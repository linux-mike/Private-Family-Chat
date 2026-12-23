package app.familychat.android.ui.settings

import android.os.Build
import androidx.activity.compose.LocalActivity
import androidx.compose.material3.Checkbox
import androidx.compose.ui.platform.testTag
import app.familychat.android.AppLanguage
import androidx.compose.ui.platform.LocalResources
import app.familychat.core.media.MediaClass
import app.familychat.core.media.NetworkKind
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
private fun Entry(title: String, value: String? = null, warn: Boolean = false, tag: String? = null, onClick: (() -> Unit)? = null) {
    Column(Modifier.fillMaxWidth().then(if (tag != null) Modifier.testTag(tag) else Modifier).then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier).padding(horizontal = 24.dp, vertical = 14.dp)) {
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

private fun autoDownloadTitle(network: NetworkKind) = when (network) {
    NetworkKind.MOBILE -> R.string.auto_mobile
    NetworkKind.ROAMING -> R.string.auto_roaming
    else -> R.string.auto_wifi
}

private fun mediaClassName(c: MediaClass) = when (c) {
    MediaClass.PHOTOS -> R.string.media_photos
    MediaClass.AUDIO -> R.string.media_audio
    MediaClass.VIDEOS -> R.string.media_videos
    MediaClass.DOCUMENTS -> R.string.media_documents
}

/** One line for the settings: what loads by itself on a kind of connection. */
fun autoDownloadSummary(resources: android.content.res.Resources, classes: Set<MediaClass>): String = when {
    classes.isEmpty() -> resources.getString(R.string.auto_none)
    classes.containsAll(MediaClass.entries) -> resources.getString(R.string.auto_all)
    else -> MediaClass.entries.filter { it in classes }.joinToString(", ") { resources.getString(mediaClassName(it)) }
}

/** The kinds of files that load by themselves on one kind of connection. Nothing is taken before OK. */
@Composable
fun AutoDownloadDialog(title: String, chosen: Set<MediaClass>, onDone: (Set<MediaClass>) -> Unit, onDismiss: () -> Unit) {
    var now by remember { mutableStateOf(chosen) }
    AlertDialog(onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column {
                MediaClass.entries.forEach { c ->
                    Row(Modifier.fillMaxWidth().heightIn(min = 52.dp).toggleable(c in now, role = Role.Checkbox) { on -> now = if (on) now + c else now - c },
                        verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(c in now, onCheckedChange = null)
                        Text(stringResource(mediaClassName(c)), Modifier.padding(start = 16.dp), style = MaterialTheme.typography.bodyLarge)
                    }
                }
            }
        },
        confirmButton = { TextButton({ onDone(now); onDismiss() }) { Text(stringResource(R.string.ok)) } },
        dismissButton = { TextButton(onDismiss) { Text(stringResource(R.string.cancel)) } })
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

/** What a language is called in the list: each by its own name, so that it is found by whoever speaks only that one. */
@Composable
private fun languageName(tag: String) = stringResource(when (tag) {
    "en" -> R.string.language_en
    "de" -> R.string.language_de
    "pt" -> R.string.language_pt
    else -> R.string.language_system
})

/** The phone's language, or one of the app's own. The one that is tapped is taken at once ([current]: "" is the phone's). */
@Composable
fun LanguageDialog(current: String, onPick: (String) -> Unit, onDismiss: () -> Unit) {
    AlertDialog(onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.settings_language)) },
        text = {
            Column(Modifier.selectableGroup()) {
                AppLanguage.CHOICES.forEach { tag ->
                    Row(Modifier.fillMaxWidth().heightIn(min = 52.dp).testTag("language-" + tag.ifEmpty { "system" })
                        .selectable(tag == current, role = Role.RadioButton) { onDismiss(); onPick(tag) },
                        verticalAlignment = Alignment.CenterVertically) {
                        RadioButton(tag == current, onClick = null)
                        Text(languageName(tag), Modifier.padding(start = 16.dp), style = MaterialTheme.typography.bodyLarge)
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
            // Read each time the screen is put together: a new language starts the screen anew.
            val language = AppLanguage.current(context)
            var askLanguage by remember { mutableStateOf(false) }
            val activity = LocalActivity.current
            if (askLanguage) LanguageDialog(language, onDismiss = { askLanguage = false }, onPick = { tag ->
                if (tag != language) {
                    AppLanguage.set(context, tag)
                    // Since Android 13 the phone starts the screens anew by itself.
                    if (Build.VERSION.SDK_INT < 33) activity?.recreate()
                }
            })
            Entry(stringResource(R.string.settings_language), languageName(language), tag = "settings-language") { askLanguage = true }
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
            val autoDownload = container().autoDownload
            val autoRules by autoDownload.rules.collectAsStateWithLifecycle()
            var askAuto by remember { mutableStateOf<NetworkKind?>(null) }
            val resources = LocalResources.current
            Column(Modifier.fillMaxWidth().padding(start = 24.dp, end = 24.dp, top = 18.dp, bottom = 2.dp)) {
                Text(stringResource(R.string.settings_auto_download), style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
                Text(stringResource(R.string.settings_auto_download_body), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            for (net in listOf(NetworkKind.MOBILE, NetworkKind.WIFI, NetworkKind.ROAMING)) {
                Entry(stringResource(autoDownloadTitle(net)), autoDownloadSummary(resources, autoRules.on(net))) { askAuto = net }
            }
            askAuto?.let { net ->
                AutoDownloadDialog(stringResource(autoDownloadTitle(net)), autoRules.on(net), onDone = { autoDownload.set(net, it) }, onDismiss = { askAuto = null })
            }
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
