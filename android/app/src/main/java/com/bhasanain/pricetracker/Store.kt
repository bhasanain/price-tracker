package com.bhasanain.pricetracker

import android.content.Context
import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

data class Part(
    val name: String,
    val url: String,
    val lastSeen: Double,
    val target: Double?,
    val inBuild: Boolean,
    val buying: Boolean,
    val spamDiscount: Double?,
    val goalPart: Boolean,
    val group: String?,
    val bought: Double?,
    val replaces: String? = null
) {
    val tier: String get() = group ?: (if (inBuild) "core" else "alt")
    val short: String get() = name.replaceFirst(" - ", " · ")
}

/** Last good price (and when), plus how the most recent attempt went. */
data class Reading(
    val price: Double?, val list: Double?, val okTs: Long, val status: String, val title: String? = null,
    val stock: String? = null, val seller: String? = null, val offers: String? = null
)

data class Pt(val date: String, val price: Double)
data class RunState(val date: String, val attempts: Int, val done: Boolean)

private fun JSONObject.dbl(key: String): Double? =
    if (has(key) && !isNull(key)) getDouble(key) else null

object Store {
    /** Bumped whenever data changes so the screen knows to redraw. */
    @Volatile
    var version = 0

    private fun prefs(ctx: Context): SharedPreferences =
        ctx.applicationContext.getSharedPreferences("pt", Context.MODE_PRIVATE)

    // ---------- parts (from the bundled parts.json, plus what you marked as bought) ----------

