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
import com.seaflow.shared.protocol.VolumeAction
import com.seaflow.shared.ui.SeaflowHaptics
import com.seaflow.shared.voice.ParsedCommand
import com.seaflow.shared.voice.SeaflowVoiceProfile
import com.seaflow.shared.voice.VoiceCommandParser
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.io.File
import java.util.Base64
import java.util.concurrent.atomic.AtomicInteger

/**
 * Foreground voice assistant service for SEA FLOW Mobile.
 *
 * Supports TWO real modes:
 * 1. Push-to-Talk (1-tap Orb): listens for ONE direct command (English or Hinglish)
 *    without requiring a wake phrase.
 * 2. Continuous Wake Mode: keeps listening inside a user-started foreground service
 *    for "Hey SeaFlow" (tolerating common ASR spellings like "hey c flow" / "hey see flow").
 *
 * Uses async TvRemoteClient + CompanionClient (zero main-thread network calls),
 * tactile haptics, echo prevention while speaking, and same-voice TTS WAV relay to TV.
 */
class VoiceListeningService : Service(), RecognitionListener {
    private var recognizer: SpeechRecognizer? = null
    private var ownedRemote: TvRemoteClient? = null
    private var speaker: TextToSpeech? = null
    private lateinit var haptics: SeaflowHaptics
    private var ttsReady = false
    private val mainHandler = Handler(Looper.getMainLooper())

    private var listening = false
    private var restarting = false
    private var speaking = false
    private var micMuted = false
    private var wakeModeEnabled = false
    private var directCommandOnce = false
    private var offlineFallbackAttempted = false
    private var activeMic = MicSource.PHONE
    private var nickname = VoiceCommandParser.DEFAULT_WAKE_NAME
    private var recognitionLanguage = "en-IN"
    private var preferOfflineRecognition = false

    private val recognitionEpoch = AtomicInteger(0)
    private var activeSessionEpoch = 0
    private var activeSessionDirect = false

    private var utteranceStartedAt = 0L
    private var rmsTotal = 0f
    private var rmsSamples = 0
    private var peakRms = Float.NEGATIVE_INFINITY
    private var currentMood = SeaflowMood.NEUTRAL
    private var lastLevelEmitMs = 0L

