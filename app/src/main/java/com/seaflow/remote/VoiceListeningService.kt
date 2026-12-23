package com.seaflow.remote

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import com.seaflow.remote.protocol.TvRemoteClient
import com.seaflow.shared.audio.VoiceMoodAnalyzer
import com.seaflow.shared.protocol.AssistantState
import com.seaflow.shared.protocol.AssistantSyncSnapshot
import com.seaflow.shared.protocol.MicSource
import com.seaflow.shared.protocol.SeaflowMood
import com.seaflow.shared.voice.ParsedCommand
import com.seaflow.shared.voice.SeaflowVoiceProfile
import com.seaflow.shared.voice.VoiceCommandParser
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.io.File
import java.util.Base64

/**
 * Foreground voice assistant service for SEA FLOW Mobile.
 *
 * Uses Android's SpeechRecognizer inside an explicit user-started foreground
 * microphone service (note: Android does not expose raw always-on DSP wake-word
 * detection to ordinary apps). Features:
 * - Official wake phrase: "Hey SeaFlow" (plus natural variants)
 * - Official voice identity: Male, Deep, Confident, Professional, Indian English (en-IN)
 * - Real-time state sync with SEA FLOW TV Companion (STANDBY/WAKE/LISTENING/PROCESSING/SPEAKING/ERROR)
 * - Same-voice TTS WAV relay streamed to TV Companion when connected
 * - Echo prevention: pauses recognition while SEA FLOW is speaking
 * - Dual-channel execution: SEA FLOW TV Companion + Android TV Remote v2 fallback
 */
class VoiceListeningService : Service(), RecognitionListener {
    private var recognizer: SpeechRecognizer? = null
    private var ownedRemote: TvRemoteClient? = null
    private var speaker: TextToSpeech? = null
    private var ttsReady = false
    private val mainHandler = Handler(Looper.getMainLooper())

    private var listening = false
    private var restarting = false
    private var speaking = false
    private var micMuted = false
    private var activeMic = MicSource.PHONE
    private var nickname = VoiceCommandParser.DEFAULT_WAKE_NAME
    private var recognitionLanguage = "en-IN"
    private var preferOfflineRecognition = false
    private var voiceProfileLabel = "Indian English (en-IN)"

    private var utteranceStartedAt = 0L
    private var rmsTotal = 0f
    private var rmsSamples = 0
    private var peakRms = Float.NEGATIVE_INFINITY
    private var currentMood = SeaflowMood.NEUTRAL
    private var lastLevelEmitMs = 0L

    override fun onCreate() {
        super.onCreate()
        createChannel()
        initTts()
        startForeground(NOTIFICATION_ID, buildNotification("Listening for “Hey $nickname”"))
        _running.value = true
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_SET_MUTE -> {
                micMuted = intent.getBooleanExtra(EXTRA_MUTED, false)
                CompanionSessionHolder.companionClient?.selectMic(
                    if (micMuted) MicSource.MUTED else activeMic,
                    micMuted
                )
                updateSnapshot { it.copy(micMuted = micMuted, activeMic = if (micMuted) MicSource.MUTED else activeMic) }
                if (micMuted) pauseRecognition() else scheduleRestart(250)
                return START_STICKY
            }
            ACTION_SELECT_MIC -> {
                val source = MicSource.fromString(intent.getStringExtra(EXTRA_MIC_SOURCE))
                activeMic = source
                micMuted = source == MicSource.MUTED
                CompanionSessionHolder.companionClient?.selectMic(source, micMuted)
                updateSnapshot { it.copy(activeMic = source, micMuted = micMuted) }
                if (micMuted) pauseRecognition() else scheduleRestart(250)
                return START_STICKY
            }
            ACTION_TRIGGER_PROMPT -> {
                val commandText = intent.getStringExtra(EXTRA_TEXT).orEmpty()
                if (commandText.isNotBlank()) {
                    handleParsedCommand(commandText)
                }
                return START_STICKY
            }
        }

