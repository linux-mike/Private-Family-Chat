package app.familychat.android.ui.theme

import android.content.SharedPreferences
import androidx.compose.runtime.compositionLocalOf
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.io.File

/** How large the words of a message are, against the phone's own text size. */
enum class FontSize(val stored: String, val scale: Float) { SMALL("small", 0.88f), MEDIUM("medium", 1f), LARGE("large", 1.2f) }

/** What lies behind the messages of every chat. */
sealed interface Wallpaper {
    /** The app's own quiet background, light or dark with the look. */
    data object Default : Wallpaper
    data class Plain(val argb: Int) : Wallpaper
    /** One of this person's own photos, kept as a copy in the app's private files. */
    data class Photo(val path: String) : Wallpaper
}

/** The colours offered as a wallpaper: six for the dark look, six for the light one. */
val WALLPAPER_COLOURS: List<Int> = listOf(
    0xFF0B1530, 0xFF15171C, 0xFF0F2A22, 0xFF2A1630, 0xFF331418, 0xFF0E2E36,
    0xFFF4EBD9, 0xFFDDEFE3, 0xFFD8E8F8, 0xFFF6DDE2, 0xFFE9E0D0, 0xFFE4E1F5,
).map { it.toInt() }

/** The message text size for whatever is drawn below; 1 where nothing says otherwise. */
val LocalChatFontScale = compositionLocalOf { 1f }

/**
 * How the chats look on this phone: text size and wallpaper. Kept in [prefs]; a photo is kept as a file in [dir]
 * under a new name each time, so that nothing which remembers pictures by their path shows the old one.
 */
class ChatLookSetting(private val prefs: SharedPreferences, private val dir: File) {
    private val size = MutableStateFlow(FontSize.entries.firstOrNull { it.stored == prefs.getString(KEY_SIZE, null) } ?: FontSize.MEDIUM)
    val fontSize: StateFlow<FontSize> = size

    private val paper = MutableStateFlow(read(prefs.getString(KEY_PAPER, null)))
    val wallpaper: StateFlow<Wallpaper> = paper

    fun setFontSize(choice: FontSize) {
        prefs.edit().putString(KEY_SIZE, choice.stored).apply()
        size.value = choice
    }

    fun setDefault() = store("default", Wallpaper.Default)

    fun setPlain(argb: Int) = store("color:" + Integer.toHexString(argb), Wallpaper.Plain(argb))

    /** Takes [picture] (a file the caller made for this; it is moved away) as the wallpaper. False if that failed. */
    fun setPhoto(picture: File): Boolean {
        val name = "$PREFIX${System.currentTimeMillis()}.jpg"
        val kept = File(dir, name)
        try {
            dir.mkdirs()
            if (!picture.renameTo(kept)) { picture.copyTo(kept, overwrite = true); picture.delete() }
        } catch (e: java.io.IOException) {
            kept.delete()
            return false
        }
        store("photo:$name", Wallpaper.Photo(kept.absolutePath))
        return true
    }

    private fun store(stored: String, value: Wallpaper) {
        prefs.edit().putString(KEY_PAPER, stored).apply()
        paper.value = value
        // an earlier photo is of no use any more
        val keep = (value as? Wallpaper.Photo)?.path
        dir.listFiles { f -> f.name.startsWith(PREFIX) && f.absolutePath != keep }?.forEach { it.delete() }
    }

    private fun read(stored: String?): Wallpaper = when {
        stored == null -> Wallpaper.Default
        stored.startsWith("color:") -> stored.removePrefix("color:").toLongOrNull(16)?.let { Wallpaper.Plain(it.toInt()) } ?: Wallpaper.Default
        stored.startsWith("photo:") -> File(dir, stored.removePrefix("photo:")).takeIf { it.name.startsWith(PREFIX) && it.isFile }?.let { Wallpaper.Photo(it.absolutePath) } ?: Wallpaper.Default
        else -> Wallpaper.Default
    }

    private companion object {
        const val KEY_SIZE = "chatFontSize"
        const val KEY_PAPER = "chatWallpaper"
        const val PREFIX = "wallpaper-"
    }
}
