package com.trickster.mobile

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.inputmethod.EditorInfo
import android.webkit.CookieManager
import android.webkit.HttpAuthHandler
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.webkit.ProxyConfig
import androidx.webkit.ProxyController
import androidx.webkit.WebViewFeature

/**
 * TRIAL: one profile in Android's own Chromium (System WebView) instead of Firefox's engine.
 * It has separate storage from the Firefox version and starts signed out: no logins are copied in,
 * so trying it can't disturb a client's account. It identifies honestly as a WebView on this phone.
 */
class ChromiumActivity : AppCompatActivity() {
    private lateinit var web: WebView
    private lateinit var address: EditText
    private lateinit var progress: ProgressBar
    private lateinit var note: TextView
    private lateinit var filter: AdultFilter
    private lateinit var blockedPage: String
    private var proxyHost = ""
    private var proxyUser = ""
    private var proxyPass = ""

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null && intent.getBooleanExtra(AppLock.EXTRA_UNLOCKED, false)) AppLock.markUnlocked()
        Cloud.init(this)
        VersionGate.check(this)
        val pid = intent.getStringExtra("profile") ?: run { finish(); return }
        val prof = Cloud.cachedProfiles().firstOrNull { it.id == pid } ?: run { finish(); return }
        if (Build.VERSION.SDK_INT < 28) { stopWith("Chromium needs Android 9 or newer."); return }
        try {
            fun asset(n: String) = assets.open("strictblocker/$n").bufferedReader().use { it.readText() }
            filter = AdultFilter(asset("background.js")); blockedPage = asset("blocked.html")
            // Each profile gets its own folder. One process can only ever use one, so it ends on close.
            if (folder == null) { WebView.setDataDirectorySuffix(pid.replace(Regex("[^A-Za-z0-9_]"), "_")); folder = pid }
            check(folder == pid) { "another profile is still closing" }
            build(pid)
        } catch (e: Exception) { stopWith("Couldn't start Chromium: ${e.message}"); return }

        val start = { open(prof.startUrl.ifBlank { "https://www.google.com/" }) }
        if (!prof.hasProxy) { note.text = "Chromium trial. No proxy. Signed out, with its own storage."; start(); return }
        if (!WebViewFeature.isFeatureSupported(WebViewFeature.PROXY_OVERRIDE)) {
            stopWith("This phone's Chromium can't use a proxy. Update Android System WebView."); return
        }
        val server = prof.proxy.optString("server", "").removePrefix("http://").removePrefix("https://").trimEnd('/')
        proxyHost = server.substringBeforeLast(":"); proxyUser = prof.proxy.optString("username", ""); proxyPass = prof.proxy.optString("password", "")
        try {
            // No direct fallback: if the proxy is down, pages fail instead of showing the phone's address.
            ProxyController.getInstance().setProxyOverride(
                ProxyConfig.Builder().addProxyRule("http://$server").build(), ContextCompat.getMainExecutor(this)) {
                if (!isFinishing && !isDestroyed) { note.text = "Chromium trial. Using the profile's proxy. Signed out, with its own storage."; start() }
            }
        } catch (e: IllegalArgumentException) { stopWith("The proxy address isn't valid.") }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun build(pid: String) {
        web = WebView(this)
        web.settings.apply {
            javaScriptEnabled = true; domStorageEnabled = true
            useWideViewPort = true; loadWithOverviewMode = true
            builtInZoomControls = true; displayZoomControls = false
            allowFileAccess = false; allowContentAccess = false
        }
        web.webViewClient = Client()
        web.webChromeClient = object : WebChromeClient() {
            override fun onProgressChanged(v: WebView, p: Int) { progress.progress = p; Ui.show(progress, p in 1..99) }
        }
        web.setDownloadListener { _, _, _, _, _ -> toast("Downloads aren't part of this trial.") }

        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(Ui.BG); setPadding(8, Ui.dp(this@ChromiumActivity, 30), 8, 0) }
        root.addView(Ui.text(this, "$pid  ·  Chromium", 15f, Ui.TEXT, true))
        note = Ui.text(this, "Starting...", 12f, Ui.MUTED); root.addView(note)
        val bar = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, 8, 0, 8) }
        address = Ui.input(this, "Search or type a link").apply {
            imeOptions = EditorInfo.IME_ACTION_GO; textSize = 14f
            setOnEditorActionListener { _, _, _ -> go(text.toString()); true }
        }
        bar.addView(address, LinearLayout.LayoutParams(0, -2, 1f).apply { rightMargin = 6 })
        bar.addView(Ui.button(this, "Reload", false) { web.reload() }, LinearLayout.LayoutParams(-2, -2))
        bar.addView(Ui.button(this, "Close", false) { finish() }, LinearLayout.LayoutParams(-2, -2))
        root.addView(bar)
        progress = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply { max = 100; visibility = View.GONE }
        root.addView(progress, LinearLayout.LayoutParams(-1, Ui.dp(this, 3)))
        root.addView(web, LinearLayout.LayoutParams(-1, 0, 1f))
        setContentView(root)
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() { if (web.canGoBack()) web.goBack() else finish() }
        })
    }

    private fun go(t: String) {
        val s = t.trim(); if (s.isEmpty()) return
        open(if (s.contains(" ") || !s.contains(".")) "https://www.google.com/search?q=" + Uri.encode(s)
             else if (s.startsWith("http://") || s.startsWith("https://")) s else "https://$s")
    }

    private fun open(url: String) { if (filter.blocks(Uri.parse(url).host)) showBlocked() else web.loadUrl(url) }

    private fun showBlocked() { web.stopLoading(); web.loadDataWithBaseURL(null, blockedPage, "text/html", "utf-8", null) }

    private fun toast(s: String) = android.widget.Toast.makeText(this, s, android.widget.Toast.LENGTH_LONG).show()
    private fun stopWith(s: String) { toast(s); finish() }

    private inner class Client : WebViewClient() {
        override fun shouldOverrideUrlLoading(v: WebView, r: WebResourceRequest): Boolean {
            if (r.url.scheme != "https" && r.url.scheme != "http") { toast("Blocked a link to another app."); return true }
            if (r.isForMainFrame && filter.blocks(r.url.host)) { showBlocked(); return true }
            return false
        }
        // Also catches pages opened by a form, which the check above doesn't see.
        override fun shouldInterceptRequest(v: WebView, r: WebResourceRequest): WebResourceResponse? =
            if (r.isForMainFrame && filter.blocks(r.url.host)) WebResourceResponse("text/html", "utf-8", blockedPage.byteInputStream()) else null
        override fun onPageStarted(v: WebView, url: String, icon: Bitmap?) {
            if (filter.blocks(Uri.parse(url).host)) { showBlocked(); return }
            if (url != "about:blank") address.setText(url)
        }
        override fun doUpdateVisitedHistory(v: WebView, url: String, reload: Boolean) { if (url != "about:blank") address.setText(url) }
        override fun onReceivedError(v: WebView, r: WebResourceRequest, e: WebResourceError) {
            if (r.isForMainFrame) note.text = "Couldn't load the page: ${e.description}"
        }
        override fun onReceivedHttpAuthRequest(v: WebView, h: HttpAuthHandler, host: String, realm: String) {
            // The proxy's password is only for the proxy. The second check stops a loop if it's wrong.
            if (proxyUser.isNotEmpty() && host.equals(proxyHost, true) && h.useHttpAuthUsernamePassword()) h.proceed(proxyUser, proxyPass) else h.cancel()
        }
        override fun onRenderProcessGone(v: WebView, d: RenderProcessGoneDetail): Boolean { stopWith("The page crashed. Open the profile again."); return true }
    }

    override fun onStart() { super.onStart(); AppLock.onStart(this, ChromiumLockActivity::class.java) }
    override fun onStop() {
        if (::web.isInitialized) CookieManager.getInstance().flush()
        AppLock.onStop(); super.onStop()
    }

    override fun onDestroy() {
        super.onDestroy()
        if (::web.isInitialized) web.destroy()
        // End this process so the next profile starts clean with its own folder and proxy.
        if (isFinishing) Handler(Looper.getMainLooper()).postDelayed({ android.os.Process.killProcess(android.os.Process.myPid()) }, 1500)
    }

    private companion object { var folder: String? = null }
}

class ChromiumLockActivity : LockActivity()
