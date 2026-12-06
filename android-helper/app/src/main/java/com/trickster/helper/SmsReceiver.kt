package com.trickster.helper

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.provider.Telephony

/**
 * Looks at each incoming text for one thing only: a TikTok or Instagram verification code.
 * It passes the code on only if your manager has just asked for one. Everything else is ignored
 * and never stored or sent anywhere.
 */
class SmsReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Telephony.Sms.Intents.SMS_RECEIVED_ACTION) return
        val token = Store.token(context) ?: return
        val body = Telephony.Sms.Intents.getMessagesFromIntent(intent)
            .joinToString("") { it.messageBody ?: "" }
        val hit = Matcher.parse(body) ?: return
        val app = context.applicationContext
        val label = if (hit.platform == "tiktok") "TikTok" else "Instagram"
        val pending = goAsync()
        Thread {
            try {
                var sent = false
                for (attempt in 0..1) {
                    val reqs = Api.info(token).optJSONArray("requests")
                    var id: String? = null
                    if (reqs != null) {
                        for (i in 0 until reqs.length()) {
                            val r = reqs.getJSONObject(i)
                            if (r.optString("platform") == hit.platform) { id = r.getString("id"); break }
                        }
                    }
                    if (id != null) {
                        val ok = Api.submit(token, id, hit.code).optBoolean("ok")
                        Store.log(app, if (ok) "Sent a $label code to your manager." else "Couldn't send the $label code.")
                        sent = true
                        break
                    }
                    if (attempt == 0) Thread.sleep(5000)   // your manager may be a moment behind
                }
                if (!sent) Store.log(app, "A $label code arrived, but nobody had asked for one, so it was ignored.")
            } catch (e: Exception) {
                Store.log(app, "Couldn't reach the server for a $label code.")
            } finally {
                pending.finish()
            }
        }.start()
    }
}
