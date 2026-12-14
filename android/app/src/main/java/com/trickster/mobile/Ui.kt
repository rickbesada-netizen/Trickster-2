package com.trickster.mobile

import android.content.Context
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.util.TypedValue
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView

/** Small helpers so the screens can be built in code. */
object Ui {
    val BG = Color.parseColor("#0F1517")
    val PANEL = Color.parseColor("#182025")
    val TEXT = Color.parseColor("#E6EDF0")
    val MUTED = Color.parseColor("#8A9AA3")
    val ACCENT = Color.parseColor("#2DD4BF")
    val BAD = Color.parseColor("#F87171")
    val WARN = Color.parseColor("#E8B04B")

    fun dp(c: Context, v: Int) = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), c.resources.displayMetrics).toInt()

    fun text(c: Context, s: String, size: Float = 15f, color: Int = TEXT, bold: Boolean = false) = TextView(c).apply {
        text = s; textSize = size; setTextColor(color)
        if (bold) setTypeface(typeface, android.graphics.Typeface.BOLD)
    }

    fun button(c: Context, s: String, primary: Boolean = true, onClick: () -> Unit) = Button(c).apply {
        text = s; isAllCaps = false; textSize = 15f
        setTextColor(if (primary) Color.parseColor("#06201C") else TEXT)
        background = GradientDrawable().apply {
            cornerRadius = dp(c, 10).toFloat()
            setColor(if (primary) ACCENT else PANEL)
        }
        setOnClickListener { onClick() }
    }

    fun input(c: Context, hint: String, password: Boolean = false) = EditText(c).apply {
        this.hint = hint; setHintTextColor(MUTED); setTextColor(TEXT); textSize = 16f
        setSingleLine(true)
        background = GradientDrawable().apply { cornerRadius = dp(c, 10).toFloat(); setColor(PANEL) }
        setPadding(dp(c, 14), dp(c, 12), dp(c, 14), dp(c, 12))
        if (password) inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD
    }

    fun card(c: Context) = LinearLayout(c).apply {
        orientation = LinearLayout.VERTICAL
        background = GradientDrawable().apply { cornerRadius = dp(c, 12).toFloat(); setColor(PANEL) }
        setPadding(dp(c, 14), dp(c, 12), dp(c, 14), dp(c, 12))
    }

    fun lp(c: Context, top: Int = 0, w: Int = LinearLayout.LayoutParams.MATCH_PARENT) =
        LinearLayout.LayoutParams(w, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(c, top) }

    fun show(v: View, on: Boolean) { v.visibility = if (on) View.VISIBLE else View.GONE }
}
