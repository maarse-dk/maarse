package dk.maarse.app

import kotlinx.coroutines.flow.MutableStateFlow
import org.json.JSONObject

/**
 * Which repeaters this device controls, learned from their answers. Nothing here is a claim of ownership.
 *
 * A Må:rse repeater has no owner record: it keeps a list of up to four administrator devices and obeys a signed request
 * from one of them. The app cannot read another repeater's list, so it remembers what the repeater answered: an answer
 * to a management request (status, radio, neighbours, settings) means this device is on the list; the answer "not an
 * administrator" means it is not. A MeshCore repeater uses passwords: an administrator login gives control, a guest
 * login only shows its status. The record is kept on this device only; [forget] removes it.
 *
 * Keys: a Må:rse address (32 hex digits) or "mc:" + a MeshCore public key. The same rules as the PC client
 * (the repeater access code in maarse-client/index.html).
 */
object RepeaterAccess {
    /** What the last answer of a repeater says about this device's access. */
    enum class State { CONTROL, GUEST, REFUSED, UNKNOWN }

    /**
     * [ok]: last answer as administrator (millis), [no]: last refusal, [guest]: last MeshCore login was a guest login.
     * [noise] (estimated noise floor, dBm), [rssi] and [snr] of the last packet it received, measured at [sigAt]: the last
     * values the repeater reported, kept so they are shown with their age (nothing is fetched by itself: airtime).
     */
    data class Record(val ok: Long = 0, val no: Long = 0, val guest: Long = 0,
                      val noise: Int? = null, val rssi: Int? = null, val snr: Int? = null, val sigAt: Long = 0,
                      /** Its name when last seen, so My repeaters can list it while it is not heard. */
                      val name: String? = null)

    val records = MutableStateFlow<Map<String, Record>>(emptyMap())
    private var loaded = false

    /** What the newest answer says. */
    fun stateOf(r: Record?): State = when {
        r == null -> State.UNKNOWN
        r.ok > 0 && r.ok >= r.no && r.ok >= r.guest -> State.CONTROL
        r.guest > 0 && r.guest >= r.no -> State.GUEST
        r.no > 0 -> State.REFUSED
        else -> State.UNKNOWN
    }

    /** The access state of one repeater, reading the stored records on first use. */
    fun state(key: String): State { load(); return stateOf(records.value[key]) }
    /** The stored record of one repeater, or null. */
    fun record(key: String): Record? { load(); return records.value[key] }
    /** Every record, read from the settings on first use. */
    fun all(): Map<String, Record> { load(); return records.value }
    /** The record key of a MeshCore repeater. */
    fun mcKey(key: String) = "mc:$key"

    /** A reply that came back from another node over remote control (`Ev.RemoteReply`). */
    fun onReply(from: String, inner: Ev?) {
        when (inner) {
            is Ev.Error -> if (inner.text.contains("not an administrator", ignoreCase = true)) mark(from, no = true)
            is Ev.Stats -> { mark(from, no = false); val m = inner.items.toMap(); onSignal(from, m[80], m[34], m[35]) }
            is Ev.Neighbors, is Ev.Radio, is Ev.Name, is Ev.Regions, is Ev.Sharing, is Ev.Site, is Ev.BleName, is Ev.BlePin -> mark(from, no = false)
            else -> {}
        }
    }

    /** The answer of a MeshCore repeater to a login: 1 administrator, 2 guest, 3 refused. */
    fun onMcLogin(key: String, kind: Int) {
        val now = System.currentTimeMillis()
        update(mcKey(key)) { when (kind) { 1 -> it.copy(ok = now); 2 -> it.copy(guest = now); 3 -> it.copy(no = now); else -> it } }
    }

    /** Signal values a repeater reported (Må:rse stats 80, 34, 35; MeshCore noise_floor, last_rssi, last_snr). */
    fun onSignal(key: String, noise: Int?, rssi: Int?, snr: Int?) {
        if (noise == null && rssi == null && snr == null) return
        val now = System.currentTimeMillis()
        update(key) { it.copy(noise = noise ?: it.noise, rssi = rssi ?: it.rssi, snr = snr ?: it.snr, sigAt = now) }
    }

    /** Removes a repeater's record. */
    fun forget(key: String) { load(); records.value = records.value - key; save() }

    /** Puts a record back (Undo after [forget]). */
    fun restore(key: String, r: Record) { load(); records.value = records.value + (key to r); save() }

    /** Notes that a repeater accepted or refused a management request just now. */
    private fun mark(addr: String, no: Boolean) {
        val now = System.currentTimeMillis()
        update(addr) { if (no) it.copy(no = now) else it.copy(ok = now) }
    }

    /** Changes one record, keeps the repeater's latest name in it and saves. */
    private fun update(key: String, change: (Record) -> Record) {
        load()
        val old = records.value[key] ?: Record()
        val name = if (key.startsWith("mc:")) Node.meshcoreAccess.value.nodes.find { it.key == key.removePrefix("mc:") }?.name
            else Node.nodes.value[key]?.name
        records.value = records.value + (key to change(old).let { r -> name?.takeIf { it.isNotBlank() }?.let { r.copy(name = it) } ?: r })
        save()
    }

    /** Reads the stored records the first time they are needed. */
    private fun load() {
        if (loaded) return
        loaded = true
        val text = runCatching { Node.prefs.repeaterAccess }.getOrNull() ?: return
        records.value = decode(text)
    }

    /** Stores the records in the settings; a failure is ignored. */
    private fun save() { runCatching { Node.prefs.repeaterAccess = encode(records.value) } }

    /** The records as the JSON text kept in the settings. */
    fun encode(m: Map<String, Record>): String = JSONObject().apply {
        for ((k, r) in m) put(k, JSONObject().put("ok", r.ok).put("no", r.no).put("guest", r.guest).put("sigAt", r.sigAt).apply {
            r.noise?.let { put("noise", it) }; r.rssi?.let { put("rssi", it) }; r.snr?.let { put("snr", it) }; r.name?.let { put("name", it) }
        })
    }.toString()

    /** The records from the stored JSON text; empty when it cannot be read. */
    fun decode(text: String): Map<String, Record> = runCatching {
        val o = JSONObject(text)
        /** The integer field `n`, or null when the object has none. */
        fun JSONObject.int(n: String): Int? = if (has(n)) optInt(n) else null
        o.keys().asSequence().associateWith { k -> o.getJSONObject(k).let { Record(it.optLong("ok"), it.optLong("no"), it.optLong("guest"), it.int("noise"), it.int("rssi"), it.int("snr"), it.optLong("sigAt"), it.optString("name").ifEmpty { null }) } }
    }.getOrDefault(emptyMap())
}
