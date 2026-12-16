package com.trickster.mobile

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricManager.Authenticators.BIOMETRIC_WEAK
import androidx.biometric.BiometricManager.Authenticators.DEVICE_CREDENTIAL
import androidx.biometric.BiometricPrompt
import androidx.core.content.ContextCompat

/**
 * Optional lock: finger, face, or the phone's own PIN. Asks again after 30 seconds away.
 * The browser runs in its own process, so each process keeps its own copy of this state.
 */
object AppLock {
    private const val ALLOWED = BIOMETRIC_WEAK or DEVICE_CREDENTIAL
    private const val AWAY_MS = 30_000L
    const val EXTRA_UNLOCKED = "opened_from_unlocked_app"

    private var unlocked = false
    private var leftAt = 0L

    // Kept apart from the account settings, which are wiped on sign-out.
    private fun prefs(c: Context) = c.getSharedPreferences("trickster_lock", Context.MODE_PRIVATE)

    fun enabled(c: Context) = prefs(c).getBoolean("on", false)

    fun available(c: Context) =
        BiometricManager.from(c).canAuthenticate(ALLOWED) == BiometricManager.BIOMETRIC_SUCCESS

    fun setEnabled(c: Context, on: Boolean) {
        prefs(c).edit().putBoolean("on", on).commit()
        unlocked = true
    }

    fun isOpen(c: Context) = !enabled(c) || unlocked

    fun markUnlocked() { unlocked = true; leftAt = 0L }

    /** Call before opening another Trickster screen, so coming back doesn't count as being away. */
    fun stayingInside() { leftAt = -1L }

    fun onStart(a: Activity, lockScreen: Class<out LockActivity>) {
        val on = enabled(a)
        if (Build.VERSION.SDK_INT >= 33) a.setRecentsScreenshotEnabled(!on)
        if (on && leftAt > 0 && SystemClock.elapsedRealtime() - leftAt > AWAY_MS) unlocked = false
        leftAt = 0L
        val locked = on && !unlocked
        a.findViewById<View>(android.R.id.content).visibility = if (locked) View.INVISIBLE else View.VISIBLE
        if (locked) a.startActivity(Intent(a, lockScreen))
    }

    fun onStop() { if (leftAt != -1L) leftAt = SystemClock.elapsedRealtime() }

    fun ask(a: AppCompatActivity, onOk: () -> Unit, onProblem: (String) -> Unit) {
        val info = BiometricPrompt.PromptInfo.Builder()
            .setTitle("Unlock Trickster").setAllowedAuthenticators(ALLOWED).build()
        BiometricPrompt(a, ContextCompat.getMainExecutor(a), object : BiometricPrompt.AuthenticationCallback() {
            override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) = onOk()
            override fun onAuthenticationError(code: Int, message: CharSequence) {
                val dismissed = code == BiometricPrompt.ERROR_USER_CANCELED ||
                    code == BiometricPrompt.ERROR_CANCELED || code == BiometricPrompt.ERROR_NEGATIVE_BUTTON
                if (!dismissed) onProblem(message.toString())
            }
        }).authenticate(info)
    }
}

/** A separate screen, so it also covers any open dialog. */
open class LockActivity : AppCompatActivity() {
    private var asked = false
    private lateinit var msg: android.widget.TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER; setBackgroundColor(Ui.BG)
            setPadding(Ui.dp(this@LockActivity, 32), 0, Ui.dp(this@LockActivity, 32), 0)
        }
        root.addView(Ui.text(this, "Trickster is locked", 22f, Ui.TEXT, true), LinearLayout.LayoutParams(-2, -2))
        root.addView(Ui.button(this, "Unlock") { ask() }, Ui.lp(this, 20))
        msg = Ui.text(this, "", 14f, Ui.BAD)
        root.addView(msg, Ui.lp(this, 12))
        setContentView(root)
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() { moveTaskToBack(true) }
        })
    }

    override fun onResume() {
        super.onResume()
        if (!asked) { asked = true; ask() }
    }

    private fun ask() {
        msg.text = ""
        AppLock.ask(this, onOk = { AppLock.markUnlocked(); finish() }, onProblem = { msg.text = it })
    }
}

/** The same screen inside the browser's process. */
class BrowserLockActivity : LockActivity()
