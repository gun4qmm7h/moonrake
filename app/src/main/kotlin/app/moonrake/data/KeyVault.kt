package app.moonrake.data

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.io.File
import java.security.KeyStore
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

interface Sealer {
    fun seal(plain: ByteArray): ByteArray
    fun open(sealed: ByteArray): ByteArray
}

/** AES-GCM with a key that the Android Keystore creates and never hands out. */
class KeystoreSealer : Sealer {
    private fun key(): SecretKey {
        val store = KeyStore.getInstance(PROVIDER).apply { load(null) }
        (store.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, PROVIDER).run {
            init(
                KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).setKeySize(256).build(),
            )
            generateKey()
        }
    }

    override fun seal(plain: ByteArray): ByteArray = Cipher.getInstance(MODE).run { init(Cipher.ENCRYPT_MODE, key()); iv + doFinal(plain) }

    override fun open(sealed: ByteArray): ByteArray = Cipher.getInstance(MODE).run {
        init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, sealed, 0, IV))
        doFinal(sealed, IV, sealed.size - IV)
    }

    private companion object {
        const val PROVIDER = "AndroidKeyStore"
        const val ALIAS = "moonraker-api-key"
        const val MODE = "AES/GCM/NoPadding"
        const val IV = 12
    }
}

/** The optional Moonraker API key. [file] belongs in the no-backup folder, so the key stays on this phone. */
class KeyVault(private val file: File, private val sealer: Sealer) {
    val present: Boolean get() = file.exists()

    @Synchronized fun read(): String? = try {
        if (file.exists()) String(sealer.open(file.readBytes()), Charsets.UTF_8) else null
    } catch (_: AEADBadTagException) {
        // It was sealed with a Keystore entry that is gone. Nothing can open it any more, so the user has to enter it again.
        file.delete()
        null
    } catch (_: Exception) {
        // The Keystore is in trouble at the moment. The next attempt may go better.
        null
    }

    /** Returns false when the key could not be stored. */
    @Synchronized fun write(key: String?): Boolean {
        val k = key?.trim().orEmpty()
        return try {
            if (k.isEmpty()) { file.delete(); true } else { file.writeBytes(sealer.seal(k.toByteArray(Charsets.UTF_8))); true }
        } catch (_: Exception) {
            file.delete()
            false
        }
    }
}
