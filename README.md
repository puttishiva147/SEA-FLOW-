# SEA FLOW

SEA FLOW is a connected, voice-first Android phone and Android TV assistant ecosystem by **Shiva Technologies Group (STG)**.

> **One intelligent voice assistant connecting your phone and television.**

## Architecture (Two Separate Apps + Shared Core)

- **`:app` — SEA FLOW Mobile (`com.seaflow.remote`)**: Discovers compatible TVs (`_seaflow._tcp.` and `_androidtvremote2._tcp.`), scans TV-generated QR pairing codes offline via Camera2 + ZXing, verifies the 6-digit Short Authentication String (SAS), manages paired TVs and revocation, hosts the remote-control + app-launcher UI, microphone selection (`PHONE` / `TV` / `AUTO` / `MUTED`), foreground voice assistant service, glass activity panel, and mascot.
- **`:tvapp` — SEA FLOW TV (`com.seaflow.tv`)**: Standalone Android TV Leanback companion app. Hosts a mutual-TLS server on port `6470`, advertises `_seaflow._tcp.` via mDNS, generates short-lived QR pairing sessions (128-bit one-time nonce, 5-minute expiry, no reusable secret), requires explicit on-TV SAS confirmation, pins paired phone certificate fingerprints, supports revocation, lists and launches installed TV apps, controls volume and media playback, provides an optional user-enabled AccessibilityService (`BACK`/`HOME`/`SELECT`/text entry), optional floating glass assistant overlay, and optional TV microphone capture with hardware `NS`/`AEC`/`AGC` and adaptive VAD.
- **`:shared` (`com.seaflow.shared`)**: Shared wire framing (`CompanionWire`), pairing protocol & replay protection (`CompanionPairingProtocol`), AndroidKeyStore RSA-2048 identity & strict certificate pinning (`CompanionIdentity`, `CompanionPeerStore`), offline ZXing QR encoder/decoder (`QrCodeGenerator`), PCM16 prosody/VAD/mood pipeline (`ProsodyAnalyzer`, `VadDetector`, `VoiceMoodAnalyzer`, `SeaflowAudioCapture`, `TtsAudioPlayer`), official voice profile (`SeaflowVoiceProfile`), wake-phrase & command router (`VoiceCommandParser`), and shared visual components (`SeaflowTheme`, `SeaflowMascot`, `SeaflowMascotOrGif`, `GlassAssistantPanel`).

## Voice Assistant

- **Official wake phrase**: `"Hey SeaFlow"` (also recognizes `"Hi SeaFlow"`, `"Okay SeaFlow"`, `"Ok SeaFlow"`, and spaced `"Hey sea flow"`).
- **Official voice identity**: Male · Deep · Confident · Professional · Indian English (`en-IN`). Actual timbre depends on voices installed in Android's TTS engine; when linked to SEA FLOW TV, the phone synthesizes the reply once and streams PCM audio over mTLS to the TV so both devices speak with the exact same voice.
- **Platform honesty (wake-word & lock screen)**: Voice listening runs through Android's `SpeechRecognizer` inside an explicit, user-started `FOREGROUND_SERVICE_MICROPHONE` service with a persistent notification. Android does not expose raw always-on low-power DSP wake-word detection to ordinary third-party apps; do not expect offline background wake-word when the service has not been started by the user.

## Core Capabilities

- Real device discovery (`_seaflow._tcp.` and `_androidtvremote2._tcp.`) + manual IP fallback.
- Secure QR + 6-digit SAS pairing with replay protection, expiry, rate limiting, mutual TLS, certificate pinning, and revocation.
- Automatic reconnect with bounded exponential backoff + jitter and heartbeat timeouts.
- Real TV execution: installed app listing & launching, URL/deep-link launch, volume up/down/mute/unmute/set %, media play/pause/stop/next/previous/rewind/fast-forward, and navigation (dual-channel via Android TV Remote v2 + optional TV AccessibilityService).
- Dual-microphone selection (`PHONE`, `TV`, `AUTO`, `MUTED`), encrypted PCM16 streaming, adaptive noise-floor VAD, hardware `AEC`/`NS`/`AGC` status reporting, and echo prevention while speaking.
- Official SEA FLOW visual identity, ocean-glass assistant panel, and state-driven mascot (`STANDBY`, `WAKE`, `LISTENING`, `PROCESSING`, `SPEAKING`, `ERROR`) with optional GIF drop-in support via `SeaflowMascotOrGif` (`res/raw/`).

## Build & Release Signing

Both `:app` and `:tvapp` support environment-based or `local.properties` release signing (never commit keystores or passwords):

- `SEAFLOW_KEYSTORE_PATH` / `seaflow.keystore.path`
- `SEAFLOW_KEYSTORE_PASSWORD` / `seaflow.keystore.password`
- `SEAFLOW_KEY_ALIAS` / `seaflow.key.alias`
- `SEAFLOW_KEY_PASSWORD` / `seaflow.key.password`

```bash
gradle testDebugUnitTest
gradle :app:assembleDebug :tvapp:assembleDebug :app:assembleRelease :tvapp:assembleRelease
```

## Security

- Private keys are generated and retained inside `AndroidKeyStore` (RSA-2048).
- QR payloads contain no reusable secrets — only a short-lived one-time nonce, endpoint, and certificate fingerprint prefix.
- Subsequent connections enforce mutual TLS with pinned SHA-256 certificate fingerprints.
- Never commit TV credentials, keystores, API keys, or sensitive configuration.

## Verification Notes

Automated unit tests and dual-APK CI builds verify protocol framing, pairing security rules, wake-phrase/command parsing, voice profile scoring, audio prosody/VAD/WAV utilities, and Kotlin/Compose compilation. Full end-to-end validation on **physical Android phone + Android TV/Google TV hardware** (QR camera scan, LAN mDNS across router configurations, hardware AEC/NS/AGC behavior, AccessibilityService navigation, and TTS voice timbre) remains required before production release sign-off.

## Creator & Founder

**Putti Shiva Mallaya — Founder of EZflexz.**

EZflexz is the founder's public-facing technology and creative brand. EZflexz Studios represents its creative and production work. SHIVA TECHNOLOGIES GROUP (STG) is the broader corporate identity and organizational umbrella.

---

<div align="center">
  <a href="https://shiva-technologies-group.vercel.app/"><img src="STG-logo.svg" alt="Shiva Technologies Group" width="140" /></a>
  <p><sub>Developed by Shiva Technologies Group (STG)</sub></p>
</div>

## Repository standards
[Contributing guidelines](CONTRIBUTING.md) · [Security policy](SECURITY.md)
