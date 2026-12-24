package dk.maarse.app

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream

/**
 * The map of Denmark kept on this phone: the person chooses whether to download it. The same files and the
 * same checks as on the host (docs/map.md).
 */
object OfflineMap {
    /** The map file on this phone. */
    data class Installed(val level: String, val bytes: Long, val build: String, val maxZoom: Int)
    /** A download that is running. */
    data class Download(val level: String, val received: Long, val total: Long, val verifying: Boolean = false, val waitingWifi: Boolean = false)
    /** What the map screen shows. */
    data class State(
        val installed: Installed? = null,
        val files: List<MapTiles.MapFile> = emptyList(),
        val download: Download? = null,
        val checking: Boolean = false,
        val onlineOn: Boolean = true,
        val error: String = "",
    )

    val state = MutableStateFlow(State())

    private lateinit var app: Context
    private val http by lazy { okhttp3.OkHttpClient() }
    @Volatile private var cancelled = false
    private var build = ""

    /** The folder of the map files. */
    private fun dir() = File(app.filesDir, "map").apply { mkdirs() }
    /** The downloaded map file. */
    fun file() = File(dir(), "denmark.pmtiles")
    /** The note of which level is installed. */
    private fun note() = File(dir(), "installed.json")
    /** The map's settings. */
    private fun prefs() = app.getSharedPreferences("map", Context.MODE_PRIVATE)

    /** Reads which map is installed, once. */
    fun init(context: Context) {
        if (::app.isInitialized) return
        app = context.applicationContext
        val installed = runCatching {
            val o = JSONObject(note().readText())
            val level = o.getString("level")
            Installed(level, o.getLong("bytes"), o.optString("build"), o.optInt("maxzoom", MapTiles.maxZoomOf(level))).takeIf { file().length() == it.bytes }
        }.getOrNull()
        state.value = State(installed = installed, onlineOn = prefs().getBoolean("online", true))
    }

    /** Saves whether the online map may be used. */
    fun setOnline(on: Boolean) {
        prefs().edit().putBoolean("online", on).apply()
        state.update { it.copy(onlineOn = on) }
    }

    /** Download only over Wi-Fi (or another connection that is not metered); on by default. */
    var wifiOnly: Boolean
        get() = runCatching { prefs().getBoolean("wifiOnly", true) }.getOrDefault(true)
        set(v) { prefs().edit().putBoolean("wifiOnly", v).apply() }

