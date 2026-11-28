package app.minimalf1.tvplayer

import android.os.Bundle
import android.view.View
import android.webkit.CookieManager
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.ImageView
import android.widget.TextView
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.isActive as stillRunning

class SignInActivity : FragmentActivity() {
    private lateinit var status: TextView
    private lateinit var codeView: TextView
    private lateinit var pageView: TextView
    private lateinit var qrView: ImageView
    private var pair: View? = null
    private lateinit var web: WebView
    private var pairing: Job? = null
    private var onTv = false
    private var webDestroyed = false
    private var returned = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_sign_in)
        findViewById<View>(R.id.root)?.let { ScreenLayout.applySystemBars(it) }
        status = findViewById(R.id.status)
        web = findViewById(R.id.web)
        if (!ScreenLayout.isTelevision(this)) {
            showWeb()
            return
        }
        codeView = findViewById(R.id.code)
        pageView = findViewById(R.id.page)
        qrView = findViewById(R.id.qr)
        pair = findViewById(R.id.pair)
        findViewById<View>(R.id.on_tv).setOnClickListener { showWeb() }
        startPairing()
    }

    override fun onDestroy() {
        pairing?.cancel()
        lastSaved = null
        destroyWeb()
        super.onDestroy()
    }

    private fun startPairing() {
        pairing?.cancel()
        val login = DeviceLogin()
        pairing = lifecycleScope.launch {
            while (isActive && !onTv) {
                status.text = "Asking F1 for a code…"
                val code = withContext(Dispatchers.IO) { runCatching { login.requestCode() } }
                val issued = code.getOrElse { error ->
                    status.text = error.message ?: "Could not start sign-in."
                    return@launch
                }
                if (!isActive || onTv) return@launch
                show(login, issued)
                if (!waitForApproval(login, issued)) return@launch
            }
        }
    }

    private fun show(login: DeviceLogin, code: DeviceLogin.Code) {
        pageView.text = code.page
        codeView.text = code.userCode
        val minutes = ((code.expiresAt - System.currentTimeMillis()) / 60000L).coerceAtLeast(1L)
        status.text = "Scan the code, or enter it on your phone. It expires in $minutes minutes."
        qrView.setImageBitmap(login.qr(code.qrUrl, 800))
    }

    private suspend fun waitForApproval(login: DeviceLogin, code: DeviceLogin.Code): Boolean {
        var interval = code.intervalMs
        while (coroutineContext.stillRunning && !onTv && System.currentTimeMillis() < code.expiresAt) {
            delay(interval)
            if (!coroutineContext.stillRunning || onTv) return false
            when (val result = withContext(Dispatchers.IO) { login.poll(code.deviceCode) }) {
                DeviceLogin.Poll.Pending -> Unit
                DeviceLogin.Poll.SlowDown -> interval = (interval + 5_000L).coerceAtMost(60_000L)
                is DeviceLogin.Poll.Approved -> {
                    completeSignIn(result.token)
                    return false
                }
                is DeviceLogin.Poll.Failed -> {
                    if (result.message == "That code expired.") return true
                    status.text = result.message
                    return false
                }
            }
        }
        return coroutineContext.stillRunning && !onTv
    }

    private fun showWeb() {
        onTv = true
        pairing?.cancel()
        pair?.visibility = View.GONE
        web.visibility = View.VISIBLE
        CookieManager.getInstance().setAcceptCookie(true)
        CookieManager.getInstance().setAcceptThirdPartyCookies(web, false)
        web.settings.javaScriptEnabled = true
        web.settings.domStorageEnabled = true
        web.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean =
                request.url.scheme != "https"

            override fun onPageFinished(view: WebView, url: String) {
                if (webDestroyed || returned) return
                view.evaluateJavascript(SCAN_JWTS) { raw ->
                    if (webDestroyed || returned) return@evaluateJavascript
                    val token = F1Client.extractSubscription((raw ?: "") + "\n" + cookieJwts())
                    if (token != null && token != lastSaved) completeSignIn(token)
                }
            }
        }
        web.loadUrl(LOGIN)
    }

    private fun completeSignIn(token: String) {
        if (returned || isFinishing) return
        returned = true
        SessionStore(this).save(token)
        lastSaved = token
        window.decorView.post {
            if (!isFinishing && !isDestroyed) finish()
        }
    }

    private fun destroyWeb() {
        if (webDestroyed || !::web.isInitialized) return
        webDestroyed = true
        runCatching {
            web.stopLoading()
            web.loadUrl("about:blank")
            web.clearHistory()
            web.removeAllViews()
            web.destroy()
        }
    }

    /** Cookie header values filtered to JWT-shaped strings only. */
    private fun cookieJwts(): String {
        val manager = CookieManager.getInstance()
        return listOf(
            manager.getCookie("https://f1tv.formula1.com"),
            manager.getCookie("https://account.formula1.com"),
            manager.getCookie("https://api.formula1.com"),
            manager.getCookie("https://www.formula1.com"),
        ).filterNotNull()
            .flatMap { header -> JWT.findAll(header).map { it.value } }
            .distinct()
            .joinToString("\n")
    }

    companion object {
        private const val LOGIN = "https://account.formula1.com/#/en/login"
        private val JWT = Regex("""eyJ[A-Za-z0-9_-]{20,}\.[A-Za-z0-9_-]{20,}\.[A-Za-z0-9_-]{20,}""")

        /**
         * Only returns JWT-shaped strings from auth-related storage keys and
         * document.cookie — not the full storage dump.
         */
        private const val SCAN_JWTS = """
            (function() {
              var re = /eyJ[A-Za-z0-9_-]{20,}\.[A-Za-z0-9_-]{20,}\.[A-Za-z0-9_-]{20,}/g;
              var parts = [];
              function scan(text) {
                if (!text) return;
                var m;
                re.lastIndex = 0;
                while ((m = re.exec(text)) !== null) parts.push(m[0]);
              }
              function interesting(key) {
                if (!key) return false;
                var lower = key.toLowerCase();
                return lower.indexOf('token') >= 0
                  || lower.indexOf('session') >= 0
                  || lower.indexOf('ascendon') >= 0
                  || lower.indexOf('auth') >= 0
                  || lower.indexOf('jwt') >= 0
                  || lower.indexOf('login') >= 0
                  || lower.indexOf('subscriber') >= 0;
              }
              function take(store) {
                try {
                  for (var i = 0; i < store.length; i++) {
                    var key = store.key(i);
                    if (!interesting(key)) continue;
                    scan(store.getItem(key));
                  }
                } catch (e) {}
              }
              take(localStorage);
              take(sessionStorage);
              try { scan(document.cookie); } catch (e) {}
              return parts.join('\n');
            })()
        """
        private var lastSaved: String? = null
    }
}
