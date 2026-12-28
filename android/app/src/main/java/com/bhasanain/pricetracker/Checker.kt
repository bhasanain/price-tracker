package com.bhasanain.pricetracker

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext
import java.time.LocalDate
import java.time.LocalTime
import kotlin.random.Random

object Net {
    /** True if there is working internet that you allowed (Wi-Fi/hotspot, or mobile data if enabled). */
    fun allowed(ctx: Context): Boolean {
        val cm = ctx.getSystemService(ConnectivityManager::class.java)
        val net = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(net) ?: return false
        if (!caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)) return false
        if (!Store.wifiOnly(ctx)) return true
        return caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
            caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)
    }
}

enum class Mode { SCHEDULED, MANUAL }

/** Same day-plan as run.sh: one full check a day after the start hour, retries on later runs, loud follow-ups. */
object Checker {
    private val lock = Mutex()

    private fun freshToday(r: Reading?, today: String) = r.todayPrice(today) != null

    private fun freshRecent(r: Reading?): Boolean {
        if (r == null || r.price == null) return false
        return System.currentTimeMillis() - r.okTs < 30 * 60 * 1000L
    }

    suspend fun run(ctx: Context, mode: Mode) {
        val app = ctx.applicationContext
        if (!lock.tryLock()) return
        var fetcher: PageFetcher? = null
        try {
            val today = LocalDate.now().toString()
            if (mode == Mode.SCHEDULED && LocalTime.now().hour < Store.startHour(app)) return
            if (!Net.allowed(app)) {
                // a scheduled run just waits for the next hour; only a manual tap gets an explanation
                if (mode == Mode.MANUAL) Store.setLastRun(app, "No allowed connection (Wi-Fi/hotspot). Nothing checked.")
                return
            }

            val parts = Store.loadParts(app)
            val readings = Store.loadReadings(app)
            val st = Store.runState(app)
            val doneToday = st.date == today && st.done
            val deals = Store.deals(app)

            val haveGpu = Logic.gpuBought(parts)
            // once a GPU is bought, the other GPUs are no longer read or watched
            val wanted = parts.filter { it.bought == null && !(haveGpu && it.goalPart) }
            val todo: List<Part> = when {
                mode == Mode.SCHEDULED && doneToday -> wanted.filter { it.name in deals }
                mode == Mode.SCHEDULED -> wanted.filter { !freshToday(readings[it.name], today) }
                else -> wanted.filter { !freshRecent(readings[it.name]) }
            }
            if (mode == Mode.SCHEDULED && doneToday && todo.isEmpty()) return

            val attempt = if (mode == Mode.SCHEDULED && !doneToday) {
                if (st.date == today) st.attempts + 1 else 1
            } else {
                st.attempts
            }

            var blocked = false
            if (todo.isNotEmpty()) {
                fetcher = PageFetcher(app)
                var n = 0
                // watched parts first, then core parts, then the rest, so a robot check hits the least important pages
                fun prio(p: Part) = if (p.buying) 0 else if (p.tier == "core") 1 else 2
                for (p in todo.shuffled().sortedBy { prio(it) }) {
                    n++
                    Store.setProgress(app, "Checking $n of ${todo.size}: ${p.short}")
                    var r = fetcher.fetch(p.url)
                    if (r.status == "captcha") {
                        Store.setProgress(app, "Amazon showed a robot check. Waiting a minute, then trying again...")
                        delay(Random.nextLong(45_000, 75_000))
                        r = fetcher.fetch(p.url)
                    }
                    val old = readings[p.name]
                    // A price that suddenly drops by more than 60% is almost always a wrong read (another item on the page): ignore it.
                    val oldP = old?.price
                    val newP = r.price
                    if (r.status == "ok" && newP != null && oldP != null && newP < oldP * 0.4) {
                        r = FetchResult(null, null, "no_price")
                    }
                    val price = r.price
                    if (r.status == "ok" && price != null) {
                        readings[p.name] = Reading(price, r.list, System.currentTimeMillis(), "ok", r.title ?: old?.title, r.stock, r.seller, r.offers)
                    } else if (r.status == "unavailable") {
                        // page read fine but cannot be bought: keep the old price, remember why
                        readings[p.name] = Reading(old?.price, old?.list, System.currentTimeMillis(), "ok", r.title ?: old?.title, r.stock, r.seller, r.offers)
                    } else {
                        readings[p.name] = Reading(old?.price, old?.list, old?.okTs ?: 0L, r.status, old?.title, old?.stock, old?.seller, old?.offers)
                    }
                    Store.saveReadings(app, readings)
                    if (r.status == "captcha") {
                        blocked = true // two robot checks in a row: stop now, a later run finishes the rest
                        break
                    }
                    delay(Random.nextLong(6_000, 12_000))
                }
            }

            val history = Store.loadHistory(app)
            checkDeals(app, parts, readings, history, today)

            val needed = parts.filter { it.bought == null }
            val allFresh = needed.all { freshToday(readings[it.name], today) }
            if (mode == Mode.SCHEDULED && doneToday) {
                // hourly deal follow-up only
            } else {
                if (mode == Mode.SCHEDULED) Store.setRunState(app, RunState(today, attempt, false))
                val finalAttempt = mode == Mode.SCHEDULED && attempt >= 4
                if (allFresh || finalAttempt) {
                    finalizeDay(app, parts, readings, history, today, sendReport = !doneToday)
                    Store.setRunState(app, RunState(today, attempt, true))
                }
            }

            val read = needed.count { freshToday(readings[it.name], today) }
            val stamp = LocalTime.now().withSecond(0).withNano(0).toString()
            val note = if (blocked) " - Amazon blocked it, will retry later" else ""
            Store.setLastRun(app, "Checked $stamp: $read of ${needed.size} prices read today$note")
        } finally {
            fetcher?.let { withContext(NonCancellable) { it.close() } }
            Store.setProgress(app, "")
            lock.unlock()
        }
    }

