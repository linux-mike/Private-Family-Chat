package app.familychat.android.call

import app.familychat.protocol.groupIdOf
import app.familychat.protocol.groupChatId
import kotlinx.coroutines.Job
import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.Person
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import app.familychat.android.AppContainer
import app.familychat.android.FamilyChatApp
import app.familychat.android.MainActivity
import app.familychat.android.R
import app.familychat.android.sync.Notifier
import app.familychat.core.call.CallPhase
import app.familychat.core.call.CallState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

private const val INCOMING_ID = 2
private const val ONGOING_ID = 3
private const val CH_INCOMING = "calls_incoming"
private const val CH_ONGOING = "calls_ongoing"
private const val CH_MISSED = "calls_missed"

private fun granted(context: Context, permission: String) = ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED

/** The notifications of calls: the ringing one, the one of the call in progress, and "missed call". */
class CallNotifier(private val context: Context, private val container: AppContainer) {
    private val nm = NotificationManagerCompat.from(context)
    private val main = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    init {
        // Whatever an earlier run of the app left behind when it was killed in a call: its buttons lead nowhere now.
        nm.cancel(INCOMING_ID); nm.cancel(ONGOING_ID)
        // The ringing itself is done by the app (so that it can stop the moment the call is answered elsewhere or given
        // up); these channels are silent.
        nm.createNotificationChannel(NotificationChannel(CH_INCOMING, context.getString(R.string.channel_calls_incoming), NotificationManager.IMPORTANCE_HIGH).apply {
            setSound(null, null); enableVibration(false); setShowBadge(false); lockscreenVisibility = Notification.VISIBILITY_PUBLIC
        })
        nm.createNotificationChannel(NotificationChannel(CH_ONGOING, context.getString(R.string.channel_calls_ongoing), NotificationManager.IMPORTANCE_LOW).apply { setShowBadge(false) })
        nm.createNotificationChannel(NotificationChannel(CH_MISSED, context.getString(R.string.channel_calls_missed), NotificationManager.IMPORTANCE_HIGH))
    }

    private suspend fun name(userId: String) = container.contacts.get(userId)?.displayName ?: context.getString(R.string.unknown_name)
    private suspend fun person(userId: String) = Person.Builder().setName(name(userId)).setKey(userId).setImportant(true).build()
    /** Whom a call is with, as Android shows it: the person, or — a group's call — the group. */
    private suspend fun with(s: CallState): Person {
        val groupId = s.groupId ?: return person(s.peerUserId)
        if (s.room) return Person.Builder().setName(context.getString(R.string.call_link_title)).setKey(groupChatId(groupId)).setImportant(true).build()
        return Person.Builder().setName(container.groups.group(groupId)?.name?.takeIf { it.isNotBlank() } ?: context.getString(R.string.unknown_name))
            .setKey(groupChatId(groupId)).setImportant(true).build()
    }

    private fun screen(action: String? = null, request: Int = 0) = PendingIntent.getActivity(context, request,
        CallActivity.intent(context).setAction(action), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)

    private fun act(action: String) = PendingIntent.getBroadcast(context, 0,
        Intent(context, CallActionReceiver::class.java).setAction(action), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)

