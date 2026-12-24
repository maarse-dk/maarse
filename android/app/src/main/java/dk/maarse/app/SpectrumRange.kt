package dk.maarse.app

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlin.math.max
import kotlin.math.min

/**
 * The range of a spectrum scan. The radio says what it can tune to (`SpectrumInfo`); a sweep is always 64 steps.
 * The rules are the web client's (`XR` in maarse-client/index.html); the sweep times are a port of
 * `maarse-core/src/spectrum.rs`. All frequencies are in kHz.
 */
object SpectrumRange {
    const val BINS = 64
    const val MIN_SPAN = 1000L

    /** What the radio can tune to and the band it is made for, in kHz. */
    data class Limits(val min: Long, val max: Long, val designLo: Long, val designHi: Long)
    /** A chosen range in kHz. */
    data class Range(val lo: Long, val hi: Long)
    /** The sweep sent to the radio: first frequency, step and number of steps. */
    data class Band(val startKhz: Long, val stepKhz: Int, val count: Int) {
        val endKhz get() = startKhz + stepKhz.toLong() * count
    }

    /** The normal band, used when no range is chosen or the radio has not said what it can scan. */
    val DEFAULT = Band(863_000, 110, BINS)
    val DEFAULT_RANGE = Range(863_000, 870_000)

    /** A range inside the radio's limits and at least 1 MHz wide. `movedHi`: the upper end was changed, so it wins. */
    fun clamp(l: Limits, lo: Long, hi: Long, movedHi: Boolean = false): Range {
        var a = min(l.max - MIN_SPAN, max(l.min, lo))
        var b = min(l.max, max(l.min + MIN_SPAN, hi))
        if (b - a < MIN_SPAN) {
            if (movedHi) a = max(l.min, b - MIN_SPAN)
            b = max(b, a + MIN_SPAN)
            a = min(a, b - MIN_SPAN)
        }
        return Range(a, b)
    }

    /** The sweep for a chosen range inside the radio's limits; the normal band when either is unknown. */
    fun band(l: Limits?, r: Range?): Band {
        if (l == null || r == null) return DEFAULT
        val c = clamp(l, r.lo, r.hi)
        val step = max(1L, (c.hi - c.lo + BINS - 1) / BINS)
        return Band(min(c.lo, l.max - step * (BINS - 1)), step.toInt(), BINS)
    }

    /** Partly outside the band the radio and its antenna are made for. */
    fun outside(l: Limits, b: Band) = b.startKhz < l.designLo || b.startKhz + b.stepKhz.toLong() * (b.count - 1) > l.designHi

    /** The image calibration code of the block a frequency is in. */
    private fun imageCal(khz: Long): Long = when (khz) {
        in 430_000L..440_000L -> 0x6b6f
        in 470_000L..510_000L -> 0x7581
        in 779_000L..787_000L -> 0xc1c5
        in 863_000L..870_000L -> 0xd7db
        in 902_000L..928_000L -> 0xe1e9
        else -> min(47L, khz / 20_000) * 1285 + 5 // both bytes of the block
    }

    /** About how long one sweep takes, in milliseconds. */
    fun estimateMs(l: Limits?, b: Band): Long {
        val top = l?.max ?: 960_000
        val plain = b.stepKhz <= 250 && b.startKhz >= (l?.designLo ?: 863_000) && b.startKhz + b.stepKhz.toLong() * (b.count - 1) <= (l?.designHi ?: 928_000)
        val per = if (plain) 1 else max(1, (b.stepKhz + 499) / 500)
        var arms = 0L
        var moves = 0L
        var cals = 0L
        var armed = 0L
        var cal = -1L
        for (i in 0 until b.count * per) {
            val khz = min(top, b.startKhz + (i / per).toLong() * b.stepKhz + (i % per).toLong() * b.stepKhz / per)
            var arm = i == 0
            if (!plain) {
                val want = imageCal(khz)
                if (want != cal) { cal = want; cals++; arm = true }
                if (khz - armed >= 4000) arm = true
            }
            if (arm) { armed = khz; arms++ } else moves++
        }
        return arms * 13 + moves * 1500 / 1000 + cals * 4
    }

    /** "863.0" style without needless decimals: 863, 869.525. */
    fun mhz(khz: Long): String = java.math.BigDecimal.valueOf(khz, 3).stripTrailingZeros().toPlainString()

    /** A typed frequency in MHz (comma or point) as kHz. */
    fun parseMhz(text: String): Long? = text.trim().replace(',', '.').toDoubleOrNull()?.takeIf { it > 0 && it < 100_000 }?.let { Math.round(it * 1000) }

    // ---------- what the radios have said, and what the person chose ----------

    /** Limits per radio: "" = the one connected to this phone, else a node's address. */
    val limits = MutableStateFlow<Map<String, Limits>>(emptyMap())
    /** null = the normal band. */
    val range = MutableStateFlow<Range?>(null)
    private var prefs: SharedPreferences? = null

    /** Reads the chosen range from the preferences. */
    fun init(ctx: Context) {
        val p = ctx.applicationContext.getSharedPreferences("spectrum", Context.MODE_PRIVATE)
        prefs = p
        range.value = if (p.contains("lo")) Range(p.getLong("lo", 0), p.getLong("hi", 0)) else null
    }

    /** Sets and remembers the range; null goes back to the normal band. */
    fun choose(r: Range?) {
        range.value = r
        prefs?.edit()?.apply { if (r == null) { remove("lo"); remove("hi") } else { putLong("lo", r.lo); putLong("hi", r.hi) } }?.apply()
    }

    /** Keeps the limits a radio reported. */
    fun onLimits(who: String, ev: Ev.SpectrumInfo) = limits.update { it + (who to Limits(ev.min, ev.max, ev.designLo, ev.designHi)) }

    /** Asks a radio what it can scan: our own when `who` is empty, else that node by remote command. */
    fun ask(who: String) {
        val inner = Cmd.spectrumInfo()
        Node.send(if (who.isEmpty()) inner else Cmd.remote(Node.req(), who, inner))
    }

    /** The sweep to use for a radio with the chosen range. */
    fun current(who: String = "") = band(limits.value[who], range.value)
}
