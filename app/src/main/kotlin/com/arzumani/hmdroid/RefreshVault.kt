package com.arzumani.hmdroid

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import java.io.File
import java.net.URI
import java.security.KeyStore
import java.security.MessageDigest
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Opaque refresh only. Origin is authenticated as AES/GCM associated data, never a password. */
class RefreshVault(context: Context, private val origin: URI) {
    private val record = AtomicFile(File(context.noBackupFilesDir.resolve("sessions").also { check(it.mkdirs() || it.isDirectory) },
        MessageDigest.getInstance("SHA-256").digest(origin.toASCIIString().toByteArray()).joinToString("") { "%02x".format(it) } + ".refresh"))
    private fun key(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
            init(KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setRandomizedEncryptionRequired(true).build())
            generateKey()
        }
    }
    fun read(): String? {
        if (!record.baseFile.exists()) return null
        try {
            val bytes = record.openRead().use { it.readNBytes(MAX_RECORD + 1) }
            check(bytes.size in 30..MAX_RECORD && bytes[0].toInt() == 1)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, bytes.copyOfRange(1, 13)))
            cipher.updateAAD(origin.toASCIIString().toByteArray())
            return cipher.doFinal(bytes.copyOfRange(13, bytes.size)).toString(Charsets.UTF_8).also {
                check(it.isNotBlank() && it.none(Char::isISOControl))
            }
        } catch (_: Exception) { throw VaultException() }
    }
    fun save(token: String?) {
        if (token == null) {
            record.delete()
            if (record.baseFile.exists()) throw VaultException()
            return
        }
        try {
            check(token.toByteArray().size < MAX_RECORD - 64 && token.isNotBlank())
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, key())
            cipher.updateAAD(origin.toASCIIString().toByteArray())
            val bytes = byteArrayOf(1) + cipher.iv + cipher.doFinal(token.toByteArray())
            check(cipher.iv.size == 12)
            val output = record.startWrite()
            try { output.write(bytes); record.finishWrite(output) }
            catch (failure: Exception) { record.failWrite(output); throw failure }
        } catch (_: Exception) { throw VaultException() }
    }
    companion object { private const val ALIAS = "hmc-refresh-aes-gcm"; private const val MAX_RECORD = 16384 }
}
class VaultException : Exception("Credential storage unavailable")
