package com.bhasanain.pricetracker

import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.net.Uri
import android.os.Bundle
import android.view.Gravity
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView

/** Full-screen "incoming call" style screen for a really good deal. The ringing itself comes from the notification. */
class AlarmActivity : Activity() {
    private var name = ""
    private var price = 0.0
    private var url = ""
    private var notifId = 0

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setShowWhenLocked(true)
        setTurnScreenOn(true)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        load(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        load(intent)
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun load(i: Intent) {
        name = i.getStringExtra("name") ?: ""
        price = i.getDoubleExtra("price", 0.0)
        url = i.getStringExtra("url") ?: ""
        notifId = i.getIntExtra("id", 0)
        val reasons = i.getStringExtra("reasons") ?: ""
        val title = i.getStringExtra("title") ?: name.replaceFirst(" - ", "\n")

        val root = LinearLayout(this)
        root.orientation = LinearLayout.VERTICAL
        root.gravity = Gravity.CENTER
        root.setBackgroundColor(Color.parseColor("#B71C1C"))
        root.setPadding(dp(24), dp(24), dp(24), dp(24))

        fun text(s: String, size: Float, bold: Boolean = false): TextView {
            val t = TextView(this)
            t.text = s
            t.textSize = size
            t.setTextColor(Color.WHITE)
            t.gravity = Gravity.CENTER
            if (bold) t.setTypeface(null, Typeface.BOLD)
            t.setPadding(0, dp(8), 0, dp(8))
            return t
        }

        root.addView(text("BUY ALERT", 34f, true))
        root.addView(text(title, 20f, true))
        root.addView(text("SAR " + Logic.money(price), 40f, true))
        root.addView(text(reasons, 16f))

        val open = Button(this)
        open.text = "OPEN ON AMAZON.SA"
        open.setOnClickListener {
            silence()
            try {
                startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
            } catch (e: Exception) {
                // no app to open the link
            }
            finish()
        }
        val dismiss = Button(this)
        dismiss.text = "DISMISS (quiet unless it drops more)"
        dismiss.setOnClickListener {
            silence()
            finish()
        }
        val lp = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        lp.topMargin = dp(16)
        root.addView(open, lp)
        root.addView(dismiss, lp)
        setContentView(root)
    }

    private fun silence() {
        if (name.isNotEmpty() && !name.startsWith("TEST")) Store.setAck(this, name, price)
        Notifier.cancel(this, notifId)
    }
}
