package app.familychat.android.ui.settings

import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Image
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.familychat.android.R
import app.familychat.android.media.ImagePrep
import app.familychat.android.ui.common.BackTopBar
import app.familychat.android.ui.common.container
import app.familychat.android.ui.theme.FamilyChatTheme
import app.familychat.android.ui.theme.FontSize
import app.familychat.android.ui.theme.WALLPAPER_COLOURS
import app.familychat.android.ui.theme.Wallpaper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

fun fontSizeName(size: FontSize) = when (size) {
    FontSize.SMALL -> R.string.font_small
    FontSize.MEDIUM -> R.string.font_medium
    FontSize.LARGE -> R.string.font_large
}

/** Small, medium or large: picked at once, like the theme. */
@Composable
fun FontSizeDialog(choice: FontSize, onPick: (FontSize) -> Unit, onDismiss: () -> Unit) {
    AlertDialog(onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.settings_font_size)) },
        text = {
            Column {
                for (size in FontSize.entries) {
                    androidx.compose.foundation.layout.Row(Modifier.fillMaxWidth().selectable(size == choice, role = Role.RadioButton) { onPick(size); onDismiss() }.padding(vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        RadioButton(size == choice, onClick = null)
                        Text(stringResource(fontSizeName(size)), Modifier.padding(start = 16.dp), style = MaterialTheme.typography.bodyLarge)
                    }
                }
            }
        },
        confirmButton = { TextButton(onDismiss) { Text(stringResource(R.string.cancel)) } })
}

/** What lies behind the messages: the app's own background, a colour, or one of this person's photos. */
@Composable
fun WallpaperScreen(onBack: () -> Unit) {
    val c = container()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val look = c.chatLook
    val current by look.wallpaper.collectAsStateWithLifecycle()
    var busy by remember { mutableStateOf(false) }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null && !busy) {
            busy = true
            scope.launch {
                // shrunk and written anew: the copy carries nothing of where and with what the photo was taken
                val ok = withContext(Dispatchers.IO) {
                    try { look.setPhoto(ImagePrep.prepare(context, uri, c.files).file) } catch (e: Exception) { if (e is kotlinx.coroutines.CancellationException) throw e; false }
                }
                busy = false
                if (!ok) Toast.makeText(context, R.string.wallpaper_failed, Toast.LENGTH_LONG).show()
            }
        }
    }
    val photo = current as? Wallpaper.Photo
    var picture by remember { mutableStateOf<ImageBitmap?>(null) }
    LaunchedEffect(photo?.path) { picture = photo?.let { c.picture(it.path, video = false, maxPx = 400) } }

    Scaffold(topBar = { BackTopBar(stringResource(R.string.settings_wallpaper), onBack) }) { pad ->
        LazyVerticalGrid(GridCells.Fixed(3), Modifier.fillMaxSize().padding(pad), contentPadding = PaddingValues(16.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            item(span = { GridItemSpan(3) }) {
                Text(stringResource(R.string.wallpaper_body), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            item {
                Swatch(FamilyChatTheme.chatColors.chatBackground, current == Wallpaper.Default, stringResource(R.string.wallpaper_default)) { look.setDefault() }
            }
            items(WALLPAPER_COLOURS) { argb ->
                Swatch(Color(argb), current == Wallpaper.Plain(argb), stringResource(R.string.wallpaper_colour)) { look.setPlain(argb) }
            }
            if (photo != null) item {
                Swatch(MaterialTheme.colorScheme.surfaceVariant, true, stringResource(R.string.wallpaper_photo), picture) {}
            }
            item(span = { GridItemSpan(3) }) {
                OutlinedButton(onClick = { pick.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }, enabled = !busy, modifier = Modifier.fillMaxWidth()) {
                    Icon(Icons.Filled.Image, null, Modifier.size(18.dp))
                    Text(stringResource(R.string.wallpaper_choose_photo), Modifier.padding(start = 8.dp))
                }
            }
        }
    }
}

@Composable
private fun Swatch(colour: Color, selected: Boolean, label: String, picture: ImageBitmap? = null, onClick: () -> Unit) {
    val shape = RoundedCornerShape(12.dp)
    Box(Modifier.fillMaxWidth().aspectRatio(0.75f).clip(shape).background(colour)
        .border(if (selected) 3.dp else 1.dp, if (selected) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.outlineVariant, shape)
        .selectable(selected, role = Role.RadioButton, onClick = onClick).semantics { contentDescription = label }, contentAlignment = Alignment.Center) {
        if (picture != null) Image(picture, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        if (selected) Box(Modifier.size(32.dp).clip(CircleShape).background(MaterialTheme.colorScheme.tertiary), contentAlignment = Alignment.Center) {
            Icon(Icons.Filled.Check, null, Modifier.size(20.dp), tint = if (MaterialTheme.colorScheme.tertiary.luminance() > 0.5f) Color.Black else Color.White)
        }
    }
}