        val host = intent?.getStringExtra(EXTRA_HOST)
        val cert = intent?.getStringExtra(EXTRA_CERT)
        nickname = intent?.getStringExtra(EXTRA_NICKNAME)?.takeIf { it.isNotBlank() } ?: nickname
        recognitionLanguage = intent?.getStringExtra(EXTRA_LANGUAGE)?.takeIf { it.isNotBlank() } ?: recognitionLanguage
        preferOfflineRecognition = intent?.getBooleanExtra(EXTRA_PREFER_OFFLINE, false) ?: preferOfflineRecognition

        // Connect fallback Android TV Remote v2 channel if credentials were supplied and none is live.
        if (CompanionSessionHolder.atvRemoteClient == null && ownedRemote == null &&
            !host.isNullOrBlank() && !cert.isNullOrBlank()
        ) {
            Thread {
                try {
                    val connected = TvRemoteClient(applicationContext, host, Base64.getDecoder().decode(cert)) { status ->
                        emit(ACTION_STATE, status)
                    }
                    ownedRemote = connected
                    emit(ACTION_STATE, "Background Android TV Remote ready")
                } catch (error: Exception) {
                    emit(ACTION_ERROR, "Background TV connection failed: ${error.localizedMessage ?: "unknown error"}")
                }
            }.start()
        }

