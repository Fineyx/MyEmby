package tv.myemby

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import org.json.JSONObject
import java.security.KeyStore
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

data class Session(val server: String, val user: String, val token: String)

// The server can include a reverse-proxy path. A renewed token still belongs to the same account.
internal val Session.helperKey get() = "helper:${server.length}:$server:$user"

class SessionStore(context: Context) {
    private val prefs = context.getSharedPreferences("connection", Context.MODE_PRIVATE)
    init {
        // Older versions stored one unscoped endpoint. Never assign it to a guessed account.
        if (prefs.contains("helper")) prefs.edit().remove("helper").apply()
    }

    val device = prefs.getString("device", null) ?: UUID.randomUUID().toString().also {
        prefs.edit().putString("device", it).apply()
    }

    private fun key(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        return store.getKey("session", null) as? SecretKey ?: KeyGenerator
            .getInstance("AES", "AndroidKeyStore").apply {
                init(KeyGenParameterSpec.Builder("session",
                    KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes("GCM").setEncryptionPaddings("NoPadding").build())
            }.generateKey()
    }

    fun save(s: Session) {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key())
        val data = JSONObject().put("server", s.server).put("user", s.user).put("token", s.token)
        val bytes = cipher.iv + cipher.doFinal(data.toString().toByteArray())
        check(prefs.edit().putString("login", Base64.encodeToString(bytes, Base64.NO_WRAP)).commit())
    }

    fun read(): Session? {
        val raw = prefs.getString("login", null) ?: return null
        return runCatching {
            val bytes = Base64.decode(raw, Base64.NO_WRAP)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, bytes, 0, 12))
            val data = JSONObject(String(cipher.doFinal(bytes, 12, bytes.size - 12), Charsets.UTF_8))
            Session(data.getString("server"), data.getString("user"), data.getString("token"))
        }.getOrNull()
    }

    fun helper(session: Session) = prefs.getString(session.helperKey, null).orEmpty()

    fun setHelper(session: Session, value: String) {
        prefs.edit().putString(session.helperKey, value.takeIf { it.isNotBlank() }).apply()
    }

    fun clear() = prefs.edit().remove("login").apply()
}
