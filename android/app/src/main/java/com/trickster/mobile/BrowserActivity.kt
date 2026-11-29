package com.trickster.mobile

import android.annotation.SuppressLint
import android.os.Bundle
import android.view.KeyEvent
import android.view.inputmethod.EditorInfo
import android.webkit.CookieManager
import android.webkit.HttpAuthHandler
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.LinearLayout
import android.widget.ProgressBar
import androidx.appcompat.app.AppCompatActivity
import androidx.webkit.ProxyConfig
import androidx.webkit.ProxyController
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import org.json.JSONArray
import org.json.JSONObject
import kotlin.concurrent.thread

/**
 * One profile in a phone browser. Each profile keeps its own logins on the phone (separate cookie
 * jar), starts with the logins saved by the Windows app, uses the profile's proxy and user agent.
 * This is a normal Android browser engine, so the deep fingerprint spoofing of the Windows app
 * (canvas, fonts, WebGL) is NOT available here.
 */
class BrowserActivity : AppCompatActivity() {
    private lateinit var web: WebView
    private lateinit var address: android.widget.EditText
    private var proxyUser = ""
    private var proxyPass = ""

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Cloud.init(this)
        val pid = intent.getStringExtra("profile") ?: run { finish(); return }
        val prof = Cloud.cachedProfiles().firstOrNull { it.id == pid } ?: run { finish(); return }

        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(Ui.BG) }
        val bar = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(8, 36, 8, 8) }
        address = Ui.input(this, "Search or type a link").apply {
            imeOptions = EditorInfo.IME_ACTION_GO; textSize = 14f
            setOnEditorActionListener { _, _, _ -> go(text.toString()); true }
        }
        bar.addView(Ui.button(this, "<", false) { if (web.canGoBack()) web.goBack() }, LinearLayout.LayoutParams(Ui.dp(this, 48), -2))
        bar.addView(address, LinearLayout.LayoutParams(0, -2, 1f).apply { leftMargin = 8; rightMargin = 8 })
        bar.addView(Ui.button(this, "Close", false) { finish() }, LinearLayout.LayoutParams(-2, -2))
        val progress = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply { max = 100 }

        // A separate cookie jar per profile (needs a recent Android System WebView).
        var separate = false
        web = WebView(this)
        if (WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)) {
            try { WebViewCompat.setProfile(web, "p_" + pid.replace(Regex("[^A-Za-z0-9_]"), "_")); separate = true } catch (e: Exception) { }
        }

        root.addView(bar); root.addView(progress, LinearLayout.LayoutParams(-1, Ui.dp(this, 3)))
        root.addView(web, LinearLayout.LayoutParams(-1, 0, 1f))
        setContentView(root)

        web.settings.apply {
            javaScriptEnabled = true; domStorageEnabled = true
            if (prof.userAgent.isNotBlank()) userAgentString = prof.userAgent
            useWideViewPort = true; loadWithOverviewMode = true
            setSupportZoom(true); builtInZoomControls = true; displayZoomControls = false
            mediaPlaybackRequiresUserGesture = false
        }
        val cm = if (separate) androidx.webkit.ProfileStore.getInstance().getProfile(
            "p_" + pid.replace(Regex("[^A-Za-z0-9_]"), "_"))?.cookieManager ?: CookieManager.getInstance() else CookieManager.getInstance()
        cm.setAcceptCookie(true); cm.setAcceptThirdPartyCookies(web, true)

        // language and time zone of the profile
        val lang = prof.config.optString("locale", "")
        val tz = prof.config.optString("timezone_id", "")
        if ((lang.isNotBlank() || tz.isNotBlank()) && WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
            val js = """
                (function(){try{
                  var L=${JSONObject.quote(lang)}, Z=${JSONObject.quote(tz)};
                  if(L){Object.defineProperty(navigator,'language',{get:function(){return L}});
                        Object.defineProperty(navigator,'languages',{get:function(){return [L,L.split('-')[0]]}});}
                  if(Z){var o=Intl.DateTimeFormat.prototype.resolvedOptions;
                        Intl.DateTimeFormat.prototype.resolvedOptions=function(){var r=o.call(this);r.timeZone=Z;return r;};}
                }catch(e){}})();"""
            WebViewCompat.addDocumentStartJavaScript(web, js, setOf("*"))
        }

        web.webChromeClient = object : WebChromeClient() {
            override fun onProgressChanged(view: WebView, newProgress: Int) {
                progress.progress = newProgress; progress.visibility = if (newProgress in 1..99) android.view.View.VISIBLE else android.view.View.GONE
            }
        }
        web.webViewClient = object : WebViewClient() {
            override fun onPageFinished(view: WebView, url: String) { address.setText(url); cm.flush() }
            override fun onReceivedHttpAuthRequest(view: WebView, handler: HttpAuthHandler, host: String, realm: String) {
                if (proxyUser.isNotEmpty()) handler.proceed(proxyUser, proxyPass) else handler.cancel()
            }
        }

        // proxy
        val server = prof.proxy.optString("server", "")
        if (prof.hasProxy && WebViewFeature.isFeatureSupported(WebViewFeature.PROXY_OVERRIDE)) {
            proxyUser = prof.proxy.optString("username", ""); proxyPass = prof.proxy.optString("password", "")
            val rule = server.removePrefix("http://").removePrefix("https://")
            ProxyController.getInstance().setProxyOverride(ProxyConfig.Builder().addProxyRule(rule).build(), { it.run() }, {})
        }

        val start = prof.startUrl.ifBlank { "https://www.google.com/" }
        // Bring the logins the Windows app saved, then open the page.
        thread {
            try {
                val cookies = Cloud.cookies(pid)
                runOnUiThread { applyCookies(cm, cookies); web.loadUrl(start) }
            } catch (e: Exception) {
                runOnUiThread { web.loadUrl(start) }
            }
        }
    }

    private fun applyCookies(cm: CookieManager, a: JSONArray) {
        for (i in 0 until a.length()) {
            val c = a.getJSONObject(i)
            val domain = c.optString("domain", "")
            if (domain.isBlank()) continue
            val path = c.optString("path", "/")
            val url = "https://" + domain.trimStart('.') + path
            val sb = StringBuilder("${c.getString("name")}=${c.optString("value", "")}; Domain=$domain; Path=$path")
            val exp = c.optDouble("expires", -1.0)
            if (exp > 0) sb.append("; Max-Age=").append(maxOf(0L, (exp - System.currentTimeMillis() / 1000.0).toLong()))
            if (c.optBoolean("secure", false)) sb.append("; Secure")
            if (c.optBoolean("httpOnly", false)) sb.append("; HttpOnly")
            when (c.optString("sameSite", "")) { "Lax" -> sb.append("; SameSite=Lax"); "Strict" -> sb.append("; SameSite=Strict"); "None" -> sb.append("; SameSite=None") }
            cm.setCookie(url, sb.toString())
        }
        cm.flush()
    }

    private fun go(t: String) {
        val s = t.trim(); if (s.isEmpty()) return
        web.loadUrl(if (s.contains(" ") || !s.contains(".")) "https://www.google.com/search?q=" + java.net.URLEncoder.encode(s, "UTF-8")
                    else if (s.startsWith("http")) s else "https://$s")
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        if (keyCode == KeyEvent.KEYCODE_BACK && web.canGoBack()) { web.goBack(); return true }
        return super.onKeyDown(keyCode, event)
    }

    override fun onDestroy() {
        try { ProxyController.getInstance().clearProxyOverride({ it.run() }, {}) } catch (e: Exception) { }
        web.destroy(); super.onDestroy()
    }
}
