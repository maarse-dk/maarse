package dk.maarse.app.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dk.maarse.app.DhtCheck
import dk.maarse.app.tr

/** Experimental > DHT check: asks the host whether the backbone DHT works as intended. */
@Composable
fun DhtPage() {
    val run by DhtCheck.run.collectAsState()
    val busy = run?.done == false
    Column(Modifier.fillMaxWidth()) {
        // Mockup: one line, the button, then the result.
        PageIntro("Asks the host whether the backbone DHT works as it should.")
        PrimaryButton(if (busy) "Checking…" else "Check now", { DhtCheck.start() }, Modifier.padding(horizontal = 16.dp, vertical = 8.dp), enabled = !busy)
        if (SettingsView.advanced) WhyCard("Do the contacts answer, can the other hosts find the records this host publishes, do they agree where an address is, and does a lookup succeed. Needs a host; costs a few internet requests, no radio airtime.", "Why?")
        val r = run
        if (r != null) {
            GroupTitle("Result")
            Card2 {
                if (r.done) {
                    val worst = DhtCheck.worst(r)
                    Text(
                        if (worst >= 3) "The DHT has a problem." else if (worst == 2) "The DHT works, with things to look at." else "The DHT works.",
                        fontWeight = FontWeight.SemiBold,
                    )
                }
                for (l in r.lines) Text(
                    "${tr(DhtCheck.LEVELS.getOrElse(l.level) { "" })}: ${l.text}",
                    style = MaterialTheme.typography.bodyMedium,
                    color = when (l.level) { 3 -> Color(0xFFD1453B); 2 -> Color(0xFFB8860B); else -> MaterialTheme.colorScheme.onSurfaceVariant },
                )
            }
        }
    }
}
