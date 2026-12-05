package com.mirai.dynamicdot.app

import android.app.Activity
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.Gravity
import android.widget.LinearLayout
import android.widget.TextView
import com.mirai.dynamicdot.dot.Palette

/** Écran plein d'appel de test (obligatoire pour qu'Android accepte une notification d'appel). */
class FakeCallActivity : Activity() {
    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        val d = resources.displayMetrics.density
        fun dp(v: Int) = (v * d).toInt()
        fun pill(label: String, color: Int, onClick: () -> Unit) = TextView(this).apply {
            text = label
            textSize = 16f
            gravity = Gravity.CENTER
            setTextColor(Palette.WHITE)
            minHeight = dp(56)
            background = GradientDrawable().apply { cornerRadius = dp(28).toFloat(); setColor(color) }
            setOnClickListener { onClick(); finish() }
        }
        setContentView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(dp(32), dp(32), dp(32), dp(32))
            setBackgroundColor(0xFF03041A.toInt())
            addView(TextView(context).apply {
                text = "Camille"; textSize = 32f; setTextColor(Palette.WHITE); gravity = Gravity.CENTER
            })
            addView(TextView(context).apply {
                text = "Appel de test"; textSize = 15f; setTextColor(Palette.MUTED); gravity = Gravity.CENTER
            })
            addView(pill("Répondre", Palette.GREEN) { TestFeeds.ongoingCall(this@FakeCallActivity) },
                LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(48) })
            addView(pill("Refuser", Palette.RED) { TestFeeds.endCall(this@FakeCallActivity) },
                LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(12) })
        })
    }
}
