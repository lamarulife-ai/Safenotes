# SafeNotes (NocBook) — Security & Privacy White Paper

**Version:** 1.7.2 · **Package:** `com.nocbook.app` · **Platform:** Android  
**Repository:** https://github.com/lamarulife-ai/Safenotes

---

## 1. Executive Summary

**SafeNotes** is a 100% offline, zero-knowledge personal diary, encrypted voice journal, and private family-tree (**My Roots**) app for Android. It is built so that your thoughts, photos, voice recordings, and family records **never leave your device**.

Check **Android Settings → Apps → SafeNotes → Permissions**: SafeNotes does not even request `INTERNET` access.

---

## 2. Zero-Knowledge & Serverless Model

- **No Internet Permission:** The app cannot transmit data over the network.
- **No Accounts, No Ads, No Analytics:** Zero third-party tracking or telemetry SDKs.
- **No Biometrics:** Authentication relies strictly on your 7-digit PIN and optional 8-character 2FA passkey—biometric data is never requested or stored.
- **No Server Recovery:** Only you hold your PIN and passkey.

---

## 3. Cryptographic Architecture

| Layer | Implementation |
|---|---|
| **Database** | **SQLCipher** (`nocbook.db`) — full-database AES encryption |
| **Preferences** | **AndroidX `EncryptedSharedPreferences`** (AES-256-SIV keys, AES-256-GCM values) |
| **Key Derivation** | **`PBKDF2WithHmacSHA256`**, 120,000 iterations, 256-bit key, unique 16-byte random salts |
| **Voice Diary (`.enc`)** | **AES-256-GCM** (`AES/GCM/NoPadding`, 128-bit tag, 12-byte random IV, 16-byte salt) in app-private `filesDir/audio_enc/` |
| **Encrypted Backups (`.nbk`)** | ZIP archive encrypted with **AES-256-GCM** using PBKDF2-derived key from your PIN |
| **Authentication** | Custom 7-digit PIN (weak PINs blocked on first setup) + optional **8-character 2FA passkey** (1 uppercase, 1 lowercase, 1 number, 1 special char, no commas) |
| **Brute-Force Lockout** | 5 wrong PIN or passkey attempts → 10-minute cooldown persisted in `EncryptedSharedPreferences` |
| **Screen & Trace Guard** | `FLAG_SECURE` screenshot/screen-recording block, instant temp-file cleanup, and one-tap **Wipe all data** |

---

## 4. Auditable Source Files

- [`security/CryptoUtils.kt`](security/CryptoUtils.kt)
- [`security/PinManager.kt`](security/PinManager.kt)
- [`security/AudioDiaryManager.kt`](security/AudioDiaryManager.kt)
