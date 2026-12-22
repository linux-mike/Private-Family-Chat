package app.familychat.android.ui.onboarding

import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.runtime.LaunchedEffect
import app.familychat.android.ui.update.UpdateBanner
import app.familychat.android.update.UpdateState
import app.familychat.android.update.Updater
import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Forum
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LifecycleResumeEffect
import app.familychat.android.R
import app.familychat.android.ui.common.container
import app.familychat.android.ui.common.errorText
import app.familychat.protocol.MAX_DISPLAY_NAME
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
private fun Page(content: @Composable () -> Unit) {
    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Column(
            Modifier.fillMaxSize().safeDrawingPadding().imePadding().verticalScroll(rememberScrollState()).padding(24.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp), horizontalAlignment = Alignment.CenterHorizontally,
        ) { content() }
    }
}

/** Welcome → invite code → name → registered. The session turning active takes the person onward. */
@Composable
fun OnboardingScreen(initialInvite: String?) {
    val c = container()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var code by rememberSaveable(initialInvite) { mutableStateOf(initialInvite.orEmpty()) }
    var codeOk by rememberSaveable { mutableStateOf(false) }
    var name by rememberSaveable { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val inviteInvalid = stringResource(R.string.invite_invalid)

    fun run(block: suspend () -> Unit) {
        if (busy) return
        busy = true; error = null
        scope.launch {
            try { block() } catch (e: CancellationException) { throw e } catch (e: Exception) { error = errorText(context, e) } finally { busy = false }
        }
    }

    Page {
        Spacer(Modifier.height(24.dp))
        Icon(Icons.Filled.Forum, null, Modifier.size(72.dp), tint = MaterialTheme.colorScheme.primary)
        if (!codeOk) {
            Text(stringResource(R.string.welcome_title), style = MaterialTheme.typography.headlineMedium, textAlign = TextAlign.Center)
            Text(stringResource(R.string.welcome_body), style = MaterialTheme.typography.bodyLarge, textAlign = TextAlign.Center)
            Text(stringResource(R.string.invite_code_hint), style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.Center,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            val check = {
                run {
                    c.ready.await()
                    if (c.api.inviteInfo(code.trim()).valid) codeOk = true else error = inviteInvalid
                }
            }
            OutlinedTextField(code, { code = it.uppercase().take(20); error = null }, Modifier.fillMaxWidth(), singleLine = true,
                label = { Text(stringResource(R.string.invite_code_label)) }, placeholder = { Text("XXXX-XXXX-XXXX") },
                isError = error != null, supportingText = { error?.let { Text(it) } },
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Characters, autoCorrectEnabled = false, imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { if (code.isNotBlank()) check() }))
            Button(onClick = check, enabled = code.isNotBlank() && !busy, modifier = Modifier.fillMaxWidth()) {
                if (busy) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp) else Text(stringResource(R.string.continue_label))
            }
        } else {
            Text(stringResource(R.string.name_title), style = MaterialTheme.typography.headlineMedium, textAlign = TextAlign.Center)
            Text(stringResource(R.string.name_body), style = MaterialTheme.typography.bodyLarge, textAlign = TextAlign.Center)
            val join = { run { c.join(code.trim(), name.trim()) } }
            OutlinedTextField(name, { name = it.take(MAX_DISPLAY_NAME); error = null }, Modifier.fillMaxWidth(), singleLine = true, enabled = !busy,
                label = { Text(stringResource(R.string.name_label)) },
                isError = error != null, supportingText = { error?.let { Text(it) } },
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Words, imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { if (name.isNotBlank()) join() }))
            Button(onClick = join, enabled = name.isNotBlank() && !busy, modifier = Modifier.fillMaxWidth()) {
                if (busy) {
                    CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                    Text("  " + stringResource(R.string.joining))
                } else Text(stringResource(R.string.join))
            }
        }
    }
}

fun notificationsAllowed(context: Context) = Build.VERSION.SDK_INT < 33 ||
    ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

