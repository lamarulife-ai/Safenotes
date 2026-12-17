# SafeNotes (NocBook) — Security & Backup Specification

**100% offline · No Internet permission · No accounts · No ads · No biometrics**

Check **Android Settings → Apps → SafeNotes → Permissions**: SafeNotes does not even request `INTERNET` access.

---

## Encryption Stack

| Component | Implementation |
|---|---|
| **Database** | **SQLCipher** (`nocbook.db`) — full-database encryption |
| **Preferences** | **AndroidX `EncryptedSharedPreferences`** (AES-256-SIV keys, AES-256-GCM values) |
| **Key Derivation** | **`PBKDF2WithHmacSHA256`**, 120,000 iterations, 256-bit key, unique 16-byte random salts |
| **Voice Diary (`.enc`)** | **AES-256-GCM** (`AES/GCM/NoPadding`, 128-bit tag, 12-byte random IV, 16-byte salt) stored in app-private `filesDir/audio_enc/` |
| **Backups (`.nbk`)** | ZIP archive encrypted with **AES-256-GCM** using PBKDF2-derived key from your PIN |
| **Authentication** | Custom 7-digit PIN (weak PINs blocked) + optional **8-character 2FA passkey** (1 uppercase, 1 lowercase, 1 number, 1 special char, no commas) |
| **Brute-Force Protection** | 5 wrong attempts → 10-minute lockout persisted in `EncryptedSharedPreferences` |
| **Screen & Trace Guard** | `FLAG_SECURE` screenshot/screen-recording block, instant temp-file cleanup, and one-tap **Wipe all data** |

---

## Auditable Security Files

- [`security/CryptoUtils.kt`](security/CryptoUtils.kt) — PBKDF2-HMAC-SHA256, SHA-256, and constant-time comparison.
- [`security/PinManager.kt`](security/PinManager.kt) — PIN & 8-char 2FA passkey hashing, validation, and rate-limited lockout.
- [`security/AudioDiaryManager.kt`](security/AudioDiaryManager.kt) — Encrypted voice diary recording, AES-256-GCM encryption, and PIN-rotation re-encryption.
