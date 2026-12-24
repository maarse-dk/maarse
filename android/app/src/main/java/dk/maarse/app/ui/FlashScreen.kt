package dk.maarse.app.ui

import androidx.compose.foundation.layout.heightIn
import androidx.compose.ui.Alignment
import androidx.compose.foundation.clickable
import androidx.compose.material3.Text as RawText
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.sp
import androidx.compose.ui.text.style.TextAlign
import android.net.Uri
import android.view.WindowManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton

import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import dk.maarse.app.FirmwareLibrary
import dk.maarse.app.FlashBoard
import dk.maarse.app.Node
import dk.maarse.app.Flasher
import dk.maarse.app.tr

/** "New radio by cable": choose the board, plug it in, press Install. */
@Composable
fun FlashSection(onClose: () -> Unit) {
    val ctx = LocalContext.current
    val view = LocalView.current
    val state by Flasher.state.collectAsState()
    var board by remember { mutableStateOf(FlashBoard.ALL.first()) }
    var own by remember { mutableStateOf<Uri?>(null) }
    var readError by remember { mutableStateOf(false) }
    // Never remembered: erasing is chosen anew each time.
    var erase by remember { mutableStateOf(false) }
    var confirm by remember { mutableStateOf(false) }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { own = it; readError = false }

    // The screen stays on while the board is written.
    DisposableEffect(state.busy) {
        view.keepScreenOn = state.busy
        onDispose { view.keepScreenOn = false }
    }
    DisposableEffect(Unit) { onDispose { Flasher.reset() } }
    LaunchedEffect(Unit) { FirmwareLibrary.refresh(ctx) }
    LaunchedEffect(state.done) { if (state.done) erase = false }

    /**
     * Reads the person's own firmware file, if one was chosen, and starts writing the board; an unreadable file is
     * only flagged.
     */
    fun install() {
        val uri = own
        val bytes = uri?.let { runCatching { ctx.contentResolver.openInputStream(it)!!.use { s -> s.readBytes() } }.getOrNull() }
        readError = uri != null && bytes == null
        if (!readError) Flasher.install(ctx, board, bytes, erase)
    }

    var step by remember { mutableStateOf(0) }
    var variants by remember { mutableStateOf(board.gateway) }
    val p = Palette.c
    val failed = state.error.isNotEmpty() || readError
    // The mockup's order; the technical variants (gateways) come last.
    val order = listOf("heltec-v4", "heltec-v3", "wismesh-tag", "heltec-t114", "xiao-nrf52840", "xiao-esp32s3")
    val shown = FlashBoard.ALL.filter { variants || !it.gateway }.sortedBy { order.indexOf(it.id).let { i -> if (i < 0) order.size else i } }

    FullGuide {
        GuideScaffold(
            "New radio by cable", if (state.busy || state.done || failed) 2 else step, 3,
            onBack = { if (state.busy) Unit else if (step > 0 && !state.done && !failed) step-- else onClose() },
            onClose = { if (!state.busy) onClose() },
            primary = when {
                state.busy -> null
                state.done && !failed -> "Done"
                failed -> "Try again"
                step < 2 -> "Continue"
                else -> "Install"
            },
            onPrimary = {
                when {
                    state.done && !failed -> { Flasher.reset(); onClose() }
                    failed -> { readError = false; Flasher.reset(); step = 2 }
                    step < 2 -> step++
                    erase -> confirm = true
                    else -> install()
                }
            },
        ) {
            when {
                state.busy -> {
                    GuideQuestion(Scene.CABLE, "Installing", "Do not unplug the cable.")
                    Card2(Modifier.padding(horizontal = 16.dp)) {
                        RawText(tr(state.step), style = Type.rowTitle, color = p.text)
                        if (state.progress >= 0f) {
                            LinearProgressIndicator(progress = { state.progress }, modifier = Modifier.fillMaxWidth().padding(top = 12.dp).height(10.dp).clip(Radius.pill), color = p.accent, trackColor = p.surface2)
                            RawText("${(state.progress * 100).toInt()} %", style = Type.rowSub, color = p.textSub)
                        } else LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 12.dp).clip(Radius.pill), color = p.accent, trackColor = p.surface2)
                    }
                }
                state.done && !failed -> if (board.gateway) GuideResult(true, tr("The firmware is on the radio"), tr(state.step))
                    else GuideResult(true, tr("Må:rse is on the radio"), tr("Set it up now: purpose, name, place and code."))
                failed -> {
                    GuideResult(false, tr(if (readError) "Could not read the file." else "The radio does not answer"), tr(if (readError) "Choose the file again." else state.error))
                    GroupTitle("Try this")
                    Group {
                        ListRow("Unplug the cable and plug it in again", trailing = Trailing.None); RowDivider(16.dp)
                        ListRow("Hold the BOOT button while you plug it in", trailing = Trailing.None); RowDivider(16.dp)
                        ListRow("Use a cable that can carry data", trailing = Trailing.None)
                    }
                }
                step == 0 -> {
                    GuideQuestion(Scene.RADIO, "Which radio is it?", "Put Må:rse on a new radio, or repair one, with a USB cable from the phone.")
                    GuideNote("Tip: the name is printed on the board or on its box.")
                    Group {
                        shown.forEachIndexed { i, b ->
                            ListRow(boardName(b), sub = boardSub(b), trailing = Trailing.Radio(b == board),
                                onClick = { board = b; own = null; erase = false; Flasher.reset() })
                            if (i < shown.lastIndex) RowDivider(16.dp)
                        }
                    }
                    if (!variants) Quiet("Advanced: show technical variants") { variants = true }
                }
                step == 1 -> {
                    GuideQuestion(Scene.CABLE, "Plug it in", "Plug the radio into the phone's USB port. Use a cable that can carry data.")
                    Group {
                        SwitchRow("Erase everything on the radio", "Factory reset. Leave it off for an ordinary update.", erase, last = true) { erase = it }
                    }
                    if (erase) GuideNote("This cannot be undone. The radio loses its identity, name, radio settings, contacts, administrators, stored messages, sensor setup and Bluetooth pairings. Afterwards it is a new radio that others have to add again.", bad = true)
                    WhyCard("A new board has no Må:rse yet, so the phone writes it over the cable. Android asks once whether Må:rse may use the USB device: tap Allow.", "Why a cable?")
                }
                else -> {
                    GuideQuestion(null, "Ready to install")
                    if (board.untested) GuideNote("This screen version has not been tested on a board yet. If it does not work, flash another firmware over USB again.", bad = true)
                    if (board.hybrid) {
                        GuideNote("Settings do not carry over from the plain MeshCore gateway to the hybrid repeater. Set up Wi-Fi and pairing again, and check the radio settings.", bad = true)
                        GuideNote("A board that already ran a MeshCore repeater keeps its name, identity, radio settings and passwords. The plain gateway settings stay on the board and come back if you flash the plain gateway again. Erase everything removes the identity and the settings of both.")
                    } else if (board.gateway) {
                        GuideNote("Settings do not carry over from the hybrid repeater to the plain MeshCore gateway. Its MQTT and remote management stop, and you set up Wi-Fi and pairing again unless the board was a plain gateway before.", bad = true)
                        GuideNote("The MeshCore identity stays. The hybrid settings stay on the board and come back if you flash the hybrid again. Erase everything removes the identity and the settings of both.")
                    }
                    Group {
                        ListRow("Radio", trailing = Trailing.Value(boardName(board))); RowDivider(16.dp)
                        ListRow("Version", trailing = Trailing.Value(tr(if (own != null) "Your own file" else "Newest, from this phone or the internet"))); RowDivider(16.dp)
                        ListRow("Settings", trailing = Trailing.Value(tr(if (erase) "Erased" else "Kept")), titleColor = if (erase) p.bad else androidx.compose.ui.graphics.Color.Unspecified)
                    }
                    Quiet(if (own == null) "Use my own firmware file instead" else "Using your own file. Choose another") { pick.launch(arrayOf("*/*")) }
                    Hint("Without your own file the newest version is downloaded from the internet first.")
                    FirmwareKept()
                }
            }
        }
    }
    if (confirm) ConfirmDialog("Erase everything?", "The radio's identity and everything stored on it is removed. It cannot be brought back.", "Yes, erase the radio", { confirm = false; install() }, { confirm = false })
}

