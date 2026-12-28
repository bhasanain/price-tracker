package com.bhasanain.pricetracker

import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import java.time.Instant
import java.time.ZoneId
import java.util.Locale

enum class Light { GOOD, NEAR, WAIT, EARLY }

data class Status(val light: Light, val text: String)
data class FetchResult(
    val price: Double?, val list: Double?, val status: String, val title: String? = null,
    val stock: String? = null, val seller: String? = null, val offers: String? = null
)
data class BuildNumbers(val total: Double, val spent: Double, val stale: List<String>)
data class Report(val title: String, val body: String)

/** Price of a reading if it was read today, otherwise null. */
fun Reading?.todayPrice(today: String): Double? {
    if (this == null) return null
    val p = this.price ?: return null
    return if (Logic.isToday(this.okTs, today)) p else null
}

/** Port of the logic in tracker.py (prices, status, alerts, goal price, deal reasons). */
object Logic {
    const val JUMP_PCT = 10.0

    private val PRICE_SELECTORS = listOf(
        "#corePrice_feature_div span.a-price span.a-offscreen",
        "#corePriceDisplay_desktop_feature_div span.a-price span.a-offscreen",
        "#apex_desktop span.a-price span.a-offscreen",
        "span.priceToPay span.a-offscreen"
    )
    private val LIST_SELECTORS = listOf(
        "#corePriceDisplay_desktop_feature_div span.a-price.a-text-price span.a-offscreen",
        "#corePrice_feature_div span.a-price.a-text-price span.a-offscreen",
        "span.basisPrice span.a-offscreen",
        "span.a-price.a-text-price[data-a-strike='true'] span.a-offscreen",
        "#listPrice"
    )
    private val CAPTCHA_MARKERS = listOf(
        "api-services-support@amazon",
        "Enter the characters you see",
        "/errors/validateCaptcha"
    )

    fun money(x: Double): String =
        if (x < 100) String.format(Locale.US, "%,.2f", x) else String.format(Locale.US, "%,.0f", x)

    fun isToday(ts: Long, today: String): Boolean {
        if (ts <= 0) return false
        return Instant.ofEpochMilli(ts).atZone(ZoneId.systemDefault()).toLocalDate().toString() == today
    }

    // ---------- reading prices from a page ----------

    fun parsePrice(text: String?): Double? {
        if (text == null) return null
        val m = Regex("""\d[\d,.\s]*""").find(text) ?: return null
        var raw = m.value.trim().replace(" ", "")
        if (raw.contains(",") && raw.contains(".")) {
            raw = if (raw.lastIndexOf(',') > raw.lastIndexOf('.')) {
                raw.replace(".", "").replace(",", ".")
            } else {
                raw.replace(",", "")
            }
        } else if (raw.contains(",")) {
            val tail = raw.substringAfterLast(",")
            raw = if (tail.length == 1 || tail.length == 2) raw.replace(",", ".") else raw.replace(",", "")
        }
        val v = raw.trimEnd('.').toDoubleOrNull() ?: return null
        return if (v > 0) v else null
    }

    fun extract(html: String): FetchResult {
        if (CAPTCHA_MARKERS.any { html.contains(it) }) return FetchResult(null, null, "captcha")
        val doc = Jsoup.parse(html)
        val title = doc.selectFirst("#productTitle")?.text()?.trim()?.takeIf { it.isNotEmpty() }
        val stock = stockOf(doc)
        val seller = sellerOf(doc)
        val offers = offersOf(doc)
        for (sel in PRICE_SELECTORS) {
            val node = doc.selectFirst(sel) ?: continue
            val price = parsePrice(node.text()) ?: continue
            return FetchResult(price, listPrice(doc, price), "ok", title, stock, seller, offers)
        }
        if (stock != "in" && title != null) return FetchResult(null, null, "unavailable", title, stock, seller, offers)
        return FetchResult(null, null, "no_price")
    }

    /** "in" = can be added to the cart, "out" = Amazon says unavailable, "nobuy" = page has no buy button (only other sellers). */
    private fun stockOf(doc: Document): String {
        val avail = (doc.selectFirst("#availability")?.text() ?: "").lowercase()
        val outText = avail.contains("currently unavailable") || avail.contains("out of stock") || avail.contains("غير متوفر")
        if (outText || doc.selectFirst("#outOfStock") != null) return "out"
        val buy = doc.selectFirst("#add-to-cart-button, #buy-now-button")
        return if (buy == null) "nobuy" else "in"
    }

    private fun sellerOf(doc: Document): String? {
        val t = doc.selectFirst("#sellerProfileTriggerId")?.text()?.trim()?.takeIf { it.isNotEmpty() }
            ?: doc.selectFirst("#merchant-info")?.text()?.trim()?.takeIf { it.isNotEmpty() }
            ?: doc.select("#tabular-buybox .tabular-buybox-text").lastOrNull()?.text()?.trim()?.takeIf { it.isNotEmpty() }
        return t?.take(70)
    }

