package com.trickster.helper

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.text.InputType
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat

class MainActivity : Activity() {
    private lateinit var root: LinearLayout
    private var message = ""

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val scroll = ScrollView(this)
        root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(28), dp(20), dp(28))
        }
        scroll.addView(root)
        scroll.setBackgroundColor(Color.parseColor("#F4F6F7"))
        setContentView(scroll)
        handleLink(intent)
        render()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleLink(intent)
    }

    override fun onResume() {
        super.onResume()
        render()
    }

    override fun onRequestPermissionsResult(code: Int, perms: Array<out String>, results: IntArray) {
        super.onRequestPermissionsResult(code, perms, results)
        render()
    }

    private fun handleLink(i: Intent?) {
        val data: Uri = i?.data ?: return
        if (data.scheme == "tricksterhelper") connect(data.getQueryParameter("t") ?: "")
    }

    /** Accepts the whole link or just the code at the end of it. */
    private fun connect(raw: String) {
        val text = raw.trim()
        val token = (if (text.contains("t=")) Uri.parse(text).getQueryParameter("t") else null) ?: text
        if (token.length < 20) { message = "That doesn't look like your link. Paste the whole link you were sent."; render(); return }
        message = "Checking..."
        render()
        Thread {
            try {
                val info = Api.info(token)
                val status = info.optString("status")
                runOnUiThread {
                    when {
                        !info.optBoolean("found") -> message = "That link isn't valid. Ask for a new one."
                        status == "active" -> { Store.connect(this, token, info.optString("name")); message = "" }
                        status == "invited" -> message = "Open your link first and tap \"I agree\", then come back here."
                        else -> message = "Access on that link has been switched off."
                    }
                    render()
                }
            } catch (e: Exception) {
                runOnUiThread { message = "No connection. Please try again."; render() }
            }
        }.start()
    }

    private fun smsAllowed() =
        ContextCompat.checkSelfPermission(this, Manifest.permission.RECEIVE_SMS) == PackageManager.PERMISSION_GRANTED

    private fun text(t: String, size: Int = 16, bold: Boolean = false, color: String = "#16222B", top: Int = 12): TextView =
        TextView(this).apply {
            this.text = t; textSize = size.toFloat(); setTextColor(Color.parseColor(color))
            if (bold) setTypeface(typeface, Typeface.BOLD)
            setPadding(0, dp(top), 0, 0)
        }

    private fun button(label: String, primary: Boolean = true, onClick: () -> Unit): Button =
        Button(this).apply {
            this.text = label; isAllCaps = false; textSize = 16f
            if (primary) { setBackgroundColor(Color.parseColor("#0F766E")); setTextColor(Color.WHITE) }
            setOnClickListener { onClick() }
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(52)).apply { topMargin = dp(14) }
        }

    private fun render() {
        root.removeAllViews()
        root.addView(text("Trickster Helper", 26, true, top = 0))
        val token = Store.token(this)

        if (token == null) {
            root.addView(text("Passes your social media verification codes (only for apps you allowed on your page) to your social media manager, so you never have to type them.", 16, color = "#5B6B76"))
            root.addView(text("On your page, tap \"Connect the helper\". Or paste your link here:", 16))
            val box = EditText(this).apply {
                hint = "Paste your link"; inputType = InputType.TYPE_TEXT_VARIATION_URI
                setSingleLine(true)
            }
            root.addView(box)
            root.addView(button("Connect") { connect(box.text.toString()) })
        } else {
            root.addView(text("Connected as ${Store.name(this)}", 18, true, "#0F766E"))
            if (!smsAllowed()) {
                root.addView(text("One more step: allow the helper to see new text messages. It only acts on codes from apps you allowed.", 16))
                root.addView(button("Allow") {
                    ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.RECEIVE_SMS), 1)
                })
            } else {
                root.addView(text("All set. You don't need to do anything. Leave this installed.", 16))
            }
            root.addView(text("What it does", 17, true, top = 22))
            root.addView(text("• Looks at each new text for a TikTok, Instagram, Facebook or YouTube verification code, and nothing else.\n" +
                "• Sends a code on only when your manager has just asked for one. Otherwise it is ignored.\n" +
                "• Never stores your messages, and never reads old ones.\n" +
                "• Stops the moment you tap Disconnect, or switch off access on your page.", 15, color = "#5B6B76"))
            val last = Store.last(this)
            if (last.isNotEmpty()) root.addView(text("Last activity: $last", 14, color = "#5B6B76", top = 18))
            root.addView(text("If codes seem slow, set this app's battery use to Unrestricted.", 14, color = "#5B6B76", top = 18))
            root.addView(button("Open app settings", primary = false) {
                startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
            })
            root.addView(button("Disconnect", primary = false) { Store.disconnect(this); message = ""; render() })
        }
        if (message.isNotEmpty()) root.addView(text(message, 15, true, "#B42318", top = 16))
        root.visibility = View.VISIBLE
    }
}
