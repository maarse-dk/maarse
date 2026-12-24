package dk.maarse.app

import android.annotation.SuppressLint
import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.media.AudioAttributes
import android.media.RingtoneManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import kotlinx.coroutines.flow.MutableStateFlow

/**
 * "Are you OK?" on this phone. The deadlines are kept by Android's alarm clock ([AlarmManager.setAlarmClock]), which
 * also fires with the screen off and in Doze, and starts the app again if Android has closed it. The foreground
 * service ([NodeService]) keeps the connection meanwhile.
 */
object CheckIn {
    val trip = MutableStateFlow<CheckInRules.Trip?>(null)

    const val ACTION_WAKE = "dk.maarse.app.CHECKIN_WAKE"
    const val ACTION_OK = "dk.maarse.app.CHECKIN_OK"
    private const val CH_ALARM = "checkin-alarm"
    private const val CH_STATUS = "checkin"
    private const val NOTE_ID = 0x0C

    private lateinit var app: Context
    private val main by lazy { Handler(Looper.getMainLooper()) }
    private var manager: LocationManager? = null
    private val listener = LocationListener { note(it) }

    /** The wall clock in milliseconds. */
    private fun now() = System.currentTimeMillis()
    /** The preferences file of the trip. */
    private fun store() = app.getSharedPreferences("maarse-checkin", Context.MODE_PRIVATE)
    /** The chat ID of the trip's contact. */
    private fun conv(t: CheckInRules.Trip) = "dm:${t.contact}"

    val active get() = trip.value != null

    /** Keeps the application context and reads the saved trip, the first time only; a kept trip is then resumed. */
    fun load(context: Context) {
        if (::app.isInitialized) return
        app = context.applicationContext
        trip.value = store().getString("trip", null)?.let { CheckInRules.parse(it) }
        if (trip.value != null) main.post { resume() }
    }

    /** Keeps the trip, or removes it, in memory and on disk. */
    private fun save(t: CheckInRules.Trip?) {
        trip.value = t
        // Written at once: the process may be closed right after.
        store().edit().apply { if (t == null) remove("trip") else putString("trip", CheckInRules.json(t)) }.commit()
    }

    /** Why a trip cannot be started now, or "". */
    fun blocked(): String = when {
        Node.prefs.mode == Mode.SERVER -> "These tools are not available while this phone runs as a server."
        Node.conn.value.state != Conn.State.ONLINE -> "Connect to your radio first."
        else -> ""
    }

    /** True when the app may post notifications and the warning channel is not switched off. */
    fun notificationsAllowed(context: Context): Boolean {
        val nm = context.getSystemService(NotificationManager::class.java)
        val granted = Build.VERSION.SDK_INT < 33 || context.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
        return granted && nm.areNotificationsEnabled() && nm.getNotificationChannel(CH_ALARM)?.importance != NotificationManager.IMPORTANCE_NONE
    }

    /** Without this Android may ring late: it saves up the alarms of apps while the phone rests. */
    fun exactAllowed(context: Context): Boolean =
        Build.VERSION.SDK_INT < 31 || context.getSystemService(AlarmManager::class.java).canScheduleExactAlarms()

    /**
     * Starts a trip with [contact]: tells the contact, follows the position and sets the alarm clock. Does nothing
     * while a trip runs or when [blocked] gives a reason. The node service is started again so that it may follow the
     * position while another app is on the screen.
     */
    fun start(context: Context, contact: String, everyMin: Int) {
        load(context)
        if (blocked().isNotEmpty() || active) return
        channels()
        save(CheckInRules.start(contact, everyMin, now(), radioPos()))
        Node.sendText("dm:$contact", CheckInRules.startText(everyMin))
        afterRestart(true)
        // Restarted so that it may follow the position while another app is on the screen.
        NodeService.start(app)
        follow()
        show()
        schedule()
    }

    /**
     * "I am OK": the clock starts again. When an alarm message may have left the phone, the contact is told to ignore
     * it.
     */
    fun ok(context: Context) {
        load(context)
        val t = refreshPos(trip.value ?: return)
        // The alarm may have gone out: tell the contact. One still waiting on the phone is simply removed.
        if (t.phase == CheckInRules.Phase.ALARM && withdraw(t)) Node.sendText(conv(t), CheckInRules.clearText())
        save(CheckInRules.ok(t, now()))
        show()
        schedule()
    }

    /** Ends the trip: withdraws a waiting alarm, tells the contact and takes down the alarm clock and notification. */
    fun end(context: Context) {
        load(context)
        val t = trip.value ?: return
        if (!Node.prefs.running && Node.prefs.mode != Mode.SERVER) Node.start(Node.prefs.mode)
        if (t.phase == CheckInRules.Phase.ALARM) withdraw(t)
        Node.sendText(conv(t), CheckInRules.endText())
        save(null)
        cancel()
    }

    /** The chat messages that are this trip's alarm. */
    private fun alarmRows(t: CheckInRules.Trip) = if (t.rows.isEmpty()) emptyList() else Node.db.messages(conv(t), 100).filter { it.id in t.rows }

