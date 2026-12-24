package dk.maarse.app

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import org.json.JSONObject

/** How the app reaches a node. */
enum class Mode(val title: String, val help: String) {
    BLE("Radio over Bluetooth", "The app talks to your Må:rse radio. The radio is the node."),
    PHONE("Phone as node", "The phone runs maarse-host: its own identity on the internet backbone, mail kept by post offices."),
    REMOTE("Host elsewhere", "Follow a maarse-host on another machine (home PC, over VPN) with its access key."),
    SERVER("Server on this phone", "An old phone on Wi-Fi and a charger as a backbone node and post office. Stops when Wi-Fi or power goes."),
}

/** A message in a conversation. `conv` is "dm:<address>" or "ch:<channel address>". */
data class Msg(
    val id: Long,
    val conv: String,
    val mine: Boolean,
    val from: String,
    val text: String,
    val ts: Long,
    val status: String,
    val msgId: Long,
    val hops: Int,
    /** An attachment: path in the app's files, and its MIME type. */
    val file: String? = null,
    val mime: String? = null,
    /** Area ID a received channel message was sent to (0 = none). */
    val region: Int = 0,
    /** How it travelled, when the node told us. */
    val info: MsgInfo? = null,
)

/**
 * How a message came (or, for ours, how it was acknowledged). [via]: 0 radio, 1 internet, 2 post office,
 * 3 carried by another radio. [snr] of the last hop (radio only). [tries] and [secs] are ours (0 = unknown).
 * [path]: the repeaters' path IDs, in order.
 */
data class MsgInfo(val via: Int, val snr: Int, val tries: Int, val secs: Int, val path: List<String>) {
    /** The text form of the details, as kept in the database. */
    fun stored() = "$via|$snr|$tries|$secs|" + path.joinToString(",")

    /** Reading of the stored form. */
    companion object {
        /** Parses the stored form; null when it cannot be read. */
        fun read(s: String): MsgInfo? = runCatching {
            val p = s.split("|")
            MsgInfo(p[0].toInt(), p[1].toInt(), p[2].toInt(), p[3].toInt(), p[4].split(",").filter { it.isNotEmpty() })
        }.getOrNull()
    }
}

/** A node we have heard of. */
data class NodeEntry(
    val addr: String,
    val name: String? = null,
    val hops: Int? = null,
    val lastHeard: Long = 0,
    val mv: Int? = null,
    val usb: Boolean? = null,
    val lat: Double? = null,
    val lon: Double? = null,
    /** Role byte of the announce (0 client, 1 repeater, 2 relay, 3 anchor), null until an announce with the field was heard. */
    val role: Int? = null,
    /** The announce claims this node is a device of a person (app-data field 0x08). */
    val person: Boolean = false,
    /** How exactly the node shares its position: 1 about 10 km, 2 about 1 km, 3 precise; 0 unknown. */
    val prec: Int = 0,
)

/** The app's SQLite database: messages, heard nodes, channels and offline pages. */
class Db(ctx: Context) : SQLiteOpenHelper(ctx, "maarse.db", null, 2) {
    /** The application context, for code that has no Context of its own (a notification from Pages, say). */
    val context: Context = ctx.applicationContext

