package tutor.platform

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

class AndroidSecureTokenStore(context: Context) : SecureTokenStore {
    private val storage = context.applicationContext.getSharedPreferences(ALIAS, Context.MODE_PRIVATE)

    private companion object {
        const val ALIAS = "app.engtutor.refresh.v1"
        const val PROVIDER = "AndroidKeyStore"
        const val CIPHER = "AES/GCM/NoPadding"
        val mutex = Mutex()
    }

    private fun keyStore() = KeyStore.getInstance(PROVIDER).apply { load(null) }

    private fun generateKey(): SecretKey {
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, PROVIDER)
        val spec = KeyGenParameterSpec.Builder(
            ALIAS,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
        ).setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .build()
        generator.init(spec)
        return generator.generateKey()
    }

    override suspend fun load(): String? = withContext(Dispatchers.IO) {
        mutex.withLock {
            val encoded = storage.getString(ALIAS, null) ?: return@withLock null
            val key = keyStore().getKey(ALIAS, null) as? SecretKey ?: return@withLock null
            val bytes = Base64.decode(encoded, Base64.NO_WRAP)
            val cipher = Cipher.getInstance(CIPHER)
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, bytes, 0, 12))
            cipher.doFinal(bytes, 12, bytes.size - 12).decodeToString()
        }
    }

    override suspend fun save(refreshToken: String) = withContext(Dispatchers.IO) {
        require(refreshToken.isNotBlank())
        mutex.withLock {
            val key = keyStore().getKey(ALIAS, null) as? SecretKey ?: generateKey()
            val cipher = Cipher.getInstance(CIPHER)
            cipher.init(Cipher.ENCRYPT_MODE, key)
            check(cipher.iv.size == 12)
            val bytes = cipher.iv + cipher.doFinal(refreshToken.encodeToByteArray())
            val encoded = Base64.encodeToString(bytes, Base64.NO_WRAP)
            check(storage.edit().putString(ALIAS, encoded).commit())
        }
    }

    override suspend fun clear() = withContext(Dispatchers.IO) {
        mutex.withLock {
            keyStore().deleteEntry(ALIAS)
            check(storage.edit().remove(ALIAS).commit())
        }
    }
}
