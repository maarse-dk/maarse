package dk.maarse.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.size
import androidx.compose.ui.draw.clip
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material.icons.outlined.Smartphone
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import dk.maarse.app.ShareApp
import dk.maarse.app.tr
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * The page for sending the app to a phone nearby: the send button, a code to compare and the steps for the other
 * phone.
 */
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
fun ShareAppPage() {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val blocked = remember { ShareApp.cannotShare(ctx) }
    val size = remember { ShareApp.apkSize(ctx) }
    val fingerprint = remember { ShareApp.sharedFingerprint(ctx) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }

    val pal = Palette.c
    PageIntro("Send the app to a phone nearby. No internet.")
    // The shared chain diagram (dashed lines with dots), as on the other pages.
    ChainCard(listOf(
        androidx.compose.material.icons.Icons.Outlined.Smartphone to tr("Your phone"),
        androidx.compose.material.icons.Icons.Outlined.Share to "Quick Share" + (if (ShareApp.megabytes(size) > 0) "\n" + ShareApp.megabytes(size) + " MB" else ""),
        androidx.compose.material.icons.Icons.Outlined.Smartphone to tr("Their phone"),
    ), Modifier.padding(top = 8.dp))
    if (blocked != null) {
        Hint(tr(blocked))
    } else {
        PrimaryButton(if (busy) "Getting ready…" else "Send the app", {
            busy = true; error = ""
            scope.launch {
                val file = runCatching { withContext(Dispatchers.IO) { ShareApp.prepare(ctx) } }
                busy = false
                file.onSuccess { runCatching { ctx.startActivity(ShareApp.chooser(ctx, it)) }.onFailure { error = "Could not open the share list." } }
                    .onFailure { error = "Could not copy the app. Is there room on this phone?" }
            }
        }, Modifier.padding(horizontal = 16.dp, vertical = 8.dp), enabled = !busy)
        if (error.isNotEmpty()) Text(tr(error), Modifier.padding(horizontal = 16.dp), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
        PageNote(tr("The file is {0}. Quick Share takes under a minute, Bluetooth several minutes.", if (ShareApp.megabytes(size) > 0) tr("about {0} MB", ShareApp.megabytes(size)) else tr("a small file")))
    }

    GroupTitle("App code: must be the same on both phones")
    if (fingerprint != null) androidx.compose.foundation.layout.FlowRow(Modifier.fillMaxWidth().padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp, androidx.compose.ui.Alignment.CenterHorizontally), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        // A short code people can compare at a glance: the first 3 bytes. The whole fingerprint is in the Advanced view.
        fingerprint.filter { it.isLetterOrDigit() }.uppercase().take(6).chunked(2).forEach { g ->
            androidx.compose.foundation.layout.Box(Modifier.clip(Radius.field).background(pal.surface).padding(horizontal = 12.dp, vertical = 8.dp)) {
                androidx.compose.material3.Text(g, fontFamily = FontFamily.Monospace, style = Type.rowTitle.copy(fontWeight = androidx.compose.ui.text.font.FontWeight.Bold), color = pal.text)
            }
        }
    } else PageNote(tr("Android does not show this phone's app code."))
    PageNote("If the codes differ, do not use the app.")
    if (fingerprint != null && SettingsView.advanced) PageNote(tr("Whole fingerprint: {0}", ShareApp.groupFingerprint(fingerprint, perLine = 16)))

    GroupTitle("On the other phone")
    Group {
        listOf(
            "Allow \"Install unknown apps\"" to "Once, for the app you open the file from",
            "Open the file and install" to "Accept it in Quick Share or Bluetooth first",
            "Compare the app code" to "You › Share Må:rse",
        ).forEachIndexed { i, (t, sub) ->
            ListRow(t, sub = tr(sub), leading = {
                androidx.compose.foundation.layout.Box(Modifier.size(26.dp).clip(androidx.compose.foundation.shape.CircleShape).background(pal.accentContainer), contentAlignment = androidx.compose.ui.Alignment.Center) {
                    androidx.compose.material3.Text("${i + 1}", style = Type.rowSub.copy(fontWeight = androidx.compose.ui.text.font.FontWeight.Bold), color = pal.accent)
                }
            }, trailing = Trailing.None)
            if (i < 2) RowDivider(56.dp)
        }
    }
    if (SettingsView.advanced) PageNote("If Må:rse is already on that phone, it is updated and keeps its chats. Android only does this when both apps come from the same maker key. If it refuses, remove the old app first, but that also removes its chats.")
}
