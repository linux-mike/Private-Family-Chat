package app.familychat.android.ui.map

import android.Manifest
import android.annotation.SuppressLint
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.app.NotificationManager
import androidx.core.app.NotificationManagerCompat
import androidx.core.location.LocationManagerCompat
import androidx.lifecycle.compose.LifecycleResumeEffect
import android.os.Looper
import android.provider.Settings
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MyLocation
import androidx.compose.material.icons.filled.Place
import androidx.compose.material.icons.filled.ShareLocation
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.ContextCompat
import app.familychat.android.R
import app.familychat.android.ui.common.BackTopBar
import app.familychat.android.ui.common.container
import app.familychat.core.geo.zoomFor
import app.familychat.core.msg.ChatMessage
import app.familychat.core.msg.live
import app.familychat.protocol.Share
import app.familychat.protocol.MAX_ACCURACY_M
import app.familychat.protocol.Position
import app.familychat.protocol.SharedLocation
import app.familychat.protocol.b64
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale
import kotlin.math.roundToInt

fun hasLocationPermission(context: Context): Boolean =
    ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED ||
    ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED

/**
 * Where this phone is, as the phone itself works it out (satellites, and the networks around it) — no Google
 * service is asked. Ends at once if the app may not see it. A rough position is passed on only until a better
 * one is there, or when the better one has become old.
 */
@SuppressLint("MissingPermission")
fun positions(context: Context, everyMs: Long = 4_000L, everyMeters: Float = 3f): Flow<Position> = callbackFlow {
    val manager = context.getSystemService(LocationManager::class.java)
    if (manager == null || !hasLocationPermission(context)) { close(); return@callbackFlow }
    var bestAccuracy = Float.MAX_VALUE
    var bestAt = 0L
    fun take(l: Location) {
        val accuracy = if (l.hasAccuracy()) l.accuracy.takeIf { it.isFinite() && it >= 0f && it < MAX_ACCURACY_M } else null
        val p = Position(l.latitude, l.longitude, accuracy).takeIf { it.valid() } ?: return
        val now = System.currentTimeMillis()
        val a = accuracy ?: 5_000f
        if (a <= bestAccuracy * 2 || now - bestAt > 20_000) { bestAccuracy = a; bestAt = now; trySend(p) }
    }
    val listener = object : LocationListener {
        override fun onLocationChanged(location: Location) = take(location)
        override fun onProviderEnabled(provider: String) = Unit
        override fun onProviderDisabled(provider: String) = Unit
        @Deprecated("called by older Android versions") override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) = Unit
    }
    val fine = ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
    val providers = providersFor(runCatching { manager.allProviders }.getOrDefault(emptyList()), fine)
    providers.mapNotNull { runCatching { manager.getLastKnownLocation(it) }.getOrNull() }.filter { System.currentTimeMillis() - it.time < 120_000 }
        .maxByOrNull { it.time }?.let { take(it) }
    for (p in providers) runCatching { manager.requestLocationUpdates(p, everyMs, everyMeters, listener, Looper.getMainLooper()) }
    awaitClose { runCatching { manager.removeUpdates(listener) } }
}

/**
 * The phone's own ways of finding its position that the app listens to: satellites (only with the precise
 * permission), the networks around it, and the phone's own blend of both where it has one. Ones that are switched
 * off are listened to as well — they report once they are switched on.
 */
fun providersFor(all: List<String>, fine: Boolean): List<String> =
    listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER, "fused").filter { it in all && (it != LocationManager.GPS_PROVIDER || fine) }

/** Why no position will come, as a text to show; null if one can come. */
fun positionProblem(granted: Boolean, locationOn: Boolean, anyProvider: Boolean): Int? = when {
    !granted -> R.string.location_no_permission
    !locationOn -> R.string.location_switched_off
    !anyProvider -> R.string.location_no_source
    else -> null
}

