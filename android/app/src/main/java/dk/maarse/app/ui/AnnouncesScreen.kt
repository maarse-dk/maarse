package dk.maarse.app.ui

import androidx.compose.material3.Icon
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.outlined.Public
import androidx.compose.material.icons.outlined.Person
import androidx.compose.material.icons.outlined.CellTower
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dk.maarse.app.Node
import dk.maarse.app.Pages
import dk.maarse.app.tr

/**
 * Who announces themselves, live: repeaters, then people and other radios, named ones first, then by signal and time.
 * A second view lists nodes sharing Pages, favourites first, but nothing in this function switches to it or sets the
 * search text.
 */
@Composable
fun AnnouncesPage(onUser: (String) -> Unit = { PagesNav.contact(it) }) {
    val list by Node.announces.collectAsState()
    val nodes by Node.nodes.collectAsState()
    val v = Pages.version.collectAsState().value
    var tab by remember { mutableIntStateOf(0) }
    var query by remember { mutableStateOf("") }
    val q = query.trim().lowercase()
    /** Whether an address, its name or the extra text matches the search. */
    fun match(a: String, extra: String = "") = q.isEmpty() || Node.label(a).lowercase().contains(q) || a.startsWith(q) || extra.lowercase().contains(q)
    Column(Modifier.fillMaxSize()) {
        val now = System.currentTimeMillis()
        val last = remember(list) { list.groupBy { it.first }.mapValues { e -> e.value.maxOf { it.third } } }
        if (tab == 0) {
            // One line per node (the newest announce), grouped as in the mockup: repeaters, then people and other nodes.
            val live = list.filter { match(it.first) }.distinctBy { it.first }.take(100)
            val (reps, rest) = live.partition { nodes[it.first]?.let { n -> kindOf(n) == NodeKind.REPEATER } == true }
            LazyColumn {
                item { PageIntro("Radios and repeaters heard right now.") }
                if (live.isEmpty()) item { EmptyScene(Scene.RADIO, tr("Nobody heard yet"), tr("Devices announce themselves every few hours (on the internet every ten minutes). They show up here while you are connected.")) }
                for ((title, part) in listOf("Repeaters" to reps, (if (SettingsView.advanced) "People and other nodes" else "People and other radios") to rest)) {
                    if (part.isEmpty()) continue
                    item { GroupTitle(title) }
                    item {
                        val ranked = part.sortedWith(compareByDescending<Triple<String, Int, Long>> { !isUnnamed(friendlyName(Node.label(it.first))) }
                            .thenByDescending { snrOf(it.first) ?: -999 }.thenByDescending { it.third })
                        CappedGroup(ranked, keep = { !isUnnamed(friendlyName(Node.label(it.first))) || Node.nicknames.value.containsKey(it.first) }, stateKey = "announces-$title") { (addr, hops, at), last ->
                            val n = nodes[addr]
                            val (name, code) = listName(Node.label(addr))
                            val sub = listOfNotNull(n?.let { kindLabel(it) }, hopsPlain(hops), if (addr in Pages.sharing) tr("has Pages") else null, ago(now - at), code).joinToString(" · ")
                            ListRow(name, raw = true, sub = sub,
                                leading = { Tile(if (title == "Repeaters") Icons.Outlined.CellTower else Icons.Outlined.Person, if (title == "Repeaters") Category.NETWORK else Category.PEOPLE) },
                                trailing = Trailing.Custom { Row(verticalAlignment = Alignment.CenterVertically) { snrOf(addr)?.let { SignalBadge(it) }; Icon(Icons.AutoMirrored.Outlined.KeyboardArrowRight, null, tint = Palette.c.textSub) } },
                                onClick = { onUser(addr) })
                            if (!last) RowDivider(60.dp)
                        }
                    }
                }
                item {
                    Group(Modifier.padding(top = 12.dp)) {
                        NavRow("Pages being announced", Icons.Outlined.Public, sub = tr("In Explore"), last = true) { PagesNav.open() }
                    }
                }
            }
        } else {
            val sites = remember(v, list, q) {
                (Pages.favPages + Pages.sharing).distinct().filter { match(it, Pages.siteTitle(it)) }
                    .sortedWith(compareByDescending<String> { Pages.isFav('p', it) }.thenByDescending { last[it] ?: 0L })
            }
            if (sites.isEmpty()) Hint(if (q.isNotEmpty()) "No page matches." else "No radio sharing pages heard yet. A host with pages/index.mu says so in every announce.")
            LazyColumn {
                items(sites, key = { it }) { addr ->
                    val t = Pages.siteTitle(addr)
                    val when_ = last[addr]?.let { tr("announced {0}", ago(now - it)) } ?: tr("visited earlier")
                    Line(addr, if (t.isEmpty()) when_ else Node.label(addr) + " · " + when_, 'p', title = t.ifEmpty { Pages.siteName(addr).let { if (it.isEmpty()) null else Node.nicknames.value[addr] ?: "~$it" } },
                        action = { Button(onClick = { Pages.open("maarse://$addr/"); PagesNav.open() }, Modifier.heightIn(min = 48.dp)) { Text("Open") } }) {
                        Pages.open("maarse://$addr/"); PagesNav.open()
                    }
                }
            }
        }
    }
}

/** A row for a node in the list of shared pages: favourite star, avatar, name, a second line and an optional action. */
@Composable
private fun Line(addr: String, sub: String, kind: Char, title: String? = null, action: (@Composable () -> Unit)? = null, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(start = 4.dp, end = 16.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        FavStar(kind, addr)
        Avatar(avatarTitle(Node.label(addr)), addr)
        Column(Modifier.weight(1f)) {
            Text(title ?: friendlyName(Node.label(addr)), fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
            Text(sub, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        action?.invoke()
    }
}

/** How long ago, in seconds, minutes, hours or days. */
private fun ago(ms: Long): String {
    val s = ms / 1000
    return when {
        s < 60 -> tr("{0} s ago", s)
        s < 3600 -> tr("{0} min ago", s / 60)
        s < 86400 -> tr("{0} h ago", s / 3600)
        else -> tr("{0} d ago", s / 86400)
    }
}

/** Lets the Announces page jump to the Pages screen and to a contact (set by the shell). */
object PagesNav {
    var open: () -> Unit = {}
    var contact: (String) -> Unit = {}
}
