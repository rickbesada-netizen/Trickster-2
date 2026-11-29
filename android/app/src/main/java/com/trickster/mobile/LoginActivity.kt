package com.trickster.mobile

import android.content.Intent
import android.os.Bundle
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import kotlin.concurrent.thread

class LoginActivity : AppCompatActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Cloud.init(this)
        if (Cloud.signedIn) { startActivity(Intent(this, MainActivity::class.java)); finish(); return }

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Ui.BG)
            setPadding(Ui.dp(this@LoginActivity, 24), Ui.dp(this@LoginActivity, 80), Ui.dp(this@LoginActivity, 24), 0)
        }
        root.addView(Ui.text(this, "Trickster", 30f, Ui.TEXT, true))
        root.addView(Ui.text(this, "Sign in with the same account you use on Windows.", 14f, Ui.MUTED), Ui.lp(this, 6))
        val email = Ui.input(this, "Email").apply { inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS }
        val pass = Ui.input(this, "Password", true)
        val msg = TextView(this).apply { setTextColor(Ui.BAD); textSize = 14f }
        val go = Ui.button(this, "Sign in") {}
        root.addView(email, Ui.lp(this, 28)); root.addView(pass, Ui.lp(this, 12))
        root.addView(go, Ui.lp(this, 18)); root.addView(msg, Ui.lp(this, 12))
        setContentView(root)

        go.setOnClickListener {
            val e = email.text.toString().trim(); val p = pass.text.toString()
            if (e.isEmpty() || p.isEmpty()) { msg.text = "Enter your email and password."; return@setOnClickListener }
            go.isEnabled = false; go.text = "Signing in..."; msg.text = ""
            thread {
                try {
                    Cloud.signIn(e, p)
                    runOnUiThread { startActivity(Intent(this, MainActivity::class.java)); finish() }
                } catch (ex: Exception) {
                    runOnUiThread { msg.text = ex.message ?: "Couldn't sign in."; go.isEnabled = true; go.text = "Sign in" }
                }
            }
        }
    }
}