        if (!SpeechRecognizer.isRecognitionAvailable(this)) {
            val msg = "Speech recognition service is unavailable on this device."
            emit(ACTION_ERROR, msg)
            updateSnapshot { it.copy(state = AssistantState.ERROR, assistantText = msg) }
            stopSelf()
            return START_NOT_STICKY
        }
        if (recognizer == null) {
            recognizer = SpeechRecognizer.createSpeechRecognizer(this).also {
                it.setRecognitionListener(this)
            }
            if (!micMuted) startRecognition()
        }
        return START_STICKY
    }

    private fun initTts() {
        speaker = TextToSpeech(this) { status ->
            if (status == TextToSpeech.SUCCESS) {
                speaker?.let { engine ->
                    ttsReady = true
                    voiceProfileLabel = SeaflowVoiceProfile.applyTo(engine, SeaflowMood.NEUTRAL)
                    engine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                        override fun onStart(id: String?) {
                            speaking = true
                            syncState(AssistantState.SPEAKING)
                        }

                        override fun onDone(id: String?) {
                            if (id?.startsWith("seaflow-wav-") == true) {
                                handleSynthesizedWav(id)
                            } else {
                                speaking = false
                                syncState(AssistantState.STANDBY)
                                scheduleRestart(400)
                            }
                        }

                        @Deprecated("Deprecated in Android API")
                        override fun onError(id: String?) {
                            speaking = false
                            syncState(AssistantState.STANDBY)
                            scheduleRestart(600)
                        }
                    })
                }
            }
        }
    }

    private fun handleSynthesizedWav(utteranceId: String) {
        val wavFile = File(cacheDir, "$utteranceId.wav")
        val companion = CompanionSessionHolder.companionClient
        if (wavFile.isFile && companion?.isConnected() == true) {
            val bytes = runCatching { wavFile.readBytes() }.getOrNull()
            if (bytes != null && bytes.isNotEmpty()) {
                companion.streamTtsWav(bytes)
            }
        }
        runCatching { wavFile.delete() }
        speaking = false
        syncState(AssistantState.STANDBY)
        scheduleRestart(450)
    }

    private fun startRecognition() {
        if (listening || speaking || micMuted || recognizer == null) return
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, recognitionLanguage)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, recognitionLanguage)
            putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, preferOfflineRecognition)
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 3)
            putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, packageName)
        }
        try {
            listening = true
            recognizer?.startListening(intent)
        } catch (error: Exception) {
            listening = false
            emit(ACTION_ERROR, error.localizedMessage ?: "Could not start listening.")
            scheduleRestart(900)
        }
    }

    private fun pauseRecognition() {
        listening = false
        runCatching { recognizer?.cancel() }
    }

    override fun onResults(results: Bundle?) {
        listening = false
        val phrase = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()
        if (!phrase.isNullOrBlank()) {
            emit(ACTION_HEARD, phrase)
            val duration = (SystemClock.elapsedRealtime() - utteranceStartedAt).coerceAtLeast(400L)
            val meanRms = if (rmsSamples == 0) 4f else rmsTotal / rmsSamples
            val reading = VoiceMoodAnalyzer.classify(
                phrase,
                duration,
                meanRms,
                peakRms.takeIf { it.isFinite() } ?: meanRms
            )
            currentMood = reading.mood
            emit(ACTION_MOOD, "${reading.mood.name}|${reading.label}|${reading.confidence}")
            updateSnapshot {
                it.copy(
                    mood = reading.mood,
                    moodCaption = reading.label,
                    moodConfidence = reading.confidence,
                    finalTranscript = phrase,
                    partialTranscript = ""
                )
            }
            CompanionSessionHolder.companionClient?.syncMood(reading.mood, reading.label, reading.confidence)
            CompanionSessionHolder.companionClient?.syncFinalTranscript(phrase)

            executePhrase(phrase)
        }
        if (!speaking && !micMuted) {
            syncState(AssistantState.STANDBY)
            scheduleRestart(550)
        }
    }

    private fun executePhrase(phrase: String) {
        val command = VoiceCommandParser.extractCommand(phrase, nickname)
        if (command == null) {
            emit(ACTION_UNMAPPED, "Ignored (say 'Hey $nickname'): $phrase")
            return
        }
        handleParsedCommand(command)
    }

    private fun handleParsedCommand(command: String) {
        emit(ACTION_UNDERSTOOD, command)
        syncState(AssistantState.PROCESSING)
        val parsed = VoiceCommandParser.parse(command)
        val companion = CompanionSessionHolder.companionClient?.takeIf { it.isConnected() }
        val atv = CompanionSessionHolder.atvRemoteClient ?: ownedRemote

        when (parsed) {
            is ParsedCommand.WakeOnly -> {
                syncState(AssistantState.WAKE)
                val reply = "Yes? I'm listening. What would you like me to do?"
                finishWithReply(reply, reply)
            }
            is ParsedCommand.AssistantReply -> {
                finishWithReply(parsed.text, parsed.text)
            }
            is ParsedCommand.SelectMic -> {
                activeMic = parsed.source
                micMuted = parsed.source == MicSource.MUTED
                companion?.selectMic(parsed.source, micMuted)
                updateSnapshot { it.copy(activeMic = parsed.source, micMuted = micMuted) }
                finishWithReply(parsed.reply, parsed.reply)
            }
            is ParsedCommand.KeyAction -> {
                when {
                    // Prefer Android TV Remote v2 for hardware keys (Back/DPad/Power/Menu) when available.
                    atv != null -> {
                        try {
                            atv.press(parsed.keyCode)
                            finishWithReply(parsed.reply, "TV key: ${parsed.label}")
                        } catch (e: Exception) {
                            companion?.pressKey(parsed.keyCode)
                                ?: reportFailure(e.localizedMessage ?: "TV command failed.")
                        }
                    }
                    companion != null -> {
                        companion.pressKey(parsed.keyCode)
                        finishWithReply(parsed.reply, "Sent ${parsed.label} via Companion")
                    }
                    else -> reportFailure("No television is connected right now.")
                }
            }
            is ParsedCommand.VolumeCommand -> {
                when {
                    companion != null -> {
                        companion.volumeAction(parsed.action, parsed.levelPercent)
                        finishWithReply(parsed.reply, parsed.reply)
                    }
                    atv != null -> {
                        val key = when (parsed.action) {
                            com.seaflow.shared.protocol.VolumeAction.UP -> VoiceCommandParser.KEY_VOLUME_UP
                            com.seaflow.shared.protocol.VolumeAction.DOWN -> VoiceCommandParser.KEY_VOLUME_DOWN
                            com.seaflow.shared.protocol.VolumeAction.MUTE,
                            com.seaflow.shared.protocol.VolumeAction.UNMUTE -> VoiceCommandParser.KEY_VOLUME_MUTE
                            com.seaflow.shared.protocol.VolumeAction.SET -> {
                                reportFailure("Exact volume percentage requires the SEA FLOW TV Companion app.")
                                return
                            }
                        }
                        runCatching { atv.press(key) }
                            .onSuccess { finishWithReply(parsed.reply, parsed.reply) }
                            .onFailure { reportFailure(it.localizedMessage ?: "Volume command failed.") }
                    }
                    else -> reportFailure("Connect to your TV first to change volume.")
                }
            }
            is ParsedCommand.MediaCommand -> {
                when {
                    companion != null -> {
                        companion.mediaAction(parsed.action)
                        finishWithReply(parsed.reply, parsed.reply)
                    }
                    atv != null -> {
                        runCatching { atv.press(VoiceCommandParser.KEY_MEDIA_PLAY_PAUSE) }
                            .onSuccess { finishWithReply(parsed.reply, "Sent Play/Pause to TV") }
                            .onFailure { reportFailure(it.localizedMessage ?: "Media control failed.") }
                    }
                    else -> reportFailure("Connect to your TV first for media playback controls.")
                }
            }
            is ParsedCommand.LaunchApp -> {
                when {
                    companion != null -> {
                        companion.launchApp(parsed.appQuery, parsed.fallbackUrl)
                        finishWithReply(parsed.reply, "Launching ${parsed.appQuery}")
                    }
                    atv != null && parsed.fallbackUrl != null -> {
                        runCatching { atv.launchAppLink(parsed.fallbackUrl!!) }
                            .onSuccess { finishWithReply(parsed.reply, "Opened ${parsed.appQuery}") }
                            .onFailure { reportFailure(it.localizedMessage ?: "App launch failed.") }
                    }
                    else -> reportFailure("Install and pair SEA FLOW TV to launch any installed app by name.")
                }
            }
            is ParsedCommand.LaunchUrl -> {
                when {
                    companion != null -> {
                        companion.launchUrl(parsed.url)
                        finishWithReply(parsed.reply, "Opened ${parsed.url}")
                    }
                    atv != null -> {
                        runCatching { atv.launchAppLink(parsed.url) }
                            .onSuccess { finishWithReply(parsed.reply, "Opened ${parsed.url}") }
                            .onFailure { reportFailure(it.localizedMessage ?: "Could not open URL.") }
                    }
                    else -> reportFailure("Connect to your TV first to open links.")
                }
            }
            is ParsedCommand.TypeText -> {
                when {
                    atv != null -> {
                        runCatching { atv.sendText(parsed.text) }
                            .onSuccess { finishWithReply(parsed.reply, "Typed text on TV") }
                            .onFailure { reportFailure(it.localizedMessage ?: "Text entry failed.") }
                    }
                    companion != null -> {
                        companion.sendText(parsed.text)
                        finishWithReply(parsed.reply, "Sent text via Companion")
                    }
                    else -> reportFailure("Connect to your TV first to send text.")
                }
            }
            is ParsedCommand.Unknown -> {
                emit(ACTION_UNMAPPED, parsed.rawCommand)
                finishWithReply(
                    "Sorry, I didn't understand '${parsed.rawCommand}'. Say help to hear what I can do.",
                    "Unmapped command"
                )
            }
        }
    }

    private fun finishWithReply(spokenReply: String, actionLabel: String) {
        emit(ACTION_ACTION, actionLabel)
        updateSnapshot { it.copy(assistantText = spokenReply, lastAction = actionLabel) }
        CompanionSessionHolder.companionClient?.syncAssistantText(spokenReply, speakLocallyOnTv = false)
        speak(spokenReply)
    }

    private fun reportFailure(message: String) {
        emit(ACTION_ERROR, message)
        updateSnapshot { it.copy(state = AssistantState.ERROR, assistantText = message, lastAction = message) }
        CompanionSessionHolder.companionClient?.syncAssistantState(AssistantState.ERROR)
        CompanionSessionHolder.companionClient?.syncAssistantText(message)
        speak(message)
    }

    private fun speak(message: String) {
        val engine = speaker
        if (engine == null || !ttsReady) {
            speaking = false
            syncState(AssistantState.STANDBY)
            return
        }
        pauseRecognition()
        speaking = true
        syncState(AssistantState.SPEAKING)
        SeaflowVoiceProfile.applyTo(engine, currentMood)
        val ts = System.nanoTime()

        // Always speak on phone immediately for crisp feedback.
        engine.speak(message, TextToSpeech.QUEUE_FLUSH, null, "seaflow-phone-$ts")

        // When TV Companion is linked, also synthesize WAV to stream the EXACT same voice to TV.
        if (CompanionSessionHolder.companionClient?.isConnected() == true) {
            val wavId = "seaflow-wav-$ts"
            val outFile = File(cacheDir, "$wavId.wav")
            runCatching { engine.synthesizeToFile(message, null, outFile, wavId) }
        }
    }

    private fun syncState(state: AssistantState) {
        updateSnapshot { it.copy(state = state, updatedAtMs = System.currentTimeMillis()) }
        CompanionSessionHolder.companionClient?.syncAssistantState(state)
    }

    private fun updateSnapshot(transform: (AssistantSyncSnapshot) -> AssistantSyncSnapshot) {
        _snapshot.update(transform)
    }

    override fun onPartialResults(partialResults: Bundle?) {
        val phrase = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()
        if (!phrase.isNullOrBlank()) {
            emit(ACTION_PARTIAL, phrase)
            updateSnapshot { it.copy(partialTranscript = phrase) }
            CompanionSessionHolder.companionClient?.syncPartialTranscript(phrase)
        }
    }

    override fun onError(error: Int) {
        listening = false
        if (error != SpeechRecognizer.ERROR_CLIENT &&
            error != SpeechRecognizer.ERROR_RECOGNIZER_BUSY &&
            error != SpeechRecognizer.ERROR_NO_MATCH &&
            error != SpeechRecognizer.ERROR_SPEECH_TIMEOUT
        ) {
            emit(ACTION_ERROR, "Listening paused (speech error $error); retrying.")
        }
        if (!speaking && !micMuted) {
            syncState(AssistantState.STANDBY)
            scheduleRestart(700)
        }
    }

    private fun scheduleRestart(delayMs: Long) {
        if (restarting || speaking || micMuted) return
        restarting = true
        mainHandler.postDelayed({
            restarting = false
            if (listening) {
                runCatching { recognizer?.cancel() }
                listening = false
            }
            if (recognizer != null && !speaking && !micMuted) startRecognition()
        }, delayMs)
    }

    private fun emit(action: String, value: String) {
        sendBroadcast(Intent(action).setPackage(packageName).putExtra(EXTRA_TEXT, value))
    }

    private fun createChannel() {
        if (Build.VERSION.SDK_INT >= 26) {
            getSystemService(NotificationManager::class.java).createNotificationChannel(
                NotificationChannel(
                    CHANNEL_ID,
                    "SEA FLOW voice control",
                    NotificationManager.IMPORTANCE_LOW
                )
            )
        }
    }

    private fun buildNotification(text: String): Notification {
        val openApp = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE
        )
        val stopIntent = PendingIntent.getService(
            this,
            1,
            Intent(this, VoiceListeningService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE
        )
        val builder = if (Build.VERSION.SDK_INT >= 26) Notification.Builder(this, CHANNEL_ID)
        else {
            @Suppress("DEPRECATION")
            Notification.Builder(this)
        }
        return builder
            .setContentTitle("SEA FLOW Assistant Active")
            .setContentText(text)
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentIntent(openApp)
            .addAction(
                Notification.Action.Builder(
                    null as android.graphics.drawable.Icon?,
                    "Stop",
                    stopIntent
                ).build()
            )
            .setOngoing(true)
            .build()
    }

    override fun onReadyForSpeech(params: Bundle?) {
        emit(ACTION_STATE, "Listening")
        updateSnapshot { it.copy(state = AssistantState.LISTENING) }
        CompanionSessionHolder.companionClient?.syncAssistantState(AssistantState.LISTENING)
    }

    override fun onBeginningOfSpeech() {
        utteranceStartedAt = SystemClock.elapsedRealtime()
        rmsTotal = 0f
        rmsSamples = 0
        peakRms = Float.NEGATIVE_INFINITY
        emit(ACTION_STATE, "Hearing speech")
        updateSnapshot { it.copy(state = AssistantState.LISTENING) }
    }

    override fun onEndOfSpeech() {
        listening = false
        emit(ACTION_STATE, "Processing speech")
        syncState(AssistantState.PROCESSING)
    }

    override fun onRmsChanged(rmsdB: Float) {
        if (!rmsdB.isFinite()) return
        rmsTotal += rmsdB
        rmsSamples++
        peakRms = maxOf(peakRms, rmsdB)
        val normalized = ((rmsdB + 2f) / 12f).coerceIn(0f, 1f)
        val now = SystemClock.elapsedRealtime()
        if (now - lastLevelEmitMs >= 100L) {
            lastLevelEmitMs = now
            _snapshot.update { it.copy(audioLevel = normalized) }
            CompanionSessionHolder.companionClient?.syncAudioLevel(normalized)
        }
    }

    override fun onBufferReceived(buffer: ByteArray?) = Unit
    override fun onEvent(eventType: Int, params: Bundle?) = Unit

    override fun onDestroy() {
        _running.value = false
        listening = false
        mainHandler.removeCallbacksAndMessages(null)
        runCatching { recognizer?.cancel(); recognizer?.destroy() }
        recognizer = null
        runCatching { speaker?.stop(); speaker?.shutdown() }
        speaker = null
        ownedRemote?.close()
        ownedRemote = null
        updateSnapshot { it.copy(state = AssistantState.STANDBY, audioLevel = 0f, partialTranscript = "") }
        CompanionSessionHolder.companionClient?.syncAssistantState(AssistantState.STANDBY)
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        const val ACTION_HEARD = "com.seaflow.remote.VOICE_HEARD"
        const val ACTION_PARTIAL = "com.seaflow.remote.VOICE_PARTIAL"
        const val ACTION_STATE = "com.seaflow.remote.VOICE_STATE"
        const val ACTION_ERROR = "com.seaflow.remote.VOICE_ERROR"
        const val ACTION_UNDERSTOOD = "com.seaflow.remote.VOICE_UNDERSTOOD"
        const val ACTION_ACTION = "com.seaflow.remote.VOICE_ACTION"
        const val ACTION_UNMAPPED = "com.seaflow.remote.VOICE_UNMAPPED"
        const val ACTION_MOOD = "com.seaflow.remote.VOICE_MOOD"

        const val ACTION_STOP = "com.seaflow.remote.ACTION_STOP_VOICE"
        const val ACTION_SET_MUTE = "com.seaflow.remote.ACTION_SET_MUTE"
        const val ACTION_SELECT_MIC = "com.seaflow.remote.ACTION_SELECT_MIC"
        const val ACTION_TRIGGER_PROMPT = "com.seaflow.remote.ACTION_TRIGGER_PROMPT"

        const val EXTRA_TEXT = "text"
        const val EXTRA_HOST = "tv_host"
        const val EXTRA_CERT = "tv_certificate"
        const val EXTRA_NICKNAME = "tv_nickname"
        const val EXTRA_LANGUAGE = "recognition_language"
        const val EXTRA_PREFER_OFFLINE = "prefer_offline_recognition"
        const val EXTRA_MUTED = "muted"
        const val EXTRA_MIC_SOURCE = "mic_source"

        private const val CHANNEL_ID = "seaflow_voice"
        private const val NOTIFICATION_ID = 4102

        private val _running = MutableStateFlow(false)
        val running: StateFlow<Boolean> = _running.asStateFlow()

        private val _snapshot = MutableStateFlow(AssistantSyncSnapshot())
        val snapshot: StateFlow<AssistantSyncSnapshot> = _snapshot.asStateFlow()
    }
}