fun batteryExempt(context: Context) = context.getSystemService(PowerManager::class.java)?.isIgnoringBatteryOptimizations(context.packageName) == true

@Suppress("BatteryLife")   // a messenger without a push service is the documented case for this request
fun requestBatteryExemption(context: Context) {
    runCatching {
        context.startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:${context.packageName}")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }.onFailure {
        runCatching { context.startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
    }
}

/** Shown once after joining: the two permissions that make messages arrive while the app is closed. */
@Composable
fun SetupScreen(onDone: () -> Unit) {
    val context = LocalContext.current
    var notif by remember { mutableStateOf(notificationsAllowed(context)) }
    var battery by remember { mutableStateOf(batteryExempt(context)) }
    LifecycleResumeEffect(Unit) {
        notif = notificationsAllowed(context); battery = batteryExempt(context)
        onPauseOrDispose { }
    }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { notif = it || notificationsAllowed(context) }
    Page {
        Spacer(Modifier.height(24.dp))
        Text(stringResource(R.string.setup_title), style = MaterialTheme.typography.headlineSmall, textAlign = TextAlign.Center)
        SetupCard(stringResource(R.string.setup_notifications_title), stringResource(R.string.setup_notifications_body), notif) {
            if (Build.VERSION.SDK_INT >= 33) ask.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
        SetupCard(stringResource(R.string.setup_battery_title), stringResource(R.string.setup_battery_body), battery) { requestBatteryExemption(context) }
        Button(onClick = onDone, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.done)) }
    }
}

@Composable
private fun SetupCard(title: String, body: String, granted: Boolean, onAllow: () -> Unit) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            Text(body, style = MaterialTheme.typography.bodyMedium)
            if (granted) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Filled.CheckCircle, null, tint = MaterialTheme.colorScheme.primary)
                    Text("  " + stringResource(R.string.allowed), style = MaterialTheme.typography.labelLarge)
                }
            } else OutlinedButton(onClick = onAllow) { Text(stringResource(R.string.allow)) }
        }
    }
}

@Composable
fun RemovedScreen(onContinue: () -> Unit) {
    Page {
        Spacer(Modifier.height(48.dp))
        Text(stringResource(R.string.removed_title), style = MaterialTheme.typography.headlineSmall, textAlign = TextAlign.Center)
        Text(stringResource(R.string.removed_body), style = MaterialTheme.typography.bodyLarge, textAlign = TextAlign.Center)
        Button(onClick = onContinue, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.removed_action)) }
    }
}

/**
 * Shown instead of everything else when the phone holds chats saved by a newer version of the app than the one
 * installed (see [app.familychat.android.Session.NewerData]). The way out is the newest version: looked for at once.
 */
@Composable
fun NewerDataScreen(updater: Updater) {
    val scope = rememberCoroutineScope()
    val state by updater.state.collectAsStateWithLifecycle()
    // What the server said when it was last asked: true something newer, false nothing, null not reached.
    var answer by remember { mutableStateOf<Boolean?>(true) }
    var asking by remember { mutableStateOf(true) }
    suspend fun look() { asking = true; answer = updater.check(force = true); asking = false }
    LaunchedEffect(Unit) { look() }
    Page {
        Spacer(Modifier.height(48.dp))
        Text(stringResource(R.string.newer_data_title), style = MaterialTheme.typography.headlineSmall, textAlign = TextAlign.Center)
        Text(stringResource(R.string.newer_data_body), style = MaterialTheme.typography.bodyLarge, textAlign = TextAlign.Center)
        UpdateBanner(updater = updater)
        if (state == UpdateState.None) {
            if (asking) CircularProgressIndicator()
            else {
                Text(stringResource(if (answer == null) R.string.update_unreachable else R.string.newer_data_none), style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.Center)
                Button(onClick = { scope.launch { look() } }, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.newer_data_look)) }
            }
        }
    }
}
