# SEAFLOW

SEAFLOW is an independent Android phone + Android TV / Google TV control project. It does not modify the existing YUKRI project.

## Product priorities
1. Reliable local-network discovery and secure pairing.
2. Phone-side remote controls and voice input.
3. Optional TV-side companion app and microphone input, where Android TV permits it.
4. Device-specific adapters for commands that are not universally exposed.

## Compatibility
There is no single public Android API that lets an ordinary app control power, launch apps, volume, and navigation on every TV brand. SEAFLOW currently targets Android TV Remote v2. Other TV platforms require separate adapters and their own pairing rules.

## Current implementation
- Native Android app foundation using Kotlin and Jetpack Compose.
- Bounded mDNS discovery for `_androidtvremote2._tcp`, with multicast-lock cleanup and manual host fallback.
- Android TV Remote v2 pairing transport over TLS on port 6467.
- Client RSA identity generated and retained by Android Keystore.
- Protobuf framing and pairing-code verification.
- Paired remote-control channel and phone-side remote UI.
- Foreground microphone listening service with wake-phrase-gated voice command routing. The default wake name is now “SeaFlow” (so “Hey SeaFlow, open YouTube” is accepted).
- Live voice/activity status in the app, plus ChatGPT/Gemini web-link shortcuts.
- A translucent SEAFLOW assistant panel on the phone remote screen showing listening/standby state, recognized speech, and current status.
- Initial combined-app device-role onboarding for Phone mode and TV mode, with a per-device speech settings screen.
- Android TV / Google TV launcher compatibility declarations (`LEANBACK_LAUNCHER`) and optional touchscreen feature, allowing the same APK to be listed by compatible TV launchers. This is install/launcher compatibility only; it does not implement the TV receiver, QR host or overlay.
- Configurable recognition language (`en-IN`) and an optional Android offline-recognition preference passed into the listening service.
- A programmatically drawn, state-driven droplet mascot (not GIF playback), with animated idle/listening motion and facial expressions driven by a cautious voice-delivery estimate.
- On-device heuristic voice-delivery analysis using SpeechRecognizer RMS callbacks, utterance duration, speech pace and text cues; assistant speech rate/pitch is softened for some estimated states.
- Phone-side TTS profile configured for Indian English with a lower pitch and measured speech rate; exact male timbre depends on the installed Android TTS engine and voice data.
- Protocol unit tests for framing and pairing validation.

## Validation status
The latest source is committed. A successful Android build, unit-test run, APK artifact, and physical-TV pairing test are **not yet verified**. The microphone listener uses Android's SpeechRecognizer provider; it is not an offline, dedicated wake-word engine. Android requires microphone permission and an explicit user-started foreground service. ChatGPT/Gemini shortcuts open links; they do not guarantee control of a native TV app or transfer account sessions.

## Build
GitHub Actions is configured to run protocol unit tests and assemble a debug APK on pushes to `main`. A signed production APK is a separate release step and is not configured yet. Minimum Android SDK: 26.

## Remaining work
- [ ] Verify CI build and unit-test results; publish the debug APK artifact.
- [ ] Test pairing, reconnection, voice commands, and screen-saver behavior on a physical Android TV / Google TV.
- [ ] Harden voice-service reconnection and TV connection lifecycle.
- [ ] Add a separately installable Android TV companion app that receives phone-side assistant events and displays a listening-only circular overlay; the current repository has no TV-side app/module, so this visual is not yet implemented. The overlay must appear only while listening/processing a wake-triggered request and hide after the response/action completes.
- [ ] Import the user's exact official logo (third supplied image) as the brand mark. The current Compose mascot is a programmatic first-pass illustration; it still needs visual refinement against the supplied artwork.
- [ ] Build the same translucent glass conversation/activity panel on the TV companion, showing recognized speech, assistant replies, and live actions/resources beside the mascot.
- [ ] Improve vocal prosody analysis with pitch tracking once the microphone pipeline can expose raw PCM safely; current SpeechRecognizer RMS/timing signals are limited and cannot reliably infer emotion.
- [ ] Deliver the same SEAFLOW voice on TV. Preferred architecture: synthesize the assistant reply once on the phone and stream the generated audio to the paired TV companion, so both devices use the same voice rather than relying on potentially different TTS voices installed on each device.
- [ ] Add separate adapters for other TV platforms.
- [ ] Implement the actual TV companion host role: start a local authenticated pairing endpoint, display a QR payload plus short one-time code, and accept phone-side QR scan/code confirmation.
- [ ] Implement the reverse audio path: capture the TV microphone with platform-supported acoustic echo cancellation, noise suppression and automatic gain control where available; stream encrypted audio/features to the phone with consent and clear mic indicators.
- [ ] Implement a robust crowded-environment speech pipeline (voice activity detection, noise suppression, echo cancellation, adaptive gain and ASR evaluation). The current Android SpeechRecognizer provider may perform its own noise handling; the `en-IN` and offline-preference flags do not increase microphone hardware sensitivity or guarantee noisy-room accuracy.
- [ ] Add camera-based QR scanning on the phone and QR generation on the TV after the authenticated local pairing protocol exists.
- [ ] Configure signing and produce a signed release APK after testing.

## Security
The client private key is generated and retained in Android Keystore. Never commit TV credentials, API keys, or private signing material. TV certificate trust during pairing is established by the on-screen code verification; production hardening must also pin the paired TV certificate for the remote-control channel.


## Implementation update — PCM prosody foundation
- Added `ProsodyAnalyzer`, a PCM16 mono frame feature extractor for RMS energy, zero-crossing rate, voiced/unvoiced detection and autocorrelation-based fundamental-frequency (pitch) estimation.
- Added unit tests for a synthetic 180 Hz voiced signal and silence handling.
- This is a signal-analysis component only. It is not yet wired to microphone PCM capture because Android `SpeechRecognizer` does not expose raw PCM frames to the app. A dedicated `AudioRecord` capture pipeline is still required before live pitch/prosody analysis can run.
- No emotion model has been trained or validated. Do not label this feature as emotion recognition.