    /** The "other sellers / more buying choices" box, when Amazon shows one. */
    private fun offersOf(doc: Document): String? {
        for (sel in listOf("#mbc", "#olp_feature_div", "#aod-ingress-link", "#buybox-see-all-buying-choices")) {
            val t = doc.selectFirst(sel)?.text()?.trim()?.replace(Regex("\\s+"), " ")
            if (!t.isNullOrEmpty()) return t.take(90)
        }
        return null
    }

    private fun listPrice(doc: Document, price: Double): Double? {
        for (sel in LIST_SELECTORS) {
            val node = doc.selectFirst(sel) ?: continue
            val lp = parsePrice(node.text()) ?: continue
            if (lp > price) return lp
        }
        return null
    }

    // ---------- GPU options ----------

    /** Name to show: GPU options use the title Amazon shows on the page once it has been read. */
    fun displayName(p: Part, r: Reading?): String {
        val t = r?.title
        return if (p.group == "gpu" && t != null) t.take(75) else p.short
    }

    /** True once any 9070 XT (the main one or an option) is marked bought. */
    fun gpuBought(parts: List<Part>): Boolean = parts.any { it.goalPart && it.bought != null }

    // ---------- history helpers ----------

    fun past(history: Map<String, List<Pt>>, name: String, today: String): List<Double> =
        (history[name] ?: emptyList()).filter { it.date < today }.map { it.price }

    fun dayCount(history: Map<String, List<Pt>>, name: String, today: String): Int {
        val days = HashSet<String>()
        for (pt in history[name] ?: emptyList()) if (pt.date < today) days.add(pt.date)
        days.add(today)
        return days.size
    }

    fun record(history: MutableMap<String, MutableList<Pt>>, name: String, today: String, price: Double) {
        val list = history.getOrPut(name) { ArrayList() }
        list.removeAll { it.date == today }
        list.add(Pt(today, price))
        while (list.size > 400) list.removeAt(0)
    }

    // ---------- verdict for one part ----------

    fun partStatus(part: Part, price: Double, past: List<Double>, count: Int): Status {
        val target = part.target
        if (target != null && price <= target) return Status(Light.GOOD, "at or below your target")
        if (count < 5 || past.isEmpty()) return Status(Light.EARLY, "too early to judge ($count day(s) of data)")
        val lo = past.min()
        val hi = past.max()
        if (hi == lo && lo == price) return Status(Light.EARLY, "unchanged since tracking began")
        if (price <= lo) {
            val ls = part.lastSeen
            if (ls > 0 && price > ls * 1.05) {
                val pct = (price - ls) / ls * 100
                return Status(Light.NEAR, String.format(Locale.US, "lowest logged, but %.0f%% above first seen", pct))
            }
            return Status(Light.GOOD, "best price so far")
        }
        if (price <= lo * 1.03) return Status(Light.NEAR, "near the best price")
        return Status(Light.WAIT, String.format(Locale.US, "%.0f%% above its lowest", (price - lo) / lo * 100))
    }

    // ---------- alerts after a full day of readings ----------

    fun evaluate(part: Part, price: Double, past: List<Double>): List<String> {
        val alerts = ArrayList<String>()
        val name = part.name
        val target = part.target
        if (target != null && price <= target) {
            alerts.add("TARGET HIT: $name is SAR ${money(price)} (target SAR ${money(target)})")
        }
        if (past.isNotEmpty() && price < past.min()) {
            alerts.add("NEW LOW: $name is SAR ${money(price)} (previous low SAR ${money(past.min())})")
        }
        if (past.isNotEmpty()) {
            val prev = past.last()
            val change = (price - prev) / prev * 100
            if (change >= JUMP_PCT) {
                alerts.add(String.format(Locale.US, "PRICE JUMP: %s up %.0f%% to SAR %s (was SAR %s)", name, change, money(price), money(prev)))
            } else if (change <= -JUMP_PCT && alerts.none { it.startsWith("NEW LOW") || it.startsWith("TARGET") }) {
                alerts.add(String.format(Locale.US, "PRICE DROP: %s down %.0f%% to SAR %s (was SAR %s)", name, -change, money(price), money(prev)))
            }
        }
        return alerts
    }

    // ---------- build total and goal price ----------

    private fun knownPrice(p: Part, prices: Map<String, Double>, history: Map<String, List<Pt>>): Double =
        prices[p.name] ?: history[p.name]?.lastOrNull()?.price ?: p.lastSeen