    @Synchronized
    fun loadParts(ctx: Context): List<Part> {
        val text = ctx.assets.open("parts.json").bufferedReader().use { it.readText() }
        val arr = JSONArray(text)
        val over = JSONObject(prefs(ctx).getString("bought", "{}") ?: "{}")
        val out = ArrayList<Part>()
        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            val name = o.getString("name")
            var bought: Double? = o.dbl("bought")
            if (over.has(name)) {
                val v = over.optDouble(name, 0.0)
                bought = if (v > 0) v else null
            }
            out.add(
                Part(
                    name = name,
                    url = o.getString("url"),
                    lastSeen = o.optDouble("last_seen", 0.0),
                    target = o.dbl("target"),
                    inBuild = o.optBoolean("in_build", false),
                    buying = o.optBoolean("buying", false),
                    spamDiscount = o.dbl("spam_discount"),
                    goalPart = o.optBoolean("goal_part", false),
                    group = if (o.has("group")) o.getString("group") else null,
                    bought = bought,
                    replaces = if (o.has("replaces")) o.getString("replaces") else null
                )
            )
        }
        return out
    }

    @Synchronized
    fun setBought(ctx: Context, name: String, price: Double?) {
        val over = JSONObject(prefs(ctx).getString("bought", "{}") ?: "{}")
        over.put(name, price ?: 0.0)
        prefs(ctx).edit().putString("bought", over.toString()).apply()
        version++
    }

    // ---------- price history (one price per part per day) ----------

    @Synchronized
    fun loadHistory(ctx: Context): MutableMap<String, MutableList<Pt>> {
        val f = File(ctx.filesDir, "history.json")
        val map = LinkedHashMap<String, MutableList<Pt>>()
        if (!f.exists()) {
            seedHistory(ctx, map)
            saveHistory(ctx, map)
            return map
        }
        val o = JSONObject(f.readText())
        for (k in o.keys()) {
            val a = o.getJSONArray(k)
            val list = ArrayList<Pt>()
            for (i in 0 until a.length()) {
                val e = a.getJSONArray(i)
                list.add(Pt(e.getString(0), e.getDouble(1)))
            }
            map[k] = list
        }
        return map
    }

    @Synchronized
    fun saveHistory(ctx: Context, map: Map<String, List<Pt>>) {
        val o = JSONObject()
        for ((k, v) in map) {
            val a = JSONArray()
            for (pt in v) a.put(JSONArray().put(pt.date).put(pt.price))
            o.put(k, a)
        }
        File(ctx.filesDir, "history.json").writeText(o.toString())
        version++
    }

    /** First start: bring in the prices the Termux tracker and GitHub already logged. */
    private fun seedHistory(ctx: Context, map: MutableMap<String, MutableList<Pt>>) {
        try {
            val lines = ctx.assets.open("prices_seed.csv").bufferedReader().use { it.readLines() }
            for (line in lines.drop(1)) {
                val c = line.split(",", limit = 5)
                if (c.size < 4 || c[3] != "ok") continue
                val price = c[2].toDoubleOrNull() ?: continue
                Logic.record(map, c[1], c[0], price)
            }
        } catch (e: Exception) {
            // no seed available: start empty
        }
    }

    // ---------- latest readings ----------

    @Synchronized
    fun loadReadings(ctx: Context): MutableMap<String, Reading> {
        val f = File(ctx.filesDir, "readings.json")
        val map = LinkedHashMap<String, Reading>()
        if (!f.exists()) return map
        try {
            val o = JSONObject(f.readText())
            for (k in o.keys()) {
                val r = o.getJSONObject(k)
                map[k] = Reading(r.dbl("price"), r.dbl("list"), r.optLong("ts", 0L), r.optString("status", "ok"),
                    if (r.has("title") && !r.isNull("title")) r.getString("title") else null,
                    r.optString("stock", "").ifEmpty { null }, r.optString("seller", "").ifEmpty { null },
                    r.optString("offers", "").ifEmpty { null })
            }
        } catch (e: Exception) {
            // corrupt file: ignore
        }
        return map
    }

    @Synchronized
    fun saveReadings(ctx: Context, map: Map<String, Reading>) {
        val o = JSONObject()
        for ((k, r) in map) {
            val j = JSONObject()
            if (r.price != null) j.put("price", r.price)
            if (r.list != null) j.put("list", r.list)
            j.put("ts", r.okTs)
            j.put("status", r.status)
            if (r.title != null) j.put("title", r.title)
            if (r.stock != null) j.put("stock", r.stock)
            if (r.seller != null) j.put("seller", r.seller)
            if (r.offers != null) j.put("offers", r.offers)
            o.put(k, j)
        }
        File(ctx.filesDir, "readings.json").writeText(o.toString())
        version++
    }

    // ---------- daily run state ----------

    fun runState(ctx: Context): RunState {
        val p = prefs(ctx)
        return RunState(p.getString("st_date", "") ?: "", p.getInt("st_attempts", 0), p.getBoolean("st_done", false))
    }

    fun setRunState(ctx: Context, s: RunState) {
        prefs(ctx).edit().putString("st_date", s.date).putInt("st_attempts", s.attempts).putBoolean("st_done", s.done).apply()
        version++
    }

    // ---------- deals (parts currently at an alarm-worthy price) ----------

    fun deals(ctx: Context): Set<String> = prefs(ctx).getStringSet("deals", emptySet())?.toSet() ?: emptySet()

    fun setDeals(ctx: Context, names: Set<String>) {
        prefs(ctx).edit().putStringSet("deals", HashSet(names)).apply()
    }

    /** Price at which you silenced the alarm for a part; it only rings again if the price drops further. */
    @Synchronized
    fun acks(ctx: Context): Map<String, Double> {
        val o = JSONObject(prefs(ctx).getString("acks", "{}") ?: "{}")
        val m = HashMap<String, Double>()
        for (k in o.keys()) m[k] = o.getDouble(k)
        return m
    }

    @Synchronized
    fun setAck(ctx: Context, name: String, price: Double) {
        val o = JSONObject(prefs(ctx).getString("acks", "{}") ?: "{}")
        o.put(name, price)
        prefs(ctx).edit().putString("acks", o.toString()).apply()
    }

    @Synchronized
    fun pruneAcks(ctx: Context, keep: Set<String>) {
        val o = JSONObject(prefs(ctx).getString("acks", "{}") ?: "{}")
        val drop = ArrayList<String>()
        for (k in o.keys()) if (k !in keep) drop.add(k)
        drop.forEach { o.remove(it) }
        prefs(ctx).edit().putString("acks", o.toString()).apply()
    }

    // ---------- settings and status text ----------

    fun goal(ctx: Context): Double = prefs(ctx).getFloat("goal", 9320f).toDouble()
    fun setGoal(ctx: Context, v: Double) {
        prefs(ctx).edit().putFloat("goal", v.toFloat()).apply()
        version++
    }

    fun wifiOnly(ctx: Context): Boolean = prefs(ctx).getBoolean("wifi_only", true)
    fun setWifiOnly(ctx: Context, v: Boolean) {
        prefs(ctx).edit().putBoolean("wifi_only", v).apply()
    }

    fun startHour(ctx: Context): Int = prefs(ctx).getInt("start_hour", 6)
    fun setStartHour(ctx: Context, v: Int) {
        prefs(ctx).edit().putInt("start_hour", v).apply()
    }

    fun progress(ctx: Context): String = prefs(ctx).getString("progress", "") ?: ""
    fun setProgress(ctx: Context, s: String) {
        prefs(ctx).edit().putString("progress", s).apply()
    }

    fun lastRun(ctx: Context): String = prefs(ctx).getString("last_run", "No check yet") ?: ""
    fun setLastRun(ctx: Context, s: String) {
        prefs(ctx).edit().putString("last_run", s).apply()
        version++
    }
}
