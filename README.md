# SEAFLOW

<p align="center">
  <a href="https://shiva-technologies-group.vercel.app/"><img src="https://img.shields.io/badge/Explore%20STG-Official%20Website-C9A96E?style=for-the-badge&labelColor=111111" alt="Explore Shiva Technologies Group" /></a>
</p>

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
- [ ] Add separate adapters for other TV platforms.
- [ ] Configure signing and produce a signed release APK after testing.

## Security
The client private key is generated and retained in Android Keystore. Never commit TV credentials, API keys, or private signing material. TV certificate trust during pairing is established by the on-screen code verification; production hardening must also pin the paired TV certificate for the remote-control channel.

## Creator & Founder

**Putti Shiva Mallaya — Founder of EZflexz.**

EZflexz is the founder's public-facing technology and creative brand. EZflexz Studios represents its creative and production work. SHIVA TECHNOLOGIES GROUP (STG) is the broader corporate identity and organizational umbrella. This project remains documented according to its own product identity and scope.

---

<div align="center">
  <img src="STG-logo.svg" alt="Shiva Technologies Group (STG) official wordmark" width="240" />
  <p><strong>Developed &amp; Maintained by Shiva Technologies Group (STG)</strong></p>
  <p>This project is part of the STG product portfolio. Its product identity, technical scope, licence, and third-party attributions remain as documented above.</p>
</div>


## Repository standards
[Contributing guidelines](CONTRIBUTING.md) · [Security policy](SECURITY.md)