    /** Creates the message, node and channel tables. */
    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("""CREATE TABLE msg (id INTEGER PRIMARY KEY AUTOINCREMENT, conv TEXT NOT NULL, mine INTEGER NOT NULL,
            sender TEXT NOT NULL, text TEXT NOT NULL, ts INTEGER NOT NULL, status TEXT NOT NULL, msg_id INTEGER NOT NULL,
            hops INTEGER NOT NULL, hist_id INTEGER UNIQUE)""")
        db.execSQL("CREATE INDEX msg_conv ON msg(conv, id)")
        db.execSQL("CREATE INDEX msg_msgid ON msg(msg_id)")
        db.execSQL("""CREATE TABLE node (addr TEXT PRIMARY KEY, name TEXT, hops INTEGER, last_heard INTEGER NOT NULL,
            mv INTEGER, usb INTEGER, lat REAL, lon REAL)""")
        db.execSQL("CREATE TABLE channel (addr TEXT PRIMARY KEY, name TEXT NOT NULL)")
    }

    /** Adds the attachment columns to a version 1 database. */
    override fun onUpgrade(db: SQLiteDatabase, old: Int, new: Int) {
        if (old < 2) {
            db.execSQL("ALTER TABLE msg ADD COLUMN file TEXT")
            db.execSQL("ALTER TABLE msg ADD COLUMN mime TEXT")
        }
    }

    /** Adds missing columns and the offline page table on every open and removes Pages files from chats. */
    override fun onOpen(db: SQLiteDatabase) {
        super.onOpen(db)
        // A fresh install creates version 2 through onCreate: add the columns there too.
        runCatching { db.execSQL("ALTER TABLE msg ADD COLUMN file TEXT") }
        runCatching { db.execSQL("ALTER TABLE msg ADD COLUMN mime TEXT") }
        runCatching { db.execSQL("ALTER TABLE msg ADD COLUMN region INTEGER") }
        runCatching { db.execSQL("ALTER TABLE msg ADD COLUMN info TEXT") }
        // Role and person claim of a node, from its announce.
        runCatching { db.execSQL("ALTER TABLE node ADD COLUMN role INTEGER") }
        runCatching { db.execSQL("ALTER TABLE node ADD COLUMN person INTEGER") }
        runCatching { db.execSQL("ALTER TABLE node ADD COLUMN prec INTEGER") }
        // Pages saved for offline use (markup only; pictures need a connection).
        runCatching { db.execSQL("CREATE TABLE IF NOT EXISTS page_offline (key TEXT PRIMARY KEY, markup TEXT NOT NULL, at INTEGER NOT NULL)") }
        // Pages belong on the Pages screen only; remove any that once
        // ended up in a chat as a file.
        runCatching { db.delete("msg", "mime = ?", arrayOf(Pages.PAGE_MIME)) }
    }

    /** Sets the attachment of a message, and its text when given. */
    fun setFile(id: Long, path: String?, mime: String?, text: String? = null) {
        val v = ContentValues().apply { put("file", path); put("mime", mime); if (text != null) put("text", text) }
        writableDatabase.update("msg", v, "id = ?", arrayOf("$id"))
    }

    /** Stores a message; ignored when its history id is already there. */
    fun insert(m: Msg, histId: Long? = null): Long {
        val v = ContentValues().apply {
            put("conv", m.conv); put("mine", if (m.mine) 1 else 0); put("sender", m.from); put("text", m.text)
            put("ts", m.ts); put("status", m.status); put("msg_id", m.msgId); put("hops", m.hops)
            if (m.region != 0) put("region", m.region)
            if (m.info != null) put("info", m.info.stored())
            if (histId != null) put("hist_id", histId)
        }
        return writableDatabase.insertWithOnConflict("msg", null, v, SQLiteDatabase.CONFLICT_IGNORE)
    }

    /** All messages of one conversation key move to another (a device chat into its person's chat). */
    fun moveConv(from: String, to: String) {
        if (from == to) return
        writableDatabase.execSQL("UPDATE OR IGNORE msg SET conv = ? WHERE conv = ?", arrayOf(to, from))
    }

    /** A message the app already has from a live event: give it the host's history id instead of a second row. */
    fun adopt(histId: Long, conv: String, mine: Boolean, from: String, text: String, ts: Long): Boolean {
        // Already imported (the host sends its history again on every connect).
        if (readableDatabase.rawQuery("SELECT 1 FROM msg WHERE hist_id = ?", arrayOf("$histId")).use { it.moveToFirst() }) return true
        val id = readableDatabase.rawQuery(
            "SELECT id FROM msg WHERE hist_id IS NULL AND conv = ? AND mine = ? AND sender = ? AND text = ? AND ABS(ts - ?) < 600000 LIMIT 1",
            arrayOf(conv, if (mine) "1" else "0", from, text, "$ts"),
        ).use { if (it.moveToFirst()) it.getLong(0) else null } ?: return false
        writableDatabase.updateWithOnConflict("msg", ContentValues().apply { put("hist_id", histId) }, "id = ?", arrayOf("$id"), SQLiteDatabase.CONFLICT_IGNORE)
        return true
    }

    /**
     * A received file from the host's history that the app has: imported from the history before, or received live
     * (no history id yet) from the same conversation around the same time.
     */
    fun hasHistFile(histId: Long, conv: String, mime: String, ts: Long): Boolean = readableDatabase.rawQuery(
        "SELECT 1 FROM msg WHERE hist_id = ? OR (conv = ? AND mine = 0 AND mime = ? AND hist_id IS NULL AND ABS(ts - ?) < 120000) LIMIT 1",
        arrayOf("$histId", conv, mime, "$ts"),
    ).use { it.moveToFirst() }

    /** Sets a message's delivery status, and its message id when given. */
    fun setStatus(id: Long, status: String, msgId: Long? = null) {
        val v = ContentValues().apply { put("status", status); if (msgId != null) put("msg_id", msgId) }
        writableDatabase.update("msg", v, "id = ?", arrayOf("$id"))
    }

    /** Stores how a message travelled. */
    fun setInfo(id: Long, info: MsgInfo) {
        writableDatabase.update("msg", ContentValues().apply { put("info", info.stored()) }, "id = ?", arrayOf("$id"))
    }

    /** When message `id` was written (ms). */
    fun timeOf(id: Long): Long? = readableDatabase.rawQuery("SELECT ts FROM msg WHERE id = ?", arrayOf("$id")).use { if (it.moveToFirst()) it.getLong(0) else null }

    /** Details for a message the host's history already had here. */
    fun setInfoOfHist(histId: Long, info: MsgInfo) {
        writableDatabase.update("msg", ContentValues().apply { put("info", info.stored()) }, "hist_id = ? AND info IS NULL", arrayOf("$histId"))
    }

    /** The newest received message of the group `conv` is not proven to be from who it says; `msg` is its id there. */
    fun markUnproven(conv: String, msg: Long) {
        writableDatabase.execSQL("UPDATE msg SET status = 'unconfirmed', msg_id = ? WHERE id = (SELECT max(id) FROM msg WHERE conv = ? AND mine = 0)", arrayOf<Any>(msg, conv))
    }

    /** The group message `msg` of this conversation is proven to be from its sender: clears the mark. */
    fun confirm(conv: String, msg: Long) {
        writableDatabase.execSQL("UPDATE msg SET status = '' WHERE conv = ? AND msg_id = ? AND mine = 0", arrayOf<Any>(conv, msg))
    }

    /** The row of a received file still waiting for an answer. */
    fun askingFile(fileId: Long): Long? =
        readableDatabase.rawQuery("SELECT id FROM msg WHERE msg_id = ? AND mine = 0 AND status = 'ask'", arrayOf("$fileId")).use {
            if (it.moveToFirst()) it.getLong(0) else null
        }

    /** The row of our latest sent message with this message id, or null. */
    fun byMsgId(msgId: Long): Long? =
        readableDatabase.rawQuery("SELECT id FROM msg WHERE msg_id = ? AND mine = 1 ORDER BY id DESC LIMIT 1", arrayOf("$msgId")).use {
            if (it.moveToFirst()) it.getLong(0) else null
        }

    /** The newest `limit` messages of a conversation, oldest first. */
    fun messages(conv: String, limit: Int = 300): List<Msg> =
        readableDatabase.rawQuery("SELECT * FROM (SELECT * FROM msg WHERE conv = ? ORDER BY id DESC LIMIT $limit) ORDER BY ts, id", arrayOf(conv)).use { c ->
            buildList { while (c.moveToNext()) add(row(c)) }
        }

    /** The newest message of every conversation. */
    fun lastPerConv(): List<Msg> =
        readableDatabase.rawQuery("SELECT * FROM msg WHERE id IN (SELECT MAX(id) FROM msg GROUP BY conv) ORDER BY ts DESC", null).use { c ->
            buildList { while (c.moveToNext()) add(row(c)) }
        }

    /** Our own messages still waiting to be sent, oldest first. */
    fun queued(): List<Msg> = readableDatabase.rawQuery("SELECT * FROM msg WHERE mine = 1 AND status = 'queued' ORDER BY id", null).use { c ->
        buildList { while (c.moveToNext()) add(row(c)) }
    }

    /** Deletes one message. */
    fun delete(id: Long) { writableDatabase.delete("msg", "id = ?", arrayOf("$id")) }

    /** A message deleted on another screen: same conversation, direction and text, within two minutes. */
    fun deleteLike(conv: String, mine: Boolean, text: String, ts: Long) {
        writableDatabase.delete("msg", "conv = ? AND mine = ? AND text = ? AND ABS(ts - ?) <= 120000",
            arrayOf(conv, if (mine) "1" else "0", text, "$ts"))
    }

    /** Deletes all messages of a conversation. */
    fun deleteConv(conv: String) { writableDatabase.delete("msg", "conv = ?", arrayOf(conv)) }

    /** The message of the cursor's current row. */
    private fun row(c: android.database.Cursor) = Msg(
        c.getLong(c.getColumnIndexOrThrow("id")), c.getString(c.getColumnIndexOrThrow("conv")),
        c.getInt(c.getColumnIndexOrThrow("mine")) != 0, c.getString(c.getColumnIndexOrThrow("sender")),
        c.getString(c.getColumnIndexOrThrow("text")), c.getLong(c.getColumnIndexOrThrow("ts")),
        c.getString(c.getColumnIndexOrThrow("status")), c.getLong(c.getColumnIndexOrThrow("msg_id")),
        c.getInt(c.getColumnIndexOrThrow("hops")),
        c.getColumnIndex("file").takeIf { it >= 0 && !c.isNull(it) }?.let { c.getString(it) },
        c.getColumnIndex("mime").takeIf { it >= 0 && !c.isNull(it) }?.let { c.getString(it) },
        c.getColumnIndex("region").takeIf { it >= 0 && !c.isNull(it) }?.let { c.getInt(it) } ?: 0,
        c.getColumnIndex("info").takeIf { it >= 0 && !c.isNull(it) }?.let { MsgInfo.read(c.getString(it)) },
    )

    /** A Page kept for offline use: key is "address/path". */
    fun offlineSave(key: String, markup: String) {
        writableDatabase.insertWithOnConflict("page_offline", null, ContentValues().apply { put("key", key); put("markup", markup); put("at", System.currentTimeMillis()) }, SQLiteDatabase.CONFLICT_REPLACE)
    }

    /** The stored markup of an offline page, or null. */
    fun offlineLoad(key: String): String? = readableDatabase.rawQuery("SELECT markup FROM page_offline WHERE key = ?", arrayOf(key)).use { if (it.moveToFirst()) it.getString(0) else null }

    /** Removes an offline page. */
    fun offlineDelete(key: String) { writableDatabase.delete("page_offline", "key = ?", arrayOf(key)) }

    /** Stores or replaces a heard node. */
    fun saveNode(n: NodeEntry) {
        val v = ContentValues().apply {
            put("addr", n.addr); put("name", n.name); put("hops", n.hops); put("last_heard", n.lastHeard)
            put("mv", n.mv); put("usb", n.usb?.let { if (it) 1 else 0 }); put("lat", n.lat); put("lon", n.lon)
            put("role", n.role); put("person", if (n.person) 1 else 0); put("prec", n.prec)
        }
        writableDatabase.insertWithOnConflict("node", null, v, SQLiteDatabase.CONFLICT_REPLACE)
    }

    /** All stored nodes. */
    fun nodes(): List<NodeEntry> = readableDatabase.rawQuery("SELECT * FROM node", null).use { c ->
        /** The integer in the named column, or null. */
        fun int(n: String) = c.getColumnIndexOrThrow(n).let { if (c.isNull(it)) null else c.getInt(it) }
        /** The number in the named column, or null. */
        fun dbl(n: String) = c.getColumnIndexOrThrow(n).let { if (c.isNull(it)) null else c.getDouble(it) }
        buildList {
            while (c.moveToNext()) add(NodeEntry(
                c.getString(0), c.getColumnIndexOrThrow("name").let { if (c.isNull(it)) null else c.getString(it) },
                int("hops"), c.getLong(c.getColumnIndexOrThrow("last_heard")), int("mv"), int("usb")?.let { it != 0 }, dbl("lat"), dbl("lon"),
                int("role"), (int("person") ?: 0) != 0, int("prec") ?: 0,
            ))
        }
    }

    /** Stores or renames a channel. */
    fun saveChannel(addr: String, name: String) {
        writableDatabase.insertWithOnConflict("channel", null, ContentValues().apply { put("addr", addr); put("name", name) }, SQLiteDatabase.CONFLICT_REPLACE)
    }

    /** Removes a channel. */
    fun deleteChannel(addr: String) { writableDatabase.delete("channel", "addr = ?", arrayOf(addr)) }

    /** All channels, address to name. */
    fun channels(): Map<String, String> = readableDatabase.rawQuery("SELECT addr, name FROM channel", null).use { c ->
        buildMap { while (c.moveToNext()) put(c.getString(0), c.getString(1)) }
    }
}

