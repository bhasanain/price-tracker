package com.bhasanain.pricetracker

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.app.NotificationManager
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.text.InputType
import android.view.View
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import java.time.LocalDate
import java.time.LocalTime

class MainActivity : Activity() {
    private lateinit var scroll: ScrollView
    private lateinit var progressView: TextView
    private lateinit var list: LinearLayout
    private val ui = Handler(Looper.getMainLooper())
    private var shownVersion = -1

    private val tick = object : Runnable {
        override fun run() {
            progressView.text = Store.progress(this@MainActivity)
            if (Store.version != shownVersion) render()
            ui.postDelayed(this, 2000)
        }
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        scroll = ScrollView(this)
        val root = LinearLayout(this)
        root.orientation = LinearLayout.VERTICAL
        root.setPadding(dp(16), dp(24), dp(16), dp(32))
        scroll.addView(root)
        setContentView(scroll)

        root.addView(label("PC Price Tracker", 24f, true))
        progressView = label("", 13f, false)
        progressView.setTextColor(Color.parseColor("#1565C0"))
        root.addView(progressView)

        root.addView(buttonRow(
            button("Check prices now") {
                if (!Net.allowed(this)) {
                    Toast.makeText(this, "No Wi-Fi or hotspot connection. See Settings to allow mobile data.", Toast.LENGTH_LONG).show()
                } else {
                    App.checkNow(this)
                    Toast.makeText(this, "Checking in the background. Watch the blue line.", Toast.LENGTH_LONG).show()
                }
            },
            button("Test alarm") {
                App.testAlarm(this)
                Toast.makeText(this, "Lock your phone now. It will ring in about 10 seconds.", Toast.LENGTH_LONG).show()
            }
        ))
        root.addView(buttonRow(
            button("Allow alarm screen") { openFullScreenSettings() },
            button("Battery: no limits") { openBatterySettings() },
            button("Settings") { showSettings() }
        ))

        list = LinearLayout(this)
        list.orientation = LinearLayout.VERTICAL
        root.addView(list)

        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
        }
        App.schedule(this)
    }

    override fun onResume() {
        super.onResume()
        render()
        ui.post(tick)
    }

    override fun onPause() {
        super.onPause()
        ui.removeCallbacks(tick)
    }

    // ---------- small view helpers ----------

    private fun label(s: String, size: Float, bold: Boolean): TextView {
        val t = TextView(this)
        t.text = s
        t.textSize = size
        t.setTextColor(Color.parseColor("#212121"))
        if (bold) t.setTypeface(null, Typeface.BOLD)
        t.setPadding(0, dp(4), 0, dp(4))
        return t
    }

    private fun button(text: String, onClick: () -> Unit): Button {
        val b = Button(this)
        b.text = text
        b.isAllCaps = false
        b.textSize = 12f
        b.setOnClickListener { onClick() }
        return b
    }

    private fun buttonRow(vararg buttons: Button): LinearLayout {
        val row = LinearLayout(this)
        row.orientation = LinearLayout.HORIZONTAL
        for (b in buttons) {
            row.addView(b, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        }
        return row
    }

    private fun openUrl(url: String) {
        try {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
        } catch (e: Exception) {
            Toast.makeText(this, "Could not open the link", Toast.LENGTH_SHORT).show()
        }
    }

    private fun openFullScreenSettings() {
        try {
            if (Build.VERSION.SDK_INT >= 34) {
                val nm = getSystemService(NotificationManager::class.java)
                if (nm.canUseFullScreenIntent()) {
                    Toast.makeText(this, "Alarm screen is already allowed.", Toast.LENGTH_SHORT).show()
                    return
                }
                startActivity(Intent(Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT, Uri.parse("package:$packageName")))
            } else {
                Toast.makeText(this, "Nothing to allow on this Android version.", Toast.LENGTH_SHORT).show()
            }
        } catch (e: Exception) {
            startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
        }
    }

    private fun openBatterySettings() {
        try {
            startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
            Toast.makeText(this, "Find PC Price Tracker and choose Don't optimize / Unrestricted.", Toast.LENGTH_LONG).show()
        } catch (e: Exception) {
            startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
        }
    }

    private fun showSettings() {
        val box = LinearLayout(this)
        box.orientation = LinearLayout.VERTICAL
        box.setPadding(dp(20), dp(8), dp(20), dp(8))

        box.addView(label("Goal for the whole build (SAR)", 13f, false))
        val goal = EditText(this)
        goal.inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
        goal.setText(Store.goal(this).toLong().toString())
        box.addView(goal)

        box.addView(label("Start checking at this hour (0-23)", 13f, false))
        val hour = EditText(this)
        hour.inputType = InputType.TYPE_CLASS_NUMBER
        hour.setText(Store.startHour(this).toString())
        box.addView(hour)

        val wifi = Switch(this)
        wifi.text = "Only use Wi-Fi or hotspot (no mobile data)"
        wifi.isChecked = Store.wifiOnly(this)
        box.addView(wifi)

        AlertDialog.Builder(this)
            .setTitle("Settings")
            .setView(box)
            .setPositiveButton("Save") { _, _ ->
                goal.text.toString().toDoubleOrNull()?.let { if (it > 0) Store.setGoal(this, it) }
                hour.text.toString().toIntOrNull()?.let { if (it in 0..23) Store.setStartHour(this, it) }
                Store.setWifiOnly(this, wifi.isChecked)
                render()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun askBought(p: Part, suggested: Double) {
        val input = EditText(this)
        input.inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
        input.setText(if (suggested > 0) String.format(java.util.Locale.US, "%.2f", suggested) else "")
        AlertDialog.Builder(this)
            .setTitle("Price you paid (SAR)")
            .setMessage(p.short)
            .setView(input)
            .setPositiveButton("Mark as bought") { _, _ ->
                val v = input.text.toString().toDoubleOrNull()
                if (v != null && v > 0) Store.setBought(this, p.name, v)
                render()
            }
            .setNegativeButton("Cancel") { _, _ -> render() }
            .setOnCancelListener { render() }
            .show()
    }

    // ---------- the screen ----------

    private fun colorOf(l: Light): Int = when (l) {
        Light.GOOD -> Color.parseColor("#2E7D32")
        Light.NEAR -> Color.parseColor("#E65100")
        Light.WAIT -> Color.parseColor("#C62828")
        Light.EARLY -> Color.parseColor("#757575")
    }

    private fun iconOf(l: Light): String = when (l) {
        Light.GOOD -> "🟢"
        Light.NEAR -> "🟡"
        Light.WAIT -> "🔴"
        Light.EARLY -> "⚪"
    }

    private fun render() {
        shownVersion = Store.version
        val y = scroll.scrollY
        list.removeAllViews()

        val today = LocalDate.now().toString()
        val parts = try {
            Store.loadParts(this)
        } catch (e: Exception) {
            list.addView(label("Could not load parts: ${e.message}", 14f, false))
            return
        }
        val readings = Store.loadReadings(this)
        val history = Store.loadHistory(this)
        val goal = Store.goal(this)

        val prices = HashMap<String, Double>()
        val fresh = HashSet<String>()
        for ((n, r) in readings) {
            val p = r.price
            if (p != null) prices[n] = p
            if (r.todayPrice(today) != null) fresh.add(n)
        }
        val b = Logic.buildNumbers(parts, prices, fresh, history)
        val diff = b.total - goal

        // summary card
        val summary = LinearLayout(this)
        summary.orientation = LinearLayout.VERTICAL
        summary.setBackgroundColor(Color.parseColor(if (diff <= 0) "#E8F5E9" else "#FFEBEE"))
        summary.setPadding(dp(14), dp(10), dp(14), dp(10))
        val head = label("Build SAR ${Logic.money(b.total)}  /  goal ${Logic.money(goal)}", 20f, true)
        summary.addView(head)
        summary.addView(
            label(
                if (diff <= 0) "UNDER the goal by ${Logic.money(-diff)} - time to buy" else "SAR ${Logic.money(diff)} over the goal",
                15f, true
            )
        )
        if (b.spent > 0) {
            summary.addView(label("Bought ${Logic.money(b.spent)}  |  still to buy ${Logic.money(b.total - b.spent)}  |  budget left ${Logic.money(goal - b.spent)}", 13f, false))
        }
        summary.addView(label("Monitors and extras are not in this total.", 12f, false))
        summary.addView(label(Store.lastRun(this), 12f, false))
        val lp = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        lp.topMargin = dp(10)
        list.addView(summary, lp)

        // what to buy now
        val report = Logic.report(parts, readings, history, today, emptyList(), goal)
        val buy = label(report.body, 14f, false)
        buy.setPadding(dp(14), dp(8), dp(14), dp(8))
        buy.setBackgroundColor(Color.parseColor("#F5F5F5"))
        list.addView(label("What to buy now", 18f, true))
        list.addView(buy)

        // parts, grouped by importance
        fun section(title: String, items: List<Part>, detailed: Boolean) {
            if (items.isEmpty()) return
            list.addView(label(title, 18f, true))
            for (p in items) list.addView(partRow(p, readings, history, today, detailed))
        }

        fun rank(p: Part): Double = (readings[p.name]?.price ?: p.lastSeen)
        val sorted = parts.sortedWith(compareBy<Part>({ !it.goalPart }, { -rank(it) }))
        section("⭐ Watching (alarm on a big deal)", sorted.filter { it.buying && it.tier != "gpu" }, true)

        // every 9070 XT in one place, cheapest first, so they are easy to compare
        val gpus = parts.filter { it.goalPart && it.bought == null }
        val gpuRows = parts.filter { it.tier == "gpu" }.sortedWith(
            compareBy<Part>({ readings[it.name]?.price == null }, { readings[it.name]?.price ?: 0.0 })
        ).distinctBy { p -> // same product behind two links: show it once
            val r = readings[p.name]
            if (r?.title != null && r.price != null && p.bought == null) "${r.title}|${r.price}" else p.name
        }
        if (gpuRows.isNotEmpty()) {
            list.addView(label("🎮 All 9070 XT options (cheapest first)", 18f, true))
            val cheapest = gpus.filter { readings[it.name]?.price != null }.minByOrNull { readings[it.name]?.price ?: 0.0 }
            if (cheapest != null) {
                val cp = readings[cheapest.name]?.price ?: 0.0
                list.addView(label("Cheapest now: ${Logic.displayName(cheapest, readings[cheapest.name])} at SAR ${Logic.money(cp)}", 13f, false))
            }
            for (p in gpuRows) list.addView(partRow(p, readings, history, today, false))
        }
        section("🧱 Core parts", sorted.filter { !it.buying && it.tier == "core" }, false)
        section("🔁 Alternatives", sorted.filter { !it.buying && it.tier == "alt" }, false)
        section("🖥 Monitors", sorted.filter { !it.buying && it.tier == "monitor" }, false)
        section("✨ Looks (least important)", sorted.filter { !it.buying && it.tier == "aesthetic" }, false)

        scroll.post { scroll.scrollTo(0, y) }
    }

    private fun partRow(p: Part, readings: Map<String, Reading>, history: Map<String, List<Pt>>, today: String, detailed: Boolean): View {
        val row = LinearLayout(this)
        row.orientation = LinearLayout.HORIZONTAL
        row.setPadding(0, dp(6), 0, dp(6))

        val cb = CheckBox(this)
        cb.isChecked = p.bought != null
        row.addView(cb)

        val col = LinearLayout(this)
        col.orientation = LinearLayout.VERTICAL

        val r = readings[p.name]
        val known = r?.price
        val freshPrice = r.todayPrice(today)

        val title = TextView(this)
        val bought = p.bought
        var icon = "⚠️"
        var status: Status? = null
        if (bought != null) {
            icon = "✅"
        } else if (freshPrice != null) {
            status = Logic.partStatus(p, freshPrice, Logic.past(history, p.name, today), Logic.dayCount(history, p.name, today))
            icon = iconOf(status.light)
        }
        title.text = "$icon  ${Logic.displayName(p, r)}"
        title.textSize = 15f
        title.setTypeface(null, Typeface.BOLD)
        title.setTextColor(Color.parseColor("#0D47A1"))
        title.paintFlags = title.paintFlags or Paint.UNDERLINE_TEXT_FLAG
        title.setOnClickListener { openUrl(p.url) }
        col.addView(title)

        val info = TextView(this)
        info.textSize = 13f
        info.setTextColor(Color.parseColor("#424242"))
        val past = Logic.past(history, p.name, today)
        val bits = ArrayList<String>()
        if (bought != null) {
            bits.add("bought for SAR ${Logic.money(bought)}")
        } else if (known != null) {
            bits.add("SAR " + Logic.money(known) + if (freshPrice == null) " (old, page not read today)" else "")
            if (p.lastSeen > 0) {
                val ch = (known - p.lastSeen) / p.lastSeen * 100
                bits.add(if (Math.abs(ch) < 0.5) "same as first seen" else String.format(java.util.Locale.US, "%+.0f%% vs first seen", ch))
            }
            val lst = r?.list
            if (freshPrice != null && lst != null) bits.add(String.format(java.util.Locale.US, "list %s (%.0f%% off)", Logic.money(lst), (lst - known) / lst * 100))
            if (detailed && past.isNotEmpty()) bits.add("low ${Logic.money(past.min())} / avg ${Logic.money(past.sum() / past.size)}")
        } else {
            bits.add("no price yet")
        }
        info.text = bits.joinToString(" · ")
        col.addView(info)

        if (status != null) {
            val v = TextView(this)
            v.textSize = 12f
            v.text = status.text
            v.setTextColor(colorOf(status.light))
            col.addView(v)
        } else if (bought == null && r != null && r.status != "ok") {
            val v = TextView(this)
            v.textSize = 12f
            v.text = "last try: ${r.status} (tap the name to check by hand)"
            v.setTextColor(Color.parseColor("#C62828"))
            col.addView(v)
        }

        row.addView(col, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))

        cb.setOnClickListener {
            if (cb.isChecked) {
                askBought(p, known ?: p.lastSeen)
            } else {
                Store.setBought(this, p.name, null)
                render()
            }
        }
        return row
    }
}
