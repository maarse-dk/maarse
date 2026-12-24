package dk.maarse.app

import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.roundToInt

/**
 * The rules of antenna aiming, range walk and fox hunt: plain code, so it can be tested without a radio. The web
 * client has the same (the signal-tools block in maarse-client/index.html).
 *
 * A repeater or anchor is asked with a scan (heard in direct reach only, never passed on); any other radio with a direct
 * probe (a trace route with no way in it: only that radio answers it, nobody passes it on, and no route is searched for).
 * A scan goes out about every 10 s (the node refuses more), on a walk at most every 15 s and only after moving, so
 * that a repeater's budget of answers (30 saved up, one more every 15 s) is not used up. docs/user/signal-tools.md.
 */
object SignalRules {
    const val EVERY_MS = 10_500L
    const val WAIT_MS = 9_000L
    /** `via` of a trace route that goes straight to the radio. */
    const val DIRECT = 3
    const val RETRY_MS = 5_000L
    const val LIMIT_MS = 600_000L
    const val WALK_EVERY_MS = 15_000L
    const val WALK_MOVE_M = 30.0
    const val WALK_LIMIT_MS = 7_200_000L
    /** The spreading factor assumed until the radio says its own. */
    const val SF = 9

    /** The two live tools: antenna aiming and fox hunt. */
    enum class Kind { AIM, FOX }
    /** How a radio is asked: a scan or a direct trace route. */
    enum class Method { SCAN, TRACE }
    /** Whether a meter runs, ran out of time or failed. */
    enum class Phase { RUN, TIME_UP, ERROR }
    /** How a reading compares with the one before. */
    enum class Trend(val words: String) { FIRST("First reading"), WARMER("Warmer"), COLDER("Colder"), SAME("About the same"), NONE("No answer") }
    /** The colour of a range walk dot and its name in saved and exported data. */
    enum class Dot(val wire: String) { GREEN("green"), YELLOW("yellow"), RED("red") }

    /** The weakest signal a spreading factor can still be read at (dB), as in maarse-core/src/router.rs. */
    fun floor(sf: Int) = when (sf) {
        5, 6 -> -5; 7 -> -8; 8 -> -10; 9 -> -13; 10 -> -15; 11 -> -18
        else -> if (sf >= 12) -20 else -13
    }

    /** Clamps to 0 to 1. */
    private fun part(v: Double) = v.coerceIn(0.0, 1.0)

    /** The signal as percent of the way from the spreading factor's floor to 10 dB SNR. */
    fun percent(snr: Int, sf: Int): Int = floor(sf).let { (100 * part((snr - it).toDouble() / (10 - it))).roundToInt() }

    /** The word for a signal percentage. */
    fun word(pct: Int) = when {
        pct >= 70 -> "Very good"
        pct >= 45 -> "Good"
        pct >= 22 -> "Weak"
        else -> "Very weak"
    }

    /** For finding a radio the meter must keep rising close by, where the SNR no longer does: the strength in dBm takes over. */
    fun nearPercent(snr: Int, rssi: Int, sf: Int): Int {
        val f = floor(sf)
        if (snr < 5) return (60 * part((snr - f).toDouble() / (5 - f))).roundToInt()
        return (60 + 40 * part(if (rssi != 0) (rssi + 95) / 55.0 else (snr - 5) / 8.0)).roundToInt()
    }

    /** Milliseconds between beeps: shorter the stronger the signal. */
    fun beepMs(pct: Int) = 1600L - 14L * pct

    /** Whether the signal grew, fell or stayed since the reading before; a change under 6 points counts as the same. */
    fun trend(before: Int?, now: Int) = when {
        before == null -> Trend.FIRST
        now - before >= 6 -> Trend.WARMER
        before - now >= 6 -> Trend.COLDER
        else -> Trend.SAME
    }

    /** Metres between two positions. */
    fun metres(a: CarMap.Geo, b: CarMap.Geo) = PingTest.distanceM(a.lat, a.lon, b.lat, b.lon)

    /** A distance in metres or kilometres for the screen. */
    fun distanceText(m: Double) = if (m < 1000) "${m.roundToInt()} m" else "${"%.1f".format(java.util.Locale.ROOT, m / 1000)} km"

    /** One measured signal: percent, SNR both ways, RSSI and when. */
    data class Reading(val pct: Int, val down: Int, val up: Int?, val rssi: Int, val at: Long)

    /** What to send now. */
    sealed class Send {
        /** Send a scan, with an alias when it is for a range walk. */
        data class Scan(val alias: String?) : Send()
        /** Send a trace route over the given way. */
        data class Trace(val via: Int) : Send()
    }