    /** The phone is on a network that costs nothing per megabyte (Wi-Fi without a data limit, a cable). */
    private fun onWifi(): Boolean = runCatching {
        val m = app.getSystemService(ConnectivityManager::class.java)
        val c = m.getNetworkCapabilities(m.activeNetwork)
        c != null && c.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED) && c.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }.getOrDefault(true)

    /** Waits until such a network is there (Android tells us; nothing polls), or the download is cancelled. */
    private fun waitForUnmetered() {
        val m = app.getSystemService(ConnectivityManager::class.java)
        val latch = java.util.concurrent.CountDownLatch(1)
        val callback = object : ConnectivityManager.NetworkCallback() {
            /** A network without a data limit is there. */
            override fun onAvailable(network: android.net.Network) { latch.countDown() }
            /** The network has become unmetered. */
            override fun onCapabilitiesChanged(network: android.net.Network, c: NetworkCapabilities) {
                if (c.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)) latch.countDown()
            }
        }
        val request = android.net.NetworkRequest.Builder()
            .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED).build()
        runCatching { m.registerNetworkCallback(request, callback) }.onFailure { Thread.sleep(5000); return }
        try {
            // Wakes at once when a Wi-Fi arrives; the short turns only let "cancel" be seen.
            while (!cancelled && !latch.await(3, java.util.concurrent.TimeUnit.SECONDS)) { }
        } finally {
            runCatching { m.unregisterNetworkCallback(callback) }
        }
    }

    /** Whether the phone has internet; true when that cannot be asked. */
    private fun internet(): Boolean = runCatching {
        val m = app.getSystemService(ConnectivityManager::class.java)
        m.getNetworkCapabilities(m.activeNetwork)?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true
    }.getOrDefault(true)

    /** Where the map comes from now. */
    fun source() = MapTiles.source(state.value.installed != null, state.value.onlineOn, internet())

    /** A request for [url], from byte [from] on. */
    private fun get(url: String, from: Long = 0) = okhttp3.Request.Builder().url(url)
        .apply { if (from > 0) header("Range", "bytes=$from-") }.build()

    /** Fetches the list of map files. */
    private fun fetchManifest(): MapTiles.Manifest {
        http.newCall(get(MapTiles.MANIFEST_URL)).execute().use { r ->
            if (!r.isSuccessful) error("HTTP ${r.code}")
            val m = MapTiles.manifest(r.body?.string().orEmpty()) ?: error("not a map list")
            build = m.build
            state.update { it.copy(files = m.files) }
            return m
        }
    }

    /** Looks up what can be downloaded, and how big it is. */
    fun check() {
        if (state.value.checking || state.value.download != null) return
        state.update { it.copy(checking = true, error = "") }
        Thread {
            val result = runCatching { fetchManifest() }
            state.update { it.copy(checking = false, error = result.exceptionOrNull()?.message.orEmpty()) }
        }.start()
    }

    /** Downloads one level; a download that was stopped carries on where it was. */
    fun download(level: String) {
        if (state.value.download != null) return
        cancelled = false
        state.update { it.copy(download = Download(level, 0, 0), error = "") }
        Thread {
            val result = runCatching {
                val want = fetchManifest().files.firstOrNull { it.level == level } ?: error("not offered")
                val part = File(dir(), want.name + ".part")
                if (part.length() > want.bytes) part.delete()
                // With "Wi-Fi only" on, the download waits for Wi-Fi and carries on from where it stopped.
                var rounds = 0
                while (!cancelled && part.length() < want.bytes && rounds < 2000) {
                    if (wifiOnly && !onWifi()) {
                        state.update { it.copy(download = Download(level, part.length(), want.bytes, waitingWifi = true)) }
                        waitForUnmetered()
                        // An unmetered network exists but is not the one in use yet: do not spin.
                        if (!cancelled && !onWifi()) Thread.sleep(2000)
                        continue
                    }
                    rounds++
                    var lostWifi = false
                    http.newCall(get(MapTiles.fileUrl(MapTiles.MANIFEST_URL, want.name), part.length())).execute().use { r ->
                        if (!r.isSuccessful) error("HTTP ${r.code}")
                        val resume = r.code == 206
                        var received = if (resume) part.length() else 0L
                        var shown = 0L
                        val input = r.body?.byteStream() ?: error("empty answer")
                        FileOutputStream(part, resume).use { out ->
                            val buffer = ByteArray(1 shl 16)
                            while (!cancelled) {
                                val n = input.read(buffer)
                                if (n < 0) break
                                out.write(buffer, 0, n)
                                received += n
                                if (System.currentTimeMillis() - shown > 300) {
                                    shown = System.currentTimeMillis()
                                    state.update { it.copy(download = Download(level, received, want.bytes)) }
                                    if (wifiOnly && !onWifi()) { lostWifi = true; break }
                                }
                            }
                        }
                    }
                    // Ended early for another reason than the lost Wi-Fi: leave it to the check below.
                    if (!lostWifi) break
                }
                if (cancelled) return@runCatching
                state.update { it.copy(download = Download(level, want.bytes, want.bytes, verifying = true)) }
                when (MapTiles.install(part, want, file())) {
                    MapTiles.Install.DONE -> {
                        val maxZoom = want.maxZoom.takeIf { it > 0 } ?: MapTiles.maxZoomOf(level)
                        note().writeText(JSONObject().put("level", level).put("bytes", want.bytes).put("build", build).put("maxzoom", maxZoom).toString())
                        state.update { it.copy(installed = Installed(level, want.bytes, build, maxZoom)) }
                    }
                    MapTiles.Install.INCOMPLETE -> error("the download stopped early")
                    MapTiles.Install.WRONG -> error("checksum mismatch")
                }
            }
            state.update { it.copy(download = null, error = if (cancelled) "" else result.exceptionOrNull()?.message.orEmpty()) }
        }.start()
    }

    /** Stops the running download. */
    fun cancel() { cancelled = true }

    /** Deletes the downloaded map. */
    fun delete() {
        if (state.value.download != null) return
        dir().listFiles()?.forEach { it.delete() }
        state.update { it.copy(installed = null, error = "") }
    }
}
