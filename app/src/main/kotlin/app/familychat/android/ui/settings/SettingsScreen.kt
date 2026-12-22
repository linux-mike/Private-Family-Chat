package app.familychat.android.ui.settings

import app.familychat.android.ui.chat.BlockedListDialog
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.width
import app.familychat.android.ui.theme.Wallpaper
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.RadioButton
import androidx.compose.material3.TextButton
import app.familychat.android.ui.theme.ThemeChoice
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

/** A setting that is on or off, with a line or two on what it means. The whole row is the switch. */
@Composable
fun SwitchEntry(title: String, body: String, on: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().toggleable(on, role = Role.Switch, onValueChange = onChange).padding(horizontal = 24.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            Text(body, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Spacer(Modifier.width(12.dp))
        Switch(on, onCheckedChange = null)
    }
}

@Composable
private fun Entry(title: String, value: String? = null, warn: Boolean = false, onClick: (() -> Unit)? = null) {
    Column(Modifier.fillMaxWidth().then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier).padding(horizontal = 24.dp, vertical = 14.dp)) {
        Text(title, style = MaterialTheme.typography.titleMedium)
        if (value != null) Text(value, style = MaterialTheme.typography.bodyMedium,
            color = if (warn) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
    }
    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
}

private fun themeName(choice: ThemeChoice) = when (choice) {
    ThemeChoice.DARK -> R.string.theme_dark
    ThemeChoice.LIGHT -> R.string.theme_light
    ThemeChoice.SYSTEM -> R.string.theme_system
}

/** Dark, light, or as the phone is set. The one that is tapped is taken at once. */
@Composable
fun ThemeDialog(choice: ThemeChoice, onPick: (ThemeChoice) -> Unit, onDismiss: () -> Unit) {
    AlertDialog(onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.settings_theme)) },
        text = {
            Column(Modifier.selectableGroup()) {
                ThemeChoice.entries.forEach { c ->
                    Row(Modifier.fillMaxWidth().heightIn(min = 52.dp).selectable(c == choice, role = Role.RadioButton) { onPick(c); onDismiss() },
                        verticalAlignment = Alignment.CenterVertically) {
                        RadioButton(c == choice, onClick = null)
                        Text(stringResource(themeName(c)), Modifier.padding(start = 16.dp), style = MaterialTheme.typography.bodyLarge)
                    }
                }
            }
        },
        confirmButton = { TextButton(onDismiss) { Text(stringResource(R.string.cancel)) } })
}

@Composable
fun SettingsScreen(onBack: () -> Unit, onWallpaper: () -> Unit = {}) {
    val blockedContainer = container()
    val blockedScope = rememberCoroutineScope()
    val blockedIds by blockedContainer.blockedIds.collectAsStateWithLifecycle()
    val blockedPeople by blockedContainer.contacts.byId().collectAsStateWithLifecycle(initialValue = emptyMap())
    var showBlocked by remember { mutableStateOf(false) }
    val unknownName = stringResource(R.string.unknown_name)
    if (showBlocked) BlockedListDialog(blockedIds.map { it to (blockedPeople[it]?.displayName ?: unknownName) }.sortedBy { it.second.lowercase() },
        onDismiss = { showBlocked = false }) { id -> blockedScope.launch { blockedContainer.unblock(id) } }
    val context = LocalContext.current
    var battery by remember { mutableStateOf(batteryExempt(context)) }
    LifecycleResumeEffect(Unit) { battery = batteryExempt(context); onPauseOrDispose { } }
    Scaffold(topBar = { BackTopBar(stringResource(R.string.settings_title), onBack) }) { pad ->
        Column(Modifier.fillMaxSize().padding(pad).verticalScroll(rememberScrollState())) {
            val theme = container().theme
            val look by theme.choice.collectAsStateWithLifecycle()
            var askTheme by remember { mutableStateOf(false) }
            Entry(stringResource(R.string.settings_theme), stringResource(themeName(look))) { askTheme = true }
            if (askTheme) ThemeDialog(look, onPick = theme::set, onDismiss = { askTheme = false })
            val chatLook = container().chatLook
            val fontSize by chatLook.fontSize.collectAsStateWithLifecycle()
            val wallpaper by chatLook.wallpaper.collectAsStateWithLifecycle()
            var askFont by remember { mutableStateOf(false) }
            Entry(stringResource(R.string.settings_wallpaper), stringResource(when (wallpaper as Wallpaper) {
                Wallpaper.Default -> R.string.wallpaper_default
                is Wallpaper.Plain -> R.string.wallpaper_colour
                is Wallpaper.Photo -> R.string.wallpaper_photo
            }), onClick = onWallpaper)
            Entry(stringResource(R.string.settings_font_size), stringResource(fontSizeName(fontSize))) { askFont = true }
            if (askFont) FontSizeDialog(fontSize, onPick = chatLook::setFontSize, onDismiss = { askFont = false })
            val linkPreviews = container().linkPreviews
            val previewsOn by linkPreviews.on.collectAsStateWithLifecycle()
            SwitchEntry(stringResource(R.string.settings_link_previews), stringResource(R.string.settings_link_previews_body), previewsOn, linkPreviews::set)
            val presence = container().presenceSetting
            val presenceOn by presence.on.collectAsStateWithLifecycle()
            SwitchEntry(stringResource(R.string.settings_last_seen), stringResource(R.string.settings_last_seen_body), presenceOn, presence::set)
            Entry(stringResource(R.string.settings_blocked), if (blockedIds.isEmpty()) stringResource(R.string.settings_blocked_none) else blockedIds.size.toString()) { showBlocked = true }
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
