package dk.maarse.app

import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** The spectrum recordings (`.msr` files, see [SweepRec]) kept in the app's own folder. */
object SweepStore {
    /** One recording file in the list. */
    class Item(val file: File) {
        val name: String get() = file.nameWithoutExtension
        val at: Long get() = file.lastModified()
        val id: String get() = file.name
    }

    private lateinit var dir: File
    val items = MutableStateFlow<List<Item>>(emptyList())
    /** The recording the Recordings page opens (set when a recording has just been saved). */
    val open = MutableStateFlow<String?>(null)

    /** Sets the recordings folder, loads the chosen range and lists the files. */
    fun init(ctx: Context) {
        dir = File(ctx.applicationContext.filesDir, "recordings").also { it.mkdirs() }
        SpectrumRange.init(ctx)
        refresh()
    }

    /** Lists the recording files again, newest first. */
    fun refresh() {
        items.value = (dir.listFiles { f -> f.extension == "msr" } ?: emptyArray()).map { Item(it) }.sortedByDescending { it.at }
    }

    /** Saves a recording under a name (characters a file name cannot hold are replaced). Returns the item. */
    fun save(name: String, bytes: ByteArray): Item {
        val safe = name.replace(Regex("[^\\w .-]+"), "-").trim().ifEmpty { "Spectrum" }
        var f = File(dir, "$safe.msr")
        var n = 2
        while (f.exists()) f = File(dir, "$safe ($n).msr").also { n++ }
        f.writeBytes(bytes)
        refresh()
        return Item(f)
    }

    /** The bytes of a recording file. */
    fun read(item: Item): ByteArray = item.file.readBytes()

    /** Keeps a recording that came in a chat: the saved copy if the same bytes are already here, else a new one. */
    fun saveOnce(name: String, bytes: ByteArray): Item =
        items.value.firstOrNull { it.file.length() == bytes.size.toLong() && it.file.readBytes().contentEquals(bytes) } ?: save(name, bytes)

    /** Removes a recording file. */
    fun delete(item: Item) { item.file.delete(); refresh() }
}

/**
 * A recording being made from the live sweeps (Experimental > Spectrum > Record). The radio ends a run of sweeps after
 * 2 minutes by itself, so this stops and starts it again every 105 s; the gap is a fraction of a second.
 * Leaving the Spectrum page cancels it. The radio hears no messages while it sweeps.
 */
object SweepRecording {
    private const val RESTART_MS = 105_000L

    /** The recording being made: its recorder, start time, length, band and number of masked sweeps. */
    class Active(val rec: SweepRec.Recorder, val t0: Long, val durationS: Int, val band: SpectrumRange.Band) { @Volatile var masked = 0 }

    val active = MutableStateFlow<Active?>(null)
    val elapsedMs = MutableStateFlow(0L)
    val message = MutableStateFlow("")
    /** Set when a recording has just been saved, so the page can offer to open it. */
    val saved = MutableStateFlow<SweepStore.Item?>(null)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var job: Job? = null

    /** Asks the radio to sweep a band until told to stop. */
    private fun startSweeps(b: SpectrumRange.Band) = Node.send(Cmd.sweep(b.startKhz, b.stepKhz, b.count, 255))
    /** Stops the radio's sweeps. */
    private fun stopSweeps() = Node.send(Cmd.sweep(0, 0, 0, 0))

    /** Starts a new recording of the current band for `durationS` seconds, restarting the sweeps as needed. */
    fun start(durationS: Int) {
        cancel()
        message.value = ""; saved.value = null
        Node.send(Cmd.sweep(0, 0, 0, 0))
        Node.clearSweeps()
        val b = SpectrumRange.current()
        val a = Active(SweepRec.Recorder(SweepRec.Config(b.startKhz, b.stepKhz, durationS, 100, 6)), System.currentTimeMillis(), durationS, b)
        active.value = a
        elapsedMs.value = 0
        startSweeps(b)
        job = scope.launch {
            var nextRestart = RESTART_MS
            while (active.value === a) {
                delay(500)
                val el = System.currentTimeMillis() - a.t0
                elapsedMs.value = el
                if (el >= durationS * 1000L) { finish(); break }
                if (el >= nextRestart) {
                    nextRestart += RESTART_MS
                    stopSweeps(); delay(300)
                    if (active.value === a) startSweeps(b)
                }
            }
        }
    }

    /** Called for every sweep event. */
    fun onSweep(ev: Ev.Sweep) {
        val a = active.value ?: return
        if (ev.startKhz != a.band.startKhz || ev.stepKhz != a.band.stepKhz) return
        val over = SweepRec.isOverload(ev.rssi)
        if (over) a.masked++
        a.rec.push(System.currentTimeMillis() - a.t0, ev.rssi, over)
    }