/** Whoever shares where they are must be able to see that they do, and stop it: live sharing needs its notification. */
fun liveNoticeAllowed(notificationsOn: Boolean, channelImportance: Int?): Boolean =
    notificationsOn && channelImportance != NotificationManager.IMPORTANCE_NONE

const val LIVE_CHANNEL = "live_location"
fun liveNoticeOn(context: Context): Boolean = liveNoticeAllowed(NotificationManagerCompat.from(context).areNotificationsEnabled(),
    context.getSystemService(NotificationManager::class.java)?.getNotificationChannel(LIVE_CHANNEL)?.importance)

private fun open(context: Context, intent: Intent) {
    try { context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
    catch (e: ActivityNotFoundException) { Toast.makeText(context, R.string.no_app_to_open, Toast.LENGTH_LONG).show() }
}

/** A time of day as this phone writes it. */
fun clockTime(ms: Long, zone: ZoneId = ZoneId.systemDefault(), locale: Locale = Locale.getDefault()): String =
    DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT).withLocale(locale).format(Instant.ofEpochMilli(ms).atZone(zone)).replace('\u202f', ' ')

/** For how long to share where one is. */
@Composable
fun LiveDurationDialog(onDismiss: () -> Unit, onPick: (Long) -> Unit) {
    AlertDialog(onDismissRequest = onDismiss, title = { Text(stringResource(R.string.location_live_title)) },
        text = {
            Column {
                Text(stringResource(R.string.location_live_body), style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(bottom = 8.dp))
                for ((label, ms) in listOf(R.string.location_live_15m to 15 * 60_000L, R.string.location_live_1h to 3_600_000L, R.string.location_live_8h to 8 * 3_600_000L)) {
                    Text(stringResource(label), style = MaterialTheme.typography.bodyLarge,
                        modifier = Modifier.fillMaxWidth().clickable(role = Role.Button) { onPick(ms) }.heightIn(min = 52.dp).padding(vertical = 14.dp))
                }
            }
        },
        confirmButton = {}, dismissButton = { TextButton(onDismiss) { Text(stringResource(R.string.cancel)) } })
}