/** The app's own settings (not the node's or the host's). */
/** The person's devices (addresses) and this phone's node address, as last seen on the account. */
data class OwnDevices(val me: String, val devices: List<String>, val name: String)

/** The app's settings, kept in the private preferences file "maarse". */
class Prefs(ctx: Context) {
    private val p = ctx.getSharedPreferences("maarse", Context.MODE_PRIVATE)
    var mode: Mode
        get() = runCatching { Mode.valueOf(p.getString("mode", "BLE")!!) }.getOrDefault(Mode.BLE)
        set(v) = p.edit().putString("mode", v.name).apply()
    var bleAddress: String? get() = p.getString("ble", null); set(v) = p.edit().putString("ble", v).apply()
    var bleName: String? get() = p.getString("bleName", null); set(v) = p.edit().putString("bleName", v).apply()
    /** Which repeaters answered this device as administrator (JSON, see RepeaterAccess). */
    var repeaterAccess: String? get() = p.getString("repeaterAccess", null); set(v) = p.edit().putString("repeaterAccess", v).apply()
    /** The account (person) whose backup the user has made or confirmed; only the main device is asked. */
    fun backupDone(person: String): Boolean = p.getBoolean("backupOk:$person", false)
    /** Notes that the backup of this account is made. */
    fun setBackupDone(person: String) = p.edit().putBoolean("backupOk:$person", true).apply()
    /** A page node's last known title or name ("title" or "name"). */
    fun pageSite(what: String, addr: String): String = p.getString("page.$what.$addr", "") ?: ""
    /** Keeps a page node's title or name. */
    fun setPageSite(what: String, addr: String, v: String) = p.edit().putString("page.$what.$addr", v).apply()
    var remoteAddr: String get() = p.getString("remote", "") ?: ""; set(v) = p.edit().putString("remote", v).apply()
    /** The open backbone is the default, so a linked device finds the account's MeshCore without typing the address. */
    var meshcoreBackbone: String get() = p.getString("meshcoreBackbone", "")?.ifEmpty { null } ?: "https://nj01.dk.eu.maarse.dk"; set(v) = p.edit().putString("meshcoreBackbone", v).apply()
    var remoteKey: String get() = p.getString("remoteKey", "") ?: ""; set(v) = p.edit().putString("remoteKey", v).apply()
    /** Should the app connect at start (the user pressed Connect and not Disconnect)? */
    var running: Boolean get() = p.getBoolean("running", false); set(v) = p.edit().putBoolean("running", v).apply()
    /** Keep the newest radio firmware on this phone (FirmwareLibrary). */
    var keepFirmware: Boolean get() = p.getBoolean("keepFirmware", false); set(v) = p.edit().putBoolean("keepFirmware", v).apply()
    /** The question about keeping firmware has been answered once. */
    val firmwareAsked: Boolean get() = p.contains("keepFirmware")
    /** Settings view: false = Simple (a few settings, guided), true = Advanced (every setting). */
    var settingsAdvanced: Boolean get() = p.getBoolean("settingsAdvanced", false); set(v) = p.edit().putBoolean("settingsAdvanced", v).apply()
    /** The app's theme: "" follows the phone, "light" or "dark". */
    var theme: String get() = p.getString("theme", "") ?: ""; set(v) = p.edit().putString("theme", v).apply()
    /** Who makes the message sounds: "both" (as before), "phone" or "radio". Alarms always sound on the phone too. */
    var soundWhere: String get() = p.getString("soundWhere", "both") ?: "both"; set(v) = p.edit().putString("soundWhere", v).apply()
    /** The radio's message tones from before "phone only" silenced them, so they come back ("1,0,3,..."). */
    var radioKindsSaved: String get() = p.getString("radioKindsSaved", "") ?: ""; set(v) = p.edit().putString("radioKindsSaved", v).apply()
    /** The You pages opened last (MePage names, newest first), shown as shortcuts on You. */
    var recentPages: List<String> get() = (p.getString("recentPages", "") ?: "").split(",").filter { it.isNotEmpty() }; set(v) = p.edit().putString("recentPages", v.joinToString(",")).apply()
    /** The phone's own tones (at most [PhoneTones.MAX]), as JSON: id, name, notes (base64) and the sound file's spec. */
    var phoneTones: String get() = p.getString("phoneTones", "[]") ?: "[]"; set(v) = p.edit().putString("phoneTones", v).apply()
    /** What Explore shows under Announced now: "all" nearby, only "favs" (favourites and contacts), or "off". */
    var pagesFeed: String get() = p.getString("pagesFeed", "all") ?: "all"; set(v) = p.edit().putString("pagesFeed", v).apply()
    /** May the phone's GPS be used when the radio has no position (it has no GPS, or no radio is connected)? */
    var usePhoneGps: Boolean get() = p.getBoolean("phoneGps", true); set(v) = p.edit().putBoolean("phoneGps", v).apply()
    /** The wardriving equipment (without the board, which the radio reports); null until it has been set up. */
    var equipment: WarDrive.Equipment?
        get() = p.getString("wardrivingEquipment", null)?.let { s -> runCatching { WarDrive.parseEquipment(org.json.JSONObject(s)) }.getOrNull() }
        set(v) = p.edit().putString("wardrivingEquipment", v?.let { WarDrive.equipmentJson(it).toString() }).apply()
    /** ATAK on this phone: the bridge is off until the person turns it on (see [AtakBridge]). */
    var atak: Boolean get() = p.getBoolean("atak", false); set(v) = p.edit().putBoolean("atak", v).apply()
    /** The UDP port ATAK reads CoT from (ATAK's default input is 4242). */
    var atakInPort: Int get() = p.getInt("atakIn", 4242); set(v) = p.edit().putInt("atakIn", v).apply()
    /** The loopback UDP port Må:rse listens on for ATAK's output and chat. */
    var atakListenPort: Int get() = p.getInt("atakListen", 4243); set(v) = p.edit().putInt("atakListen", v).apply()
    var notifyMessages: Boolean get() = p.getBoolean("notifyMsg", true); set(v) = p.edit().putBoolean("notifyMsg", v).apply()
    /** MeshCore nodes in the node list outside their own filter. */
    var showMeshcoreNodes: Boolean get() = p.getBoolean("showMcNodes", true); set(v) = p.edit().putBoolean("showMcNodes", v).apply()
    /** Favourite users and favourite pages (addresses). */
    var favUsers: List<String>
        get() = (p.getString("favUsers", "") ?: "").split(',').filter { it.length == 32 }
        set(v) = p.edit().putString("favUsers", v.joinToString(",")).apply()
    var favPages: List<String>
        get() = (p.getString("favPages", "") ?: "").split(',').filter { it.length == 32 }
        set(v) = p.edit().putString("favPages", v.joinToString(",")).apply()
    /** Nodes known to share maarse:// pages (heard in announces or visited). */
    var pageNodes: List<String>
        get() = (p.getString("pageNodes", "") ?: "").split(',').filter { it.length == 32 }
        set(v) = p.edit().putString("pageNodes", v.takeLast(50).joinToString(",")).apply()
    /** The person's devices and the node address of this phone, remembered when the account was last seen (for the radio's administrators). */
    var ownDevices: OwnDevices?
        get() = p.getString("ownDevices", null)?.let { s -> runCatching { val j = org.json.JSONObject(s); OwnDevices(j.getString("me"), j.getJSONArray("devices").let { a -> (0 until a.length()).map { a.getString(it) } }, j.optString("name")) }.getOrNull() }
        set(v) = p.edit().putString("ownDevices", v?.let { org.json.JSONObject().put("me", it.me).put("devices", org.json.JSONArray(it.devices)).put("name", it.name).toString() }).apply()
    /** The own devices' names by address, for the lists shown while a radio is the node. */
    var deviceNames: Map<String, String>
        get() = runCatching { val j = org.json.JSONObject(p.getString("deviceNames", "{}")!!); j.keys().asSequence().associateWith { j.getString(it) } }.getOrDefault(emptyMap())
        set(v) = p.edit().putString("deviceNames", org.json.JSONObject(v).toString()).apply()
    /** The node that was last part of an account: when it no longer is, it has no name and the person is asked. */
    var memberNode: String get() = p.getString("memberNode", "") ?: ""; set(v) = p.edit().putString("memberNode", v).apply()
    var askName: Boolean get() = p.getBoolean("askName", false); set(v) = p.edit().putBoolean("askName", v).apply()
    /** The person's own name as typed in the first start (the owner "me" of a radio). */
    var personName: String get() = p.getString("personName", "") ?: ""; set(v) = p.edit().putString("personName", v).apply()
    /** The first-start guide has been through. */
    var onboarded: Boolean get() = p.getBoolean("onboarded", false); set(v) = p.edit().putBoolean("onboarded", v).apply()
    /** The sound chosen for a kind of notification ("dm", "channel", "mention"); see [Sounds]. */
    fun sound(kind: String): String = p.getString("sound-$kind", "") ?: ""
    /** Sets the sound of a kind of notification. */
    fun setSound(kind: String, spec: String) = p.edit().putString("sound-$kind", spec).apply()
    /** Last MeshCore chat list of the account (JSON), so the list shows at once on the next start. */
    var mcCache: String get() = p.getString("mcCache", "")!!; set(v) = p.edit().putString("mcCache", v).apply()
    /** MeshCore names seen per public key, to name nodes that a scan finds before they advertise. */
    var mcNames: Map<String, String>
        get() = runCatching { JSONObject(p.getString("mcNames", "{}")!!).let { o -> o.keys().asSequence().associateWith { o.getString(it) } } }.getOrDefault(emptyMap())
        set(v) = p.edit().putString("mcNames", JSONObject(v).toString()).apply()
    /** The area filter chosen in each open chat (conversation to scope string), kept on the device. Absent = All. */
    fun areaFilter(conv: String): String? = runCatching { JSONObject(p.getString("areaFilters", "{}")!!).optString(conv).ifEmpty { null } }.getOrNull()
    /** Remembers or clears the area filter of a chat. */
    fun setAreaFilter(conv: String, value: String?) {
        val o = runCatching { JSONObject(p.getString("areaFilters", "{}")!!) }.getOrDefault(JSONObject())
        if (value == null) o.remove(conv) else o.put(conv, value)
        p.edit().putString("areaFilters", o.toString()).apply()
    }
    var notifyChannels: Boolean get() = p.getBoolean("notifyCh", false); set(v) = p.edit().putBoolean("notifyCh", v).apply()

