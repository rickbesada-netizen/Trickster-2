package com.trickster.helper

import android.content.Context
import java.text.DateFormat
import java.util.Date

/** What the helper remembers on the phone: the private link code, the name, and a short activity note. */
object Store {
    private fun prefs(c: Context) = c.getSharedPreferences("helper", Context.MODE_PRIVATE)

    fun token(c: Context): String? = prefs(c).getString("token", null)
    fun name(c: Context): String = prefs(c).getString("name", "") ?: ""

    fun connect(c: Context, token: String, name: String) {
        prefs(c).edit().putString("token", token).putString("name", name).apply()
    }

    fun disconnect(c: Context) {
        prefs(c).edit().clear().apply()
    }

    /** Never contains a code or message text, only what happened. */
    fun log(c: Context, text: String) {
        val stamp = DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date())
        prefs(c).edit().putString("last", "$stamp - $text").apply()
    }

    fun last(c: Context): String = prefs(c).getString("last", "") ?: ""
}
