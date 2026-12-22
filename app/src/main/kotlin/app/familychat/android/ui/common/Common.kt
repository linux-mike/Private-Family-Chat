@file:OptIn(ExperimentalMaterial3Api::class)

package app.familychat.android.ui.common

import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.material3.TopAppBarColors
import app.familychat.android.ui.theme.brandBar
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.familychat.android.AppContainer
import app.familychat.android.FamilyChatApp
import app.familychat.android.R
import app.familychat.core.net.ApiCallException
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import java.io.IOException

@Composable
fun container(): AppContainer = (LocalContext.current.applicationContext as FamilyChatApp).container

private val avatarColors = listOf(0xFF2251CC, 0xFF8B5000, 0xFF00695C, 0xFF6A1B9A, 0xFFAD1457, 0xFF37474F, 0xFF2E7D32, 0xFF4527A0).map { Color(it) }

/** The colour that stands for a person or group wherever there is no photo: always the same for the same id. */
fun avatarColor(id: String): Color = avatarColors[(id.hashCode() and 0x7FFFFFFF) % avatarColors.size]

/** The member's photo, or their initial on a colour that is always the same for the same person. */
@Composable
fun Avatar(userId: String, name: String, avatarVersion: Int, size: Dp = 48.dp, modifier: Modifier = Modifier) {
    val c = container()
    val own by c.selfMember.collectAsStateWithLifecycle()
    val version = avatarVersionFor(userId, avatarVersion, c.selfId, own?.avatarVersion ?: 0)
    val photo by produceState<ImageBitmap?>(null, userId, version) { value = c.avatar(userId, version) }
    val color = avatarColor(userId)
    Box(modifier.size(size).clip(CircleShape).background(color).clearAndSetSemantics { }, contentAlignment = Alignment.Center) {
        val p = photo
        if (p != null) {
            Image(p, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.size(size))
        } else {
            Text(name.trim().take(1).uppercase().ifEmpty { "?" }, color = Color.White, fontWeight = FontWeight.SemiBold, fontSize = (size.value * 0.42f).sp)
        }
    }
}

/**
 * Which picture to show for [userId]. The lists that draw people take it from the contacts, and the phone's owner is
 * not among their own contacts: wherever they appear themselves (a group's members, who reacted, who has read) the
 * caller knows nothing ([given] is 0), and what the phone knows about its owner counts.
 */
fun avatarVersionFor(userId: String, given: Int, selfId: String?, ownVersion: Int): Int = if (userId == selfId) maxOf(given, ownVersion) else given

@Composable
fun BackTopBar(title: String, onBack: () -> Unit, actions: @Composable () -> Unit = {}) {
    TopAppBar(
        title = { Text(title, maxLines = 1) },
        navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.back)) } },
        actions = { actions() },
        colors = brandBarColors(),
    )
}

@Composable
fun brandBarColors(): TopAppBarColors {
    val (bar, onBar) = MaterialTheme.colorScheme.brandBar()
    return TopAppBarDefaults.topAppBarColors(containerColor = bar, scrolledContainerColor = bar,
        titleContentColor = onBar, navigationIconContentColor = onBar, actionIconContentColor = onBar)
}

@Composable
fun rememberQr(content: String, latin1: Boolean = false): ImageBitmap = remember(content) {
    val hints = mapOf(EncodeHintType.MARGIN to 1, EncodeHintType.CHARACTER_SET to (if (latin1) "ISO-8859-1" else "UTF-8"))
    val m = QRCodeWriter().encode(content, BarcodeFormat.QR_CODE, 0, 0, hints)
    val scale = (600 / m.width).coerceAtLeast(1)
    val bmp = Bitmap.createBitmap(m.width * scale, m.height * scale, Bitmap.Config.ARGB_8888)
    val px = IntArray(bmp.width * bmp.height) { i ->
        val x = (i % bmp.width) / scale; val y = (i / bmp.width) / scale
        if (m.get(x, y)) 0xFF000000.toInt() else 0xFFFFFFFF.toInt()
    }
    bmp.setPixels(px, 0, bmp.width, 0, 0, bmp.width, bmp.height)
    bmp.asImageBitmap()
}

fun copyToClipboard(context: Context, text: String) {
    context.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText("Family Chat", text))
}

/** A message a person can act on, for any failure of a server call. */
fun errorText(context: Context, e: Throwable): String = when {
    e is ApiCallException && e.code == "invite_invalid" -> context.getString(R.string.invite_invalid)
    e is ApiCallException && e.code == "rate_limited" -> context.getString(R.string.error_rate_limited)
    e is IOException -> context.getString(R.string.error_no_connection)
    else -> context.getString(R.string.error_generic)
}
