package app.minimalf1.tvplayer

import android.content.Context
import android.webkit.CookieManager
import android.webkit.WebStorage
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey

class SessionStore(context: Context) {
    private val prefs = EncryptedSharedPreferences.create(
        context,
        "f1_session",
        MasterKey.Builder(context).setKeyScheme(MasterKey.KeyScheme.AES256_GCM).build(),
        EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
        EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM,
    )

    /**
     * One-shot bootstrap: if encrypted prefs have no usable token, try cookies,
     * then wipe the browser surface so prefs remain the only durable store.
     */
    fun adoptCookieSession() {
        val existing = prefs.getString(KEY, null)?.takeIf { it.isNotBlank() }
        if (existing != null && F1Client.extractSubscription(existing) != null) return
        val blob = COOKIE_HOSTS.mapNotNull { host ->
            CookieManager.getInstance().getCookie(host)
        }.joinToString("\n")
        val fromCookies = F1Client.extractSubscription(blob)
        if (fromCookies != null) {
            save(fromCookies)
            return
        }
        if (existing != null) clear()
    }

    fun ascendon(): String? {
        val raw = prefs.getString(KEY, null)?.takeIf { it.isNotBlank() } ?: return null
        if (F1Client.extractSubscription(raw) == null) {
            clear()
            return null
        }
        return raw
    }

    fun save(token: String) {
        prefs.edit().putString(KEY, token).commit()
        wipeBrowserCredentials()
    }

    fun clear() {
        prefs.edit().remove(KEY).commit()
        wipeBrowserCredentials()
    }

    companion object {
        private const val KEY = "ascendon"
        private val COOKIE_HOSTS = listOf(
            "https://f1tv.formula1.com",
            "https://account.formula1.com",
            "https://api.formula1.com",
            "https://www.formula1.com",
        )

        fun wipeBrowserCredentials() {
            val cookies = CookieManager.getInstance()
            cookies.removeAllCookies(null)
            cookies.flush()
            runCatching { WebStorage.getInstance().deleteAllData() }
        }
    }
}

enum class Quality { AUTO, P720, P1080 }

class QualityStore(context: Context) {
    private val prefs = context.getSharedPreferences("f1_quality", Context.MODE_PRIVATE)

    fun get(): Quality = when (prefs.getString(KEY, Quality.AUTO.name)) {
        Quality.P720.name -> Quality.P720
        Quality.P1080.name -> Quality.P1080
        else -> Quality.AUTO
    }

    fun set(quality: Quality) {
        prefs.edit().putString(KEY, quality.name).apply()
    }

    companion object {
        private const val KEY = "quality"
    }
}