    /** Ends the recording and saves it, or says that no sweeps arrived. */
    fun finish() {
        val a = active.value ?: return
        job?.cancel(); active.value = null
        stopSweeps()
        if (a.rec.sweeps == 0) { message.value = "No sweeps arrived. Is a radio connected?"; return }
        val bytes = a.rec.finish()
        val name = "Spectrum " + SimpleDateFormat("yyyy-MM-dd HH-mm", Locale.US).format(Date(a.t0))
        val item = SweepStore.save(name, bytes)
        SweepStore.open.value = item.id
        saved.value = item
        message.value = "Saved ${item.name} (${bytes.size} bytes)."
    }

    /** Drops the recording without saving it. */
    fun cancel() {
        if (active.value == null) return
        job?.cancel(); active.value = null; stopSweeps()
    }
}

/**
 * A spectrum recording made by a radio itself: the radio connected to this phone, or a repeater reached over LoRa
 * (Experimental > Recordings > Record on a radio). The radio records on its own, then sends the finished file back
 * (about 1 KB); it arrives as an incoming file with [MIME] and is saved in [SweepStore]. A radio hears no messages for
 * about 100 ms at each sweep, so by default it sweeps once every 2 s.
 */
object RadioRec {
    const val MIME = "application/x-maarse-msr"

    /** "" = the radio connected to this phone, else the address of a node (it must have us as an administrator). */
    val target = MutableStateFlow("")
    val state = MutableStateFlow<Ev.SweepRecState?>(null)
    val message = MutableStateFlow("")
    /** Counts up each time a recording should be put on screen; the app shell opens Recordings when it changes. */
    val showRequest = MutableStateFlow(0)
    /** True from "Record on a radio" until the file arrives: only then does an incoming recording skip the chat. */
    @Volatile var waiting = false
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var poll: Job? = null

    /** Is this MSR file one we asked a radio for (so it goes to Recordings), not one a person sent in a chat? */
    fun expecting(mime: String) = waiting && mime == MIME

    /** Sends a command to the chosen radio, as a remote command when it is another node. */
    private fun send(inner: ByteArray) {
        val to = target.value
        Node.send(if (to.isEmpty()) inner else Cmd.remote(Node.req(), to, inner))
    }

    /** The radio sweeps back to back, 10 a second, and hears and sends nothing until it is done (`durationS` at most 600). */
    fun start(durationS: Int) {
        state.value = null
        waiting = true
        message.value = if (target.value.isEmpty()) "Asked the radio…" else "Asked ${Node.label(target.value)}. Waiting for its reply over LoRa…"
        val b = SpectrumRange.current(target.value)
        send(Cmd.sweepRecStart(b.startKhz, b.stepKhz, durationS, 0, 6))
        watch()
    }

    /** Tells the radio to stop recording. */
    fun stop() {
        poll?.cancel()
        waiting = false
        send(Cmd.sweepRecStop())
        state.value = null
        message.value = "Stopped."
    }

    /** While it records, ask now and then how it goes (over LoRa each question costs airtime, so not often). */
    private fun watch() {
        poll?.cancel()
        poll = scope.launch {
            repeat(2000) {
                delay(if (target.value.isEmpty()) 5_000 else 30_000)
                val s = state.value
                if (s == null || s.state != 1) return@launch
                send(Cmd.sweepRecStatus())
            }
        }
    }

    /** Takes a status report from the chosen radio. */
    fun onState(from: String, ev: Ev.SweepRecState) {
        if (from != target.value) return
        state.value = ev
        message.value = ""
        if (ev.state == 1) watch()
    }

    /** Saves a recording file that arrived from a radio and shows it; an unreadable one is ignored. */
    fun received(from: String, bytes: ByteArray) {
        if (runCatching { SweepRec.parse(bytes) }.isFailure) return
        val who = if (target.value.isEmpty()) "radio" else Node.label(from)
        val name = "Spectrum $who " + SimpleDateFormat("yyyy-MM-dd HH-mm", Locale.US).format(Date())
        val item = SweepStore.save(name, bytes)
        SweepStore.open.value = item.id
        waiting = false
        poll?.cancel()
        state.value = null
        message.value = "Received ${item.name} (${bytes.size} bytes)."
        showRequest.value++
    }

    /** "View scan" on a recording file in a chat: keep a copy (once) and open it in Recordings. Returns false if unreadable. */
    fun view(name: String, bytes: ByteArray): Boolean {
        if (runCatching { SweepRec.parse(bytes) }.isFailure) return false
        SweepStore.open.value = SweepStore.saveOnce(name, bytes).id
        showRequest.value++
        return true
    }

    /** Notes that the recording file did not arrive. */
    fun failed(why: String) {
        waiting = false
        message.value = "The file did not arrive ($why)."
    }
}
