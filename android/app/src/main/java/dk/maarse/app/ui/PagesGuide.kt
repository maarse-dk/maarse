package dk.maarse.app.ui

import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Language
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dk.maarse.app.Node
import dk.maarse.app.Pages
import dk.maarse.app.tr
import kotlinx.coroutines.delay

// The guide "Get started with Pages" (Explore): what a Page is, the Pages servers nearby, fetching one, and the result.

/** The steps of the Pages guide. */
private enum class ReadStep { WHAT, WHICH, FETCH, OPEN, FAILED }

/**
 * The guide "Get started with Pages": what a Page is, choosing a Pages server heard nearby, fetching its front page
 * for up to 90 s, and the result.
 */
@Composable
internal fun PagesReadGuide(onClose: () -> Unit) {
    Pages.version.collectAsState().value
    var step by rememberSaveable { mutableStateOf(ReadStep.WHAT) }
    var chosen by rememberSaveable { mutableStateOf(Pages.sharing.firstOrNull() ?: "") }
    var checks by rememberSaveable { mutableStateOf(listOf("run", "wait", "wait")) }
    val order = listOf(ReadStep.WHAT, ReadStep.WHICH, ReadStep.FETCH, ReadStep.OPEN)
    /** The title a Pages server is shown with: its announced title, else its site name, else "Unnamed". */
    fun name(a: String) = Pages.siteTitle(a).ifEmpty { Pages.siteName(a).ifEmpty { tr("Unnamed") } }
    val servers = Pages.sharing.toList()

    // Fetching: ask the node, follow the bytes, then show the front page (or say it did not answer).
    LaunchedEffect(step) {
        if (step != ReadStep.FETCH) return@LaunchedEffect
        checks = listOf("run", "wait", "wait")
        Pages.open("maarse://$chosen/")
        var waited = 0
        while (waited < 90) {
            val u = Pages.url
            if (u != null && Pages.markup(u) != null) break
            if (!Pages.loading && waited > 2 && Pages.status.isNotEmpty()) break
            if (Pages.pageBytes > 0) checks = listOf("done", "run", "wait")
            delay(1000); waited++
        }
        val got = Pages.url?.let { Pages.markup(it) } != null
        checks = if (got) listOf("done", "done", "done") else listOf("done", "bad", "wait")
        delay(400)
        step = if (got) ReadStep.OPEN else ReadStep.FAILED
    }

    GuideScaffold(
        "Get started with Pages", order.indexOf(step).takeIf { it >= 0 } ?: 3, order.size,
        onBack = { when (step) { ReadStep.WHAT -> onClose(); ReadStep.WHICH -> step = ReadStep.WHAT; else -> step = ReadStep.WHICH } },
        onClose = { if (step != ReadStep.OPEN) Pages.home(); onClose() },
        primary = when (step) {
            ReadStep.WHAT -> "Next"; ReadStep.WHICH -> "Open"; ReadStep.FETCH -> null
            ReadStep.OPEN -> "Show the Page"; ReadStep.FAILED -> "Try another"
        },
        primaryEnabled = step != ReadStep.WHICH || chosen.isNotEmpty(),
        onPrimary = {
            when (step) {
                ReadStep.WHAT -> step = ReadStep.WHICH
                ReadStep.WHICH -> step = ReadStep.FETCH
                ReadStep.OPEN -> onClose()
                ReadStep.FAILED -> { Pages.home(); step = ReadStep.WHICH }
                ReadStep.FETCH -> {}
            }
        },
    ) {
        when (step) {
            ReadStep.WHAT -> {
                GuideQuestion(Scene.PAGE, "Pages are small web pages over radio")
                GuideNote("A Page is a few screens of text and pictures that somebody nearby shares. It also works without internet.")
                WhyCard("Pages travel over the radio from device to device, so you can read them where there is no mobile network or internet.")
            }
            ReadStep.WHICH -> {
                GuideQuestion(null, "Pages servers nearby")
                Group {
                    ListRow(plural(servers.size, "Pages server") + " " + tr("heard right now"), raw = true, sub = tr("Announced now in Explore"), trailing = Trailing.None)
                }
                if (servers.isEmpty()) GuideNote("None heard yet. Over radio a server announces itself every few hours, over the internet every ten minutes.")
                else Group {
                    servers.forEachIndexed { i, a ->
                        val nodes = Node.nodes.value
                        val hops = nodes[a]?.hops?.let { h -> hopsPlain(h.coerceAtLeast(0)) }
                        ListRow(name(a), raw = true, sub = hops, trailing = Trailing.Radio(chosen == a), onClick = { chosen = a })
                        if (i < servers.lastIndex) RowDivider(16.dp)
                    }
                }
                Group(Modifier.padding(top = 4.dp)) {
                    ListRow("Type an address instead", sub = tr("If somebody sent you one"), leading = { Tile(Icons.Outlined.Language) }, onClick = { onClose() })
                }
            }
            ReadStep.FETCH -> {
                GuideQuestion(null, tr("Fetching {0}", name(chosen)))
                GuideChecks(listOf(
                    Triple(tr("Asking {0}", name(chosen)), checks[0], ""),
                    Triple(tr("Receiving"), checks[1], if (Pages.pageBytes > 0) tr("{0} bytes", Pages.pageBytes) else ""),
                    Triple(tr("Showing the front page"), checks[2], ""),
                ))
            }
            ReadStep.OPEN -> GuideResult(true, tr("{0} is open", name(chosen)), tr("Save it as a favourite, then it is at the top of Explore."))
            ReadStep.FAILED -> GuideResult(false, tr("{0} did not answer", name(chosen)), tr("It may be too far away right now. Try another, or try again in a moment."))
        }
    }
}
