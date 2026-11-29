# WhatChat — Ultra-Secure E2EE Messenger & HD Calling for Android

![WhatChat Banner](app/src/main/res/drawable/img_e2ee_hero.jpg)

**WhatChat** is a state-of-the-art, privacy-first mobile messaging and calling application built with **Jetpack Compose**, **Signal-style Double Ratchet E2EE**, **WebRTC HD Calling**, and **Firebase**. Every message, photo, voice note, and call is secured directly on-device before ever touching the network.

---

## Key Highlights

- **Signal Double Ratchet + X3DH Encryption:** Every conversation establishes ephemeral Diffie-Hellman keys with forward secrecy and break-in recovery.
- **HD WebRTC Audio & Video Calls:** Crystal-clear peer-to-peer voice and video calling with STUN/TURN traversal and in-call picture-in-picture.
- **Resilient Offline Architecture:** Non-destructive offline caching ensures your messages and chat feeds are always accessible even with network drops.
- **Voice Notes & Audio Waveforms:** Record and listen to encrypted voice notes with interactive animated waveform bars and duration tracking.
- **Multi-Auth Access:**
  - **Instant Guest Access:** Jump straight into WhatChat in 1 tap without any OAuth configuration.
  - **Google Sign-In:** Secure sign-in via Android Credential Manager.
  - **Email & Password:** Native encrypted credential authentication.
- **WhatsApp Luxury OLED Design:** Rich dark and light modes, smooth message tails, double ticks read receipts (`✓✓` cyan when read), and animated status indicators.
- **Encrypted Media Vault & Saved Notes:** Personal notes cloud space for privately storing media, credentials, and thoughts.

---

## Technical Specifications

| Parameter | Detail |
|---|---|
| **Package ID** | `com.aistudio.securechat.qvkmwz` |
| **Minimum OS** | Android 7.0 (Nougat, API 24) |
| **Target OS** | Android 15 / 16 (API 36) |
| **UI Toolkit** | Jetpack Compose + Material 3 |
| **Cryptography** | AES-256-GCM, ECDH (P-256), ECDSA, SHA-256, Android Keystore |
| **Signaling & Database** | Cloud Firestore + Security Rules v2 |
| **Real-time Media** | Stream WebRTC Android SDK |

---

## 10 Core Architectural Audits & Enhancements

1. **Error Resilience & Cache Preservation:** Eliminated destructive screen-blanking on network interruptions; cached feeds are retained smoothly.
2. **Hardened Security Rules:** 5-minute clock drift tolerance added to `firestore.rules` (`isValidTimestamp`) preventing intermittent `PERMISSION_DENIED` errors.
3. **Multi-Auth & Instant Guest Mode:** Added zero-config instant guest mode alongside Google and Email authentication.
4. **Contrast & Readability Polish:** Enhanced bubble text colors (`OnOutgoingBubbleDark`/`OnOutgoingBubbleLight`) ensuring 100% WCAG AAA readability.
5. **Double-Check Status Indicators:** Cyan-blue read receipt double check ticks (`ReadReceiptDoubleCheck`) and gray delivery checks.
6. **Playable Voice Notes:** Integrated audio message bubble with interactive waveforms, duration timestamps, and mic send toggle.
7. **E2EE Decryption Safety:** Double Ratchet session gaps and counter mismatches now degrade gracefully with friendly security cards rather than throwing runtime exceptions.
8. **WebRTC Permission & Foreground Service:** Android 14+ / 15+ foreground service compliance with proper camera/mic runtime permission checks.
9. **Self-Healing Personal Notes:** Saved Notes automatically initializes and verifies self encryption keys on first launch.
10. **Automated CI/CD Workflow:** Full GitHub Actions workflow (`.github/workflows/build.yml`) for automated cloud APK compilation and releases.

---

## Building & Installation

### Option 1: Download Pre-built APK / AAB
Download the latest APK or Android App Bundle (.aab) from the [Releases](https://github.com/gigknkk-create/apps/releases/tag/whatchat-v14.0) page or the live showcase:
- **Live Showcase & Download:** [https://gigknkk-create.github.io/apps/?app=whatchat](https://gigknkk-create.github.io/apps/?app=whatchat)
- **Direct APK (v14.0):** [WhatChat-v14.0.apk](https://github.com/gigknkk-create/apps/releases/download/whatchat-v14.0/WhatChat-v14.0.apk)

### Option 2: Build via GitHub Actions
Push code to `main` or trigger the workflow manually in the **Actions** tab to compile the APK and AAB on GitHub's cloud runners.

---

## Release v14.0 Highlights
- **Self-Healing Double Ratchet & X3DH:** Completely resolved session key mismatch across devices.
- **Automatic Identity Key Publishing:** Client devices publish keys to Firestore on sign-in, startup, and reconnects.
- **Pure 3-DH Cryptographic Handshake:** Eliminated one-time prekey desynchronization across multi-device installs.
- **Peer Key Rotation Detection:** Cleanly retires stale sessions when a contact reinstalls or changes keys.

---

## License
Open-source under the MIT License.
