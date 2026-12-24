package dk.maarse.app

import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.Person
import androidx.core.app.RemoteInput

/**
 * Message notifications the way Android Auto needs them: the messages themselves (so they can be read aloud),
 * and the actions "reply" and "mark as read", which the car calls. Both actions are invisible on the phone.
 */
object CarActions {
    const val REPLY = "dk.maarse.app.REPLY"
    const val MARK_READ = "dk.maarse.app.MARK_READ"
    const val CONV = "conv"
    const val TEXT = "reply"

    /** The person using the app. */
    fun self(): Person = Person.Builder().setName(tr("Me")).setKey(CarInbox.SELF).build()

    /**
     * The [Person] of a message line: [self] for one's own, else the sender's name and key, with "?" and [conv] in
     * place of blank ones.
     */
    fun person(line: CarInbox.Line, conv: String): Person =
        if (line.mine) self() else Person.Builder().setName(line.senderName.ifBlank { "?" }).setKey(line.senderKey.ifBlank { conv }).build()

    /**
     * Turns [n] into a conversation notification for [conv] with the unread messages and the two car actions.
     * [title] and [text] are used only when the database gives no unread message.
     */
    fun apply(ctx: Context, n: NotificationCompat.Builder, conv: String, title: String, text: String, mention: Boolean) {
        val unread = maxOf(1, Node.unread.value[conv] ?: 0)
        val c = CarInbox.conversation(conv, Node.convTitle(conv), Node.db.messages(conv, CarInbox.MESSAGES), unread, Node::label)
        val style = NotificationCompat.MessagingStyle(self())
        if (c != null) {
            if (c.group) {
                style.setGroupConversation(true)
                style.conversationTitle = if (mention) c.title + " · " + tr("mentioned you") else c.title
            }
            c.lines.filter { !it.read }.forEach { style.addMessage(it.text, it.ts, person(it, conv)) }
        }
        if (style.messages.isEmpty()) {
            val from = Person.Builder().setName(CarInbox.spokenName(title)).setKey(conv).build()
            style.addMessage(text, System.currentTimeMillis(), from)
        }
        n.setStyle(style)
        addActions(ctx, n, conv)
    }

    /** Adds "Reply" and "mark as read" for [conv] to [n] as invisible actions. */
    fun addActions(ctx: Context, n: NotificationCompat.Builder, conv: String) {
        val reply = NotificationCompat.Action.Builder(R.drawable.ic_stat, tr("Reply"), intent(ctx, REPLY, conv, mutable = true))
            .addRemoteInput(RemoteInput.Builder(TEXT).setLabel(tr("Reply")).build())
            .setSemanticAction(NotificationCompat.Action.SEMANTIC_ACTION_REPLY).setShowsUserInterface(false).build()
        val read = NotificationCompat.Action.Builder(R.drawable.ic_stat, tr("Mark as read"), intent(ctx, MARK_READ, conv, mutable = false))
            .setSemanticAction(NotificationCompat.Action.SEMANTIC_ACTION_MARK_AS_READ).setShowsUserInterface(false).build()
        n.addInvisibleAction(reply).addInvisibleAction(read)
    }

    /** The intent behind a notification action, one per conversation. */
    private fun intent(ctx: Context, action: String, conv: String, mutable: Boolean): PendingIntent {
        // The data keeps the intents of different conversations apart.
        val i = Intent(ctx, CarActionService::class.java).setAction(action)
            .setData(Uri.fromParts("maarse-conv", conv, null)).putExtra(CONV, conv)
        // A reply needs a mutable intent: Android writes the dictated text into it.
        val kind = if (!mutable) PendingIntent.FLAG_IMMUTABLE else if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0
        return PendingIntent.getService(ctx, 0, i, PendingIntent.FLAG_UPDATE_CURRENT or kind)
    }
}

/** Receives "reply" and "mark as read" from a message notification. */
class CarActionService : Service() {
    /** The service is not bound to. */
    override fun onBind(intent: Intent?): IBinder? = null

    /** Runs a notification action: a reply or "mark as read"; for a sensor alarm, takes the notification away and marks it seen only on a reply. */
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val conv = intent?.getStringExtra(CarActions.CONV)
        if (conv != null && conv.startsWith(SensorAlarms.PREFIX)) {
            val node = conv.removePrefix(SensorAlarms.PREFIX)
            // Hearing it is not the same as having dealt with it: only an answer marks the alarm as seen.
            if (intent.action == CarActions.REPLY) Sensors.dismiss(node)
            SensorAlarms.cancel(this, node)
        } else if (conv != null) when (intent.action) {
            CarActions.REPLY -> RemoteInput.getResultsFromIntent(intent)?.getCharSequence(CarActions.TEXT)
                ?.let { Node.reply(conv, it.toString()) }
            CarActions.MARK_READ -> Node.markRead(conv)
        }
        stopSelf(startId)
        return START_NOT_STICKY
    }
}
