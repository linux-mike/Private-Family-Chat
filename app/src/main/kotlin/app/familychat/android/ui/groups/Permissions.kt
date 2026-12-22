package app.familychat.android.ui.groups

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import app.familychat.android.R
import app.familychat.protocol.GroupSettings

/**
 * Who may do what in a group, for its admins: each switch is one rule, on for "every member", off for "admins
 * only". A switch changes that rule at once ([onChange] gets the rules as they should be now).
 */
@Composable
fun GroupPermissionsDialog(settings: GroupSettings, onChange: (GroupSettings) -> Unit, onDismiss: () -> Unit) {
    fun word(all: Boolean) = if (all) GroupSettings.ALL else GroupSettings.ADMINS
    AlertDialog(onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.group_permissions)) },
        text = {
            Column {
                Text(stringResource(R.string.group_permissions_members), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.tertiary)
                Rule("rule-edit", stringResource(R.string.group_permission_edit), stringResource(R.string.group_permission_edit_hint),
                    settings.edit == GroupSettings.ALL) { onChange(settings.copy(edit = word(it))) }
                Rule("rule-send", stringResource(R.string.group_permission_send), null, settings.send == GroupSettings.ALL) { onChange(settings.copy(send = word(it))) }
                Rule("rule-add", stringResource(R.string.group_permission_add), null, settings.add == GroupSettings.ALL) { onChange(settings.copy(add = word(it))) }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.done)) } })
}

@Composable
private fun Rule(tag: String, title: String, hint: String?, on: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().toggleable(on, role = Role.Switch, onValueChange = onChange).testTag(tag).padding(vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            if (hint != null) Text(hint, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(checked = on, onCheckedChange = null)
    }
}