    /** [waiting]: it does not ring — this phone is in a call, and this one waits. It then takes no screen of its own. */
    fun incoming(s: CallState, waiting: Boolean = false) {
        if (!granted(context, Manifest.permission.POST_NOTIFICATIONS) && Build.VERSION.SDK_INT >= 33) return
        main.launch {
            val who = with(s)
            val text = if (s.groupId != null) context.getString(if (s.video) R.string.call_group_incoming_video else R.string.call_group_incoming_voice, name(s.peerUserId))
                else context.getString(if (s.video) R.string.call_incoming_video else R.string.call_incoming_voice)
            // Still ringing? Looking up the name took a moment.
            val now = container.calls.state.value
            if (waiting) { if (container.calls.waiting.value?.callId != s.callId) return@launch }
            else if (now?.callId != s.callId || now.phase != CallPhase.RINGING_HERE) return@launch
            val n = NotificationCompat.Builder(context, CH_INCOMING)
                .setSmallIcon(R.drawable.ic_stat_chat)
                .setColor(ContextCompat.getColor(context, R.color.royal_blue))
                .setContentTitle(who.name)
                .setContentText(text)
                .apply {
                    // Android's own look for a ringing call is only for one that takes the screen (or belongs to a
                    // running service): Android 12 and later refuse it otherwise. A call that waits takes no screen,
                    // so it is a plain notification with the same two choices.
                    if (waiting) {
                        addAction(0, context.getString(R.string.call_decline), act(CallActionReceiver.DECLINE))
                        addAction(0, context.getString(R.string.call_waiting_accept), screen(CallActivity.ACTION_ACCEPT, 1))
                    } else setStyle(NotificationCompat.CallStyle.forIncomingCall(who, act(CallActionReceiver.DECLINE), screen(CallActivity.ACTION_ACCEPT, 1)).setIsVideo(s.video))
                }
                .setCategory(NotificationCompat.CATEGORY_CALL)
                .setPriority(NotificationCompat.PRIORITY_MAX)
                .setOngoing(true).setAutoCancel(false).setOnlyAlertOnce(true)
                .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
                .setContentIntent(screen())
                .apply { if (!waiting) setFullScreenIntent(screen(), true) }
                .build()
            @Suppress("MissingPermission")
            runCatching { nm.notify(INCOMING_ID, n) }
        }
    }

    fun cancelIncoming() = nm.cancel(INCOMING_ID)

    private fun ongoingBase() = NotificationCompat.Builder(context, CH_ONGOING)
        .setSmallIcon(R.drawable.ic_stat_chat)
        .setColor(ContextCompat.getColor(context, R.color.royal_blue))
        .setCategory(NotificationCompat.CATEGORY_CALL)
        .setOngoing(true).setSilent(true).setOnlyAlertOnce(true)
        .setContentIntent(screen())

    /** What [CallService] shows the instant it starts, before the name of the other person has been looked up. */
    fun ongoingAtOnce(): Notification = ongoingBase().setContentTitle(context.getString(R.string.app_name)).setShowWhen(false).build()

    /** The notification of the call in progress; it belongs to [CallService]. */
    suspend fun ongoing(s: CallState): Notification {
        val b = ongoingBase()
        val who = with(s)
        b.setContentTitle(who.name)
            .setContentText(context.getString(when (s.phase) {
                CallPhase.CALLING -> if (s.room) R.string.call_link_waiting else R.string.call_calling
                CallPhase.RINGING_THERE -> R.string.call_ringing
                CallPhase.CONNECTING -> R.string.call_connecting
                else -> if (s.screen) R.string.call_screen_ongoing else if (s.video) R.string.call_ongoing_video else R.string.call_ongoing_voice
            }))
            .setStyle(NotificationCompat.CallStyle.forOngoingCall(who, act(CallActionReceiver.HANG_UP)).setIsVideo(s.video))
        // Whoever shows their screen is somewhere else than on the call screen: it can be stopped from here.
        if (s.screen) b.addAction(NotificationCompat.Action.Builder(null, context.getString(R.string.call_screen_stop), act(CallActionReceiver.STOP_SCREEN)).build())
        val since = s.connectedAt
        if (since != null) b.setWhen(since).setUsesChronometer(true).setShowWhen(true) else b.setShowWhen(false)
        return b.build()
    }

    /** [peerUserId]: the chat the call belongs to — a person, or a group's chat. */
    fun missed(peerUserId: String, video: Boolean) {
        if (!granted(context, Manifest.permission.POST_NOTIFICATIONS) && Build.VERSION.SDK_INT >= 33) return
        main.launch {
            val groupId = groupIdOf(peerUserId)
            val title = if (groupId == null) name(peerUserId) else container.groups.group(groupId)?.name?.takeIf { it.isNotBlank() } ?: context.getString(R.string.unknown_name)
            val text = if (groupId == null) context.getString(if (video) R.string.call_missed_video else R.string.call_missed_voice)
                else context.getString(if (video) R.string.call_group_missed_video else R.string.call_group_missed_voice)
            val id = 500_000_000 + (peerUserId.hashCode() and 0x0FFFFFFF)
            val open = PendingIntent.getActivity(context, id,
                Intent(context, MainActivity::class.java).putExtra(Notifier.EXTRA_PEER, peerUserId).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
            val n = NotificationCompat.Builder(context, CH_MISSED)
                .setSmallIcon(R.drawable.ic_stat_chat)
                .setColor(ContextCompat.getColor(context, R.color.royal_blue))
                .setContentTitle(title)
                .setContentText(text)
                .setCategory(NotificationCompat.CATEGORY_MISSED_CALL)
                .setAutoCancel(true).setContentIntent(open)
                .build()
            @Suppress("MissingPermission")
            runCatching { nm.notify(id, n) }
        }
    }
}

/**
 * Runs for as long as a call does, so that Android lets the microphone (and camera) go on working when the call
 * screen is not in front, and shows the call in the status bar.
 */
class CallService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val calls get() = (application as FamilyChatApp).container.calls