    private fun finalizeDay(
        app: Context,
        parts: List<Part>,
        readings: Map<String, Reading>,
        history: MutableMap<String, MutableList<Pt>>,
        today: String,
        sendReport: Boolean
    ) {
        val alerts = ArrayList<String>()
        for (p in parts) {
            if (p.bought != null) continue
            val price = readings[p.name].todayPrice(today) ?: continue
            alerts.addAll(Logic.evaluate(p, price, Logic.past(history, p.name, today)))
        }
        val report = Logic.report(parts, readings, history, today, alerts, Store.goal(app))
        for (p in parts) {
            if (p.bought != null) continue
            val price = readings[p.name].todayPrice(today) ?: continue
            Logic.record(history, p.name, today, price)
        }
        Store.saveHistory(app, history)
        if (sendReport) Notifier.report(app, report.title, report.body)
    }

    /** Rings for watched parts at an alarm-worthy price; stays quiet once you silenced it unless it drops further. */
    private fun checkDeals(
        app: Context,
        parts: List<Part>,
        readings: Map<String, Reading>,
        history: Map<String, List<Pt>>,
        today: String
    ) {
        val prices = HashMap<String, Double>()
        for ((n, r) in readings) {
            val p = r.price
            if (p != null) prices[n] = p
        }
        val goal = Store.goal(app)
        val acks = Store.acks(app)
        val active = LinkedHashSet<String>()
        for (p in parts) {
            if (!p.buying || p.bought != null) continue
            if (p.goalPart && Logic.gpuBought(parts)) continue
            val r = readings[p.name]
            if (r?.stock == "out" || r?.stock == "nobuy") continue // cannot be bought now: no ring
            val price = r.todayPrice(today) ?: continue
            val reasons = Logic.spamReasons(parts, p, price, r?.list, Logic.past(history, p.name, today), prices, history, goal)
            if (reasons.isEmpty()) continue
            active.add(p.name)
            val ack = acks[p.name]
            if (ack == null || price < ack - 0.5) Notifier.ring(app, p, price, reasons, Logic.displayName(p, r))
        }
        val ended = Store.deals(app) - active
        if (ended.isNotEmpty()) {
            Notifier.report(app, "Deal ended", ended.joinToString("\n") { it.replaceFirst(" - ", " · ") })
        }
        Store.setDeals(app, active)
        Store.pruneAcks(app, active)
    }
}
