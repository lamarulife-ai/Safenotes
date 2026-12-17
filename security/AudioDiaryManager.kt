package com.nocbook.app.util

import android.content.Context
import android.media.MediaPlayer
import android.media.MediaRecorder
import android.os.Build
import com.nocbook.app.security.CryptoUtils
import java.io.File
import java.security.SecureRandom
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Manages encrypted voice diary clips:
 *  - Records AAC-LC / M4A (16 kHz, 32 kbps mono) for compact internal & backup size.
 *  - Enforces a 5-minute max duration guardrail per clip.
 *  - Encrypts clips with PBKDF2 + AES-256-GCM into `filesDir/audio_enc/<id>.enc`
 *    so they cannot be accessed outside the app.
 *  - Decrypts to a short-lived cache file only during playback and wipes temp files on stop.
 */
class AudioDiaryManager(private val context: Context) {

    private var recorder: MediaRecorder? = null
    private var recordingTempFile: File? = null
    private var player: MediaPlayer? = null
    private var playbackTempFile: File? = null

    fun audioDir(): File = File(context.filesDir, AUDIO_DIR).apply { mkdirs() }

    fun audioFile(name: String): File = File(audioDir(), name)

    fun startRecording(onMaxDurationReached: () -> Unit): Boolean {
        stopRecordingAndDiscard()
        val temp = File(context.cacheDir, "rec_${UUID.randomUUID()}.m4a")
        return try {
            val mr = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                MediaRecorder(context)
            } else {
                @Suppress("DEPRECATION")
                MediaRecorder()
            }
            mr.setAudioSource(MediaRecorder.AudioSource.MIC)
            mr.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
            mr.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
            mr.setAudioSamplingRate(16_000)
            mr.setAudioEncodingBitRate(32_000)
            mr.setAudioChannels(1)
            mr.setMaxDuration(MAX_DURATION_MS)
            mr.setOnInfoListener { _, what, _ ->
                if (what == MediaRecorder.MEDIA_RECORDER_INFO_MAX_DURATION_REACHED) {
                    onMaxDurationReached()
                }
            }
            mr.setOutputFile(temp.absolutePath)
            mr.prepare()
            mr.start()
            recorder = mr
            recordingTempFile = temp
            true
        } catch (_: Throwable) {
            temp.delete()
            false
        }
    }

    /** Stops recording, encrypts to `filesDir/audio_enc/<uuid>.enc`, and deletes the raw temp file. */
    fun stopAndEncrypt(pin: String): String? {
        val mr = recorder ?: return null
        val temp = recordingTempFile ?: return null
        recorder = null
        recordingTempFile = null
        return try {
            mr.stop()
            mr.release()
            val plain = temp.readBytes()
            if (plain.isEmpty()) return null
            val fileName = "${UUID.randomUUID()}.enc"
            audioFile(fileName).writeBytes(encryptBytes(plain, pin))
            fileName
        } catch (_: Throwable) {
            runCatching { mr.release() }
            null
        } finally {
            temp.delete()
        }
    }

    fun stopRecordingAndDiscard() {
        recorder?.let { mr ->
            runCatching { mr.stop() }
            runCatching { mr.release() }
        }
        recorder = null
        recordingTempFile?.delete()
        recordingTempFile = null
    }

    fun play(fileName: String, pin: String, onCompletion: () -> Unit): Boolean {
        stopPlayback()
        val encFile = audioFile(fileName)
        if (!encFile.exists()) return false
        return try {
            val plain = decryptBytes(encFile.readBytes(), pin)
            val temp = File(context.cacheDir, "play_${UUID.randomUUID()}.m4a")
            temp.writeBytes(plain)
            playbackTempFile = temp
            val mp = MediaPlayer().apply {
                setDataSource(temp.absolutePath)
                setOnCompletionListener {
                    stopPlayback()
                    onCompletion()
                }
                prepare()
                start()
            }
            player = mp
            true
        } catch (_: Throwable) {
            stopPlayback()
            false
        }
    }

    fun stopPlayback() {
        player?.let { mp ->
            runCatching { if (mp.isPlaying) mp.stop() }
            runCatching { mp.release() }
        }
        player = null
        playbackTempFile?.delete()
        playbackTempFile = null
    }

    fun deleteClip(fileName: String) {
        audioFile(fileName).delete()
    }

    /** Re-encrypts all audio clips from [oldPin] to [newPin] (used on PIN rotation / backup restore). */
    fun reencryptAll(oldPin: String, newPin: String) {
        if (oldPin == newPin) return
        audioDir().listFiles()?.forEach { encFile ->
            if (!encFile.isFile || !encFile.name.endsWith(".enc")) return@forEach
            runCatching {
                val plain = decryptBytes(encFile.readBytes(), oldPin)
                val reencrypted = encryptBytes(plain, newPin)
                encFile.writeBytes(reencrypted)
            }
        }
    }

    fun wipeAllTempFiles() {
        stopRecordingAndDiscard()
        stopPlayback()
        context.cacheDir.listFiles()?.forEach { f ->
            if (f.name.startsWith("rec_") || f.name.startsWith("play_")) {
                f.delete()
            }
        }
    }

    private fun encryptBytes(plain: ByteArray, pin: String): ByteArray {
        val random = SecureRandom()
        val salt = ByteArray(16).also(random::nextBytes)
        val iv = ByteArray(12).also(random::nextBytes)
        val key = SecretKeySpec(CryptoUtils.pbkdf2(pin.toCharArray(), salt, 256), "AES")
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(128, iv))
        val ct = cipher.doFinal(plain)
        return ByteArray(salt.size + iv.size + ct.size).apply {
            System.arraycopy(salt, 0, this, 0, salt.size)
            System.arraycopy(iv, 0, this, salt.size, iv.size)
            System.arraycopy(ct, 0, this, salt.size + iv.size, ct.size)
        }
    }

    private fun decryptBytes(blob: ByteArray, pin: String): ByteArray {
        require(blob.size > 28) { "Invalid encrypted audio" }
        val salt = blob.copyOfRange(0, 16)
        val iv = blob.copyOfRange(16, 28)
        val ct = blob.copyOfRange(28, blob.size)
        val key = SecretKeySpec(CryptoUtils.pbkdf2(pin.toCharArray(), salt, 256), "AES")
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, iv))
        return cipher.doFinal(ct)
    }

    companion object {
        const val AUDIO_DIR = "audio_enc"
        const val MAX_DURATION_MS = 5 * 60 * 1000 // 5 minutes guardrail
    }
}