    override fun onCreate() {
        super.onCreate()
        haptics = SeaflowHaptics(applicationContext)
        createChannel()
        initTts()
        startForeground(NOTIFICATION_ID, buildNotification("Ready — tap orb or say “Hey $nickname”"))
        _running.value = true
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        intent?.getStringExtra(EXTRA_NICKNAME)?.takeIf { it.isNotBlank() }?.let { nickname = it }
        intent?.getStringExtra(EXTRA_LANGUAGE)?.takeIf { it.isNotBlank() }?.let { recognitionLanguage = it }
        if (intent?.hasExtra(EXTRA_PREFER_OFFLINE) == true) {
            preferOfflineRecognition = intent.getBooleanExtra(EXTRA_PREFER_OFFLINE, false)
        }

        when (intent?.action) {
            ACTION_STOP -> {
                wakeModeEnabled = false
                directCommandOnce = false
                _wakeMode.value = false
                pauseRecognition()
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_PUSH_TO_TALK -> {
                ensureFallbackRemote(intent)
                if (!ensureRecognizer()) return START_NOT_STICKY
                micMuted = false
                updateSnapshot { it.copy(micMuted = false, partialTranscript = "") }
                if (speaking) {
                    runCatching { speaker?.stop() }
                    speaking = false
                }
                // Bump epoch before cancelling so any delayed onError(ERROR_CLIENT) from the old session is ignored.
                pauseRecognition()
                val targetEpoch = recognitionEpoch.get()
                directCommandOnce = true
                haptics.listeningStart()
                syncState(AssistantState.WAKE)
                mainHandler.postDelayed({
                    if (targetEpoch == recognitionEpoch.get() && !speaking && !micMuted) {
                        startRecognition(direct = true)
                    }
                }, 120L)
                return START_STICKY
            }
            ACTION_START_WAKE_MODE -> {
                ensureFallbackRemote(intent)
                if (!ensureRecognizer()) return START_NOT_STICKY
                wakeModeEnabled = true
                _wakeMode.value = true
                micMuted = false
                updateSnapshot { it.copy(micMuted = false) }
                haptics.wake()
                updateNotification("Listening for “Hey $nickname”")
                if (!listening && !speaking) startRecognition(direct = false)
                return START_STICKY
            }
            ACTION_STOP_WAKE_MODE -> {
                wakeModeEnabled = false
                directCommandOnce = false
                _wakeMode.value = false
                pauseRecognition()
                syncState(AssistantState.STANDBY)
                updateNotification("Wake mode paused — tap orb to speak")
                return START_STICKY
            }
            ACTION_SET_MUTE -> {
                micMuted = intent.getBooleanExtra(EXTRA_MUTED, false)
                CompanionSessionHolder.companionClient?.selectMic(
                    if (micMuted) MicSource.MUTED else activeMic,
                    micMuted
                )
                updateSnapshot { it.copy(micMuted = micMuted, activeMic = if (micMuted) MicSource.MUTED else activeMic) }
                if (micMuted) pauseRecognition() else if (wakeModeEnabled) scheduleRestart(250)
                return START_STICKY
            }
            ACTION_SELECT_MIC -> {
                val source = MicSource.fromString(intent.getStringExtra(EXTRA_MIC_SOURCE))
                activeMic = source
                micMuted = source == MicSource.MUTED
                CompanionSessionHolder.companionClient?.selectMic(source, micMuted)
                updateSnapshot { it.copy(activeMic = source, micMuted = micMuted) }
                if (micMuted) pauseRecognition() else if (wakeModeEnabled) scheduleRestart(250)
                return START_STICKY
            }
            ACTION_TRIGGER_PROMPT -> {
                ensureFallbackRemote(intent)
                val commandText = intent.getStringExtra(EXTRA_TEXT).orEmpty()
                if (commandText.isNotBlank()) {
                    val stripped = VoiceCommandParser.stripOptionalWakePhrase(commandText, nickname)
                    updateSnapshot { it.copy(finalTranscript = commandText, partialTranscript = "") }
                    CompanionSessionHolder.companionClient?.syncFinalTranscript(commandText)
                    handleParsedCommand(stripped)
                }
                return START_STICKY
            }
        }

        // Default start: enable wake mode cleanly
        ensureFallbackRemote(intent)
        if (!ensureRecognizer()) return START_NOT_STICKY
        wakeModeEnabled = true
        _wakeMode.value = true
        if (!micMuted && !listening && !speaking) startRecognition(direct = false)
        return START_STICKY
    }

    private fun ensureFallbackRemote(intent: Intent?) {
        val host = intent?.getStringExtra(EXTRA_HOST)
        val cert = intent?.getStringExtra(EXTRA_CERT)
        if (CompanionSessionHolder.atvRemoteClient == null && ownedRemote == null &&
            !host.isNullOrBlank() && !cert.isNullOrBlank()
        ) {
            Thread {
                try {
                    val connected = TvRemoteClient(applicationContext, host, Base64.getDecoder().decode(cert)) { status ->
                        emit(ACTION_STATE, status)
                    }
                    ownedRemote = connected
                    emit(ACTION_STATE, "Android TV Remote ready")
                } catch (error: Exception) {
                    emit(ACTION_ERROR, "TV remote link failed: ${error.localizedMessage ?: "unknown error"}")
                }
            }.start()
        }
    }

    private fun ensureRecognizer(): Boolean {
        if (!SpeechRecognizer.isRecognitionAvailable(this)) {
            val msg = "Speech recognition service is unavailable on this phone."
            haptics.error()
            emit(ACTION_ERROR, msg)
            updateSnapshot { it.copy(state = AssistantState.ERROR, assistantText = msg) }
            return false
        }
        if (recognizer == null) {
            recognizer = SpeechRecognizer.createSpeechRecognizer(this).also {
                it.setRecognitionListener(this)
            }
        }
        return true
    }

    private fun initTts() {
        speaker = TextToSpeech(this) { status ->
            if (status == TextToSpeech.SUCCESS) {
                speaker?.let { engine ->
                    ttsReady = true
                    SeaflowVoiceProfile.applyTo(engine, SeaflowMood.NEUTRAL)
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
                                if ((wakeModeEnabled || directCommandOnce) && !micMuted) scheduleRestart(400)
                            }
                        }

                        @Deprecated("Deprecated in Android API")
                        override fun onError(id: String?) {
                            speaking = false
                            syncState(AssistantState.STANDBY)
                            if ((wakeModeEnabled || directCommandOnce) && !micMuted) scheduleRestart(600)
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
        if ((wakeModeEnabled || directCommandOnce) && !micMuted) scheduleRestart(450)
    }

    private fun startRecognition(direct: Boolean = directCommandOnce) {
        if (listening || speaking || micMuted || recognizer == null) return
        val epoch = recognitionEpoch.incrementAndGet()
        activeSessionEpoch = epoch
        activeSessionDirect = direct
        directCommandOnce = direct
        val useOffline = preferOfflineRecognition && !offlineFallbackAttempted
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, recognitionLanguage)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, recognitionLanguage)
            putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, useOffline)
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 5)
            putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, packageName)
        }
        try {
            listening = true
            recognizer?.startListening(intent)
            syncState(AssistantState.LISTENING)
        } catch (error: Exception) {
            if (epoch == recognitionEpoch.get()) {
                listening = false
                haptics.error()
                emit(ACTION_ERROR, error.localizedMessage ?: "Could not start listening.")
                if (wakeModeEnabled) scheduleRestart(1000)
            }
        }
    }

    private fun pauseRecognition() {
        recognitionEpoch.incrementAndGet()
        listening = false
        runCatching { recognizer?.cancel() }
    }

    override fun onResults(results: Bundle?) {
        if (activeSessionEpoch != recognitionEpoch.get()) return
        listening = false
        offlineFallbackAttempted = false
        val candidates = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION).orEmpty()
        val phrase = candidates.firstOrNull { !it.isNullOrBlank() }
        val wasDirect = activeSessionDirect || directCommandOnce
        activeSessionDirect = false
        directCommandOnce = false

        if (phrase.isNullOrBlank()) {
            if (wasDirect) {
                haptics.error()
                updateSnapshot { it.copy(state = AssistantState.STANDBY, lastAction = "Didn't catch that — tap Speak to try again.") }
                emit(ACTION_ERROR, "Didn't catch that — try again.")
            } else if (wakeModeEnabled && !speaking && !micMuted) {
                syncState(AssistantState.STANDBY)
                scheduleRestart(550)
            }
            return
        }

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

        // In Push-to-Talk mode, execute ANY candidate matching a known command or installed TV app directly!
        val matchedCommand: String? = if (wasDirect) {
            candidates.firstNotNullOfOrNull { cand ->
                val stripped = VoiceCommandParser.stripOptionalWakePhrase(cand, nickname)
                if (VoiceCommandParser.parse(stripped) !is ParsedCommand.Unknown || matchInstalledTvApp(stripped) != null) {
                    stripped
                } else null
            } ?: VoiceCommandParser.stripOptionalWakePhrase(phrase, nickname)
        } else {
            candidates.firstNotNullOfOrNull { cand ->
                VoiceCommandParser.extractCommand(cand, nickname)
            }
        }

        if (matchedCommand == null) {
            val hint = "Say “Hey $nickname …” or tap Speak."
            emit(ACTION_UNMAPPED, hint)
            updateSnapshot { it.copy(state = AssistantState.STANDBY, lastAction = hint) }
            if (wakeModeEnabled && !speaking && !micMuted) scheduleRestart(650)
            return
        }

        haptics.wake()
        handleParsedCommand(matchedCommand)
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
                // After saying just "Hey SeaFlow", listen for their follow-up command immediately!
                directCommandOnce = true
                finishWithReply("Yes? Go ahead.", "Listening for command…")
            }
            is ParsedCommand.AssistantReply -> {
                haptics.success()
                finishWithReply(parsed.text, parsed.text)
            }
            is ParsedCommand.SelectMic -> {
                activeMic = parsed.source
                micMuted = parsed.source == MicSource.MUTED
                companion?.selectMic(parsed.source, micMuted)
                updateSnapshot { it.copy(activeMic = parsed.source, micMuted = micMuted) }
                haptics.success()
                finishWithReply(parsed.reply, parsed.reply)
            }
            is ParsedCommand.KeyAction -> {
                when {
                    atv != null && atv.isConnected() -> {
                        atv.press(parsed.keyCode) { ok, err ->
                            mainHandler.post {
                                if (ok) {
                                    haptics.success()
                                    finishWithReply(parsed.reply, "✓ TV: ${parsed.label}")
                                } else {
                                    companion?.pressKey(parsed.keyCode)
                                        ?.let { finishWithReply(parsed.reply, "Sent ${parsed.label} via TV App") }
                                        ?: reportFailure(err ?: "TV command failed.")
                                }
                            }
                        }
                    }
                    companion != null -> {
                        companion.pressKey(parsed.keyCode)
                        haptics.success()
                        finishWithReply(parsed.reply, "✓ Sent ${parsed.label} to TV App")
                    }
                    else -> reportFailure("No TV connected. Pair SEA FLOW TV or Android TV Remote first.")
                }
            }
            is ParsedCommand.VolumeCommand -> {
                when {
                    companion != null -> {
                        companion.volumeAction(parsed.action, parsed.levelPercent)
                        haptics.success()
                        finishWithReply(parsed.reply, "✓ ${parsed.reply}")
                    }
                    atv != null && atv.isConnected() -> {
                        val key = when (parsed.action) {
                            VolumeAction.UP -> VoiceCommandParser.KEY_VOLUME_UP
                            VolumeAction.DOWN -> VoiceCommandParser.KEY_VOLUME_DOWN
                            VolumeAction.MUTE, VolumeAction.UNMUTE -> VoiceCommandParser.KEY_VOLUME_MUTE
                            VolumeAction.SET -> {
                                reportFailure("Exact volume % requires SEA FLOW TV app connected.")
                                return
                            }
                        }
                        atv.press(key) { ok, err ->
                            mainHandler.post {
                                if (ok) {
                                    haptics.success()
                                    finishWithReply(parsed.reply, "✓ ${parsed.reply}")
                                } else {
                                    reportFailure(err ?: "Volume command failed.")
                                }
                            }
                        }
                    }
                    else -> reportFailure("Connect to your TV first to change volume.")
                }
            }
            is ParsedCommand.MediaCommand -> {
                when {
                    companion != null -> {
                        companion.mediaAction(parsed.action)
                        haptics.success()
                        finishWithReply(parsed.reply, "✓ ${parsed.reply}")
                    }
                    atv != null && atv.isConnected() -> {
                        atv.press(VoiceCommandParser.KEY_MEDIA_PLAY_PAUSE) { ok, err ->
                            mainHandler.post {
                                if (ok) {
                                    haptics.success()
                                    finishWithReply(parsed.reply, "✓ Play / Pause sent")
                                } else {
                                    reportFailure(err ?: "Media command failed.")
                                }
                            }
                        }
                    }
                    else -> reportFailure("Connect to your TV first for playback controls.")
                }
            }
            is ParsedCommand.LaunchApp -> {
                val fallbackUrl = parsed.fallbackUrl
                when {
                    companion != null -> {
                        companion.launchApp(parsed.appQuery, fallbackUrl)
                        haptics.success()
                        finishWithReply(parsed.reply, "✓ Launching ${parsed.appQuery}")
                    }
                    atv != null && atv.isConnected() && fallbackUrl != null -> {
                        atv.launchAppLink(fallbackUrl) { ok, err ->
                            mainHandler.post {
                                if (ok) {
                                    haptics.success()
                                    finishWithReply(parsed.reply, "✓ Opened ${parsed.appQuery}")
                                } else {
                                    reportFailure(err ?: "Could not launch ${parsed.appQuery}.")
                                }
                            }
                        }
                    }
                    else -> reportFailure("Connect SEA FLOW TV app to launch '${parsed.appQuery}'.")
                }
            }
            is ParsedCommand.LaunchUrl -> {
                when {
                    companion != null -> {
                        companion.launchUrl(parsed.url)
                        haptics.success()
                        finishWithReply(parsed.reply, "✓ Opening link on TV")
                    }
                    atv != null && atv.isConnected() -> {
                        atv.launchAppLink(parsed.url) { ok, err ->
                            mainHandler.post {
                                if (ok) {
                                    haptics.success()
                                    finishWithReply(parsed.reply, "✓ Opened link on TV")
                                } else {
                                    reportFailure(err ?: "Could not open URL.")
                                }
                            }
                        }
                    }
                    else -> reportFailure("Connect to your TV first to open links.")
                }
            }
            is ParsedCommand.TypeText -> {
                when {
                    atv != null && atv.isConnected() -> {
                        atv.sendText(parsed.text) { ok, err ->
                            mainHandler.post {
                                if (ok) {
                                    haptics.success()
                                    finishWithReply(parsed.reply, "✓ Typed text on TV")
                                } else {
                                    reportFailure(err ?: "Text entry failed.")
                                }
                            }
                        }
                    }
                    companion != null -> {
                        companion.sendText(parsed.text)
                        haptics.success()
                        finishWithReply(parsed.reply, "✓ Sent text to TV")
                    }
                    else -> reportFailure("Connect to your TV first to type text.")
                }
            }
            is ParsedCommand.Unknown -> {
                val matchedApp = matchInstalledTvApp(parsed.rawCommand)
                if (matchedApp != null && companion != null) {
                    companion.launchApp(matchedApp.packageName)
                    haptics.success()
                    finishWithReply("Opening ${matchedApp.label}.", "✓ Launching ${matchedApp.label}")
                } else if (companion == null && (atv == null || !atv.isConnected())) {
                    reportFailure("TV is offline — connect your TV first.")
                } else {
                    haptics.error()
                    emit(ACTION_UNMAPPED, parsed.rawCommand)
                    finishWithReply(
                        "Try saying 'open YouTube', 'volume up', 'pause', or 'home'.",
                        "Not matched: ${parsed.rawCommand}"
                    )
                }
            }
        }
    }

    private fun matchInstalledTvApp(rawCommand: String): com.seaflow.shared.protocol.TvAppInfo? {
        val apps = CompanionSessionHolder.companionClient?.state?.value?.installedApps.orEmpty()
        if (apps.isEmpty()) return null
        val cleaned = rawCommand.lowercase()
            .replace(Regex("^(please\\s+|pls\\s+)?(open|launch|start|run|play|go to|switch to|kholo|chalao|dikhao|on)\\s+"), "")
            .replace(Regex("\\s+(kholo|chalao|open karo|on karo|please|tv par|app)$"), "")
            .replace(Regex("[^a-z0-9 ]"), " ")
            .trim()
            .replace(Regex("\\s+"), " ")
        if (cleaned.length < 2) return null
        val compact = cleaned.replace(" ", "")

        return apps.firstOrNull { app ->
            val label = app.label.lowercase().replace(Regex("[^a-z0-9]"), "")
            label == compact
        } ?: apps.firstOrNull { app ->
            val label = app.label.lowercase().replace(Regex("[^a-z0-9 ]"), " ").trim()
            val labelCompact = label.replace(" ", "")
            labelCompact.contains(compact) || compact.contains(labelCompact) ||
                app.packageName.lowercase().contains(compact)
        }
    }

    private fun finishWithReply(spokenReply: String, actionLabel: String) {
        emit(ACTION_ACTION, actionLabel)
        updateSnapshot { it.copy(assistantText = spokenReply, lastAction = actionLabel) }
        CompanionSessionHolder.companionClient?.syncAssistantText(spokenReply, speakLocallyOnTv = false)
        speak(spokenReply)
    }

    private fun reportFailure(message: String) {
        haptics.error()
        emit(ACTION_ERROR, message)
        updateSnapshot { it.copy(state = AssistantState.ERROR, assistantText = message, lastAction = "✗ $message") }
        CompanionSessionHolder.companionClient?.syncAssistantState(AssistantState.ERROR)
        CompanionSessionHolder.companionClient?.syncAssistantText(message)
        speak(message)
    }

    private fun speak(message: String) {
        val engine = speaker
        if (engine == null || !ttsReady) {
            speaking = false
            syncState(AssistantState.STANDBY)
            if (wakeModeEnabled && !micMuted) scheduleRestart(600)
            return
        }
        pauseRecognition()
        speaking = true
        syncState(AssistantState.SPEAKING)
        SeaflowVoiceProfile.applyTo(engine, currentMood)
        val ts = System.nanoTime()

        engine.speak(message, TextToSpeech.QUEUE_FLUSH, null, "seaflow-phone-$ts")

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
        if (activeSessionEpoch != recognitionEpoch.get()) return
        listening = false
        val wasDirect = activeSessionDirect || directCommandOnce
        if (error == SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED || error == SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE) {
            if (!offlineFallbackAttempted && preferOfflineRecognition) {
                offlineFallbackAttempted = true
                scheduleRestart(250)
                return
            }
        }
        if (wasDirect) {
            activeSessionDirect = false
            directCommandOnce = false
            val friendly = when (error) {
                SpeechRecognizer.ERROR_NO_MATCH -> "No speech recognized — tap Speak and try again."
                SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> "Timed out waiting for voice."
                SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT -> "Network error during speech recognition."
                SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "Microphone permission is required."
                SpeechRecognizer.ERROR_AUDIO -> "Microphone busy — try again."
                else -> "Speech error ($error) — try again."
            }
            emit(ACTION_ERROR, friendly)
            updateSnapshot { it.copy(state = AssistantState.STANDBY, lastAction = friendly) }
            haptics.error()
            return
        }
        if (error != SpeechRecognizer.ERROR_CLIENT &&
            error != SpeechRecognizer.ERROR_RECOGNIZER_BUSY &&
            error != SpeechRecognizer.ERROR_NO_MATCH &&
            error != SpeechRecognizer.ERROR_SPEECH_TIMEOUT
        ) {
            emit(ACTION_ERROR, "Listening paused (error $error); retrying.")
        }
        if (!speaking && !micMuted && wakeModeEnabled) {
            syncState(AssistantState.STANDBY)
            scheduleRestart(800)
        } else {
            syncState(AssistantState.STANDBY)
        }
    }

    private fun scheduleRestart(delayMs: Long) {
        if (restarting || speaking || micMuted || (!wakeModeEnabled && !directCommandOnce)) return
        restarting = true
        val targetDirect = directCommandOnce
        mainHandler.postDelayed({
            restarting = false
            if (listening) {
                pauseRecognition()
            }
            if (recognizer != null && !speaking && !micMuted && (wakeModeEnabled || directCommandOnce)) {
                startRecognition(direct = targetDirect)
            }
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

    private fun updateNotification(text: String) {
        getSystemService(NotificationManager::class.java)?.notify(NOTIFICATION_ID, buildNotification(text))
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
            .setContentTitle("SEA FLOW Assistant")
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
        if (now - lastLevelEmitMs >= 80L) {
            lastLevelEmitMs = now
            _snapshot.update { it.copy(audioLevel = normalized) }
            CompanionSessionHolder.companionClient?.syncAudioLevel(normalized)
        }
    }

    override fun onBufferReceived(buffer: ByteArray?) = Unit
    override fun onEvent(eventType: Int, params: Bundle?) = Unit

    override fun onDestroy() {
        _running.value = false
        _wakeMode.value = false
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

        const val ACTION_PUSH_TO_TALK = "com.seaflow.remote.ACTION_PUSH_TO_TALK"
        const val ACTION_START_WAKE_MODE = "com.seaflow.remote.ACTION_START_WAKE_MODE"
        const val ACTION_STOP_WAKE_MODE = "com.seaflow.remote.ACTION_STOP_WAKE_MODE"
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

        private val _wakeMode = MutableStateFlow(false)
        val wakeMode: StateFlow<Boolean> = _wakeMode.asStateFlow()

        private val _snapshot = MutableStateFlow(AssistantSyncSnapshot())
        val snapshot: StateFlow<AssistantSyncSnapshot> = _snapshot.asStateFlow()
    }
}