    var nicknames: Map<String, String>
        get() = runCatching { JSONObject(p.getString("nicknames", "{}")!!).let { o -> o.keys().asSequence().associateWith { o.getString(it) } } }.getOrDefault(emptyMap())
        set(v) = p.edit().putString("nicknames", JSONObject(v).toString()).apply()

    /** Private groups by channel address: the key in hex, a space, the name. */
    var privateGroups: Map<String, String>
        get() = runCatching { JSONObject(p.getString("private", "{}")!!).let { o -> o.keys().asSequence().associateWith { o.getString(it) } } }.getOrDefault(emptyMap())
        set(v) = p.edit().putString("private", JSONObject(v).toString()).apply()

    /** The ids of the private groups with members, to name them before the node has said so. */
    var memberGroups: Set<String>
        get() = p.getStringSet("memberGroups", emptySet())!!.toSet()
        set(v) = p.edit().putStringSet("memberGroups", v).apply()

    /** Public keys heard per address (hex), for safety numbers. */
    var keys: Map<String, String>
        get() = runCatching { JSONObject(p.getString("keys", "{}")!!).let { o -> o.keys().asSequence().associateWith { o.getString(it) } } }.getOrDefault(emptyMap())
        set(v) = p.edit().putString("keys", JSONObject(v).toString()).apply()

