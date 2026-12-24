package dk.maarse.app

import android.content.Intent
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import dk.maarse.app.ui.AppShell
import dk.maarse.app.ui.MaarseTheme
import dk.maarse.app.ui.NetPage
import dk.maarse.app.ui.Nav
import dk.maarse.app.ui.Screen
import dk.maarse.app.ui.MePage
import dk.maarse.app.ui.Tab

/** The app's one activity. It is exported, so other apps can start it with extras of their own. */
class MainActivity : ComponentActivity() {
    private lateinit var nav: Nav

    /** Starts the node layer and the screens, and handles the intent the app was opened with. */
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Node.init(this)
        FirmwareLibrary.autoUpdate(this)
        // Light or dark follows the system (MaarseTheme), edge to edge.
        enableEdgeToEdge()
        if (Build.VERSION.SDK_INT >= 33) requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), 1)
        // First start: the guide (how to connect, then the account).
        val first = !Node.prefs.onboarded && !Node.prefs.running
        nav = Nav(if (first) Screen.Welcome else Screen.Home)
        // After a restart of the activity (dark/light switch, rotation) the open screens come back.
        savedInstanceState?.getString("nav")?.let { nav.restore(it) }
        if (savedInstanceState == null) handle(intent)
        setContent { MaarseTheme { AppShell(nav) } }
    }

    /** Keeps the open screens across a restart of the activity. */
    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString("nav", nav.save())
    }

    /** The app came to the front: resume the node connection. */
    override fun onStart() {
        super.onStart()
        Node.appVisible = true
        dk.maarse.app.ui.refreshDay()
        Node.resume()
    }

    /** The app left the screen. */
    override fun onStop() {
        Node.appVisible = false
        super.onStop()
    }

    /** A new intent while the app is open. */
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handle(intent)
    }

    /**
     * A tap on a notification: open that conversation, or the alerts, or answer a call. The activity is exported, so
     * these extras can also come from another app; answering therefore needs [answersCall].
     */
    private fun handle(i: Intent?) {
        // "Answer" on the call notification. Without the microphone the call screen asks for it.
        if (answersCall(i) && checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) == android.content.pm.PackageManager.PERMISSION_GRANTED) Calls.answer()
        // The "Are you OK?" warning was tapped.
        if (i?.getStringExtra("open") == "checkin") {
            nav.home(Tab.CHATS)
            nav.go(Screen.Page(dk.maarse.app.ui.MePage.X_OK))
        }
        when (val c = i?.getStringExtra("conv")) {
            null -> {}
            "alerts" -> { nav.home(Tab.YOU); nav.go(Screen.Page(MePage.NETHOME)); nav.go(Screen.Net(NetPage.ALERTS)) }
            else -> if (c.startsWith(SensorAlarms.PREFIX)) {
                nav.home(Tab.YOU)
                nav.go(Screen.Page(MePage.SENSORS))
                nav.go(Screen.Sensor(c.removePrefix(SensorAlarms.PREFIX)))
            } else if (c.startsWith("mc:")) {
                // A MeshCore mention: open that MeshCore conversation.
                val (kind, id) = c.removePrefix("mc:").split(":", limit = 2).let { it[0] to it.getOrElse(1) { "" } }
                val row = Node.meshcoreAccess.value.conversations.firstOrNull { it.kind == kind && it.id == id }
                nav.home(Tab.CHATS)
                dk.maarse.app.ui.MeshCoreMode.on = true
                dk.maarse.app.ui.McNav.open = row ?: Node.McConversation(kind, id, if (kind == "public") "Public" else if (kind == "channel") "#$id" else id.take(8) + "…", "", false, 0, 0)
                Notify.cancel(this, c)
            } else { nav.home(Tab.CHATS); nav.go(Screen.Chat(c)) }
        }
    }

    /** Who may answer a call through this activity. */
    companion object {
        /** The alias of this activity that only this app can start (not exported, see the manifest). */
        const val ANSWER_ACTIVITY = "dk.maarse.app.AnswerCall"

        /**
         * Is [i] "Answer" from our own call notification? Only an intent sent to [ANSWER_ACTIVITY] counts, because
         * another app may start the exported activity with any extra and so open the microphone.
         */
        fun answersCall(i: Intent?): Boolean = i?.component?.className == ANSWER_ACTIVITY && i.getStringExtra("call") == "answer"
    }
}
