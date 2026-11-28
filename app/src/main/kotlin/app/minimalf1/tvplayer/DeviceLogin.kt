package app.minimalf1.tvplayer

import android.graphics.Bitmap
import android.graphics.Color
import android.util.Base64
import com.google.zxing.BarcodeFormat
import com.google.zxing.qrcode.QRCodeWriter
import okhttp3.FormBody
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.util.concurrent.TimeUnit

class DeviceLogin {
    data class Code(
        val deviceCode: String,
        val userCode: String,
        val page: String,
        val qrUrl: String,
        val expiresAt: Long,
        val intervalMs: Long,
    )

    sealed class Poll {
        data object Pending : Poll()
        data object SlowDown : Poll()
        data class Approved(val token: String) : Poll()
        data class Failed(val message: String) : Poll()
    }

    fun requestCode(): Code {
        val response = post(
            mapOf(
                "client_id" to CLIENT_ID,
                "scope" to "openid f1tv_groups",
            ),
            "device_authorization",
        )
        if (response.code != 200) throw IllegalStateException("F1 did not return a sign-in code.")
        val json = JSONObject(response.body)
        val deviceCode = json.optString("device_code")
        val userCode = json.optString("user_code")
        val page = json.optString("verification_uri").ifBlank { "https://f1.com/pair" }
        val qrUrl = json.optString("verification_uri_complete").ifBlank { page }
        val expiresIn = json.optLong("expires_in")
        val interval = json.optLong("interval", 5L)
        if (deviceCode.isBlank() || userCode.isBlank() || expiresIn <= 0L) {
            throw IllegalStateException("F1 did not return a sign-in code.")
        }
        if (!page.startsWith("https://") || !qrUrl.startsWith("https://")) {
            throw IllegalStateException("F1 did not return a sign-in page.")
        }
        return Code(
            deviceCode = deviceCode,
            userCode = userCode,
            page = page.removePrefix("https://"),
            qrUrl = qrUrl,
            expiresAt = System.currentTimeMillis() + expiresIn * 1000L,
            intervalMs = interval.coerceIn(1L, 60L) * 1000L,
        )
    }

    fun poll(deviceCode: String): Poll {
        val response = post(
            mapOf(
                "client_id" to CLIENT_ID,
                "grant_type" to "urn:ietf:params:oauth:grant-type:device_code",
                "device_code" to deviceCode,
            ),
            "token",
        )
        if (response.code == 200) {
            val token = subscription(response.body) ?: return Poll.Failed("F1 did not return a session.")
            return Poll.Approved(token)
        }
        if (response.code >= 500) return Poll.SlowDown
        val error = runCatching { JSONObject(response.body.ifBlank { "{}" }).optString("error") }.getOrNull()
        return when (error) {
            "authorization_pending" -> Poll.Pending
            "slow_down" -> Poll.SlowDown
            "access_denied" -> Poll.Failed("Sign-in was cancelled.")
            "expired_token" -> Poll.Failed("That code expired.")
            else -> Poll.Failed("F1 refused the sign-in.")
        }
    }

    fun qr(text: String, size: Int): Bitmap {
        val matrix = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, size, size)
        val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.RGB_565)
        for (x in 0 until size) {
            for (y in 0 until size) {
                bitmap.setPixel(x, y, if (matrix.get(x, y)) Color.BLACK else Color.WHITE)
            }
        }
        return bitmap
    }

    private fun subscription(body: String): String? {
        val access = JSONObject(body).optString("access_token")
        if (access.isBlank()) return null
        val nested = payload(access)?.optString("subscriptionToken").orEmpty()
        return F1Client.extractSubscription(nested.ifBlank { access })
            ?: F1Client.extractSubscription(access)
    }

    private fun payload(token: String): JSONObject? {
        val encoded = token.split('.').getOrNull(1) ?: return null
        val bytes = try {
            Base64.decode(encoded, Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)
        } catch (_: IllegalArgumentException) {
            return null
        }
        return runCatching { JSONObject(String(bytes, Charsets.UTF_8)) }.getOrNull()
    }

    private data class HttpResult(val code: Int, val body: String)

    private fun post(fields: Map<String, String>, path: String): HttpResult {
        val form = FormBody.Builder()
        fields.forEach { (key, value) -> form.add(key, value) }
        val request = Request.Builder()
            .url("https://id.formula1.com/as/$path")
            .header("Accept", "application/json")
            .post(form.build())
            .build()
        http.newCall(request).execute().use { response ->
            return HttpResult(response.code, response.body?.string().orEmpty())
        }
    }

    companion object {
        private const val CLIENT_ID = "13c21153-f2f3-484b-a642-f2a2927e55de"
        private val http = OkHttpClient.Builder().callTimeout(25, TimeUnit.SECONDS).build()
    }
}