/**
 * Choosing a place to send: where one is now, where one is from now on (live), or any place the map is pushed to.
 * [onSend] gets the place, with a small picture of the map around it if the map could be had.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LocationPickerDialog(onDismiss: () -> Unit, onSend: (SharedLocation) -> Unit) {
    val c = container()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var granted by remember { mutableStateOf(hasLocationPermission(context)) }
    var asked by remember { mutableStateOf(false) }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { asked = true; granted = hasLocationPermission(context) }
    val manager = remember { context.getSystemService(LocationManager::class.java) }
    fun locationOn() = manager != null && LocationManagerCompat.isLocationEnabled(manager)
    fun anyProvider() = manager != null && providersFor(runCatching { manager.allProviders }.getOrDefault(emptyList()),
        ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED).isNotEmpty()
    var locationOn by remember { mutableStateOf(locationOn()) }
    var anyProvider by remember { mutableStateOf(anyProvider()) }
    // back from the phone's settings, things may have been switched on there
    LifecycleResumeEffect(Unit) {
        granted = hasLocationPermission(context); locationOn = locationOn(); anyProvider = anyProvider()
        onPauseOrDispose { }
    }
    var noNotice by remember { mutableStateOf(false) }
    var noticeAsked by remember { mutableStateOf(false) }
    val askNotice = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok -> noticeAsked = true; if (!ok) noNotice = true }
    LaunchedEffect(Unit) { if (!granted) ask.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)) }
    var mine by remember { mutableStateOf<Position?>(null) }
    val state = remember { MapState(25.0, 10.0, 2) }
    var following by remember { mutableStateOf(true) }   // the map stays on this phone's position until it is pushed away
    var durations by remember { mutableStateOf(false) }
    var sending by remember { mutableStateOf(false) }
    LaunchedEffect(granted, locationOn) {
        if (granted) positions(context).collect { p ->
            val first = mine == null
            mine = p
            if (following) state.moveTo(p, if (first) zoomFor(p.accuracy) else state.zoom)
        }
    }
    fun send(place: Position, liveMs: Long?) {
        if (sending) return
        sending = true
        scope.launch {
            // the picture is of the place itself, close up; without a connection the place goes without one
            val picture = withTimeoutOrNull(8_000) { mapSnapshot(c.tiles, place.lat, place.lon) }
            onSend(SharedLocation(place.lat, place.lon, place.accuracy, liveUntil = liveMs?.let { System.currentTimeMillis() + it }, map = picture?.b64()))
        }
    }
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        Scaffold(topBar = { BackTopBar(stringResource(R.string.location_send_title), onDismiss) }) { pad ->
            Column(Modifier.fillMaxSize().padding(pad)) {
                Box(Modifier.weight(1f).fillMaxWidth()) {
                    TileMap(state, c.tiles, Modifier.fillMaxSize(),
                        marks = listOfNotNull(mine?.let { MapMark(it, dot = true) }, if (!following) MapMark(Position(state.lat, state.lon), dot = false) else null),
                        onPushed = { following = false })
                    if (mine != null) FloatingActionButton(onClick = { following = true; mine?.let { state.moveTo(it, maxOf(state.zoom, 15)) } },
                        modifier = Modifier.align(Alignment.BottomEnd).padding(16.dp), containerColor = MaterialTheme.colorScheme.surface, contentColor = MaterialTheme.colorScheme.primary) {
                        Icon(Icons.Filled.MyLocation, stringResource(R.string.location_my_position))
                    }
                }
                Surface(tonalElevation = 2.dp) {
                    Column(Modifier.fillMaxWidth().navigationBarsPadding().padding(vertical = 4.dp)) {
                        if (sending) Row(Modifier.fillMaxWidth().heightIn(min = 64.dp).padding(horizontal = 20.dp), verticalAlignment = Alignment.CenterVertically) {
                            CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp); Spacer(Modifier.width(16.dp)); Text(stringResource(R.string.location_sending))
                        } else {
                            val here = mine
                            val problem = if (here != null) null else positionProblem(granted, locationOn, anyProvider)
                            if (problem != null) Column(Modifier.padding(horizontal = 20.dp, vertical = 8.dp)) {
                                Text(stringResource(problem), style = MaterialTheme.typography.bodyMedium)
                                if (problem == R.string.location_no_permission) OutlinedButton(onClick = {
                                    // asked once and refused: Android shows its question no more, the switch is in the phone's settings
                                    if (!asked) ask.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION))
                                    else open(context, Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null)))
                                }, modifier = Modifier.padding(top = 4.dp).heightIn(min = 48.dp)) { Text(stringResource(R.string.location_allow)) }
                                if (problem == R.string.location_switched_off) OutlinedButton(onClick = { open(context, Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS)) },
                                    modifier = Modifier.padding(top = 4.dp).heightIn(min = 48.dp)) { Text(stringResource(R.string.location_open_settings)) }
                            }
                            Choice(Icons.Filled.ShareLocation, stringResource(R.string.location_share_live), stringResource(R.string.location_share_live_hint), enabled = here != null) {
                                // no live sharing that its owner cannot see: the notification must be allowed first
                                when {
                                    liveNoticeOn(context) -> durations = true
                                    Build.VERSION.SDK_INT >= 33 && !noticeAsked &&
                                        ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED ->
                                        askNotice.launch(Manifest.permission.POST_NOTIFICATIONS)
                                    else -> noNotice = true
                                }
                            }
                            if (following) Choice(Icons.Filled.MyLocation, stringResource(R.string.location_send_current),
                                when { here == null && problem == null -> stringResource(R.string.location_searching)
                                       here?.accuracy != null -> stringResource(R.string.location_accuracy, here.accuracy!!.roundToInt().coerceAtLeast(1))
                                       else -> null }, enabled = here != null) { here?.let { send(it, null) } }
                            else Choice(Icons.Filled.Place, stringResource(R.string.location_send_this), null, enabled = true) { send(Position(state.lat, state.lon), null) }
                        }
                    }
                }
            }
        }
    }
    if (noNotice) AlertDialog(onDismissRequest = { noNotice = false }, title = { Text(stringResource(R.string.live_needs_notice_title)) },
        text = { Text(stringResource(R.string.live_needs_notice)) },
        confirmButton = { TextButton({
            noNotice = false
            open(context, Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName))
        }) { Text(stringResource(R.string.open_settings)) } },
        dismissButton = { TextButton({ noNotice = false }) { Text(stringResource(R.string.cancel)) } })
    if (durations) LiveDurationDialog(onDismiss = { durations = false }) { ms -> durations = false; mine?.let { send(it, ms) } }
}

@Composable
private fun Choice(icon: ImageVector, title: String, detail: String?, enabled: Boolean, onClick: () -> Unit) {
    val tint = if (enabled) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f)
    Row(Modifier.fillMaxWidth().clickable(enabled = enabled, role = Role.Button, onClick = onClick).heightIn(min = 64.dp).padding(horizontal = 20.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, null, tint = tint)
        Spacer(Modifier.width(20.dp))
        Column {
            Text(title, style = MaterialTheme.typography.bodyLarge, color = if (enabled) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f))
            if (detail != null) Text(detail, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/** Opens the place in whatever maps app the phone has. False if it has none. */