    /** Removes alarm messages that are still waiting on the phone; true if one may have left it. */
    private fun withdraw(t: CheckInRules.Trip): Boolean {
        val (waiting, gone) = alarmRows(t).partition { CheckInRules.neverLeft(it.status) }
        waiting.forEach { Node.cancel(it) }
        return gone.isNotEmpty() || (t.sends > 0 && waiting.isEmpty())
    }

    /** The radio's own position now, or null. */
    private fun radioPos(): CheckInRules.Pos? = PositionSource.radio(Node.stats.value)?.let { CheckInRules.Pos(it.lat, it.lon, now()) }

    /** The radio's own GPS, when it has a fix, is where we are now. */
    private fun refreshPos(t: CheckInRules.Trip): CheckInRules.Trip = radioPos()?.let { t.copy(pos = it) } ?: t

    /** A position from the phone: kept if it is newer than what we have and the radio has none. */
    private fun note(l: Location) {
        val t = trip.value ?: return
        if (radioPos() != null || (l.hasAccuracy() && l.accuracy > 500f)) return
        if (l.time <= (t.pos?.at ?: 0)) return
        save(t.copy(pos = CheckInRules.Pos(l.latitude, l.longitude, minOf(l.time, now()))))
    }

    /** Follows the phone's position now and then, if the person allows the phone's GPS. */
    @SuppressLint("MissingPermission")
    private fun follow() {
        if (manager != null || !Node.prefs.usePhoneGps || !Node.hasLocation(app)) return
        val lm = app.getSystemService(LocationManager::class.java)
        manager = lm
        val have = lm.getProviders(true)
        have.mapNotNull { runCatching { lm.getLastKnownLocation(it) }.getOrNull() }.maxByOrNull { it.time }?.let { note(it) }
        val wanted = if (Build.VERSION.SDK_INT >= 31 && LocationManager.FUSED_PROVIDER in have) listOf(LocationManager.FUSED_PROVIDER)
        else listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER).filter { it in have }
        wanted.forEach { runCatching { lm.requestLocationUpdates(it, 120_000L, 50f, listener, Looper.getMainLooper()) } }
    }

    /** Takes a kept trip up again after the process started. */
    private fun resume() {
        if (!active) return
        channels()
        follow()
        show()
        wake(app)
    }

    /** While the app is awake the clock is also looked at here; the alarm clock covers the rest. */
    private val soon = Runnable { wake(app) }

    /** The alarm clock rang, or the app looked at the clock itself. */
    fun wake(context: Context) {
        load(context)
        var t = trip.value ?: return
        t = refreshPos(t)
        val rows = alarmRows(t)
        if (t.phase == CheckInRules.Phase.ALARM && rows.any { CheckInRules.arrived(it.status) }) t = t.copy(delivered = true)
        val waiting = rows.any { CheckInRules.onItsWay(it.status) }
        val before = t.phase
        val (next, act) = CheckInRules.tick(t, now(), waiting)
        t = next
        // A message can only be sent with the connection up: bring it back if the person had switched it off.
        if (t.phase != CheckInRules.Phase.RUN && !Node.prefs.running && Node.prefs.mode != Mode.SERVER) Node.start(Node.prefs.mode)
        else if (Node.prefs.running && t.phase != before) NodeService.start(app)
        if (t.phase != before) hold()
        if (act == CheckInRules.Act.ALARM) {
            hold()
            val known = Node.db.messages(conv(t), 100).map { it.id }.toSet()
            Node.sendText(conv(t), CheckInRules.alarmText(t, now()))
            val row = Node.db.messages(conv(t), 100).lastOrNull { it.id !in known && it.mine }?.id
            t = CheckInRules.sent(t, now(), row)
        }
        val arrivedNow = t.delivered && trip.value?.delivered != true
        save(t)
        if (t.phase != before && t.phase == CheckInRules.Phase.WARN) Tones.ring(ToneRules.KIND_CHECK_IN)
        if (t.phase != before || arrivedNow) show()
        schedule()
    }

    /** Keeps the phone awake long enough to connect and send. */
    private fun hold() {
        runCatching {
            app.getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "maarse:checkin").acquire(3 * 60_000L)
        }
    }

    /** The intent the alarm clock sends to [CheckInReceiver]. */
    private fun wakeIntent() = PendingIntent.getBroadcast(
        app, 1, Intent(app, CheckInReceiver::class.java).setAction(ACTION_WAKE), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    /** The intent that opens the app on the trip. */
    private fun openIntent() = PendingIntent.getActivity(
        app, "checkin".hashCode(), Intent(app, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP).putExtra("open", "checkin"),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    /** Sets the alarm clock and the timer for the next thing to happen. */
    private fun schedule() {
        main.removeCallbacks(soon)
        val t = trip.value ?: return
        val am = app.getSystemService(AlarmManager::class.java)
        val waiting = alarmRows(t).any { CheckInRules.onItsWay(it.status) }
        val at = CheckInRules.nextWake(t, now(), waiting)
        if (at == null) am.cancel(wakeIntent())
        // Not allowed to ring on the minute: Android may then be some minutes late.
        else if (!exactAllowed(app)) am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, wakeIntent())
        else runCatching { am.setAlarmClock(AlarmManager.AlarmClockInfo(at, openIntent()), wakeIntent()) }
            .onFailure { am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, wakeIntent()) }
        // Delivery of an alarm is followed more closely while the app is awake.
        main.postDelayed(soon, if (t.phase == CheckInRules.Phase.ALARM) 10_000L else 30_000L)
    }

    /** Creates the two notification channels; the warning one uses the alarm sound. */
    private fun channels() {
        val nm = app.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CH_ALARM, tr("Are you OK? warnings"), NotificationManager.IMPORTANCE_HIGH).apply {
            description = tr("Loud warning when it is time to answer")
            // The alarm volume: it also sounds when the ringer is turned off.
            setSound(RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM), AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM).build())
            enableVibration(true)
            vibrationPattern = longArrayOf(0, 800, 400, 800, 400, 800)
            lockscreenVisibility = Notification.VISIBILITY_PUBLIC
        })
        nm.createNotificationChannel(NotificationChannel(CH_STATUS, tr("Are you OK?"), NotificationManager.IMPORTANCE_LOW))
    }

    /** Shows the trip's notification for its phase, with the "I am OK" button. */
    private fun show() {
        val t = trip.value ?: return
        val nm = app.getSystemService(NotificationManager::class.java)
        val ok = PendingIntent.getBroadcast(
            app, 2, Intent(app, CheckInReceiver::class.java).setAction(ACTION_OK), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val loud = t.phase != CheckInRules.Phase.RUN
        val title = when (t.phase) {
            CheckInRules.Phase.RUN -> tr("Are you OK? is on")
            CheckInRules.Phase.WARN -> tr("Are you OK?")
            CheckInRules.Phase.ALARM -> tr("The alarm has been sent")
        }
        val text = when (t.phase) {
            CheckInRules.Phase.RUN -> tr("Answer before {0}", CheckInRules.clock(t.due, now()))
            CheckInRules.Phase.WARN -> tr("Tap I am OK before {0}, or {1} gets an alarm", CheckInRules.clock(t.warnedAt + CheckInRules.GRACE_MS, now()), Node.label(t.contact))
            CheckInRules.Phase.ALARM -> tr("Tap I am OK to tell {0} that you are fine", Node.label(t.contact))
        }
        val b = Notification.Builder(app, if (loud) CH_ALARM else CH_STATUS)
            .setSmallIcon(R.drawable.ic_stat).setContentTitle(title).setContentText(text)
            .setStyle(Notification.BigTextStyle().bigText(text))
            .setContentIntent(openIntent()).setOngoing(true)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .addAction(Notification.Action.Builder(null as android.graphics.drawable.Icon?, tr("I am OK"), ok).build())
        if (loud) b.setCategory(Notification.CATEGORY_ALARM)
        if (t.phase == CheckInRules.Phase.WARN) b.setFullScreenIntent(openIntent(), true)
        val n = b.build()
        // The warning keeps sounding until it is answered or the notifications are opened.
        if (t.phase == CheckInRules.Phase.WARN) n.flags = n.flags or Notification.FLAG_INSISTENT
        // Taken away first, so that a new stage sounds again.
        if (loud) nm.cancel("checkin", NOTE_ID)
        nm.notify("checkin", NOTE_ID, n)
    }

    /**
     * Whether Android tells us that the phone or the app has started again. Only while a trip runs: else every restart
     * of the phone would start the app, and with it the connection, for people who never use this.
     */
    private fun afterRestart(on: Boolean) {
        app.packageManager.setComponentEnabledSetting(
            ComponentName(app, CheckInBootReceiver::class.java),
            if (on) PackageManager.COMPONENT_ENABLED_STATE_ENABLED else PackageManager.COMPONENT_ENABLED_STATE_DEFAULT,
            PackageManager.DONT_KILL_APP,
        )
    }

    /** Takes down everything of an ended trip: boot receiver, timer, alarm clock, notification and location. */
    private fun cancel() {
        afterRestart(false)
        main.removeCallbacks(soon)
        app.getSystemService(AlarmManager::class.java).cancel(wakeIntent())
        app.getSystemService(NotificationManager::class.java).cancel("checkin", NOTE_ID)
        manager?.removeUpdates(listener); manager = null
        if (Node.prefs.running) NodeService.start(app)
    }
}

/** The alarm clock and the "I am OK" button of the notification. */
class CheckInReceiver : BroadcastReceiver() {
    /** Answers "I am OK" or looks at the clock. */
    override fun onReceive(context: Context, intent: Intent) {
        CheckIn.load(context)
        when (intent.action) {
            CheckIn.ACTION_OK -> CheckIn.ok(context)
            CheckIn.ACTION_WAKE -> CheckIn.wake(context)
        }
    }
}

/** The phone or the app has started again during a trip: Android has forgotten the alarm clock, so it is set again. */
class CheckInBootReceiver : BroadcastReceiver() {
    /** Looks at the clock after a restart or an update of the app. */
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == Intent.ACTION_BOOT_COMPLETED || intent.action == Intent.ACTION_MY_PACKAGE_REPLACED) CheckIn.wake(context)
    }
}
