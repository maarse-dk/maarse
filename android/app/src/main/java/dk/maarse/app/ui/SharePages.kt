package dk.maarse.app.ui

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Download
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.draw.clip
import androidx.compose.ui.Alignment
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.runtime.collectAsState
import androidx.compose.material3.Text as RawText
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dk.maarse.app.Node
import dk.maarse.app.tr
import org.json.JSONObject
import java.net.URLEncoder

/** The + in Your Pages' top bar. */
object SharePagesNav {
    var newPage by mutableStateOf(false)
    /** The empty page has its own button, so the + is left out. */
    var empty by mutableStateOf(false)
}

/**
 * Your pages: the page files of this phone's own host. Only a node that passes traffic on for others
 * (repeater, relay or anchor) shares them; a client does not. Same page as Settings > Your pages on the PC client.
 */
@Composable
fun SharePagesPage() {
    var status by remember { mutableStateOf<String?>(null) }
    var index by remember { mutableStateOf(false) }
    var files by remember { mutableStateOf<List<Pair<String, Long>>>(emptyList()) }
    var err by remember { mutableStateOf("") }
    var reload by remember { mutableIntStateOf(0) }
    var editing by remember { mutableStateOf<String?>(null) }
    var newName by remember { mutableStateOf("") }
    val ctx = androidx.compose.ui.platform.LocalContext.current
    var note by remember { mutableStateOf("") }
    /** Shows how an import went and reloads the list. */
    fun report(r: dk.maarse.app.PagesImport.Result) {
        note = (if (r.copied > 0) tr("{0} files added.", r.copied) + " " else "") + r.skipped.take(3).joinToString("; ") { tr(it) }
        reload++
    }
    val pickFiles = androidx.activity.compose.rememberLauncherForActivityResult(androidx.activity.result.contract.ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isNotEmpty()) Thread { val r = dk.maarse.app.PagesImport.importFiles(ctx, uris); Node.post { report(r) } }.start()
    }
    val pickFolder = androidx.activity.compose.rememberLauncherForActivityResult(androidx.activity.result.contract.ActivityResultContracts.OpenDocumentTree()) { tree ->
        if (tree != null) Thread { val r = dk.maarse.app.PagesImport.importTree(ctx, tree); Node.post { report(r) } }.start()
    }
    LaunchedEffect(reload) {
        // Files a computer put in the USB folder come in first.
        Thread { val r = dk.maarse.app.PagesImport.syncInbox(ctx); if (r.copied > 0) Node.post { note = tr("{0} files added.", r.copied) } }.start()
        Node.hostCall("GET", "/api/pages/status") { code, body ->
            if (code == 200) runCatching { JSONObject(body).let { status = it.optString("state"); index = it.optBoolean("index") } }
            else { err = ""; files = dk.maarse.app.PagesImport.listFiles(ctx) }
        }
        Node.hostCall("GET", "/api/pages/files") { code, body ->
            if (code == 200) runCatching {
                val a = JSONObject(body).getJSONArray("files")
                files = (0 until a.length()).map { a.getJSONObject(it) }.filter { !it.optBoolean("dir") }.map { it.getString("path") to it.optLong("size") }
            }
        }
    }
    var importing by remember { mutableStateOf(false) }
    // The + in the top bar asks for the name of a new page.
    if (SharePagesNav.newPage) EditSheet("New page", { SharePagesNav.newPage = false }) {
        OutlinedTextField(newName, { newName = it }, Modifier.fillMaxWidth(), singleLine = true, label = { Text("Name, e.g. index.mu") })
        PrimaryButton("Create", {
            val n = newName.trim().trimStart('/')
            if (n.isNotEmpty()) { editing = if (Regex(".*\\.[A-Za-z0-9]+$").matches(n)) n else "$n.mu"; newName = ""; SharePagesNav.newPage = false }
        }, enabled = newName.isNotBlank())
    }
    if (importing) Sheet("Import", { importing = false }) {
        Group {
            ListRow("Import files", sub = tr("Pages (.mu) and pictures from this phone"), leading = { Tile(Icons.Outlined.Description) }, onClick = { importing = false; pickFiles.launch(arrayOf("*/*")) }); RowDivider(60.dp)
            ListRow("Import a folder", sub = tr("A whole folder, with its picture folders"), leading = { Tile(Icons.Outlined.Folder) }, onClick = { importing = false; pickFolder.launch(null) })
        }
        dk.maarse.app.PagesImport.inbox(ctx)?.let { PageNote(tr("From a computer: connect the phone with a USB cable and put files in the folder {0}. They are added when you open this page and when the app starts.", "Android/data/com.nullkit.dk.maarse/files/pages")) }
        androidx.compose.foundation.layout.Spacer(Modifier.padding(top = 12.dp))
    }
    val me by Node.me.collectAsState()
    val pages = files.filter { it.first.endsWith(".mu", true) }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        val nothing = status != "sharing" && pages.isEmpty()
        LaunchedEffect(nothing, status) { SharePagesNav.empty = nothing && status != "needs_role" }
        if (nothing) {
            // Nothing shared yet: one picture and one way on.
            EmptyScene(Scene.PAGE, tr("This phone does not share Pages yet"), tr(if (status == "needs_role") "Pages are shared by a device that passes messages on for others. To share from this phone, change its role to Repeater." else "Write a page or import one, and others can open it over the radio."),
                button = tr(if (status == "needs_role") "Open Role and regions" else "Share your own Pages"), onButton = { if (status == "needs_role") PageNav.open(MePage.RADIO) else importing = true })
            if (err.isNotEmpty()) PageNote(err)
            if (note.isNotEmpty()) PageNote(note)
            return@Column
        }
        // The state as one chip: sharing (and from which host), or why not.
        val sharing = status == "sharing"
        Row(Modifier.padding(horizontal = 16.dp).clip(Radius.pill).background(if (sharing) Palette.c.accentContainer else Palette.c.surface).padding(horizontal = 12.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Box(Modifier.size(8.dp).clip(CircleShape).background(if (sharing) Palette.c.ok else Palette.c.warn))
            RawText(when (status) {
                "sharing" -> tr("Sharing Pages · host: {0}", me?.name?.ifBlank { null } ?: tr("this phone")) + if (index) "" else " · " + tr("no front page yet")
                "needs_role" -> tr("Not sharing: the node is a client")
                "off" -> tr("Pages are switched off on the host")
                else -> tr("Not known yet")
            }, style = Type.rowSub.copy(fontWeight = FontWeight.SemiBold), color = Palette.c.text)
        }
        GroupTitle("Your Pages")
        Group {
            if (files.isEmpty()) ListRow("No Pages yet", sub = tr("Write one with + or import one"), trailing = Trailing.None)
            files.forEachIndexed { i, (path, size) ->
                val mu = path.endsWith(".mu", true)
                ListRow(path, raw = true, sub = if (size < 1024) tr("{0} bytes", size) else tr("{0} KB", String.format(java.util.Locale.US, "%.1f", size / 1024.0)),
                    leading = { Tile(if (mu) Icons.Outlined.Description else Icons.Outlined.Image) },
                    trailing = if (mu) Trailing.Custom { TagPill(if (sharing) "Published" else "Draft", if (sharing) TagKind.NEW else TagKind.NEUTRAL) } else Trailing.None,
                    onClick = if (mu) ({ editing = path }) else null)
                if (i < files.lastIndex) RowDivider(60.dp)
            }
        }
        Group(Modifier.padding(top = 8.dp)) {
            me?.addr?.let { a -> ListRow("Copy the address", sub = "maarse://" + a.take(8) + "…", leading = { Tile(Icons.Outlined.ContentCopy) }, trailing = Trailing.None, onClick = { copy(ctx, "Pages address", "maarse://$a/") }); RowDivider(60.dp) }
            ListRow("Import", sub = tr("Files or a folder from this phone or a computer"), leading = { Tile(Icons.Outlined.Download) }, onClick = { importing = true })
        }
        if (err.isNotEmpty()) PageNote(err)
        if (note.isNotEmpty()) PageNote(note)
    }
    editing?.let { path ->
        var text by remember(path) { mutableStateOf("") }
        var msg by remember(path) { mutableStateOf("") }
        val q = URLEncoder.encode(path, "UTF-8")
        LaunchedEffect(path) { Node.hostCall("GET", "/api/pages/file?path=$q") { code, body -> if (code == 200) text = body } }
        EditSheet(path, { editing = null }) {
            OutlinedTextField(text, { text = it }, Modifier.fillMaxWidth().heightIn(min = 240.dp), label = { Text("Page (.mu)") })
            if (msg.isNotEmpty()) Hint(msg)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = {
                    Node.hostCall("PUT", "/api/pages/file?path=$q", text) { code, body -> if (code == 200) { editing = null; reload++ } else msg = "Not saved: $body" }
                }, Modifier.heightIn(min = 48.dp)) { Text("Save") }
                TextButton(onClick = {
                    Node.hostCall("DELETE", "/api/pages/file?path=$q") { code, body -> if (code == 200) { editing = null; reload++ } else msg = "Not deleted: $body" }
                }, Modifier.heightIn(min = 48.dp)) { Text("Delete") }
            }
        }
    }
}
