package com.doom.agent

import android.app.ActivityManager
import android.app.AppOpsManager
import android.app.usage.UsageStatsManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.MediaRecorder
import android.net.Uri
import android.os.BatteryManager
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.os.StatFs
import android.provider.MediaStore
import android.provider.Settings
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.util.Base64
import androidx.core.content.FileProvider
import io.flutter.embedding.android.FlutterActivity
import io.flutter.embedding.engine.FlutterEngine
import io.flutter.plugin.common.MethodChannel
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Calendar
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.PI
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Bridges Flutter -> [AgentAccessibilityService] via `com.doom.agent/accessibility`
 * and continuous hands-free voice via `com.doom.agent/speech`.
 */
class MainActivity : FlutterActivity() {

    private val channelName = "com.doom.agent/accessibility"
    private val speechChannelName = "com.doom.agent/speech"
    private var accessibilityChannel: MethodChannel? = null
    private var speechChannel: MethodChannel? = null
    private var speechRecognizer: SpeechRecognizer? = null
    private var recognitionIntent: Intent? = null
    private var isContinuousListening = false
    private var isRestartPending = false
    private val mainHandler = Handler(Looper.getMainLooper())

    // Background Media / Music protection (avoids audio-focus theft that pauses YouTube / music players)
    private var mediaSuppressionUntil: Long = 0L

    private fun isMediaPlaybackActive(): Boolean {
        return try {
            val audioManager = getSystemService(Context.AUDIO_SERVICE) as? AudioManager
            val musicActive = audioManager?.isMusicActive ?: false
            val suppressed = System.currentTimeMillis() < mediaSuppressionUntil
            musicActive || suppressed
        } catch (_: Exception) {
            false
        }
    }

    private var mediaPlayer: android.media.MediaPlayer? = null
    private var playResult: MethodChannel.Result? = null

    private val cameraRequestCode = 9102
    private var pendingCameraResult: MethodChannel.Result? = null
    private var currentPhotoPath: String? = null

    // Sentry Tactical Anti-Theft Watchdog
    private var sensorManager: SensorManager? = null
    private var accelerometer: Sensor? = null
    private var isSentryArmed = false
    private var lastAccelMagnitude = 0f
    private var sentryLastTriggerTime = 0L

    // Air Gestures Zero-Touch Proximity Sensor
    private var proximitySensor: Sensor? = null
    private var isAirGesturesArmed = false
    private var proximityNearTime = 0L
    private var lastWaveTime = 0L