    private var watching: Job? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // First of all it shows itself: Android takes the whole app down for a call service that is started and
        // ends (the call may be over already: the other phone was busy, there was no connection) without having done so.
        val n = calls.notifier.ongoingAtOnce()
        // Each kind of use has to be named, and Android only accepts those the app has permission for.
        var types = if (Build.VERSION.SDK_INT >= 29) ServiceInfo.FOREGROUND_SERVICE_TYPE_PHONE_CALL else 0
        if (Build.VERSION.SDK_INT >= 30) {
            if (granted(this, Manifest.permission.RECORD_AUDIO)) types = types or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
            if (granted(this, Manifest.permission.CAMERA)) types = types or ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA
        }
        // Showing the screen is named only while it is shown (or about to be: the owner has just said yes to Android's
        // question) — Android refuses the name at any other time.
        val screen = Build.VERSION.SDK_INT >= 29 && calls.showsScreen
        var saysScreen = false
        try {
            ServiceCompat.startForeground(this, ONGOING_ID, n, if (screen) types or ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION else types)
            saysScreen = screen
        } catch (e: RuntimeException) {
            // Refused as asked (the screen may not be shown; or started while not in front): without the screen, and
            // failing that with the plain call kind, or without.
            val plain = if (Build.VERSION.SDK_INT >= 29) ServiceInfo.FOREGROUND_SERVICE_TYPE_PHONE_CALL else 0
            if (!screen || runCatching { ServiceCompat.startForeground(this, ONGOING_ID, n, types) }.isFailure)
                runCatching { ServiceCompat.startForeground(this, ONGOING_ID, n, plain) }
        }
        calls.serviceStarted(saysScreen)
        // From here on it follows the call: who it is with and how it stands, and it ends with the call.
        if (watching == null) watching = scope.launch {
            calls.state.collect { s ->
                if (s == null || s.over) { ServiceCompat.stopForeground(this@CallService, ServiceCompat.STOP_FOREGROUND_REMOVE); stopSelf() }
                else runCatching { getSystemService(NotificationManager::class.java).notify(ONGOING_ID, calls.notifier.ongoing(s)) }
            }
        }
        return START_NOT_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null
    override fun onDestroy() { scope.cancel(); super.onDestroy() }

    companion object {
        /** Starts it, or has a running one look again at what it may use (the camera was just allowed). */
        fun start(context: Context) { runCatching { ContextCompat.startForegroundService(context, Intent(context, CallService::class.java)) } }
        // There is no "stop": it ends by itself with the call. Stopping it from outside before Android has started
        // it would take the app down.
    }
}

/** The buttons on the call notifications that need no screen: decline, hang up. */
class CallActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val calls = (context.applicationContext as FamilyChatApp).container.calls
        when (intent.action) {
            DECLINE -> calls.decline()
            HANG_UP -> calls.hangUp()
            MUTE -> calls.media.setMuted(!calls.media.muted.value)
            STOP_SCREEN -> calls.stopScreen()
        }
    }

    companion object {
        const val DECLINE = "app.familychat.android.CALL_DECLINE"
        const val HANG_UP = "app.familychat.android.CALL_HANG_UP"
        /** The microphone button of the small window: off, or on again. */
        const val MUTE = "app.familychat.android.CALL_MUTE"
        /** Stops showing this phone's screen in the call. */
        const val STOP_SCREEN = "app.familychat.android.CALL_STOP_SCREEN"
    }
}
