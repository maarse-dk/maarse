package dk.maarse.app

/**
 * Keeps a live spectrum sweep going across a dropped link. The radio forgets the sweep command when the link drops, so
 * the page has to send it again once the link is back; until then it says "Reconnecting…" instead of "Measuring…".
 *
 * One instance per Spectrum page. Call [step] whenever `live`, the link or the band changes; it says what to do.
 */
class SweepResume {
    /** What the page does now: [send] the sweep command (and [clear] the old picture first), [stop] the sweep, or only show [reconnecting]. */
    data class Step(val send: Boolean = false, val clear: Boolean = false, val stop: Boolean = false, val reconnecting: Boolean = false)

    private var sentBand: SpectrumRange.Band? = null // the band sent on the current link; null = nothing sent on it
    private var session = false // a live run is on (the picture belongs to it)

    /** Tells the page whether to send, clear, stop or only show that it is reconnecting. */
    fun step(live: Boolean, linkUp: Boolean, band: SpectrumRange.Band): Step {
        if (!live) { session = false; sentBand = null; return Step(stop = true) }
        if (!linkUp) { sentBand = null; return Step(reconnecting = true) }
        val sent = sentBand
        if (sent == band) return Step()
        // A new run or a new range starts with an empty picture; sending again after a lost link keeps what was drawn.
        val clear = !session || sent != null
        sentBand = band; session = true
        return Step(send = true, clear = clear)
    }
}