    // Charging & Power Telemetry Receiver
    private var powerReceiver: android.content.BroadcastReceiver? = null

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == cameraRequestCode) {
            val result = pendingCameraResult
            pendingCameraResult = null
            if (resultCode == RESULT_OK && currentPhotoPath != null) {
                try {
                    val file = File(currentPhotoPath!!)
                    if (file.exists() && file.length() > 0) {
                        val bytes = file.readBytes()
                        val b64 = Base64.encodeToString(bytes, Base64.NO_WRAP)
                        result?.success(
                            mapOf(
                                "path" to file.absolutePath,
                                "base64" to b64,
                                "size" to bytes.size
                            )
                        )
                        return
                    }
                } catch (e: Exception) {
                    result?.error("CAMERA_ERROR", "Failed to process photo: ${e.message}", null)
                    return
                }
            }
            result?.error("CAMERA_CANCELLED", "User cancelled photo capture", null)
        }
    }

    override fun onDestroy() {
        stopNativeListening()
        try {
            speechRecognizer?.destroy()
            speechRecognizer = null
        } catch (_: Exception) {}
        try {
            mediaPlayer?.let {
                if (it.isPlaying) it.stop()
                it.release()
            }
        } catch (_: Exception) {}
        mediaPlayer = null
        playResult = null
        try {
            sensorManager?.unregisterListener(sentrySensorListener)
        } catch (_: Exception) {}
        try {
            sensorManager?.unregisterListener(airGestureListener)
        } catch (_: Exception) {}
        try {
            if (powerReceiver != null) {
                unregisterReceiver(powerReceiver)
                powerReceiver = null
            }
        } catch (_: Exception) {}
        isSentryArmed = false
        isAirGesturesArmed = false
        super.onDestroy()
    }

    private val sentrySensorListener = object : SensorEventListener {
        override fun onSensorChanged(event: SensorEvent?) {
            if (!isSentryArmed || event == null) return
            val x = event.values[0]
            val y = event.values[1]
            val z = event.values[2]
            val magnitude = sqrt((x * x + y * y + z * z).toDouble()).toFloat()
            if (lastAccelMagnitude == 0f) {
                lastAccelMagnitude = magnitude
                return
            }
            val delta = Math.abs(magnitude - lastAccelMagnitude)
            lastAccelMagnitude = magnitude
            // Sensitivity threshold for pick-up / movement
            if (delta > 2.2f) {
                val now = System.currentTimeMillis()
                if (now - sentryLastTriggerTime > 6000L) { // Debounce 6 seconds
                    sentryLastTriggerTime = now
                    triggerSentryAlarm(delta)
                }
            }
        }
        override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}
    }

    private fun triggerSentryAlarm(deltaMagnitude: Float) {
        mainHandler.post {
            captureFrontCameraPhotoSilent { photoBase64, photoPath ->
                val payload = mapOf(
                    "type" to "sentry_breach",
                    "timestamp" to System.currentTimeMillis(),
                    "delta" to deltaMagnitude.toDouble(),
                    "base64" to (photoBase64 ?: ""),
                    "path" to (photoPath ?: "")
                )
                accessibilityChannel?.invokeMethod("onSentryMovementDetected", payload)
            }
        }
    }

    private fun captureFrontCameraPhotoSilent(onCaptured: (String?, String?) -> Unit) {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
                val cm = getSystemService(Context.CAMERA_SERVICE) as? CameraManager
                val frontCameraId = cm?.cameraIdList?.firstOrNull { id ->
                    val chars = cm.getCameraCharacteristics(id)
                    chars.get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_FRONT
                } ?: cm?.cameraIdList?.firstOrNull()

                if (frontCameraId != null && cm != null) {
                    val photoDir = File(cacheDir, "sentry_snapshots").apply { mkdirs() }
                    val photoFile = File(photoDir, "sentry_intruder_${System.currentTimeMillis()}.jpg")

                    val reader = android.media.ImageReader.newInstance(640, 480, android.graphics.ImageFormat.JPEG, 2)
                    reader.setOnImageAvailableListener({ ir ->
                        try {
                            val img = ir.acquireLatestImage()
                            if (img != null) {
                                val buffer = img.planes[0].buffer
                                val bytes = ByteArray(buffer.remaining())
                                buffer.get(bytes)
                                img.close()
                                photoFile.writeBytes(bytes)
                                val b64 = Base64.encodeToString(bytes, Base64.NO_WRAP)
                                onCaptured(b64, photoFile.absolutePath)
                                return@setOnImageAvailableListener
                            }
                        } catch (_: Exception) {}
                        onCaptured(null, null)
                    }, mainHandler)

                    cm.openCamera(frontCameraId, object : CameraDevice.StateCallback() {
                        override fun onOpened(camera: CameraDevice) {
                            try {
                                val captureBuilder = camera.createCaptureRequest(CameraDevice.TEMPLATE_STILL_CAPTURE)
                                captureBuilder.addTarget(reader.surface)
                                camera.createCaptureSession(listOf(reader.surface), object : android.hardware.camera2.CameraCaptureSession.StateCallback() {
                                    override fun onConfigured(session: android.hardware.camera2.CameraCaptureSession) {
                                        try {
                                            session.capture(captureBuilder.build(), object : android.hardware.camera2.CameraCaptureSession.CaptureCallback() {
                                                override fun onCaptureCompleted(s: android.hardware.camera2.CameraCaptureSession, request: android.hardware.camera2.CaptureRequest, total: android.hardware.camera2.TotalCaptureResult) {
                                                    mainHandler.postDelayed({
                                                        try { camera.close() } catch (_: Exception) {}
                                                    }, 500L)
                                                }
                                            }, mainHandler)
                                        } catch (_: Exception) {
                                            try { camera.close() } catch (_: Exception) {}
                                            onCaptured(null, null)
                                        }
                                    }
                                    override fun onConfigureFailed(session: android.hardware.camera2.CameraCaptureSession) {
                                        try { camera.close() } catch (_: Exception) {}
                                        onCaptured(null, null)
                                    }
                                }, mainHandler)
                            } catch (e: Exception) {
                                try { camera.close() } catch (_: Exception) {}
                                onCaptured(null, null)
                            }
                        }
                        override fun onDisconnected(camera: CameraDevice) {
                            try { camera.close() } catch (_: Exception) {}
                            onCaptured(null, null)
                        }
                        override fun onError(camera: CameraDevice, error: Int) {
                            try { camera.close() } catch (_: Exception) {}
                            onCaptured(null, null)
                        }
                    }, mainHandler)
                    return
                }
            }
        } catch (_: Exception) {}
        onCaptured(null, null)
    }

    // -----------------------------------------------------------------
    // Air Gestures Zero-Touch Proximity Sensor Listener & Dispatcher
    // -----------------------------------------------------------------
    private val airGestureListener = object : SensorEventListener {
        override fun onSensorChanged(event: SensorEvent?) {
            if (!isAirGesturesArmed || event == null) return
            val distance = event.values[0]
            val maxRange = event.sensor.maximumRange
            val isNear = (distance < maxRange && distance <= 4.0f) || distance == 0f

            val now = System.currentTimeMillis()
            if (isNear) {
                if (proximityNearTime == 0L) {
                    proximityNearTime = now
                    android.util.Log.d("DOOM_GESTURE", "Proximity near started at $now")
                }
            } else {
                if (proximityNearTime > 0L) {
                    val duration = now - proximityNearTime
                    proximityNearTime = 0L
                    android.util.Log.d("DOOM_GESTURE", "Proximity far: duration=${duration}ms")

                    if (duration in 25..800) {
                        val waveDelta = now - lastWaveTime
                        if (waveDelta in 80..1200) {
                            lastWaveTime = 0L
                            dispatchAirGesture("double_wave", duration)
                        } else {
                            lastWaveTime = now
                            mainHandler.postDelayed({
                                if (lastWaveTime == now) {
                                    dispatchAirGesture("wave", duration)
                                }
                            }, 400L)
                        }
                    } else if (duration in 801..3500) {
                        dispatchAirGesture("palm_hover", duration)
                    }
                }
            }
        }
        override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}
    }

    private fun dispatchAirGesture(gesture: String, durationMs: Long) {
        mainHandler.post {
            val payload = mapOf(
                "gesture" to gesture,
                "durationMs" to durationMs,
                "timestamp" to System.currentTimeMillis()
            )
            accessibilityChannel?.invokeMethod("onAirGesture", payload)
        }
    }

    // -----------------------------------------------------------------
    // Doom Reactor Charging & Battery Telemetry Receiver
    // -----------------------------------------------------------------
    private fun setupPowerReceiver() {
        if (powerReceiver != null) return
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_POWER_CONNECTED)
            addAction(Intent.ACTION_POWER_DISCONNECTED)
        }
        powerReceiver = object : android.content.BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) {
                val action = intent?.action ?: return
                val isConnected = action == Intent.ACTION_POWER_CONNECTED
                val telemetry = getBatteryTelemetryDetails(isConnected)
                mainHandler.post {
                    if (isConnected) {
                        accessibilityChannel?.invokeMethod("onPowerConnected", telemetry)
                    } else {
                        accessibilityChannel?.invokeMethod("onPowerDisconnected", telemetry)
                    }
                }
            }
        }
        try {
            registerReceiver(powerReceiver, filter)
        } catch (_: Exception) {}
    }

    private fun getBatteryTelemetryDetails(forceChargingState: Boolean? = null): Map<String, Any> {
        val bm = getSystemService(Context.BATTERY_SERVICE) as? BatteryManager
        val batteryIntent = registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val level = bm?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY) ?: -1
        val isCharging = forceChargingState ?: (if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) bm?.isCharging ?: false else false)
        val voltageMv = batteryIntent?.getIntExtra(BatteryManager.EXTRA_VOLTAGE, 0) ?: 0
        val tempRaw = batteryIntent?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0) ?: 0
        val tempC = tempRaw / 10.0
        val plugged = batteryIntent?.getIntExtra(BatteryManager.EXTRA_PLUGGED, -1) ?: -1

        val currentUa = bm?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CURRENT_NOW) ?: 0
        val currentMa = Math.abs(currentUa) / 1000

        val chargeType = when (plugged) {
            BatteryManager.BATTERY_PLUGGED_AC -> "AC Turbo / Wall Adapter"
            BatteryManager.BATTERY_PLUGGED_USB -> "USB Bus Terminal"
            BatteryManager.BATTERY_PLUGGED_WIRELESS -> "Wireless Inductive Flux"
            else -> if (isCharging) "Direct Power Line" else "Internal Arc Core"
        }

        val volts = if (voltageMv > 0) voltageMv / 1000.0 else 4.0
        val amps = if (currentMa > 0) currentMa / 1000.0 else if (isCharging) 2.5 else 0.4
        val wattage = volts * amps

        return mapOf(
            "isCharging" to isCharging,
            "batteryLevel" to level,
            "voltageMv" to voltageMv,
            "temperatureC" to tempC,
            "currentMa" to currentMa,
            "chargeType" to chargeType,
            "wattage" to (Math.round(wattage * 10.0) / 10.0),
            "timestamp" to System.currentTimeMillis()
        )
    }

    private fun getTargetFolder(name: String?): File {
        return when (name?.lowercase()?.trim()) {
            "documents", "document", "docs" -> {
                Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOCUMENTS)
            }
            "pictures", "picture", "images", "photos" -> {
                Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES)
            }
            "music", "audio" -> {
                Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MUSIC)
            }
            "dcim" -> {
                Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DCIM)
            }
            "download", "downloads", null, "" -> {
                Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
            }
            else -> {
                val custom = File(Environment.getExternalStorageDirectory(), name)
                if (custom.exists() || custom.mkdirs()) custom else Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
            }
        }.apply { mkdirs() }
    }

    private fun obtainSpeechRecognizer(): SpeechRecognizer {
        // ALWAYS use standard SpeechRecognizer.createSpeechRecognizer(this),
        // which connects to Google's robust Speech Services (com.google.android.tts).
        // DO NOT use createOnDeviceSpeechRecognizer on Android 12+ / Motorola,
        // because Motorola delegates it to AiAiSpeechRecognitionService (com.google.android.as)
        // which crashes with java.io.InterruptedIOException in PipedOutputStream.
        return SpeechRecognizer.createSpeechRecognizer(this)
    }

    private fun containsWakeWord(text: String): Boolean {
        val lower = text.lowercase()
        return lower.contains("doom") ||
               lower.contains("javis") ||
               lower.contains("jervis") ||
               lower.contains("jarves") ||
               lower.contains("jarvice") ||
               lower.contains("charvis") ||
               lower.contains("travis") ||
               lower.contains("service") ||
               lower.contains("davis") ||
               lower.contains("davies") ||
               lower.contains("harvest") ||
               lower.contains("jarvi") ||
               lower.contains("google") ||
               lower.contains("j.a.r.v.i.s")
    }

    private fun safeCancelAndDestroy() {
        try {
            speechRecognizer?.destroy()
        } catch (_: Exception) {}
        speechRecognizer = null
    }

    private val restartRunnable = Runnable {
        isRestartPending = false
        if (!isContinuousListening) return@Runnable

        // If background music or media is actively playing on the phone,
        // DO NOT start SpeechRecognizer. Calling startListening() forces Google Speech Services
        // to request audio focus (AUDIOFOCUS_GAIN_TRANSIENT), which causes active media players
        // (YouTube, Spotify, etc.) to pause and resume in an endless loop.
        if (isMediaPlaybackActive()) {
            android.util.Log.d("DOOM_VOICE", "Media/Music playback is active on device. Deferring SpeechRecognizer restart.")
            scheduleRestart(1500L)
            return@Runnable
        }

        try {
            safeCancelAndDestroy()
            val recognizer = obtainSpeechRecognizer().apply {
                setRecognitionListener(recognitionListener)
            }
            speechRecognizer = recognizer
            val intent = recognitionIntent ?: buildRecognitionIntent()
            recognizer.startListening(intent)
            android.util.Log.i("DOOM_VOICE", "restartRunnable: recognizer restarted cleanly")
        } catch (e: Exception) {
            android.util.Log.e("DOOM_VOICE", "restartRunnable failed: ${e.message}")
            safeCancelAndDestroy()
            scheduleRestart(150L)
        }
    }

    private fun scheduleRestart(delayMillis: Long) {
        if (!isContinuousListening) return
        isRestartPending = true
        mainHandler.removeCallbacks(restartRunnable)
        mainHandler.postDelayed(restartRunnable, delayMillis)
    }

    private val recognitionListener = object : RecognitionListener {
        override fun onReadyForSpeech(params: Bundle?) {
            isRestartPending = false
            mainHandler.post {
                speechChannel?.invokeMethod("onSpeechStatus", "listening")
            }
        }

        override fun onBeginningOfSpeech() {}

        override fun onRmsChanged(rmsdB: Float) {
            mainHandler.post {
                speechChannel?.invokeMethod("onSoundLevel", rmsdB.toDouble())
            }
        }

        override fun onBufferReceived(buffer: ByteArray?) {}

        override fun onEndOfSpeech() {
            mainHandler.post {
                speechChannel?.invokeMethod("onSpeechStatus", "endOfSpeech")
            }
        }

        override fun onError(error: Int) {
            android.util.Log.i("DOOM_VOICE", "onError: code=$error, isContinuous=$isContinuousListening")
            mainHandler.post {
                speechChannel?.invokeMethod("onSpeechStatus", "error:$error")
            }

            if (!isContinuousListening) {
                mainHandler.post {
                    speechChannel?.invokeMethod("onSpeechStatus", "notListening")
                }
                return
            }

            // Only stop if user explicitly revoked permission
            if (error == SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS) {
                isContinuousListening = false
                safeCancelAndDestroy()
                mainHandler.post {
                    speechChannel?.invokeMethod("onSpeechStatus", "notListening")
                }
                return
            }

            // For all timeouts, silence, client hiccups, busy signals, audio glitches:
            // Destroy and re-arm cleanly so listening never stops!
            safeCancelAndDestroy()
            val delay = when (error) {
                SpeechRecognizer.ERROR_NO_MATCH,
                SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> 50L
                SpeechRecognizer.ERROR_RECOGNIZER_BUSY,
                SpeechRecognizer.ERROR_CLIENT -> 120L
                else -> 250L
            }
            scheduleRestart(delay)
        }

        override fun onResults(results: Bundle?) {
            val matches = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
            val best = matches?.firstOrNull { containsWakeWord(it) } ?: matches?.firstOrNull() ?: ""
            android.util.Log.i("DOOM_VOICE", "onResults: best='$best', matches=$matches")
            if (best.isNotEmpty()) {
                mainHandler.post {
                    speechChannel?.invokeMethod(
                        "onSpeechResult",
                        mapOf(
                            "text" to best,
                            "isFinal" to true,
                            "candidates" to (matches ?: emptyList<String>())
                        )
                    )
                }
            }

            if (isContinuousListening) {
                scheduleRestart(50L)
            } else {
                mainHandler.post {
                    speechChannel?.invokeMethod("onSpeechStatus", "notListening")
                }
            }
        }

        override fun onPartialResults(partialResults: Bundle?) {
            val matches = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
            val best = matches?.firstOrNull { containsWakeWord(it) } ?: matches?.firstOrNull() ?: ""
            if (best.isNotEmpty()) {
                mainHandler.post {
                    speechChannel?.invokeMethod(
                        "onSpeechResult",
                        mapOf(
                            "text" to best,
                            "isFinal" to false,
                            "candidates" to (matches ?: emptyList<String>())
                        )
                    )
                }
            }
        }

        override fun onSegmentResults(segmentResults: Bundle) {
            val matches = segmentResults.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
            val best = matches?.firstOrNull { containsWakeWord(it) } ?: matches?.firstOrNull() ?: ""
            if (best.isNotEmpty()) {
                mainHandler.post {
                    speechChannel?.invokeMethod(
                        "onSpeechResult",
                        mapOf(
                            "text" to best,
                            "isFinal" to false,
                            "candidates" to (matches ?: emptyList<String>())
                        )
                    )
                }
            }
        }

        override fun onEndOfSegmentedSession() {
            if (isContinuousListening) {
                scheduleRestart(50L)
            }
        }

        override fun onEvent(eventType: Int, params: Bundle?) {}
    }

    private fun startNativeListening(continuous: Boolean, manual: Boolean = false) {
        if (manual) {
            // User explicitly initiated voice command (e.g. tap on HUD or mic);
            // clear media suppression so the command is processed immediately.
            mediaSuppressionUntil = 0L
        } else if (isMediaPlaybackActive()) {
            android.util.Log.i("DOOM_VOICE", "startNativeListening: media is playing and manual=false, deferring speech recognition.")
            isContinuousListening = continuous
            scheduleRestart(1500L)
            return
        }

        if (isContinuousListening && continuous && speechRecognizer != null) {
            android.util.Log.i("DOOM_VOICE", "startNativeListening: already listening continuously, skipping redundant restart")
            return
        }
        android.util.Log.i("DOOM_VOICE", "startNativeListening: continuous=$continuous, manual=$manual")
        isContinuousListening = continuous
        mainHandler.removeCallbacks(restartRunnable)
        isRestartPending = false
        mainHandler.post {
            try {
                safeCancelAndDestroy()
                val recognizer = obtainSpeechRecognizer().apply {
                    setRecognitionListener(recognitionListener)
                }
                speechRecognizer = recognizer
                val intent = buildRecognitionIntent()
                recognitionIntent = intent
                recognizer.startListening(intent)
                speechChannel?.invokeMethod("onSpeechStatus", "listening")
            } catch (e: Exception) {
                android.util.Log.e("DOOM_VOICE", "startNativeListening failed: ${e.message}")
                safeCancelAndDestroy()
                speechChannel?.invokeMethod("onSpeechStatus", "error:${e.message}")
            }
        }
    }

    private fun stopNativeListening() {
        android.util.Log.i("DOOM_VOICE", "stopNativeListening called")
        isContinuousListening = false
        mainHandler.removeCallbacks(restartRunnable)
        isRestartPending = false
        mainHandler.post {
            safeCancelAndDestroy()
            speechChannel?.invokeMethod("onSpeechStatus", "notListening")
        }
    }

    private fun buildRecognitionIntent(): Intent {
        return Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 5)
            putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, packageName)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 3000L)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 2500L)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_MINIMUM_LENGTH_MILLIS, 100L)
        }
    }

    override fun configureFlutterEngine(flutterEngine: FlutterEngine) {
        super.configureFlutterEngine(flutterEngine)

        // Native Continuous Speech Channel
        val sChannel = MethodChannel(flutterEngine.dartExecutor.binaryMessenger, speechChannelName)
        speechChannel = sChannel
        sChannel.setMethodCallHandler { call, result ->
            when (call.method) {
                "startListening" -> {
                    val continuous = call.argument<Boolean>("continuous") ?: true
                    val manual = call.argument<Boolean>("manual") ?: false
                    startNativeListening(continuous, manual)
                    result.success(true)
                }
                "stopListening" -> {
                    stopNativeListening()
                    result.success(true)
                }
                "notifyMediaStarted" -> {
                    val durationMs = (call.argument<Number>("durationMs")?.toLong()) ?: 30000L
                    mediaSuppressionUntil = System.currentTimeMillis() + durationMs
                    android.util.Log.i("DOOM_VOICE", "notifyMediaStarted: suppressing speech recognition for ${durationMs}ms")
                    safeCancelAndDestroy()
                    scheduleRestart(1500L)
                    result.success(true)
                }
                "isAvailable" -> {
                    val available = SpeechRecognizer.isRecognitionAvailable(this)
                    result.success(available)
                }
                "recordVoiceSample" -> {
                    val durationMs = (call.argument<Number>("durationMs") ?: 3500).toInt()
                    val fileName = call.argument<String>("fileName")
                        ?: "voice_sample_${System.currentTimeMillis()}.wav"
                    Thread {
                        try {
                            val res = recordVoiceSampleInternal(durationMs, fileName)
                            mainHandler.post { result.success(res) }
                        } catch (e: Exception) {
                            mainHandler.post { result.error("VOICE_RECORD_ERROR", e.message, null) }
                        }
                    }.start()
                }
                "extractVoiceFingerprint" -> {
                    val path = call.argument<String>("path") ?: ""
                    Thread {
                        try {
                            val fp = extractVoiceFingerprintInternal(path)
                            mainHandler.post { result.success(fp) }
                        } catch (e: Exception) {
                            mainHandler.post { result.error("VOICE_FP_ERROR", e.message, null) }
                        }
                    }.start()
                }
                "compareVoiceFingerprints" -> {
                    val a = (call.argument<List<Number>>("a") ?: emptyList()).map { it.toDouble() }
                    val b = (call.argument<List<Number>>("b") ?: emptyList()).map { it.toDouble() }
                    val score = compareVoiceFingerprintsInternal(a, b)
                    result.success(score)
                }
                "deleteVoiceSample" -> {
                    val path = call.argument<String>("path") ?: ""
                    try {
                        val f = File(path)
                        val deleted = if (f.exists()) f.delete() else false
                        result.success(deleted)
                    } catch (e: Exception) {
                        result.success(false)
                    }
                }
                else -> result.notImplemented()
            }
        }

        // Accessibility & System Channel
        val aChannel = MethodChannel(flutterEngine.dartExecutor.binaryMessenger, channelName)
        accessibilityChannel = aChannel
        setupPowerReceiver()
        aChannel.setMethodCallHandler { call, result ->
                val service = AgentAccessibilityService.instance
                when (call.method) {
                    "isServiceEnabled" -> result.success(
                        AgentAccessibilityService.isConnected
                    )

                    "openAccessibilitySettings" -> {
                        startActivity(
                            Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)
                                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        )
                        result.success(true)
                    }

                    "openAppInfoSettings" -> {
                        val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                            data = Uri.fromParts("package", packageName, null)
                            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        }
                        startActivity(intent)
                        result.success(true)
                    }

                    "getSmsMessages" -> {
                        val limit = (call.argument<Number>("limit") ?: 20).toInt()
                        try {
                            val messages = mutableListOf<Map<String, Any>>()
                            val cursor = contentResolver.query(
                                Uri.parse("content://sms/inbox"),
                                arrayOf("_id", "address", "body", "date", "read"),
                                null, null, "date DESC LIMIT $limit"
                            )
                            cursor?.use {
                                val addressIdx = it.getColumnIndex("address")
                                val bodyIdx = it.getColumnIndex("body")
                                val dateIdx = it.getColumnIndex("date")
                                val readIdx = it.getColumnIndex("read")
                                val idIdx = it.getColumnIndex("_id")
                                while (it.moveToNext()) {
                                    messages.add(
                                        mapOf(
                                            "id" to if (idIdx >= 0) (it.getString(idIdx) ?: "") else "",
                                            "sender" to if (addressIdx >= 0) (it.getString(addressIdx) ?: "") else "",
                                            "body" to if (bodyIdx >= 0) (it.getString(bodyIdx) ?: "") else "",
                                            "date" to if (dateIdx >= 0) it.getLong(dateIdx) else 0L,
                                            "isRead" to (if (readIdx >= 0) it.getInt(readIdx) == 1 else false)
                                        )
                                    )
                                }
                            }
                            if (messages.isEmpty()) {
                                val notifs = InboxNotificationListenerService.getRecentSms()
                                result.success(notifs)
                            } else {
                                result.success(messages)
                            }
                        } catch (e: Exception) {
                            val fallback = InboxNotificationListenerService.getRecentSms()
                            result.success(fallback)
                        }
                    }

                    "getEmailNotifications" -> {
                        result.success(InboxNotificationListenerService.getRecentEmails())
                    }

                    "isNotificationListenerEnabled" -> {
                        val flat = Settings.Secure.getString(contentResolver, "enabled_notification_listeners")
                        val enabled = flat != null && flat.contains(packageName)
                        result.success(enabled)
                    }

                    "openNotificationListenerSettings" -> {
                        val intent = Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS).apply {
                            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        }
                        startActivity(intent)
                        result.success(true)
                    }

                    "openOverlaySettings" -> {
                        val intent = Intent(
                            Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                            Uri.parse("package:$packageName")
                        ).apply {
                            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        }
                        startActivity(intent)
                        result.success(true)
                    }

                    "openBatteryOptimizationSettings" -> {
                        val intent = Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS).apply {
                            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        }
                        startActivity(intent)
                        result.success(true)
                    }

                    "getScreenSize" -> {
                        val metrics = resources.displayMetrics
                        result.success(
                            mapOf(
                                "width" to metrics.widthPixels,
                                "height" to metrics.heightPixels
                            )
                        )
                    }

                    "dumpScreen" -> {
                        if (service == null) {
                            result.error(
                                "SERVICE_OFF",
                                "DoomAgent accessibility service is not enabled",
                                null
                            )
                        } else {
                            try {
                                result.success(service.dumpScreen())
                            } catch (e: Exception) {
                                result.error("DUMP_FAILED", e.message, null)
                            }
                        }
                    }

                    "takeScreenshot" -> {
                        if (service == null) {
                            result.error(
                                "SERVICE_OFF",
                                "DoomAgent accessibility service is not enabled",
                                null
                            )
                        } else {
                            service.takeScreenshotBase64(result)
                        }
                    }

                    "clickAt" -> {
                        val x = (call.argument<Number>("x") ?: 0).toFloat()
                        val y = (call.argument<Number>("y") ?: 0).toFloat()
                        if (service == null) {
                            result.error("SERVICE_OFF", "Accessibility service is not enabled", null)
                        } else {
                            service.clickAt(x, y, result)
                        }
                    }

                    "swipe" -> {
                        val sx = (call.argument<Number>("startX") ?: 0).toFloat()
                        val sy = (call.argument<Number>("startY") ?: 0).toFloat()
                        val ex = (call.argument<Number>("endX") ?: 0).toFloat()
                        val ey = (call.argument<Number>("endY") ?: 0).toFloat()
                        val duration = (call.argument<Number>("durationMs") ?: 350).toLong()
                        if (service == null) {
                            result.error("SERVICE_OFF", "Accessibility service is not enabled", null)
                        } else {
                            service.swipe(sx, sy, ex, ey, duration, result)
                        }
                    }

                    "scroll" -> {
                        val direction = call.argument<String>("direction") ?: "down"
                        if (service == null) {
                            result.error("SERVICE_OFF", "Accessibility service is not enabled", null)
                        } else {
                            service.scroll(direction, result)
                        }
                    }

                    "typeText" -> {
                        val text = call.argument<String>("text") ?: ""
                        if (service == null) {
                            result.error("SERVICE_OFF", "Accessibility service is not enabled", null)
                        } else {
                            result.success(service.typeText(text))
                        }
                    }

                    "pressKey" -> {
                        val key = call.argument<String>("key") ?: ""
                        if (service == null) {
                            result.error("SERVICE_OFF", "Accessibility service is not enabled", null)
                        } else {
                            result.success(service.pressKey(key))
                        }
                    }

                    "getBatteryStatus" -> {
                        try {
                            val bm = getSystemService(android.content.Context.BATTERY_SERVICE) as? android.os.BatteryManager
                            val level = bm?.getIntProperty(android.os.BatteryManager.BATTERY_PROPERTY_CAPACITY) ?: -1
                            val isCharging = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.M) {
                                bm?.isCharging ?: false
                            } else {
                                false
                            }
                            result.success(mapOf("level" to level, "isCharging" to isCharging))
                        } catch (e: Exception) {
                            result.success(mapOf("level" to -1, "isCharging" to false))
                        }
                    }

                    "setTorch" -> {
                        val enable = call.argument<Boolean>("enable") ?: false
                        try {
                            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.M) {
                                val cm = getSystemService(android.content.Context.CAMERA_SERVICE) as? android.hardware.camera2.CameraManager
                                val cameraId = cm?.cameraIdList?.firstOrNull()
                                if (cameraId != null) {
                                    cm.setTorchMode(cameraId, enable)
                                    result.success(true)
                                } else {
                                    result.success(false)
                                }
                            } else {
                                result.success(false)
                            }
                        } catch (e: Exception) {
                            result.success(false)
                        }
                    }

                    "playAudioFile" -> {
                        val path = call.argument<String>("path")
                        if (path.isNullOrEmpty()) {
                            result.error("INVALID_PATH", "Audio file path is empty", null)
                            return@setMethodCallHandler
                        }
                        try {
                            playResult?.success(false)
                            playResult = result

                            mediaPlayer?.let {
                                if (it.isPlaying) it.stop()
                                it.release()
                            }
                            mediaPlayer = android.media.MediaPlayer().apply {
                                setDataSource(path)
                                setOnPreparedListener { start() }
                                setOnCompletionListener {
                                    release()
                                    mediaPlayer = null
                                    playResult?.success(true)
                                    playResult = null
                                }
                                setOnErrorListener { _, what, extra ->
                                    release()
                                    mediaPlayer = null
                                    playResult?.error("PLAY_ERROR", "MediaPlayer error $what extra $extra", null)
                                    playResult = null
                                    true
                                }
                                prepareAsync()
                            }
                        } catch (e: Exception) {
                            playResult = null
                            result.error("PLAY_FAILED", e.message, null)
                        }
                    }

                    "stopAudio" -> {
                        try {
                            mediaPlayer?.let {
                                if (it.isPlaying) it.stop()
                                it.release()
                            }
                            mediaPlayer = null
                            playResult?.success(false)
                            playResult = null
                            result.success(true)
                        } catch (e: Exception) {
                            result.success(false)
                        }
                    }

                    // ---------------------------------------------------------
                    // Doom Eye Optical Scanner (Camera Capture)
                    // ---------------------------------------------------------
                    "captureCameraPhoto" -> {
                        try {
                            val photoDir = File(cacheDir, "camera_snapshots").apply { mkdirs() }
                            val photoFile = File(photoDir, "doom_eye_${System.currentTimeMillis()}.jpg")
                            currentPhotoPath = photoFile.absolutePath
                            val photoUri = FileProvider.getUriForFile(
                                this,
                                "$packageName.fileprovider",
                                photoFile
                            )
                            val takePictureIntent = Intent(MediaStore.ACTION_IMAGE_CAPTURE).apply {
                                putExtra(MediaStore.EXTRA_OUTPUT, photoUri)
                                addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
                                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                            }
                            pendingCameraResult = result
                            startActivityForResult(takePictureIntent, cameraRequestCode)
                        } catch (e: Exception) {
                            pendingCameraResult = null
                            result.error("CAMERA_LAUNCH_FAILED", e.message, null)
                        }
                    }

                    // ---------------------------------------------------------
                    // Autonomous Macro Recorder (Doom Self-Creating Skills)
                    // ---------------------------------------------------------
                    "startMacroRecording" -> {
                        val s = AgentAccessibilityService.instance
                        if (s == null) {
                            result.error("SERVICE_OFF", "Accessibility service is not enabled", null)
                        } else {
                            s.startMacroRecording()
                            result.success(true)
                        }
                    }

                    "stopMacroRecording" -> {
                        val s = AgentAccessibilityService.instance
                        if (s == null) {
                            result.error("SERVICE_OFF", "Accessibility service is not enabled", null)
                        } else {
                            val events = s.stopMacroRecording()
                            result.success(events)
                        }
                    }

                    "isMacroRecording" -> {
                        val s = AgentAccessibilityService.instance
                        result.success(s?.getMacroRecordingStatus() ?: false)
                    }

                    // ---------------------------------------------------------
                    // 1. Direct Running System Specs Diagnostics (RAM, ROM, Battery, OS)
                    // ---------------------------------------------------------
                    "getSystemDiagnostics" -> {
                        try {
                            val actManager = getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
                            val memInfo = ActivityManager.MemoryInfo()
                            actManager.getMemoryInfo(memInfo)
                            val totalRamMb = (memInfo.totalMem / (1024 * 1024)).toInt()
                            val availRamMb = (memInfo.availMem / (1024 * 1024)).toInt()
                            val usedRamMb = totalRamMb - availRamMb

                            val statFs = StatFs(Environment.getDataDirectory().path)
                            val totalRomGb = (statFs.totalBytes.toDouble() / (1024 * 1024 * 1024)).roundToInt()
                            val freeRomGb = (statFs.availableBytes.toDouble() / (1024 * 1024 * 1024)).roundToInt()
                            val usedRomGb = totalRomGb - freeRomGb

                            val bm = getSystemService(Context.BATTERY_SERVICE) as? BatteryManager
                            val batteryLevel = bm?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY) ?: -1
                            val isCharging = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) bm?.isCharging ?: false else false

                            val batteryIntent = registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
                            val rawTemp = batteryIntent?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0) ?: 0
                            val batteryTempC = rawTemp / 10.0

                            result.success(mapOf(
                                "androidVersion" to "Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})",
                                "manufacturer" to Build.MANUFACTURER,
                                "model" to Build.MODEL,
                                "device" to Build.DEVICE,
                                "totalRamMb" to totalRamMb,
                                "availRamMb" to availRamMb,
                                "usedRamMb" to usedRamMb,
                                "totalRomGb" to totalRomGb,
                                "freeRomGb" to freeRomGb,
                                "usedRomGb" to usedRomGb,
                                "batteryLevel" to batteryLevel,
                                "isCharging" to isCharging,
                                "batteryTempC" to batteryTempC
                            ))
                        } catch (e: Exception) {
                            result.error("DIAGNOSTICS_FAILED", e.message, null)
                        }
                    }

                    // ---------------------------------------------------------
                    // 2. Direct Top Installed Apps Tool
                    // ---------------------------------------------------------
                    "getInstalledApps" -> {
                        try {
                            val pm = packageManager
                            val intent = Intent(Intent.ACTION_MAIN, null).apply {
                                addCategory(Intent.CATEGORY_LAUNCHER)
                            }
                            val resolveInfos = pm.queryIntentActivities(intent, 0)
                            val apps = resolveInfos.map { ri ->
                                val appName = ri.loadLabel(pm).toString()
                                val pkgName = ri.activityInfo.packageName
                                mapOf(
                                    "name" to appName,
                                    "packageName" to pkgName
                                )
                            }.distinctBy { it["packageName"] }.sortedBy { (it["name"] ?: "").lowercase() }

                            val limit = (call.argument<Number>("limit") ?: 10).toInt()
                            result.success(apps.take(limit))
                        } catch (e: Exception) {
                            result.error("APPS_FAILED", e.message, null)
                        }
                    }

                    // ---------------------------------------------------------
                    // 3. Most Used Apps & Screen Time Tool
                    // ---------------------------------------------------------
                    "getAppUsageStats" -> {
                        try {
                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
                                val usm = getSystemService(Context.USAGE_STATS_SERVICE) as UsageStatsManager
                                val cal = Calendar.getInstance()
                                val endTime = cal.timeInMillis
                                cal.set(Calendar.HOUR_OF_DAY, 0)
                                cal.set(Calendar.MINUTE, 0)
                                cal.set(Calendar.SECOND, 0)
                                val startTime = cal.timeInMillis

                                val stats = usm.queryUsageStats(UsageStatsManager.INTERVAL_DAILY, startTime, endTime)
                                if (stats.isNullOrEmpty()) {
                                    result.success(emptyList<Map<String, Any>>())
                                    return@setMethodCallHandler
                                }

                                val pm = packageManager
                                val list = stats.filter { it.totalTimeInForeground > 60000L }
                                    .sortedByDescending { it.totalTimeInForeground }
                                    .take(10)
                                    .map { stat ->
                                        val appName = try {
                                            val appInfo = pm.getApplicationInfo(stat.packageName, 0)
                                            pm.getApplicationLabel(appInfo).toString()
                                        } catch (_: Exception) {
                                            stat.packageName
                                        }
                                        val minutes = stat.totalTimeInForeground / (1000 * 60)
                                        val hours = minutes / 60
                                        val remMin = minutes % 60
                                        val formatted = if (hours > 0) "${hours}h ${remMin}m" else "${remMin}m"
                                        mapOf(
                                            "name" to appName,
                                            "packageName" to stat.packageName,
                                            "minutes" to minutes,
                                            "formatted" to formatted
                                        )
                                    }
                                result.success(list)
                            } else {
                                result.success(emptyList<Map<String, Any>>())
                            }
                        } catch (e: Exception) {
                            result.error("USAGE_STATS_FAILED", e.message, null)
                        }
                    }

                    "hasUsageStatsPermission" -> {
                        val appOps = getSystemService(Context.APP_OPS_SERVICE) as AppOpsManager
                        val mode = appOps.checkOpNoThrow(
                            AppOpsManager.OPSTR_GET_USAGE_STATS,
                            Process.myUid(),
                            packageName
                        )
                        result.success(mode == AppOpsManager.MODE_ALLOWED)
                    }

                    "openUsageStatsSettings" -> {
                        startActivity(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                        result.success(true)
                    }

                    // ---------------------------------------------------------
                    // 4. Direct Phone Storage CRUD File Tool
                    // ---------------------------------------------------------
                    "manageStorageFile" -> {
                        val action = (call.argument<String>("action") ?: "read").lowercase()
                        val folderName = call.argument<String>("folder") ?: "Download"
                        val fileName = call.argument<String>("fileName") ?: ""
                        val content = call.argument<String>("content") ?: ""
                        val append = call.argument<Boolean>("append") ?: false

                        try {
                            val targetDir = getTargetFolder(folderName)
                            when (action) {
                                "create", "write" -> {
                                    if (fileName.isEmpty()) {
                                        result.error("INVALID_FILE", "File name cannot be empty", null)
                                        return@setMethodCallHandler
                                    }
                                    val file = File(targetDir, fileName)
                                    if (append && file.exists()) {
                                        file.appendText(content)
                                    } else {
                                        file.writeText(content)
                                    }
                                    val uri = Uri.fromFile(file)
                                    sendBroadcast(Intent(Intent.ACTION_MEDIA_SCANNER_SCAN_FILE, uri))
                                    result.success(mapOf(
                                        "success" to true,
                                        "path" to file.absolutePath,
                                        "size" to file.length(),
                                        "message" to "File $fileName successfully written to $folderName."
                                    ))
                                }
                                "read" -> {
                                    val file = File(targetDir, fileName)
                                    if (!file.exists()) {
                                        result.error("NOT_FOUND", "File $fileName not found in $folderName", null)
                                        return@setMethodCallHandler
                                    }
                                    val text = file.readText()
                                    result.success(mapOf(
                                        "success" to true,
                                        "content" to text,
                                        "path" to file.absolutePath,
                                        "size" to file.length()
                                    ))
                                }
                                "list" -> {
                                    val files = targetDir.listFiles()?.map { f ->
                                        mapOf(
                                            "name" to f.name,
                                            "path" to f.absolutePath,
                                            "isDirectory" to f.isDirectory,
                                            "size" to f.length(),
                                            "lastModified" to f.lastModified()
                                        )
                                    } ?: emptyList<Map<String, Any>>()
                                    result.success(mapOf(
                                        "success" to true,
                                        "folder" to targetDir.absolutePath,
                                        "files" to files
                                    ))
                                }
                                "delete" -> {
                                    val file = File(targetDir, fileName)
                                    val deleted = if (file.exists()) file.delete() else false
                                    result.success(mapOf(
                                        "success" to deleted,
                                        "message" to if (deleted) "File $fileName deleted." else "File $fileName could not be deleted."
                                    ))
                                }
                                else -> result.error("UNKNOWN_ACTION", "Action $action not recognized", null)
                            }
                        } catch (e: Exception) {
                            result.error("STORAGE_ERROR", e.message, null)
                        }
                    }

                    // ---------------------------------------------------------
                    // 5. Tactical Sentry Mode Anti-Theft Watchdog
                    // ---------------------------------------------------------
                    "startSentryMode" -> {
                        try {
                            if (sensorManager == null) {
                                sensorManager = getSystemService(Context.SENSOR_SERVICE) as SensorManager
                                accelerometer = sensorManager?.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
                            }
                            isSentryArmed = true
                            lastAccelMagnitude = 0f
                            sentryLastTriggerTime = 0L
                            sensorManager?.registerListener(sentrySensorListener, accelerometer, SensorManager.SENSOR_DELAY_NORMAL)
                            result.success(true)
                        } catch (e: Exception) {
                            isSentryArmed = false
                            result.error("SENTRY_FAILED", e.message, null)
                        }
                    }

                    "stopSentryMode" -> {
                        isSentryArmed = false
                        try {
                            sensorManager?.unregisterListener(sentrySensorListener)
                        } catch (_: Exception) {}
                        android.util.Log.i("SENTRY_WATCHDOG", "Sentry mode stopped and sensor listener detached.")
                        result.success(true)
                    }

                    "isSentryArmed" -> {
                        result.success(isSentryArmed)
                    }

                    // ---------------------------------------------------------
                    // 6. Doctor Doom Zero-Touch Air Gestures
                    // ---------------------------------------------------------
                    "startAirGestures" -> {
                        try {
                            if (sensorManager == null) {
                                sensorManager = getSystemService(Context.SENSOR_SERVICE) as SensorManager
                            }
                            proximitySensor = sensorManager?.getDefaultSensor(Sensor.TYPE_PROXIMITY)
                            if (proximitySensor == null) {
                                result.success(false)
                            } else {
                                isAirGesturesArmed = true
                                proximityNearTime = 0L
                                lastWaveTime = 0L
                                sensorManager?.registerListener(airGestureListener, proximitySensor, SensorManager.SENSOR_DELAY_UI)
                                result.success(true)
                            }
                        } catch (e: Exception) {
                            isAirGesturesArmed = false
                            result.error("AIR_GESTURE_ERROR", e.message, null)
                        }
                    }

                    "stopAirGestures" -> {
                        isAirGesturesArmed = false
                        try {
                            sensorManager?.unregisterListener(airGestureListener)
                        } catch (_: Exception) {}
                        result.success(true)
                    }

                    "isAirGesturesArmed" -> {
                        result.success(isAirGesturesArmed)
                    }

                    // ---------------------------------------------------------
                    // 7. Doom Reactor Charging Telemetry
                    // ---------------------------------------------------------
                    "getChargingTelemetry" -> {
                        try {
                            val data = getBatteryTelemetryDetails()
                            result.success(data)
                        } catch (e: Exception) {
                            result.error("BATTERY_ERROR", e.message, null)
                        }
                    }

                    // ---------------------------------------------------------
                    // 8. Network Subnet ARP Table Scanner
                    // ---------------------------------------------------------
                    "getNetworkArpTable" -> {
                        try {
                            val arpList = mutableListOf<Map<String, String>>()
                            val file = File("/proc/net/arp")
                            if (file.exists() && file.canRead()) {
                                file.forEachLine { line ->
                                    val parts = line.trim().split("\\s+".toRegex())
                                    if (parts.size >= 4 && parts[0] != "IP" && parts[3] != "00:00:00:00:00:00") {
                                        arpList.add(mapOf(
                                            "ip" to parts[0],
                                            "mac" to parts[3],
                                            "device" to (if (parts.size > 5) parts[5] else "wlan0")
                                        ))
                                    }
                                }
                            }
                            result.success(arpList)
                        } catch (e: Exception) {
                            result.success(emptyList<Map<String, String>>())
                        }
                    }


                    else -> result.notImplemented()
                }
            }
    }


    // -------------------------------------------------------------------------
    // Voice Enrollment / Verification (DOOM Voice Lock)
    // -------------------------------------------------------------------------

    private data class VoiceSampleMetrics(
        val path: String,
        val durationMs: Long,
        val sampleRate: Int,
        val rms: Double,
        val peak: Int,
        val silenceRatio: Double,
        val clippingRatio: Double,
        val voicedFrameRatio: Double,
        val energyVariance: Double,
        val isClear: Boolean,
        val isReal: Boolean,
        val qualityScore: Double,
        val message: String
    )

    private fun recordVoiceSampleInternal(durationMs: Int, fileName: String): Map<String, Any> {
        val sampleRate = 16000
        val channelConfig = AudioFormat.CHANNEL_IN_MONO
        val audioFormat = AudioFormat.ENCODING_PCM_16BIT
        val minBuffer = AudioRecord.getMinBufferSize(sampleRate, channelConfig, audioFormat)
        val bufferSize = max(minBuffer, sampleRate) // at least 1 second buffer

        val recorder = AudioRecord(
            MediaRecorder.AudioSource.MIC,
            sampleRate,
            channelConfig,
            audioFormat,
            bufferSize
        )

        if (recorder.state != AudioRecord.STATE_INITIALIZED) {
            try { recorder.release() } catch (_: Exception) {}
            throw IllegalStateException("AudioRecord failed to initialize (mic permission or mic busy)")
        }

        val totalSamplesTarget = (sampleRate * (durationMs / 1000.0)).toInt().coerceAtLeast(sampleRate)
        val pcmData = ShortArray(totalSamplesTarget)
        var samplesReadTotal = 0
        val readBuffer = ShortArray(bufferSize / 2)

        // Pause speech recognizer while recording to avoid mic conflicts
        val wasListening = isContinuousListening
        try {
            mainHandler.post { safeCancelAndDestroy() }
            Thread.sleep(150)

            recorder.startRecording()
            val start = System.currentTimeMillis()
            while (samplesReadTotal < totalSamplesTarget) {
                val remaining = totalSamplesTarget - samplesReadTotal
                val toRead = min(readBuffer.size, remaining)
                val n = recorder.read(readBuffer, 0, toRead)
                if (n > 0) {
                    System.arraycopy(readBuffer, 0, pcmData, samplesReadTotal, n)
                    samplesReadTotal += n
                } else if (n < 0) {
                    break
                }
                // Safety timeout
                if (System.currentTimeMillis() - start > durationMs + 1500L) break
            }
        } finally {
            try {
                if (recorder.recordingState == AudioRecord.RECORDSTATE_RECORDING) {
                    recorder.stop()
                }
            } catch (_: Exception) {}
            try { recorder.release() } catch (_: Exception) {}
            if (wasListening) {
                scheduleRestart(400L)
            }
        }

        val actualSamples = if (samplesReadTotal > 0) pcmData.copyOf(samplesReadTotal) else ShortArray(0)
        val metrics = computeVoiceSampleMetrics(actualSamples, sampleRate)

        val outDir = File(cacheDir, "voice_auth").apply { mkdirs() }
        val outFile = File(outDir, if (fileName.endsWith(".wav")) fileName else "$fileName.wav")
        writeWavFile(outFile, actualSamples, sampleRate)

        return mapOf(
            "path" to outFile.absolutePath,
            "durationMs" to metrics.durationMs,
            "sampleRate" to metrics.sampleRate,
            "rms" to metrics.rms,
            "peak" to metrics.peak,
            "silenceRatio" to metrics.silenceRatio,
            "clippingRatio" to metrics.clippingRatio,
            "voicedFrameRatio" to metrics.voicedFrameRatio,
            "energyVariance" to metrics.energyVariance,
            "isClear" to metrics.isClear,
            "isReal" to metrics.isReal,
            "qualityScore" to metrics.qualityScore,
            "message" to metrics.message
        )
    }

    private fun computeVoiceSampleMetrics(samples: ShortArray, sampleRate: Int): VoiceSampleMetrics {
        val durationMs = if (sampleRate > 0) ((samples.size.toLong() * 1000L) / sampleRate) else 0L
        if (samples.isEmpty()) {
            return VoiceSampleMetrics(
                path = "",
                durationMs = durationMs,
                sampleRate = sampleRate,
                rms = 0.0,
                peak = 0,
                silenceRatio = 1.0,
                clippingRatio = 0.0,
                voicedFrameRatio = 0.0,
                energyVariance = 0.0,
                isClear = false,
                isReal = false,
                qualityScore = 0.0,
                message = "No audio captured"
            )
        }

        var sumSq = 0.0
        var peak = 0
        var clipCount = 0
        for (s in samples) {
            val v = s.toInt()
            val av = abs(v)
            if (av > peak) peak = av
            sumSq += (v.toDouble() * v.toDouble())
            if (av >= 30000) clipCount++
        }
        val rms = sqrt(sumSq / samples.size.toDouble())
        val clippingRatio = clipCount.toDouble() / samples.size.toDouble()

        val frameSize = 400 // 25ms @ 16kHz
        val hop = 160       // 10ms
        val frameRmsValues = mutableListOf<Double>()
        var silenceFrames = 0
        var voicedFrames = 0
        var i = 0
        while (i + frameSize <= samples.size) {
            var fSum = 0.0
            for (j in 0 until frameSize) {
                val v = samples[i + j].toDouble()
                fSum += v * v
            }
            val fRms = sqrt(fSum / frameSize.toDouble())
            frameRmsValues.add(fRms)
            if (fRms < 500.0) {
                silenceFrames++
            } else {
                voicedFrames++
            }
            i += hop
        }
        val totalFrames = frameRmsValues.size.coerceAtLeast(1)
        val silenceRatio = silenceFrames.toDouble() / totalFrames.toDouble()
        val voicedFrameRatio = voicedFrames.toDouble() / totalFrames.toDouble()

        val meanFrameRms = if (frameRmsValues.isNotEmpty()) frameRmsValues.average() else 0.0
        val energyVariance = if (frameRmsValues.isNotEmpty()) {
            frameRmsValues.map { (it - meanFrameRms) * (it - meanFrameRms) }.average()
        } else 0.0
        val energyStd = sqrt(energyVariance)

        // Quality checks (clear)
        val longEnough = durationMs >= 1800L
        val loudEnough = rms >= 700.0
        val notTooQuiet = meanFrameRms >= 350.0
        val notMostlySilence = silenceRatio <= 0.72
        val notClipped = clippingRatio <= 0.08
        val hasVoicedSpeech = voicedFrameRatio >= 0.18

        // Liveness / "real" heuristics:
        // - natural speech has energy variation (not a flat synthetic tone)
        // - has a reasonable dynamic range
        // - not pure silence / not a constant blast
        val hasDynamicRange = energyStd >= 120.0
        val dynamicRangeRatio = if (meanFrameRms > 0.0) (energyStd / meanFrameRms) else 0.0
        val naturalDynamics = dynamicRangeRatio >= 0.15
        val peakToRms = if (rms > 0.0) (peak.toDouble() / rms) else 0.0
        val plausibleSpeechEnvelope = peakToRms in 2.0..30.0

        val isClear = longEnough && loudEnough && notTooQuiet && notMostlySilence && notClipped && hasVoicedSpeech
        val isReal = isClear && hasDynamicRange && naturalDynamics && plausibleSpeechEnvelope

        var score = 0.0
        if (longEnough) score += 0.15
        if (loudEnough) score += 0.15
        if (notTooQuiet) score += 0.10
        if (notMostlySilence) score += 0.15
        if (notClipped) score += 0.10
        if (hasVoicedSpeech) score += 0.15
        if (hasDynamicRange) score += 0.08
        if (naturalDynamics) score += 0.07
        if (plausibleSpeechEnvelope) score += 0.05
        score = min(1.0, max(0.0, score))

        val message = when {
            !longEnough -> "Recording too short. Speak for a bit longer."
            !loudEnough || !notTooQuiet -> "Voice too quiet. Move closer to the mic and speak clearly."
            !hasVoicedSpeech || notMostlySilence -> "Not enough speech detected. Please speak the phrase clearly."
            !notClipped -> "Audio is clipping. Move slightly away from the mic."
            !hasDynamicRange || !naturalDynamics -> "Voice does not sound natural/clear enough. Please speak naturally."
            !plausibleSpeechEnvelope -> "Audio signal looks unnatural. Please try again in a quieter place."
            isClear && isReal -> "Voice sample accepted."
            else -> "Voice sample quality insufficient. Please try again."
        }

        return VoiceSampleMetrics(
            path = "",
            durationMs = durationMs,
            sampleRate = sampleRate,
            rms = rms,
            peak = peak,
            silenceRatio = silenceRatio,
            clippingRatio = clippingRatio,
            voicedFrameRatio = voicedFrameRatio,
            energyVariance = energyVariance,
            isClear = isClear,
            isReal = isReal,
            qualityScore = score,
            message = message
        )
    }

    private fun writeWavFile(file: File, samples: ShortArray, sampleRate: Int) {
        val channels = 1
        val bitsPerSample = 16
        val byteRate = sampleRate * channels * bitsPerSample / 8
        val blockAlign = (channels * bitsPerSample / 8)
        val dataSize = samples.size * 2
        val totalDataLen = 36 + dataSize

        FileOutputStream(file).use { fos ->
            fun writeIntLE(v: Int) {
                fos.write(byteArrayOf(
                    (v and 0xff).toByte(),
                    ((v shr 8) and 0xff).toByte(),
                    ((v shr 16) and 0xff).toByte(),
                    ((v shr 24) and 0xff).toByte()
                ))
            }
            fun writeShortLE(v: Int) {
                fos.write(byteArrayOf(
                    (v and 0xff).toByte(),
                    ((v shr 8) and 0xff).toByte()
                ))
            }

            fos.write("RIFF".toByteArray(Charsets.US_ASCII))
            writeIntLE(totalDataLen)
            fos.write("WAVE".toByteArray(Charsets.US_ASCII))
            fos.write("fmt ".toByteArray(Charsets.US_ASCII))
            writeIntLE(16) // PCM chunk size
            writeShortLE(1) // PCM format
            writeShortLE(channels)
            writeIntLE(sampleRate)
            writeIntLE(byteRate)
            writeShortLE(blockAlign)
            writeShortLE(bitsPerSample)
            fos.write("data".toByteArray(Charsets.US_ASCII))
            writeIntLE(dataSize)

            val buffer = ByteBuffer.allocate(dataSize).order(ByteOrder.LITTLE_ENDIAN)
            for (s in samples) {
                buffer.putShort(s)
            }
            fos.write(buffer.array())
        }
    }

    private fun readWavPcm16Mono(path: String): Pair<ShortArray, Int> {
        val file = File(path)
        if (!file.exists()) return Pair(ShortArray(0), 16000)
        FileInputStream(file).use { fis ->
            val bytes = fis.readBytes()
            if (bytes.size < 44) return Pair(ShortArray(0), 16000)
            val bb = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
            // Basic WAV header parsing
            val riff = String(bytes, 0, 4, Charsets.US_ASCII)
            val wave = String(bytes, 8, 4, Charsets.US_ASCII)
            if (riff != "RIFF" || wave != "WAVE") return Pair(ShortArray(0), 16000)

            var offset = 12
            var sampleRate = 16000
            var bitsPerSample = 16
            var channels = 1
            var dataOffset = -1
            var dataSize = 0

            while (offset + 8 <= bytes.size) {
                val chunkId = String(bytes, offset, 4, Charsets.US_ASCII)
                val chunkSize = bb.getInt(offset + 4)
                val chunkDataStart = offset + 8
                if (chunkId == "fmt " && chunkDataStart + 16 <= bytes.size) {
                    channels = bb.getShort(chunkDataStart + 2).toInt()
                    sampleRate = bb.getInt(chunkDataStart + 4)
                    bitsPerSample = bb.getShort(chunkDataStart + 14).toInt()
                } else if (chunkId == "data") {
                    dataOffset = chunkDataStart
                    dataSize = chunkSize
                    break
                }
                offset = chunkDataStart + chunkSize + (chunkSize % 2)
                if (offset <= 0) break
            }

            if (dataOffset < 0 || dataOffset + dataSize > bytes.size) {
                // Fallback: assume standard 44-byte header
                dataOffset = 44
                dataSize = bytes.size - 44
            }
            if (bitsPerSample != 16 || dataSize <= 0) return Pair(ShortArray(0), sampleRate)

            val sampleCount = dataSize / 2 / max(1, channels)
            val samples = ShortArray(sampleCount)
            var si = 0
            var bi = dataOffset
            while (si < sampleCount && bi + 1 < bytes.size && bi + 1 < dataOffset + dataSize) {
                val lo = bytes[bi].toInt() and 0xff
                val hi = bytes[bi + 1].toInt()
                val v = (hi shl 8) or lo
                var sVal = v.toShort()
                if (channels > 1 && bi + 3 < bytes.size) {
                    // downmix: take left channel only for simplicity
                }
                samples[si] = sVal
                si++
                bi += 2 * channels
            }
            return Pair(if (si == samples.size) samples else samples.copyOf(si), sampleRate)
        }
    }

    private fun extractVoiceFingerprintInternal(path: String): List<Double> {
        val (samples, sampleRate) = readWavPcm16Mono(path)
        if (samples.isEmpty()) return emptyList()

        val frameSize = 400
        val hop = 160
        val minVoicedFrames = 20

        val frameRms = mutableListOf<Double>()
        val frameZcr = mutableListOf<Double>()
        val bandMeans = Array(8) { mutableListOf<Double>() }

        // Frequency band centers (Hz) for simple Goertzel features
        val bandCenters = listOf(120.0, 240.0, 480.0, 960.0, 1500.0, 2400.0, 3400.0, 5000.0)

        var i = 0
        while (i + frameSize <= samples.size) {
            var sumSq = 0.0
            var zc = 0
            var prev = samples[i].toDouble()
            for (j in 0 until frameSize) {
                val v = samples[i + j].toDouble()
                sumSq += v * v
                if (j > 0) {
                    val cur = v
                    if ((prev >= 0 && cur < 0) || (prev < 0 && cur >= 0)) zc++
                    prev = cur
                }
            }
            val rms = sqrt(sumSq / frameSize.toDouble())
            val zcr = zc.toDouble() / frameSize.toDouble()

            // Only use voiced frames for the fingerprint
            if (rms >= 500.0) {
                frameRms.add(rms)
                frameZcr.add(zcr)
                for (b in bandCenters.indices) {
                    val e = goertzelEnergy(samples, i, frameSize, bandCenters[b], sampleRate)
                    bandMeans[b].add(e)
                }
            }
            i += hop
        }

        if (frameRms.size < minVoicedFrames) {
            // Fallback: if too few voiced frames, use all frames to still produce a vector
            frameRms.clear(); frameZcr.clear(); for (b in 0 until 8) bandMeans[b].clear()
            i = 0
            while (i + frameSize <= samples.size) {
                var sumSq = 0.0
                var zc = 0
                var prev = samples[i].toDouble()
                for (j in 0 until frameSize) {
                    val v = samples[i + j].toDouble()
                    sumSq += v * v
                    if (j > 0) {
                        val cur = v
                        if ((prev >= 0 && cur < 0) || (prev < 0 && cur >= 0)) zc++
                        prev = cur
                    }
                }
                val rms = sqrt(sumSq / frameSize.toDouble())
                frameRms.add(rms)
                frameZcr.add(zc.toDouble() / frameSize.toDouble())
                for (b in bandCenters.indices) {
                    val e = goertzelEnergy(samples, i, frameSize, bandCenters[b], sampleRate)
                    bandMeans[b].add(e)
                }
                i += hop
            }
        }

        if (frameRms.isEmpty()) return List(20) { 0.0 }

        val features = mutableListOf<Double>()
        // Normalize RMS by 32768 to keep scale stable
        val rmsNorm = frameRms.map { it / 32768.0 }
        val zcrNorm = frameZcr

        features.add(meanOf(rmsNorm))
        features.add(stdOf(rmsNorm))
        features.add(meanOf(zcrNorm))
        features.add(stdOf(zcrNorm))

        for (b in 0 until 8) {
            val bandNorm = bandMeans[b].map { ln(1.0 + it) } // log-compress
            features.add(meanOf(bandNorm))
            features.add(stdOf(bandNorm))
        }

        // L2-normalize the whole vector for cosine similarity stability
        return l2Normalize(features)
    }

    private fun goertzelEnergy(samples: ShortArray, start: Int, length: Int, freqHz: Double, sampleRate: Int): Double {
        val k = (0.5 + (length * freqHz / sampleRate.toDouble())).toInt()
        val w = (2.0 * PI / length.toDouble()) * k.toDouble()
        val cosW = cos(w)
        val coeff = 2.0 * cosW
        var sPrev = 0.0
        var sPrev2 = 0.0
        var i = 0
        while (i < length && (start + i) < samples.size) {
            val x = samples[start + i].toDouble() / 32768.0
            val s = x + coeff * sPrev - sPrev2
            sPrev2 = sPrev
            sPrev = s
            i++
        }
        val power = sPrev2 * sPrev2 + sPrev * sPrev - coeff * sPrev * sPrev2
        return max(0.0, power) / length.toDouble()
    }

    private fun meanOf(values: List<Double>): Double {
        if (values.isEmpty()) return 0.0
        return values.sum() / values.size.toDouble()
    }

    private fun stdOf(values: List<Double>): Double {
        if (values.size < 2) return 0.0
        val m = meanOf(values)
        var v = 0.0
        for (x in values) {
            val d = x - m
            v += d * d
        }
        return sqrt(v / values.size.toDouble())
    }

    private fun l2Normalize(values: List<Double>): List<Double> {
        var norm = 0.0
        for (v in values) norm += v * v
        norm = sqrt(norm)
        if (norm <= 1e-9) return values.map { 0.0 }
        return values.map { it / norm }
    }

    private fun compareVoiceFingerprintsInternal(a: List<Double>, b: List<Double>): Double {
        if (a.isEmpty() || b.isEmpty() || a.size != b.size) return 0.0
        var dot = 0.0
        var na = 0.0
        var nb = 0.0
        for (i in a.indices) {
            dot += a[i] * b[i]
            na += a[i] * a[i]
            nb += b[i] * b[i]
        }
        val denom = sqrt(na) * sqrt(nb)
        if (denom <= 1e-9) return 0.0
        val cosine = dot / denom
        // Map cosine (-1..1) to (0..1)
        return ((cosine + 1.0) / 2.0).coerceIn(0.0, 1.0)
    }

}
