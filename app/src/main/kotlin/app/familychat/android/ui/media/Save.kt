package app.familychat.android.ui.media

import android.content.ActivityNotFoundException
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import app.familychat.android.R
import app.familychat.android.ui.common.canSaveToGallery
import app.familychat.android.ui.common.container
import app.familychat.android.ui.common.saveName
import app.familychat.android.ui.common.saveTo
import app.familychat.android.ui.common.saveToGallery
import app.familychat.core.msg.MessageAttachment
import app.familychat.protocol.AttachmentKind
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * "Save a copy": photos and videos go to the phone's gallery; everything else (and everything on Android 9 and
 * older) goes wherever the person picks on the system's "save as" page. The copy leaves the app's protected storage.
 */
@Composable
fun rememberSaveAction(): (MessageAttachment) -> Unit {
    val c = container()
    val context = LocalContext.current
    var pending by rememberSaveable { mutableStateOf<String?>(null) }
    fun report(ok: Boolean, done: Int) = Toast.makeText(context, if (ok) done else R.string.save_failed, Toast.LENGTH_SHORT).show()
    val saveAs = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("*/*")) { target ->
        val path = pending
        pending = null
        if (target != null && path != null) c.scope.launch {
            val ok = withContext(Dispatchers.IO) { saveTo(context, path, target) }
            withContext(Dispatchers.Main) { report(ok, R.string.saved) }
        }
    }
    return action@{ att ->
        val path = att.localPath ?: return@action
        if (canSaveToGallery && (att.kind == AttachmentKind.IMAGE || att.kind == AttachmentKind.VIDEO)) {
            c.scope.launch {
                val ok = withContext(Dispatchers.IO) { saveToGallery(context, path, att) }
                withContext(Dispatchers.Main) { report(ok, R.string.saved_to_gallery) }
            }
        } else {
            pending = path
            try { saveAs.launch(saveName(att)) } catch (e: ActivityNotFoundException) { pending = null; report(false, R.string.saved) }
        }
    }
}