    /** Contacts marked as verified: address -> the key that was verified. */
    var verified: Map<String, String>
        get() = runCatching { JSONObject(p.getString("verified", "{}")!!).let { o -> o.keys().asSequence().associateWith { o.getString(it) } } }.getOrDefault(emptyMap())
        set(v) = p.edit().putString("verified", JSONObject(v).toString()).apply()

    /** Pinned conversations (conversation ids), newest pin first: they stay at the top of Chats. */
    var pinnedChats: List<String>
        get() = (p.getString("pinnedChats", "") ?: "").split('\n').filter { it.isNotEmpty() }
        set(v) = p.edit().putString("pinnedChats", v.joinToString("\n")).apply()

    /** Muted conversations: conversation id to the time (ms) the mute ends. */
    var mutedChats: Map<String, Long>
        get() = runCatching { JSONObject(p.getString("mutedChats", "{}")!!).let { o -> o.keys().asSequence().associateWith { o.getLong(it) } } }.getOrDefault(emptyMap())
        set(v) = p.edit().putString("mutedChats", JSONObject(v).toString()).apply()

    /** Pages kept for offline use ("address/path"); the text itself is in the database. */
    var offlinePages: Set<String>
        get() = p.getStringSet("offlinePages", emptySet())?.toSet() ?: emptySet()
        set(v) = p.edit().putStringSet("offlinePages", v).apply()
    /** Page nodes hidden from Announced now with "Not interested" (addresses). */
    var hiddenPages: Set<String>
        get() = p.getStringSet("hiddenPages", emptySet())?.toSet() ?: emptySet()
        set(v) = p.edit().putStringSet("hiddenPages", v).apply()
    /** Keep new versions of favourite Pages offline (on by default). */
    var pagesAutoOffline: Boolean get() = p.getBoolean("pagesAutoOffline", true); set(v) = p.edit().putBoolean("pagesAutoOffline", v).apply()
    /** Tell when a favourite or a contact starts sharing Pages (off by default). */
    var pagesNotify: Boolean get() = p.getBoolean("pagesNotify", false); set(v) = p.edit().putBoolean("pagesNotify", v).apply()
    /** The "Your first trip" guide of wardriving has been through. */
    var warGuideDone: Boolean get() = p.getBoolean("warGuideDone", false); set(v) = p.edit().putBoolean("warGuideDone", v).apply()

