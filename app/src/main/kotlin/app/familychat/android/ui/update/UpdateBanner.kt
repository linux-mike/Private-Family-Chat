package app.familychat.android.ui.update

import app.familychat.android.update.Updater
import android.widget.Toast
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.SystemUpdate
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.familychat.android.R
import app.familychat.android.ui.common.container
import app.familychat.android.update.UpdateState

/** Says that a newer version waits on the server, fetches it and opens Android's installer. Nothing while up to date. */
@Composable
fun UpdateBanner(modifier: Modifier = Modifier, updater: Updater = container().updater) {
    val context = LocalContext.current
    val state by updater.state.collectAsStateWithLifecycle()
    // "Update" was tapped: when the file is here, the installer opens by itself — one tap, not two.
    var wanted by rememberSaveable { mutableStateOf(false) }
    // Not opened although the file is here: say so. (If the file was gone, the banner offers the update again.)
    fun install() { if (!updater.install(context) && updater.state.value is UpdateState.Ready) Toast.makeText(context, R.string.update_cannot_install, Toast.LENGTH_LONG).show() }
    LaunchedEffect(state) {
        if (wanted && state is UpdateState.Ready) { wanted = false; install() }
        if (state is UpdateState.Failed || state == UpdateState.None) wanted = false
    }
    val s = state
    if (s == UpdateState.None) return
    Surface(color = MaterialTheme.colorScheme.secondaryContainer, contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
        modifier = modifier.fillMaxWidth().semantics { liveRegion = LiveRegionMode.Polite }) {
        Column(Modifier.padding(horizontal = 16.dp, vertical = 10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Filled.SystemUpdate, null)
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    when (s) {
                        is UpdateState.Available -> {
                            Text(stringResource(R.string.update_available), style = MaterialTheme.typography.titleSmall)
                            Text(stringResource(R.string.update_available_body, s.release.versionName), style = MaterialTheme.typography.bodySmall)
                        }
                        is UpdateState.Downloading -> Text(stringResource(R.string.update_downloading, (s.fraction * 100).toInt()), style = MaterialTheme.typography.titleSmall)
                        is UpdateState.Ready -> {
                            Text(stringResource(R.string.update_ready), style = MaterialTheme.typography.titleSmall)
                            Text(stringResource(R.string.update_ready_body), style = MaterialTheme.typography.bodySmall)
                        }
                        is UpdateState.Failed -> Text(stringResource(R.string.update_failed), style = MaterialTheme.typography.titleSmall)
                        UpdateState.None -> Unit
                    }
                }
                val action: Pair<Int, () -> Unit>? = when (s) {
                    is UpdateState.Available -> R.string.update_action to { wanted = true; updater.fetch() }
                    is UpdateState.Failed -> R.string.update_retry to { wanted = true; updater.fetch() }
                    is UpdateState.Ready -> R.string.update_install to { install() }
                    else -> null
                }
                if (action != null) {
                    Spacer(Modifier.width(8.dp))
                    Button(onClick = action.second, colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.secondary, contentColor = MaterialTheme.colorScheme.onSecondary)) {
                        Text(stringResource(action.first))
                    }
                }
            }
            if (s is UpdateState.Downloading) {
                Spacer(Modifier.height(8.dp))
                LinearProgressIndicator(progress = { s.fraction }, modifier = Modifier.fillMaxWidth())
            }
        }
    }
}
