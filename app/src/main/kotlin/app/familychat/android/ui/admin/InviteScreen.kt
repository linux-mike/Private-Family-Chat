package app.familychat.android.ui.admin

import android.content.Intent
import android.widget.Toast
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import app.familychat.android.R
import app.familychat.android.ui.common.BackTopBar
import app.familychat.android.ui.common.container
import app.familychat.android.ui.common.copyToClipboard
import app.familychat.android.ui.common.errorText
import app.familychat.android.ui.common.rememberQr
import app.familychat.protocol.CreatedInvite
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

@Composable
fun InviteScreen(onBack: () -> Unit) {
    val c = container()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var open by remember { mutableStateOf<List<CreatedInvite>>(emptyList()) }
    var shown by remember { mutableStateOf<CreatedInvite?>(null) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    suspend fun reload() { open = c.api.openInvites() }
    fun run(block: suspend () -> Unit) {
        if (busy) return
        busy = true; error = null
        scope.launch { try { block() } catch (e: CancellationException) { throw e } catch (e: Exception) { error = errorText(context, e) } finally { busy = false } }
    }
    LaunchedEffect(Unit) { run { reload() } }
    val dateFmt = remember { DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM) }

    Scaffold(topBar = { BackTopBar(stringResource(R.string.invite_title), onBack) }) { pad ->
        Column(Modifier.fillMaxSize().padding(pad).verticalScroll(rememberScrollState()).padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(stringResource(R.string.invite_body), style = MaterialTheme.typography.bodyLarge, textAlign = TextAlign.Center)
            Button(onClick = { run { shown = c.api.createInvite(); reload() } }, enabled = !busy, modifier = Modifier.fillMaxWidth()) {
                Text(stringResource(R.string.invite_create))
            }
            error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            shown?.let { inv ->
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.fillMaxWidth().padding(16.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Image(rememberQr(inv.url), stringResource(R.string.invite_qr_description),
                            Modifier.size(220.dp).clip(RoundedCornerShape(8.dp)).background(Color.White).padding(8.dp))
                        SelectionContainer { Text(inv.code, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.headlineSmall) }
                        SelectionContainer { Text(inv.url, style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.Center) }
                        val shareText = stringResource(R.string.invite_share_text, inv.url)
                        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            OutlinedButton(onClick = { copyToClipboard(context, inv.url); Toast.makeText(context, R.string.copied, Toast.LENGTH_SHORT).show() }) {
                                Text(stringResource(R.string.copy))
                            }
                            Button(onClick = {
                                val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, shareText)
                                context.startActivity(Intent.createChooser(send, null))
                            }) { Text(stringResource(R.string.share)) }
                        }
                    }
                }
            }
            if (open.isNotEmpty()) {
                Text(stringResource(R.string.invite_open_title), style = MaterialTheme.typography.titleMedium, modifier = Modifier.fillMaxWidth().padding(top = 12.dp))
                open.forEach { inv ->
                    Row(Modifier.fillMaxWidth().clickable { shown = inv }.padding(vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(inv.code, Modifier.weight(1f), fontFamily = FontFamily.Monospace)
                        Text(stringResource(R.string.invite_expires, dateFmt.format(Instant.ofEpochMilli(inv.expiresAt).atZone(ZoneId.systemDefault()))),
                            style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }
    }
}