    var dismissedAlerts: Set<String>
        get() = p.getStringSet("dismissed", emptySet()) ?: emptySet()
        set(v) = p.edit().putStringSet("dismissed", v).apply()
}

/** Pinned and muted conversations (kept in [Prefs]); [version] changes whenever either set changes, so lists redraw. */
object ChatMarks {
    val version = kotlinx.coroutines.flow.MutableStateFlow(0)
    const val MUTE_MS = 8L * 60 * 60 * 1000

    /** Whether a conversation is pinned. */
    fun isPinned(conv: String) = conv in Node.prefs.pinnedChats

    /** Pins a conversation at the top, or unpins it. */
    fun togglePin(conv: String) {
        val list = Node.prefs.pinnedChats
        Node.prefs.pinnedChats = if (conv in list) list - conv else listOf(conv) + list
        version.value++
    }

    /** Position of a pinned conversation (0 = first); null when it is not pinned. */
    fun pinIndex(conv: String): Int? = Node.prefs.pinnedChats.indexOf(conv).takeIf { it >= 0 }

    /** When the mute ends (ms), or 0 when the conversation is not muted. Past mutes are forgotten. */
    fun mutedUntil(conv: String): Long {
        val until = Node.prefs.mutedChats[conv] ?: return 0
        return if (until > System.currentTimeMillis()) until else 0
    }