    /** A question that is out: when, from where and whether the radio said it sent it. */
    private class Asked(val at: Long, val pos: CarMap.Geo? = null) {
        var done = false
        var sent: Boolean? = null
    }

    /** A live meter for one radio (antenna aiming and fox hunt). [tick] says what to send, the on…() calls take what came back. */
    class Meter(val kind: Kind, val target: String, val method: Method, val startedAt: Long) {
        var phase = Phase.RUN; private set
        var nextAt = startedAt; private set
        private var asked: Asked? = null
        var reading: Reading? = null; private set
        var best: Int? = null; private set
        var trend = Trend.FIRST; private set
        var misses = 0; private set
        var asks = 0; private set
        var answers = 0; private set
        var sf = SF; private set
        var mute = false; private set
        var refused = false; private set
        var error = ""; private set

        val live get() = phase == Phase.RUN

        /** Records an answer as the latest reading and updates trend and best. */
        private fun take(down: Int, up: Int?, rssi: Int, at: Long) {
            asked?.done = true
            answers++; misses = 0; mute = false
            val pct = if (kind == Kind.FOX) nearPercent(down, rssi, sf) else percent(if (up == null) down else minOf(down, up), sf)
            trend = trend(reading?.pct, pct)
            reading = Reading(pct, down, up, rssi, at)
            if (up != null && pct > (best ?: -1)) best = pct
        }

        /** What the list of repeaters just measured counts as the first reading, so no second question is needed for it. */
        fun seed(down: Int, up: Int?, rssi: Int, askedAt: Long) {
            asked = Asked(askedAt)
            take(down, up, rssi, askedAt)
            nextAt = askedAt + EVERY_MS
        }

        /** What the meter should send now; closes an unanswered question and stops at the time limit. */
        fun tick(now: Long): Send? {
            if (!live) return null
            if (now - startedAt >= LIMIT_MS) { phase = Phase.TIME_UP; return null }
            val a = asked
            if (a != null && !a.done) {
                if (now - a.at < WAIT_MS) return null
                a.done = true
                // The node did not even say it asked.
                if (method == Method.SCAN && a.sent == null) mute = true else { misses++; trend = Trend.NONE }
            }
            if (now < nextAt) return null
            asked = Asked(now)
            nextAt = now + EVERY_MS
            asks++
            return if (method == Method.SCAN) Send.Scan(null) else Send.Trace(DIRECT)
        }

        /** The radio acknowledged the scan; a refusal is retried sooner. */
        fun onScanStarted(sent: Boolean, now: Long, radioSf: Int?) {
            radioSf?.let { sf = it }
            val a = asked ?: return
            if (method != Method.SCAN || a.done) return
            a.sent = sent; mute = false; refused = !sent
            if (!sent) { a.done = true; nextAt = now + RETRY_MS }
        }

        /** Takes a scan answer from the target that arrived in time. */
        fun onAnswer(addr: String, snr: Int, up: Int?, rssi: Int, now: Long) {
            val a = asked ?: return
            if (method != Method.SCAN || addr != target || !live || now - a.at > WAIT_MS) return
            take(snr, up, rssi, now)
        }

        /** Takes a direct trace answer as a reading; an answer through another radio is ignored. */
        fun onTrace(path: List<Int>, out: List<Int>, back: List<Int>, now: Long) {
            // A way through another radio says nothing about where this one is.
            if (asked == null || !live || path.isNotEmpty() || out.isEmpty() || back.isEmpty()) return
            take(back.last(), out.last(), 0, now)
        }

        /** Stops the meter with the error text. */
        fun onError(text: String) {
            phase = Phase.ERROR; error = text; asked?.done = true
        }
    }

    /** One place of a range walk and how the signal was there. */
    data class WalkDot(val lat: Double, val lon: Double, val at: Long, val q: Dot, val snr: Int?, val up: Int?, val rssi: Int?) {
        val geo get() = CarMap.Geo(lat, lon)
    }

    /** A range walk: a dot for every place where the repeater was asked, green, yellow or red. */
    class Walk(val target: String, val alias: String, val startedAt: Long, dots: List<WalkDot> = emptyList()) {
        var running = true; private set
        var timeUp = false; private set
        private var nextAt = startedAt
        private var asked: Asked? = null
        private var last: CarMap.Geo? = null
        var dots = dots; private set
        var sf = SF; private set
        var mute = false; private set

        /** Ends the walk. */
        fun stop() { running = false }

        /** Adds a dot at the place a question was asked from. */
        private fun dot(q: Dot, a: Asked, snr: Int? = null, up: Int? = null, rssi: Int? = null) {
            val p = a.pos ?: return
            dots = dots + WalkDot(p.lat, p.lon, a.at, q, snr, up, rssi)
        }

