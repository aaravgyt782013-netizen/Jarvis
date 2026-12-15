package com.privateagent.private_agent

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.content.pm.ServiceInfo
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.util.Log

/**
 * User-enabled DOOM hands-free microphone session.
 *
 * The foreground service owns SpeechRecognizer so the recognition session
 * is not tied to MainActivity's lifecycle while the app is backgrounded.
 * Android can still terminate it after force-stop or revoke background access.
 */
class DoomKeepAliveService : Service() {
    private var wakeLock: PowerManager.WakeLock? = null
    private var recognizer: SpeechRecognizer? = null
    private var listeningEnabled = false
    private val handler = Handler(Looper.getMainLooper())
    private var restartPending = false

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
        val launchIntent = packageManager.getLaunchIntentForPackage(packageName)
        val pendingIntent = launchIntent?.let {
            PendingIntent.getActivity(
                this, 0, it,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
        }
        val notificationBuilder = Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_lock_silent_mode_off)
            .setContentTitle("D.O.O.M is active")
            .setContentText("Hands-free microphone is active")
            .setCategory(Notification.CATEGORY_SERVICE)
            .setOngoing(true)
        pendingIntent?.let { notificationBuilder.setContentIntent(it) }
        val notification = notificationBuilder.build()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }

        val powerManager = getSystemService(Context.POWER_SERVICE) as PowerManager
        wakeLock = powerManager.newWakeLock(
            PowerManager.PARTIAL_WAKE_LOCK,
            "DOOM:HandsFreeSession"
        ).apply { setReferenceCounted(false); acquire() }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START_LISTENING -> {
                listeningEnabled = true
                getSharedPreferences(PREFS, MODE_PRIVATE).edit()
                    .putBoolean(KEY_ENABLED, true).apply()
                startRecognition()
            }
            ACTION_STOP_LISTENING -> {
                listeningEnabled = false
                getSharedPreferences(PREFS, MODE_PRIVATE).edit()
                    .putBoolean(KEY_ENABLED, false).apply()
                handler.removeCallbacks(restartRunnable)
                restartPending = false
                destroyRecognizer()
                sendStatus("notListening")
                // Do not leave a permanent foreground notification or wake lock
                // after the user disables hands-free listening.
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                    stopForeground(STOP_FOREGROUND_REMOVE)
                } else {
                    @Suppress("DEPRECATION")
                    stopForeground(true)
                }
                stopSelf(startId)
                return START_NOT_STICKY
            }
            else -> {
                // A sticky restart is attempted only if the user had enabled the session.
                listeningEnabled = getSharedPreferences(PREFS, MODE_PRIVATE)
                    .getBoolean(KEY_ENABLED, false)
                if (listeningEnabled) scheduleRestart(500L)
            }
        }
        return START_STICKY
    }

    private fun startRecognition() {
        if (!listeningEnabled || !SpeechRecognizer.isRecognitionAvailable(this)) {
            sendStatus("unavailable")
            stopForegroundCompat()
            stopSelf()
            return
        }
        handler.removeCallbacks(restartRunnable)
        restartPending = false
        try {
            destroyRecognizer()
            val engine = SpeechRecognizer.createSpeechRecognizer(this)
            recognizer = engine
            engine.setRecognitionListener(object : RecognitionListener {
                override fun onReadyForSpeech(params: Bundle?) = sendStatus("listening")
                override fun onBeginningOfSpeech() = Unit
                override fun onRmsChanged(rmsdB: Float) {
                    sendBroadcast(Intent(ACTION_SOUND_LEVEL).setPackage(packageName)
                        .putExtra(EXTRA_LEVEL, rmsdB.toDouble()))
                }
                override fun onBufferReceived(buffer: ByteArray?) = Unit
                override fun onEndOfSpeech() = sendStatus("endOfSpeech")
                override fun onError(error: Int) {
                    Log.w(TAG, "Speech recognition error=$error")
                    sendStatus("error:$error")
                    if (error == SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS) {
                        listeningEnabled = false
                        getSharedPreferences(PREFS, MODE_PRIVATE).edit()
                            .putBoolean(KEY_ENABLED, false).apply()
                        handler.removeCallbacks(restartRunnable)
                        restartPending = false
                        stopForegroundCompat()
                        stopSelf()
                    } else {
                        scheduleRestart(retryDelay(error))
                    }
                }
                override fun onResults(results: Bundle?) {
                    val matches = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                        ?: arrayListOf()
                    val best = matches.firstOrNull().orEmpty()
                    if (best.isNotBlank()) {
                        sendBroadcast(Intent(ACTION_SPEECH_RESULT).setPackage(packageName)
                            .putExtra(EXTRA_TEXT, best)
                            .putStringArrayListExtra(EXTRA_CANDIDATES, ArrayList(matches))
                            .putExtra(EXTRA_FINAL, true))
                    }
                    scheduleRestart(180L)
                }
                override fun onPartialResults(partialResults: Bundle?) = Unit
                override fun onEvent(eventType: Int, params: Bundle?) = Unit
            })
            val speechIntent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, false)
                putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 5)
                putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, packageName)
                putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 2200L)
                putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 1800L)
                putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_MINIMUM_LENGTH_MILLIS, 150L)
            }
            engine.startListening(speechIntent)
        } catch (e: Exception) {
            Log.e(TAG, "Unable to start SpeechRecognizer", e)
            destroyRecognizer()
            scheduleRestart(700L)
        }
    }

    private fun retryDelay(error: Int): Long = when (error) {
        SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> 180L
        SpeechRecognizer.ERROR_RECOGNIZER_BUSY, SpeechRecognizer.ERROR_CLIENT -> 350L
        else -> 700L
    }

    private fun scheduleRestart(delayMs: Long) {
        if (!listeningEnabled || restartPending) return
        restartPending = true
        handler.removeCallbacks(restartRunnable)
        handler.postDelayed(restartRunnable, delayMs)
    }

    private val restartRunnable = Runnable {
        restartPending = false
        if (listeningEnabled) startRecognition()
    }

    private fun stopForegroundCompat() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            stopForeground(STOP_FOREGROUND_REMOVE)
        } else {
            @Suppress("DEPRECATION")
            stopForeground(true)
        }
    }

    private fun destroyRecognizer() {
        try { recognizer?.cancel() } catch (_: Exception) {}
        try { recognizer?.destroy() } catch (_: Exception) {}
        recognizer = null
    }

    private fun sendStatus(status: String) {
        sendBroadcast(Intent(ACTION_SPEECH_STATUS).setPackage(packageName)
            .putExtra(EXTRA_STATUS, status))
    }

    override fun onDestroy() {
        listeningEnabled = false
        handler.removeCallbacksAndMessages(null)
        destroyRecognizer()
        try { wakeLock?.let { if (it.isHeld) it.release() } } catch (_: Exception) {}
        wakeLock = null
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "DOOM hands-free assistant",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Shows when DOOM's microphone assistant is active."
                setShowBadge(false)
            }
            getSystemService(NotificationManager::class.java)
                .createNotificationChannel(channel)
        }
    }

    companion object {
        const val CHANNEL_ID = "doom_hands_free"
        const val NOTIFICATION_ID = 7301
        const val ACTION_START_LISTENING = "com.privateagent.doom.START_LISTENING"
        const val ACTION_STOP_LISTENING = "com.privateagent.doom.STOP_LISTENING"
        const val ACTION_SPEECH_RESULT = "com.privateagent.doom.SPEECH_RESULT"
        const val ACTION_SPEECH_STATUS = "com.privateagent.doom.SPEECH_STATUS"
        const val ACTION_SOUND_LEVEL = "com.privateagent.doom.SOUND_LEVEL"
        const val EXTRA_TEXT = "text"
        const val EXTRA_CANDIDATES = "candidates"
        const val EXTRA_FINAL = "isFinal"
        const val EXTRA_STATUS = "status"
        const val EXTRA_LEVEL = "level"
        private const val PREFS = "doom_hands_free"
        private const val KEY_ENABLED = "enabled"
        private const val TAG = "DOOM_VOICE"
    }
}
