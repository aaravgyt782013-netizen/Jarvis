package com.privateagent.private_agent

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.content.pm.ServiceInfo
import android.util.Log

/**
 * Owns DOOM's microphone session independently of MainActivity.
 * It runs only after the user explicitly starts voice mode from the visible app.
 */
class DoomVoiceService : Service() {
    private val handler = Handler(Looper.getMainLooper())
    private var recognizer: SpeechRecognizer? = null
    private var continuous = true
    private var manual = false
    private var restartPending = false
    private var mediaSuppressionUntil = 0L
    private var sessionRequested = false

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
        startForegroundCompat()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                sessionRequested = false
                stopRecognition()
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_MEDIA_STARTED -> {
                val duration = intent.getLongExtra(EXTRA_DURATION_MS, 30000L)
                mediaSuppressionUntil = System.currentTimeMillis() + duration
                destroyRecognizer()
                if (sessionRequested && continuous) scheduleRestart(1200L)
            }
            ACTION_START -> {
                sessionRequested = true
                continuous = intent.getBooleanExtra(EXTRA_CONTINUOUS, true)
                manual = intent.getBooleanExtra(EXTRA_MANUAL, false)
                if (manual) mediaSuppressionUntil = 0L
                startRecognition()
            }
        }
        return START_STICKY
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "DOOM voice session",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Visible indicator while DOOM is actively using the microphone."
                setShowBadge(false)
            }
            getSystemService(NotificationManager::class.java)
                .createNotificationChannel(channel)
        }
    }

    private fun startForegroundCompat() {
        val launch = packageManager.getLaunchIntentForPackage(packageName)
        val pending = launch?.let {
            PendingIntent.getActivity(this, 71, it,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        }
        val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(this, CHANNEL_ID)
        } else {
            Notification.Builder(this)
        }
        val notification = builder
            .setSmallIcon(R.drawable.doom_icon)
            .setContentTitle("D.O.O.M is listening")
            .setContentText("Microphone session active — tap to open controls")
            .setCategory(Notification.CATEGORY_SERVICE)
            .setOngoing(true)
            .also { notificationBuilder -> pending?.let(notificationBuilder::setContentIntent) }
            .build()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(NOTIFICATION_ID, notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun isMediaPlaybackActive(): Boolean {
        val musicActive = try {
            (getSystemService(Context.AUDIO_SERVICE) as AudioManager).isMusicActive
        } catch (_: Exception) { false }
        return musicActive || System.currentTimeMillis() < mediaSuppressionUntil
    }

    private fun startRecognition() {
        if (checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) !=
            android.content.pm.PackageManager.PERMISSION_GRANTED) {
            emitStatus("error:microphone_permission_denied")
            sessionRequested = false
            stopSelf()
            return
        }
        if (isMediaPlaybackActive() && !manual) {
            emitStatus("paused:media_playback")
            scheduleRestart(1500L)
            return
        }
        handler.removeCallbacksAndMessages(RESTART_TOKEN)
        restartPending = false
        destroyRecognizer()
        try {
            recognizer = SpeechRecognizer.createSpeechRecognizer(this).also {
                it.setRecognitionListener(listener)
                it.startListening(buildRecognitionIntent())
            }
            emitStatus("listening")
        } catch (error: Exception) {
            Log.e(TAG, "Unable to start speech recognition", error)
            destroyRecognizer()
            if (continuous) scheduleRestart(500L) else stopSelf()
        }
    }

    private fun buildRecognitionIntent() = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
        putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
        putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
        putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 5)
        putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, packageName)
        putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 2500L)
        putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 1800L)
        putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_MINIMUM_LENGTH_MILLIS, 100L)
    }

    private val listener = object : RecognitionListener {
        override fun onReadyForSpeech(params: android.os.Bundle?) = emitStatus("listening")
        override fun onBeginningOfSpeech() {}
        override fun onRmsChanged(rmsdB: Float) = emitSound(rmsdB)
        override fun onBufferReceived(buffer: ByteArray?) {}
        override fun onEndOfSpeech() = emitStatus("endOfSpeech")
        override fun onEvent(eventType: Int, params: android.os.Bundle?) {}

        override fun onPartialResults(partialResults: android.os.Bundle?) {
            emitResults(partialResults, false)
        }

        override fun onResults(results: android.os.Bundle?) {
            emitResults(results, true)
            if (continuous) scheduleRestart(180L) else {
                emitStatus("notListening")
                handler.postDelayed({ stopSelf() }, 250L)
            }
        }

        override fun onError(error: Int) {
            emitStatus("error:$error")
            if (error == SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS) {
                continuous = false
                stopSelf()
            } else if (continuous) {
                val delay = when (error) {
                    SpeechRecognizer.ERROR_NO_MATCH,
                    SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> 180L
                    SpeechRecognizer.ERROR_RECOGNIZER_BUSY,
                    SpeechRecognizer.ERROR_CLIENT -> 350L
                    else -> 600L
                }
                scheduleRestart(delay)
            } else {
                emitStatus("notListening")
                stopSelf()
            }
        }

        override fun onSegmentResults(segmentResults: android.os.Bundle) {
            emitResults(segmentResults, false)
        }

        override fun onEndOfSegmentedSession() {
            if (continuous) scheduleRestart(180L)
        }
    }

    private fun emitResults(bundle: android.os.Bundle?, isFinal: Boolean) {
        val matches = bundle?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
            ?: arrayListOf()
        val best = matches.firstOrNull() ?: return
        val event = Intent(ACTION_EVENT).setPackage(packageName).apply {
            putExtra(EXTRA_EVENT, EVENT_RESULT)
            putExtra(EXTRA_TEXT, best)
            putExtra(EXTRA_IS_FINAL, isFinal)
            putStringArrayListExtra(EXTRA_CANDIDATES, ArrayList(matches))
        }
        sendBroadcast(event)
    }

    private fun emitStatus(status: String) {
        sendBroadcast(Intent(ACTION_EVENT).setPackage(packageName).apply {
            putExtra(EXTRA_EVENT, EVENT_STATUS)
            putExtra(EXTRA_STATUS, status)
        })
    }

    private fun emitSound(level: Float) {
        sendBroadcast(Intent(ACTION_EVENT).setPackage(packageName).apply {
            putExtra(EXTRA_EVENT, EVENT_SOUND)
            putExtra(EXTRA_LEVEL, level)
        })
    }

    private fun scheduleRestart(delayMs: Long) {
        if (!sessionRequested || !continuous || restartPending) return
        restartPending = true
        handler.removeCallbacksAndMessages(RESTART_TOKEN)
        handler.postAtTime({
            restartPending = false
            if (continuous) startRecognition()
        }, RESTART_TOKEN, android.os.SystemClock.uptimeMillis() + delayMs)
    }

    private fun destroyRecognizer() {
        try { recognizer?.cancel() } catch (_: Exception) {}
        try { recognizer?.destroy() } catch (_: Exception) {}
        recognizer = null
    }

    private fun stopRecognition() {
        sessionRequested = false
        continuous = false
        handler.removeCallbacksAndMessages(RESTART_TOKEN)
        restartPending = false
        destroyRecognizer()
        emitStatus("notListening")
    }

    override fun onDestroy() {
        stopRecognition()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        const val ACTION_EVENT = "com.privateagent.doomvoice.EVENT"
        const val ACTION_START = "com.privateagent.doomvoice.START"
        const val ACTION_STOP = "com.privateagent.doomvoice.STOP"
        const val ACTION_MEDIA_STARTED = "com.privateagent.doomvoice.MEDIA_STARTED"
        const val EXTRA_CONTINUOUS = "continuous"
        const val EXTRA_MANUAL = "manual"
        const val EXTRA_DURATION_MS = "durationMs"
        const val EXTRA_EVENT = "event"
        const val EXTRA_TEXT = "text"
        const val EXTRA_IS_FINAL = "isFinal"
        const val EXTRA_CANDIDATES = "candidates"
        const val EXTRA_STATUS = "status"
        const val EXTRA_LEVEL = "level"
        const val EVENT_RESULT = "result"
        const val EVENT_STATUS = "status"
        const val EVENT_SOUND = "sound"
        private const val CHANNEL_ID = "doom_voice_session"
        private const val NOTIFICATION_ID = 7301
        private const val TAG = "DOOM_VOICE"
        private val RESTART_TOKEN = Any()
    }
}
