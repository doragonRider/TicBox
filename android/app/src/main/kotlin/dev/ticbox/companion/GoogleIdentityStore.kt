package dev.ticbox.companion

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

private const val ALIAS = "ticbox.google.identity.v1"

private fun accountKey(create: Boolean): SecretKey {
    val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
    (store.getKey(ALIAS, null) as? SecretKey)?.let {
        return it
    }
    check(create)
    return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
        init(
            KeyGenParameterSpec.Builder(
                    ALIAS,
                    KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
                )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build()
        )
        generateKey()
    }
}

/** One explicitly remembered account per phone, outside preferences and all backups. */
internal class GoogleIdentityStore(
    directory: File,
    private val key: (Boolean) -> SecretKey = ::accountKey,
) {
    private val file = AtomicFile(File(directory, "google-identity.v1"))

    fun load(): GoogleIdentity? =
        synchronized(lock) {
            if (!file.baseFile.exists()) return null
            val bytes = file.openRead().use { it.readNBytes(4097) }
            check(bytes.size in 29..4096)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, key(false), GCMParameterSpec(128, bytes, 0, 12))
            cipher.updateAAD(ALIAS.encodeToByteArray())
            DataInputStream(ByteArrayInputStream(cipher.doFinal(bytes, 12, bytes.size - 12))).use {
                GoogleIdentity(it.readUTF(), it.readUTF(), it.readLong())
            }
        }

    fun save(identity: GoogleIdentity) =
        synchronized(lock) {
            val clear = ByteArrayOutputStream()
            DataOutputStream(clear).use {
                it.writeUTF(identity.email)
                it.writeUTF(identity.subject)
                it.writeLong(identity.verifiedAtMillis)
            }
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, key(true))
            cipher.updateAAD(ALIAS.encodeToByteArray())
            check(cipher.iv.size == 12)
            val bytes = cipher.iv + cipher.doFinal(clear.toByteArray())
            val output = file.startWrite()
            try {
                output.write(bytes)
                file.finishWrite(output)
            } catch (e: Exception) {
                file.failWrite(output)
                throw e
            }
            check(file.readFully().contentEquals(bytes))
        }

    fun forget() =
        synchronized(lock) {
            file.delete()
            check(!file.baseFile.exists())
        }

    private companion object {
        val lock = Any()
    }
}