    /** Whether a conversation is muted now. */
    fun isMuted(conv: String) = mutedUntil(conv) > 0

    /**
     * Safety messages that a mute must never hide: the Are you OK? alarm, the emergency message and its channel.
     * They are recognised by their start, in English and in the language of this phone.
     */
    fun isUrgent(text: String): Boolean {
        val t = text.trimStart()
        val starts = listOf("ALARM:", "EMERGENCY!", "NØD!")
        return starts.any { t.startsWith(it, ignoreCase = true) }
    }

    /** True when the conversation is the emergency channel (the address maps to the name "nød"). */
    fun isEmergencyChannel(conv: String): Boolean {
        if (!conv.startsWith("ch:")) return false
        val name = Node.channels.value[conv.removePrefix("ch:")] ?: return false
        return name.removePrefix("#") == Emergency.CHANNEL
    }

    /** Mutes a conversation for eight hours, or unmutes it. */
    fun toggleMute(conv: String) {
        val m = Node.prefs.mutedChats.filterValues { it > System.currentTimeMillis() }.toMutableMap()
        val on = m.remove(conv) == null
        if (on) m[conv] = System.currentTimeMillis() + MUTE_MS
        Node.prefs.mutedChats = m
        version.value++
        // The speaker icon goes when the time is up.
        if (on) android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({ version.value++ }, MUTE_MS + 1_000)
    }

    /** Forgets pin and mute of a conversation that has been deleted. */
    fun forget(conv: String) {
        var changed = false
        if (conv in Node.prefs.pinnedChats) { Node.prefs.pinnedChats = Node.prefs.pinnedChats - conv; changed = true }
        if (Node.prefs.mutedChats.containsKey(conv)) { Node.prefs.mutedChats = Node.prefs.mutedChats - conv; changed = true }
        if (changed) version.value++
    }
}