    fun buildNumbers(
        parts: List<Part>,
        prices: Map<String, Double>,
        fresh: Set<String>,
        history: Map<String, List<Pt>>
    ): BuildNumbers {
        var total = 0.0
        var spent = 0.0
        val stale = ArrayList<String>()
        // a bought GPU option takes the place of the main GPU in the build
        val swapped = parts.filter { it.bought != null && it.replaces != null }
        for (s in swapped) {
            total += s.bought ?: 0.0
            spent += s.bought ?: 0.0
        }
        val replacedNames = swapped.mapNotNull { it.replaces }.toSet()
        for (p in parts) {
            if (!p.inBuild || p.name in replacedNames) continue
            val bought = p.bought
            val price: Double
            if (bought != null) {
                price = bought
                spent += bought
            } else {
                price = knownPrice(p, prices, history)
                if (p.name !in fresh) stale.add(p.name)
            }
            total += price
        }
        return BuildNumbers(total, spent, stale)
    }

    /** Highest price this part can cost for the whole build to still hit the goal. */
    fun goalPrice(
        parts: List<Part>,
        prices: Map<String, Double>,
        history: Map<String, List<Pt>>,
        part: Part,
        goal: Double
    ): Double {
        var others = 0.0
        for (p in parts) {
            if (!p.inBuild || p.name == part.name || p.name == part.replaces) continue
            val bought = p.bought
            others += bought ?: knownPrice(p, prices, history)
        }
        return goal - others
    }

    /** Why this part deserves the ringing alarm right now (empty = no). */
    fun spamReasons(
        parts: List<Part>,
        part: Part,
        price: Double,
        listPrice: Double?,
        past: List<Double>,
        prices: Map<String, Double>,
        history: Map<String, List<Pt>>,
        goal: Double
    ): List<String> {
        val reasons = ArrayList<String>()
        val pct = part.spamDiscount
        if (part.goalPart) {
            val gp = goalPrice(parts, prices, history, part, goal)
            if (price <= gp) {
                reasons.add("at or below SAR ${money(gp)}, which puts your whole build back on the SAR ${money(goal)} goal")
            }
        }
        if (pct != null && listPrice != null && (listPrice - price) / listPrice * 100 >= pct) {
            reasons.add(String.format(Locale.US, "%.0f%% off Amazon's list price (SAR %s)", (listPrice - price) / listPrice * 100, money(listPrice)))
        }
        if (pct != null && past.isNotEmpty()) {
            val avg = past.sum() / past.size
            if ((avg - price) / avg * 100 >= pct) {
                reasons.add(String.format(Locale.US, "%.0f%% below its average logged price (SAR %s)", (avg - price) / avg * 100, money(avg)))
            }
        }
        return reasons
    }

    // ---------- the daily "what should I buy" text ----------

    fun report(
        parts: List<Part>,
        readings: Map<String, Reading>,
        history: Map<String, List<Pt>>,
        today: String,
        alerts: List<String>,
        goal: Double
    ): Report {
        val prices = HashMap<String, Double>()
        val fresh = HashSet<String>()
        for ((n, r) in readings) {
            val p = r.price
            if (p != null) prices[n] = p
            if (r.todayPrice(today) != null) fresh.add(n)
        }
        val b = buildNumbers(parts, prices, fresh, history)
        val diff = b.total - goal
        val title = if (diff <= 0) {
            "BUILD UNDER GOAL - BUY! SAR ${money(b.total)}"
        } else {
            "Build SAR ${money(b.total)} / ${money(goal)} (${money(diff)} over)"
        }
        val good = ArrayList<String>()
        val near = ArrayList<String>()
        for (p in parts) {
            if (p.bought != null) continue
            val price = readings[p.name].todayPrice(today) ?: continue
            val st = partStatus(p, price, past(history, p.name, today), dayCount(history, p.name, today))
            val line = "${displayName(p, readings[p.name])}: SAR ${money(price)} - ${st.text}"
            if (st.light == Light.GOOD) good.add(line) else if (st.light == Light.NEAR) near.add(line)
        }
        val lines = ArrayList<String>()
        if (diff <= 0) lines.add("Your whole build is under the goal. Buy it now.")
        if (good.isNotEmpty()) {
            lines.add("GOOD PRICE NOW:")
            good.forEach { lines.add("  $it") }
        } else {
            lines.add("Nothing is at a really good price yet. Wait.")
        }
        if (near.isNotEmpty()) {
            lines.add("Close:")
            near.forEach { lines.add("  $it") }
        }
        if (alerts.isNotEmpty()) {
            lines.add("Alerts:")
            alerts.take(6).forEach { lines.add("  $it") }
        }
        val blocked = parts.count { it.bought == null && readings[it.name].todayPrice(today) == null }
        if (blocked > 0) lines.add("$blocked page(s) could not be read today (old price used).")
        return Report(title, lines.joinToString("\n"))
    }
}
