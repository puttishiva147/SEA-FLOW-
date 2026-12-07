# SEA FLOW Android TV Companion — Foundation Design

Status: implementation specification for `feature/tv-companion-foundation`.

This document defines the first safe implementation slice. It does not claim that a TV receiver, QR pairing, microphone relay, or listening overlay already exists.

## 1. Scope of the first slice

Build a separately installable Android TV companion that can:
- launch from the Android TV Leanback launcher;
- create a short-lived pairing session and render a QR code plus human-readable code;
- accept a phone pairing request only after explicit confirmation on the TV;
- establish an authenticated local control channel;
- display a listening/processing/speaking state and a small assistant activity panel;
- revoke a paired phone and expire abandoned pairing sessions.

Do not implement TV microphone streaming in this slice. Add it only after pairing and channel lifecycle tests pass.

## 2. Pairing protocol

1. TV companion creates a cryptographically random session nonce (at least 128 bits) and a short expiry (5 minutes).
2. TV advertises a bounded local-network service and displays a QR payload containing protocol version, TV endpoint, nonce, and expiry. The QR payload contains no reusable secret.
3. Phone connects to the advertised endpoint and requests pairing. TV displays the requesting device name and a short authentication code derived from the session transcript.
4. User confirms the same code on both screens. Reject mismatches, expired sessions, replayed nonces, and concurrent unauthorised attempts.
5. Both sides establish a session key using an authenticated key agreement supported by Android platform crypto. Bind the transcript to protocol version, both public keys, endpoint identity, and nonce.
6. Persist only the paired peer public key/certificate fingerprint and non-secret device metadata. Keep private keys in Android Keystore.
7. Pin the TV identity on the phone and the phone identity on the TV. Reconnection must authenticate against the stored peer identity; never silently trust a changed certificate.
8. Provide a visible unpair/revoke action on both devices.

Use TLS with peer identity validation for the transport. Do not invent a custom cipher, reuse the QR nonce as a long-term key, or transmit private keys.

## 3. Message model

Version every message and reject unknown mandatory fields. Initial message types:
- `PAIR_REQUEST`, `PAIR_CHALLENGE`, `PAIR_CONFIRM`, `PAIR_RESULT`
- `PING`, `PONG`, `SESSION_CLOSE`
- `ASSISTANT_STATE` with enum: `STANDBY`, `LISTENING`, `PROCESSING`, `SPEAKING`
- `TRANSCRIPT_PARTIAL`, `TRANSCRIPT_FINAL`
- `ASSISTANT_TEXT`, `ACTION_STATUS`

Apply strict payload-size limits, rate limits, and schema validation. Do not include credentials, access tokens, or arbitrary executable commands in assistant events.

## 4. TV listening/activity UI

The overlay is visible only while a valid paired session reports an active assistant state. It must:
- show the SeaFlow listening indicator and a concise activity transcript;
- distinguish partial from final transcript text;
- hide after an explicit idle state or session timeout;
- never capture audio merely because the overlay is visible;
- show a persistent, unmistakable microphone indicator if/when TV audio capture is later implemented.

The overlay must not obscure Android TV system navigation or block the user's ability to exit.

## 5. Lifecycle and resilience

- Use a foreground service only while a user-started active session requires it.
- Handle Wi-Fi loss, DHCP address changes, TV sleep/wake, process death, and phone app restarts.
- Use bounded exponential backoff with jitter for reconnect attempts.
- Clear stale listening UI on disconnect and after a bounded heartbeat timeout.
- Do not restart microphone capture automatically after reboot or without fresh user consent.

## 6. Test gates

Before enabling TV microphone streaming:
- unit-test nonce expiry, replay rejection, code mismatch, key pinning, message size limits, and protocol version handling;
- instrument pairing success, cancellation, revoke, reconnect, and network-loss cases;
- verify Leanback navigation using a remote control;
- test at least one physical Android TV / Google TV device;
- confirm the phone and TV show the same session identity and state transitions.

## 7. Follow-on slices

A. Android TV module + Leanback entry point + pairing-session screen.
B. QR generation/scanning and authenticated pairing transport.
C. Persistent peer pinning, revoke, reconnect, heartbeat, and lifecycle tests.
D. Listening/activity overlay driven by authenticated phone events.
E. TV microphone capture and encrypted audio relay, only after explicit permission and hardware validation.
F. Stream phone-synthesized assistant audio to TV so both devices use the same voice.

## 8. Current repository facts

The current README describes a phone-side Kotlin/Compose app and Android TV Remote v2 phone controller. The existing TV-mode screen is a role-selection placeholder, not a receiver. The existing PCM prosody analyzer is not connected to raw microphone capture; Android SpeechRecognizer callbacks do not provide PCM frames. Do not market these placeholders as completed capabilities.
