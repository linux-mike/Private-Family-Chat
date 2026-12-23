package app.familychat.android.call

import androidx.compose.runtime.mutableStateOf
import android.Manifest
import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.getValue
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import app.familychat.android.FamilyChatApp
import app.familychat.android.R
import app.familychat.android.ui.theme.FamilyChatTheme
import app.familychat.core.call.CallPhase
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * The call screen: ringing, calling, talking. Shows over the lock screen, so a call can be answered without unlocking.
 * It is also where the microphone and camera are asked for, the first time they are needed.
 */
class CallActivity : ComponentActivity() {
    private val calls get() = (application as FamilyChatApp).container.calls

    override fun attachBaseContext(newBase: android.content.Context) = super.attachBaseContext(app.familychat.android.AppLanguage.wrap(newBase))
    /** What to do once Android has answered about the microphone and camera. */
    private var afterAsking: ((mic: Boolean, camera: Boolean) -> Unit)? = null
    /** A call is being started: Android may still be asking for the microphone or camera, so there is no call yet. */
    private val starting = mutableStateOf(false)
    /** The call shows in a small window over whatever else is on screen. */
    private val small = mutableStateOf(false)
    private var started = false
    private val ask = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        val then = afterAsking; afterAsking = null
        then?.invoke(has(Manifest.permission.RECORD_AUDIO), has(Manifest.permission.CAMERA))
    }

    /** Android's own question whether the screen may be shown; a yes comes with a pass that is good for one showing. */
    private val askScreen = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val pass = result.data?.takeIf { result.resultCode == RESULT_OK } ?: return@registerForActivityResult   // "no" needs no word
        lifecycleScope.launch { if (!calls.shareScreen(pass)) Toast.makeText(this@CallActivity, R.string.call_screen_failed, Toast.LENGTH_LONG).show() }
    }

    /** "Share screen" and "Stop sharing". */
    private fun screen(on: Boolean) {
        if (!on) { calls.stopScreen(); return }
        runCatching {
            val ask = getSystemService(android.media.projection.MediaProjectionManager::class.java).createScreenCaptureIntent()
            // (Being asked is not leaving the call: it must not shrink into its small window.)
            askScreen.launch(ask.addFlags(Intent.FLAG_ACTIVITY_NO_USER_ACTION))
        }.onFailure { Toast.makeText(this, R.string.call_screen_failed, Toast.LENGTH_LONG).show() }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT >= 27) { setShowWhenLocked(true); setTurnScreenOn(true) }
        else @Suppress("DEPRECATION") window.addFlags(WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        setContent {
            val look by (application as FamilyChatApp).container.theme.choice.collectAsStateWithLifecycle()
            FamilyChatTheme(darkTheme = look.dark(androidx.compose.foundation.isSystemInDarkTheme())) {
                val state by calls.state.collectAsStateWithLifecycle()
                val muted by calls.media.muted.collectAsStateWithLifecycle()
                // A call with a picture shrinks to a small window when one leaves it, instead of vanishing.
                val shrinks = pipEligible(state)
                androidx.compose.runtime.LaunchedEffect(shrinks, muted) { runCatching { setPictureInPictureParams(smallWindow(shrinks)) } }
                // (Where the phone has no small window, or it is switched off for this app, Back leaves the screen as ever.)
                androidx.activity.compose.BackHandler(enabled = shrinks && !small.value) { if (!shrink()) moveTaskToBack(true) }
                androidx.compose.runtime.CompositionLocalProvider(LocalScreenShare provides ::screen) {
                    CallScreen(state, calls, starting = starting.value, pip = small.value,
                        onAccept = ::accept,
                        onCamera = ::camera,
                        onGone = { finishAndRemoveTask() },   // a finished call leaves no card in Recents that would dial again
                        onReply = ::reply)
                }
            }
        }
        if (startsCall(intent, restored = savedInstanceState != null) || answersCall(intent, restored = savedInstanceState != null)) handle(intent)
    }

    override fun onStart() {
        super.onStart()
        started = true; showsCall = !small.value
        // What Android showed for a waiting call while this screen was away: the screen shows it now.
        if (calls.waiting.value != null && calls.state.value?.phase != CallPhase.RINGING_HERE) calls.notifier.cancelIncoming()
    }

    override fun onStop() {
        started = false; showsCall = false
        calls.waiting.value?.let { calls.notifier.incoming(it, waiting = true) }
        super.onStop()
    }

    override fun onUserLeaveHint() { super.onUserLeaveHint(); shrink() }


    override fun onPictureInPictureModeChanged(isInPictureInPictureMode: Boolean, newConfig: android.content.res.Configuration) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        small.value = isInPictureInPictureMode
        showsCall = started && !isInPictureInPictureMode
        // A caller who waits shows on the full screen, and as Android's notification beside the small window.
        val k = calls.waiting.value
        if (k != null && calls.state.value?.phase != CallPhase.RINGING_HERE) { if (showsCall) calls.notifier.cancelIncoming() else calls.notifier.incoming(k, waiting = true) }
    }

    private fun smallWindow(auto: Boolean): android.app.PictureInPictureParams {
        fun button(action: String, icon: Int, label: Int) = android.app.RemoteAction(android.graphics.drawable.Icon.createWithResource(this, icon), getString(label), getString(label),
            android.app.PendingIntent.getBroadcast(this, 0, Intent(this, CallActionReceiver::class.java).setAction(action),
                android.app.PendingIntent.FLAG_UPDATE_CURRENT or android.app.PendingIntent.FLAG_IMMUTABLE))
        val muted = calls.media.muted.value
        return android.app.PictureInPictureParams.Builder()
            .setAspectRatio(android.util.Rational(9, 16))
            .setActions(listOf(
                button(CallActionReceiver.MUTE, if (muted) R.drawable.ic_call_mic_off else R.drawable.ic_call_mic, if (muted) R.string.call_unmute else R.string.call_mute),
                button(CallActionReceiver.HANG_UP, R.drawable.ic_call_end, R.string.call_hang_up)))
            .apply { if (Build.VERSION.SDK_INT >= 31) { setAutoEnterEnabled(auto); setSeamlessResizeEnabled(false) } }
            .build()
    }

    /** Makes the call a small window, if it has a picture to show there. False if it did not become one. */
    private fun shrink(): Boolean {
        if (small.value) return true
        // (Not while Android asks for the microphone or the camera: its question is a screen of its own.)
        if (afterAsking != null || !pipEligible(calls.state.value) || !packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE)) return false
        return runCatching { enterPictureInPictureMode(smallWindow(true)) }.getOrDefault(false)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handle(intent)
    }

    private fun handle(intent: Intent?) {
        when (intent?.action) {
            ACTION_ACCEPT -> accept()
            ACTION_CALL -> {
                val peer = intent.getStringExtra(EXTRA_PEER)
                val group = intent.getStringExtra(EXTRA_GROUP)
                val room = intent.getStringExtra(EXTRA_ROOM)?.let(app.familychat.protocol.CallLink::decode)
                if (peer == null && group == null && room == null) return
                val video = room?.video ?: intent.getBooleanExtra(EXTRA_VIDEO, false)
                val join = intent.getBooleanExtra(EXTRA_JOIN, false)
                val ring = intent.getStringArrayExtra(EXTRA_RING)?.toSet()
                intent.action = null   // not again when the screen is rebuilt
                starting.value = true
                withPermissions(video) { mic, camera ->
                    if (!mic) { starting.value = false; Toast.makeText(this, R.string.call_needs_microphone, Toast.LENGTH_LONG).show(); finishIfIdle(); return@withPermissions }
                    lifecycleScope.launch {
                        if (room != null) {
                            val entry = try { calls.joinRoom(room, video && camera) } finally { starting.value = false }
                            val why = when (entry) {
                                app.familychat.core.call.RoomEntry.IN -> null
                                app.familychat.core.call.RoomEntry.IN_A_CALL -> R.string.call_link_busy
                                app.familychat.core.call.RoomEntry.NO_SERVER -> R.string.call_link_no_server
                                app.familychat.core.call.RoomEntry.FULL -> R.string.call_end_full
                                app.familychat.core.call.RoomEntry.NOT_A_ROOM -> R.string.call_link_bad
                            }
                            if (why != null) { Toast.makeText(this@CallActivity, why, Toast.LENGTH_LONG).show(); finishIfIdle() }
                            return@launch
                        }
                        val started = try {
                            when {
                                group == null -> calls.call(peer!!, video && camera)
                                // Joining never turns into a new call: the one to join may have ended while Android asked.
                                join -> calls.joinGroup(group, video && camera)
                                else -> calls.callGroup(group, video && camera, ring)
                            }
                        } finally { starting.value = false }
                        if (!started) {
                            val why = if (join && calls.state.value == null) R.string.call_group_over else R.string.call_not_possible
                            Toast.makeText(this@CallActivity, why, Toast.LENGTH_LONG).show(); finishIfIdle()
                        }
                    }
                }
            }
        }
    }

    private fun accept() {
        // A call that waits while another runs: taking it ends that one.
        val k = calls.waiting.value
        if (k != null && calls.state.value?.phase != CallPhase.RINGING_HERE) {
            withPermissions(k.video) { mic, camera ->
                if (!mic) { Toast.makeText(this, R.string.call_needs_microphone, Toast.LENGTH_LONG).show(); return@withPermissions }
                calls.acceptWaiting(camera = k.video && camera)
            }
            return
        }
        val s = calls.state.value ?: return
        if (s.phase != CallPhase.RINGING_HERE) return
        withPermissions(s.camera) { mic, camera ->
            if (!mic) { Toast.makeText(this, R.string.call_needs_microphone, Toast.LENGTH_LONG).show(); return@withPermissions }
            if (s.camera && !camera) calls.setCamera(false)
            calls.accept()
        }
    }

    /** Declines the ringing call and tells the caller why: with [text], or — null — in the chat, which opens to write it. */
    private fun reply(text: String?) {
        val s = calls.state.value ?: return
        if (s.phase != CallPhase.RINGING_HERE) return
        val container = (application as FamilyChatApp).container
        val chat = s.peerUserId
        calls.decline()
        if (text != null) { container.scope.launch { runCatching { container.sendText(s.peerUserId, text) } }; return }
        // Writing needs the phone unlocked; Android asks for that before the chat shows.
        getSystemService(KeyguardManager::class.java)?.takeIf { it.isKeyguardLocked }?.requestDismissKeyguard(this, null)
        startActivity(Intent(this, app.familychat.android.MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK).putExtra(app.familychat.android.sync.Notifier.EXTRA_PEER, chat))
    }

    /** The camera button. Turning it on may need the permission first. */
    private fun camera(on: Boolean) {
        if (!on) { calls.setCamera(false); return }
        withPermissions(true) { _, camera ->
            if (!camera) { Toast.makeText(this, R.string.call_needs_camera, Toast.LENGTH_LONG).show(); return@withPermissions }
            calls.setCamera(true)
            CallService.start(this)   // so that the running call may use the camera when this screen is not in front
        }
    }

    private fun withPermissions(camera: Boolean, then: (mic: Boolean, camera: Boolean) -> Unit) {
        val missing = buildList {
            if (!has(Manifest.permission.RECORD_AUDIO)) add(Manifest.permission.RECORD_AUDIO)
            if (camera && !has(Manifest.permission.CAMERA)) add(Manifest.permission.CAMERA)
        }
        if (missing.isEmpty()) { then(true, has(Manifest.permission.CAMERA)); return }
        // Android asks only on an unlocked phone.
        val keyguard = getSystemService(KeyguardManager::class.java)
        if (keyguard?.isKeyguardLocked == true) keyguard.requestDismissKeyguard(this, null)
        afterAsking = then
        ask.launch(missing.toTypedArray())
    }

    private fun has(permission: String) = ContextCompat.checkSelfPermission(this, permission) == PackageManager.PERMISSION_GRANTED

    /** Closes the screen if no call came of it. */
    private fun finishIfIdle() {
        lifecycleScope.launch {
            val s = withTimeoutOrNull(300) { calls.state.first { it != null } }
            if (s == null) finishAndRemoveTask()
        }
    }

    companion object {
        const val ACTION_ACCEPT = "app.familychat.android.CALL_ACCEPT"
        const val ACTION_CALL = "app.familychat.android.CALL_START"
        const val EXTRA_PEER = "peer"
        const val EXTRA_VIDEO = "video"
        const val EXTRA_GROUP = "group"
        const val EXTRA_JOIN = "join"
        const val EXTRA_RING = "ring"
        const val EXTRA_ROOM = "room"
        /** The call screen is in front, full size: what happens around the call shows there, not as a notification. */
        @Volatile var showsCall = false

        /** Whether opening the screen with [intent] is a request to call someone now. */
        internal fun startsCall(intent: Intent?, restored: Boolean): Boolean =
            !restored && intent?.action == ACTION_CALL && intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY == 0

        /** Whether opening the screen with [intent] is the person answering a call now. */
        internal fun answersCall(intent: Intent?, restored: Boolean): Boolean =
            !restored && intent?.action == ACTION_ACCEPT && intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY == 0

        fun intent(context: Context): Intent = Intent(context, CallActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)

        /** Brings the call screen to the front. */
        fun show(context: Context) { runCatching { context.startActivity(intent(context)) } }

        /** Calls someone: the screen asks for the microphone (and camera) if need be, then starts the call. */
        fun call(context: Context, peerUserId: String, video: Boolean) {
            // Someone who is blocked is not called either: unblock them first.
            val container = (context.applicationContext as app.familychat.android.FamilyChatApp).container
            if (peerUserId in container.blockedIds.value) {
                container.scope.launch(kotlinx.coroutines.Dispatchers.Main) {
                    val name = container.contacts.get(peerUserId)?.displayName ?: context.getString(R.string.unknown_name)
                    android.widget.Toast.makeText(context.applicationContext, context.getString(R.string.call_blocked, name), android.widget.Toast.LENGTH_LONG).show()
                }
                return
            }
            context.startActivity(intent(context).setAction(ACTION_CALL).putExtra(EXTRA_PEER, peerUserId).putExtra(EXTRA_VIDEO, video))
        }

        /** Calls a group: everyone in it rings, or only [ring]. (If a call is running in it, that one is joined.) */
        fun callGroup(context: Context, groupId: String, video: Boolean, ring: Set<String>? = null) {
            context.startActivity(intent(context).setAction(ACTION_CALL).putExtra(EXTRA_GROUP, groupId).putExtra(EXTRA_VIDEO, video).putExtra(EXTRA_JOIN, false)
                .apply { if (ring != null) putExtra(EXTRA_RING, ring.toTypedArray()) })
        }

        /** Comes into the call behind a call link: nobody is rung, and whoever is first waits there. */
        fun joinRoom(context: Context, link: app.familychat.protocol.CallLink) {
            context.startActivity(intent(context).setAction(ACTION_CALL).putExtra(EXTRA_ROOM, link.code()))
        }

        /** Joins the call that is running in a group; if it has ended, says so and rings nobody. */
        fun joinGroup(context: Context, groupId: String, video: Boolean) {
            context.startActivity(intent(context).setAction(ACTION_CALL).putExtra(EXTRA_GROUP, groupId).putExtra(EXTRA_VIDEO, video).putExtra(EXTRA_JOIN, true))
        }
    }
}
