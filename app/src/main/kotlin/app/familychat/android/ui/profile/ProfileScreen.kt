package app.familychat.android.ui.profile

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.net.Uri
import android.os.Build
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.familychat.android.R
import app.familychat.android.data.AccountEntity
import app.familychat.android.ui.common.Avatar
import app.familychat.android.ui.common.BackTopBar
import app.familychat.android.ui.common.container
import app.familychat.android.ui.common.squareJpeg
import app.familychat.android.ui.common.errorText
import app.familychat.protocol.MAX_ABOUT
import app.familychat.protocol.MAX_DISPLAY_NAME
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream

@Composable
fun ProfileScreen(account: AccountEntity, onBack: () -> Unit) {
    val c = container()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val me by c.selfMember.collectAsStateWithLifecycle()
    var name by rememberSaveable { mutableStateOf(account.displayName) }
    var about by rememberSaveable { mutableStateOf(account.about) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }

    fun run(onOk: () -> Unit = {}, block: suspend () -> Unit) {
        if (busy) return
        busy = true; error = null
        scope.launch {
            try { block(); onOk() } catch (e: CancellationException) { throw e } catch (e: Exception) { error = errorText(context, e) } finally { busy = false }
        }
    }
    val photoFailed = stringResource(R.string.photo_failed)
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) run {
            val jpeg = try { withContext(Dispatchers.IO) { squareJpeg(context, uri) } } catch (e: Exception) { error = photoFailed; return@run }
            c.setAvatar(jpeg)
        }
    }
    Scaffold(topBar = { BackTopBar(stringResource(R.string.profile_title), onBack) }) { pad ->
        Column(Modifier.fillMaxSize().padding(pad).imePadding().verticalScroll(rememberScrollState()).padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Avatar(account.userId, account.displayName, me?.avatarVersion ?: 0, size = 112.dp)
            TextButton(onClick = { pick.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }, enabled = !busy) {
                Text(stringResource(R.string.change_photo))
            }
            OutlinedTextField(name, { name = it.take(MAX_DISPLAY_NAME) }, Modifier.fillMaxWidth(), singleLine = true, label = { Text(stringResource(R.string.name_label)) })
            OutlinedTextField(about, { about = it.take(MAX_ABOUT) }, Modifier.fillMaxWidth(), maxLines = 3, label = { Text(stringResource(R.string.about_label)) })
            error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            Button(onClick = { run({ Toast.makeText(context, R.string.profile_saved, Toast.LENGTH_SHORT).show() }) { c.updateProfile(name.trim(), about.trim()) } },
                enabled = !busy && name.isNotBlank() && (name.trim() != account.displayName || about.trim() != account.about), modifier = Modifier.fillMaxWidth()) {
                Text(stringResource(R.string.save))
            }
        }
    }
}
