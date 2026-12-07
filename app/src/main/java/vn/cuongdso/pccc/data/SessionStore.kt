package vn.cuongdso.pccc.data

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.security.GeneralSecurityException
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

private val Context.sessions by preferencesDataStore("pccc_session")
private val encryptedSession = stringPreferencesKey("encrypted_session")

internal class Tokens(val access: String, val refresh: String) {
    companion object {
        fun from(json: JSONObject) = Tokens(json.getString("token"), json.getString("refreshToken"))
    }
}

internal class SessionStore(private val context: Context) {
    suspend fun load(): Tokens? = withContext(Dispatchers.IO) {
        val encoded = context.sessions.data.first()[encryptedSession] ?: return@withContext null
        try {
            val bytes = Base64.decode(encoded, Base64.NO_WRAP)
            require(bytes.size > 12)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, bytes.copyOfRange(0, 12)))
            Tokens.from(JSONObject(cipher.doFinal(bytes.copyOfRange(12, bytes.size)).decodeToString()))
        } catch (_: GeneralSecurityException) {
            clear()
            null
        } catch (_: IllegalArgumentException) {
            clear()
            null
        } catch (_: org.json.JSONException) {
            clear()
            null
        }
    }

    suspend fun save(tokens: Tokens) = withContext(Dispatchers.IO) {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key())
        val json = JSONObject().put("token", tokens.access).put("refreshToken", tokens.refresh)
        val bytes = cipher.iv + cipher.doFinal(json.toString().encodeToByteArray())
        context.sessions.edit { it[encryptedSession] = Base64.encodeToString(bytes, Base64.NO_WRAP) }
        Unit
    }

    suspend fun clear() {
        context.sessions.edit { it.remove(encryptedSession) }
    }

    private fun key(): SecretKey {
        val alias = "pccc.thingsboard.session.v1"
        val keyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        return (keyStore.getKey(alias, null) as? SecretKey)
            ?: KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
                init(
                    KeyGenParameterSpec.Builder(
                        alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
                    ).setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                        .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                        .build()
                )
                generateKey()
            }
    }
}
