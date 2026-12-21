package app.familychat.android.ui.settings

import app.familychat.android.ui.common.container
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.Alignment
import androidx.compose.material3.Switch
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.layout.Row
import android.content.Intent
import android.provider.Settings
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import app.familychat.android.BuildConfig
import android.widget.Toast
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.launch
import app.familychat.android.ui.update.UpdateBanner
import app.familychat.android.R
import app.familychat.android.ui.common.BackTopBar
import app.familychat.android.ui.onboarding.batteryExempt
import app.familychat.android.ui.onboarding.requestBatteryExemption

@Composable
private fun Entry(title: String, value: String? = null, warn: Boolean = false, onClick: (() -> Unit)? = null) {
    Column(Modifier.fillMaxWidth().then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier).padding(horizontal = 24.dp, vertical = 14.dp)) {
        Text(title, style = MaterialTheme.typography.titleMedium)
        if (value != null) Text(value, style = MaterialTheme.typography.bodyMedium,
            color = if (warn) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
    }
    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
}

@Composable
fun SettingsScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    var battery by remember { mutableStateOf(batteryExempt(context)) }
    LifecycleResumeEffect(Unit) { battery = batteryExempt(context); onPauseOrDispose { } }
    Scaffold(topBar = { BackTopBar(stringResource(R.string.settings_title), onBack) }) { pad ->
        Column(Modifier.fillMaxSize().padding(pad).verticalScroll(rememberScrollState())) {
            Entry(stringResource(R.string.settings_notifications)) {
                context.startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName))
            }
            Entry(stringResource(R.string.settings_battery),
                stringResource(if (battery) R.string.settings_battery_ok else R.string.settings_battery_fix), warn = !battery,
                onClick = if (battery) null else ({ requestBatteryExemption(context) }))
            val calls = container().calls
            val relay by calls.alwaysRelay.collectAsStateWithLifecycle()
            Row(Modifier.fillMaxWidth().toggleable(relay, role = Role.Switch) { calls.setAlwaysRelay(it) }.padding(horizontal = 24.dp, vertical = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(stringResource(R.string.settings_relay), style = MaterialTheme.typography.titleMedium)
                    Text(stringResource(R.string.settings_relay_body), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Switch(relay, onCheckedChange = null, modifier = Modifier.padding(start = 16.dp))
            }
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            Entry(stringResource(R.string.settings_server), BuildConfig.SERVER_URL)
            val c = container()
            val scope = rememberCoroutineScope()
            Entry(stringResource(R.string.settings_version), stringResource(R.string.settings_version_check, BuildConfig.VERSION_NAME)) {
                scope.launch {
                    when (c.updater.check(force = true)) {
                        true -> Unit   // the banner below says so
                        false -> Toast.makeText(context, R.string.update_none, Toast.LENGTH_LONG).show()
                        null -> Toast.makeText(context, R.string.update_unreachable, Toast.LENGTH_LONG).show()
                    }
                }
            }
            UpdateBanner()
            Entry(stringResource(R.string.settings_licence), stringResource(R.string.settings_licence_body))
        }
    }
}