        /** What the walk should send at this position; marks an unanswered question and stops at the time limit. */
        fun tick(now: Long, pos: CarMap.Geo?): Send? {
            if (!running) return null
            val a = asked
            if (a != null && !a.done) {
                if (now - a.at < WAIT_MS) return null
                if (a.sent == true) dot(Dot.RED, a) else mute = true
                a.done = true
            }
            if (now - startedAt >= WALK_LIMIT_MS) { running = false; timeUp = true; return null }
            if (pos == null || now < nextAt) return null
            last?.let { if (metres(it, pos) < WALK_MOVE_M) return null }
            asked = Asked(now, pos)
            nextAt = now + WALK_EVERY_MS
            return Send.Scan(alias)
        }

        /** The radio acknowledged the scan of the walk; a refusal is retried sooner. */
        fun onScanStarted(sent: Boolean, now: Long, radioSf: Int?) {
            radioSf?.let { sf = it }
            val a = asked ?: return
            if (a.done) return
            a.sent = sent; mute = false
            if (sent) last = a.pos else { a.done = true; nextAt = now + RETRY_MS }
        }

        /** Adds a green or yellow dot for an answer from the repeater. */
        fun onAnswer(addr: String, snr: Int, up: Int?, rssi: Int, now: Long) {
            val a = asked ?: return
            if (addr != target || !running || a.done || now - a.at > WAIT_MS) return
            // Green only when both directions are comfortably readable.
            val q = if (up != null && minOf(snr, up) >= floor(sf) + 5) Dot.GREEN else Dot.YELLOW
            dot(q, a, snr, up, rssi.takeIf { it != 0 })
            last = a.pos; a.done = true; mute = false
        }
    }

    /** Dot counts of a walk and how far the furthest green one is. */
    data class Summary(val green: Int, val yellow: Int, val red: Int, val farM: Double?, val fromRepeater: Boolean)

    /** Counts, and the furthest green dot: from the repeater when it shares its position, otherwise from the first dot. */
    fun summary(dots: List<WalkDot>, repeater: CarMap.Geo?): Summary {
        val base = repeater ?: dots.firstOrNull()?.geo
        return Summary(
            dots.count { it.q == Dot.GREEN }, dots.count { it.q == Dot.YELLOW }, dots.count { it.q == Dot.RED },
            base?.let { b -> dots.filter { it.q == Dot.GREEN }.maxOfOrNull { metres(b, it.geo) } }, repeater != null,
        )
    }

    /** The walk as CSV, the same columns as the web client. */
    fun csv(target: String, dots: List<WalkDot>): String {
        val iso = java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", java.util.Locale.ROOT).apply { timeZone = java.util.TimeZone.getTimeZone("UTC") }
        val rows = dots.map {
            listOf(iso.format(java.util.Date(it.at)), target, it.lat, it.lon, it.q.wire, it.snr ?: "", it.up ?: "", it.rssi ?: "").joinToString(",")
        }
        return (listOf("time_iso,repeater,lat,lon,result,we_hear_it_snr_db,it_hears_us_snr_db,rssi_dbm") + rows).joinToString("\n") + "\n"
    }

    /** One saved range walk. */
    data class Saved(val at: Long, val target: String, val name: String, val dots: List<WalkDot>)

    /** The saved walks as the text kept on the phone. */
    fun savedJson(walks: List<Saved>): String = JSONArray().apply {
        for (w in walks) put(JSONObject().put("at", w.at).put("target", w.target).put("name", w.name).put("dots", JSONArray().apply {
            for (d in w.dots) put(JSONObject().put("lat", d.lat).put("lon", d.lon).put("at", d.at).put("q", d.q.wire)
                .put("snr", d.snr ?: JSONObject.NULL).put("up", d.up ?: JSONObject.NULL).put("rssi", d.rssi ?: JSONObject.NULL))
        }))
    }.toString()

    /** The saved walks from their text; empty when it cannot be read. */
    fun parseSaved(text: String): List<Saved> = runCatching {
        val all = JSONArray(text)
        (0 until all.length()).map { i ->
            val w = all.getJSONObject(i)
            val dots = w.getJSONArray("dots")
            Saved(w.getLong("at"), w.getString("target"), w.getString("name"), (0 until dots.length()).map { j ->
                val d = dots.getJSONObject(j)
                /** The integer at key `k`, or null when it is JSON null or missing. */
                fun int(k: String) = if (d.isNull(k)) null else d.getInt(k)
                WalkDot(d.getDouble("lat"), d.getDouble("lon"), d.getLong("at"), Dot.entries.first { it.wire == d.getString("q") }, int("snr"), int("up"), int("rssi"))
            })
        }
    }.getOrDefault(emptyList())
}