/** The short name people know a board by; the technical variants say what they are in a second line. */
private fun boardName(b: FlashBoard): String = when (b.id) {
    "heltec-v4" -> "Heltec V4"
    "heltec-v3" -> "Heltec V3"
    "heltec-t114" -> "Heltec T114"
    "xiao-esp32s3" -> "Seeed XIAO ESP32-S3"
    "xiao-nrf52840" -> "Seeed XIAO nRF52840"
    "heltec-v4-gateway" -> "Heltec V4 (OLED)"
    "heltec-v4-tft-gateway" -> "Heltec V4 (TFT)"
    "heltec-v4-hybrid" -> "Heltec V4 (OLED)"
    "heltec-v4-hybrid-tft" -> "Heltec V4 (TFT)"
    else -> b.name
}

/** What a technical variant is; the two gateway kinds share their board names. */
@Composable
private fun boardSub(b: FlashBoard): String? = when {
    b.untested -> tr("Hybrid repeater, not tested on a board yet")
    b.hybrid -> tr("Hybrid repeater")
    b.gateway -> tr("MeshCore gateway")
    else -> null
}

/** A centred text button at least 48 dp high. */
@Composable
private fun Quiet(text: String, onClick: () -> Unit) {
    androidx.compose.foundation.layout.Box(Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable(onClick = onClick), contentAlignment = Alignment.Center) {
        Text(text, style = Type.button, color = Palette.c.accent)
    }
}

/**
 * The "Without internet" group: the switch that keeps the newest firmware on this phone, what is kept, and a button to
 * look again.
 */
@Composable
internal fun FirmwareKept() {
    val ctx = LocalContext.current
    val status by FirmwareLibrary.status.collectAsState()
    var keep by remember { mutableStateOf(Node.prefs.keepFirmware) }

    GroupTitle("Without internet")
    Group {
        SwitchRow("Keep the newest firmware on this phone", "About 7 MB, fetched on Wi-Fi when a new version comes", keep, last = true) {
            keep = it
            Node.prefs.keepFirmware = it
            if (it) FirmwareLibrary.update(ctx) else FirmwareLibrary.remove(ctx)
        }
    }
    if (!keep) return
    Hint(
        when {
            status.busy -> "Fetching firmware…"
            status.files == 0 -> "Nothing is kept yet."
            else -> tr("Version {0} is on this phone, for {1} kinds of radio.", status.version.ifEmpty { "?" }, status.files)
        },
    )
    if (status.error.isNotEmpty()) Text(tr(status.error), Modifier.padding(horizontal = 16.dp), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
    SecondaryButton("Look for a new version now", { FirmwareLibrary.update(ctx) }, Modifier.padding(horizontal = 16.dp, vertical = 4.dp), enabled = !status.busy)
}
