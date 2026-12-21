package app.familychat.core.util

import java.util.Locale

/** A file size for people: "740 KB", "3.4 MB". */
fun formatBytes(bytes: Long): String {
    val b = bytes.coerceAtLeast(0)
    val kb = 1024.0
    return when {
        b < 1024 -> "$b B"
        b < 1024 * 1024 -> "${(b / kb).toInt()} KB"
        b < 1024L * 1024 * 1024 -> (b / kb / kb).let { if (it >= 100) "${it.toInt()} MB" else String.format(Locale.ROOT, "%.1f MB", it) }
        else -> String.format(Locale.ROOT, "%.1f GB", b / kb / kb / kb)
    }
}

/** A length of time for people: "0:07", "12:05", "1:02:03". */
fun formatDuration(ms: Long): String {
    val total = ms.coerceAtLeast(0) / 1000
    val h = total / 3600; val m = total % 3600 / 60; val s = total % 60
    return if (h > 0) String.format(Locale.ROOT, "%d:%02d:%02d", h, m, s) else String.format(Locale.ROOT, "%d:%02d", m, s)
}