fun openInMaps(context: Context, lat: Double, lon: Double): Boolean = try {
    context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("geo:$lat,$lon?q=$lat,$lon")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); true
} catch (e: ActivityNotFoundException) { false }

/** The place of a message on a map of its own. A live place moves as its writer does. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MapViewerDialog(m: ChatMessage, title: String, onDismiss: () -> Unit, onStop: (() -> Unit)?) {
    val place = m.share?.location ?: return
    val c = container()
    val context = LocalContext.current
    val state = remember { MapState(place.lat, place.lon, zoomFor(place.accuracy).coerceAtMost(16)) }
    var following by remember { mutableStateOf(true) }
    LaunchedEffect(place.lat, place.lon) { if (following) state.moveTo(Position(place.lat, place.lon)) }
    val now = System.currentTimeMillis()
    val isLive = m.live(now)
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        Scaffold(topBar = { BackTopBar(title, onDismiss) }) { pad ->
            Column(Modifier.fillMaxSize().padding(pad)) {
                TileMap(state, c.tiles, Modifier.weight(1f).fillMaxWidth(), marks = listOf(MapMark(place.position(), dot = place.liveUntil != null)), onPushed = { following = false })
                Surface(tonalElevation = 2.dp) {
                    Column(Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 20.dp, vertical = 10.dp)) {
                        if (place.name.isNotEmpty()) Text(place.name, style = MaterialTheme.typography.titleMedium)
                        place.liveUntil?.let { until ->
                            Text(if (isLive) stringResource(R.string.location_live_until, clockTime(until)) else stringResource(R.string.location_live_ended), style = MaterialTheme.typography.bodyLarge)
                            place.at?.let { Text(stringResource(R.string.location_updated, clockTime(it)), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                        }
                        Row(Modifier.padding(top = 4.dp)) {
                            TextButton(onClick = { if (!openInMaps(context, place.lat, place.lon)) Toast.makeText(context, R.string.location_no_maps_app, Toast.LENGTH_LONG).show() }) {
                                Text(stringResource(R.string.location_open_elsewhere))
                            }
                            if (isLive && onStop != null) TextButton(onClick = onStop) { Text(stringResource(R.string.location_stop), color = MaterialTheme.colorScheme.error) }
                        }
                    }
                }
            }
        }
    }
}
