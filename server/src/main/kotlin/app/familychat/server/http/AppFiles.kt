package app.familychat.server.http

import app.familychat.protocol.AppRelease
import app.familychat.protocol.WireJson
import java.io.File

/**
 * The app for download: a folder the owner puts a signed `familychat.apk` into, with a `version.json` describing it
 * (see `deploy/publish-app.sh`). The server only hands the file out; it never builds, signs or changes it.
 * Nothing is offered unless the description is sound and matches the file.
 */
class AppFiles(dir: String?) {
    private val apk = dir?.let { File(it, "familychat.apk") }
    private val json = dir?.let { File(it, "version.json") }
    private class Seen(val jsonAt: Long, val apkAt: Long, val apkSize: Long, val release: AppRelease?)
    @Volatile private var seen: Seen? = null

    /** The published app, or null if there is none (or it is half copied, or its description is broken). */
    fun release(): AppRelease? {
        val apk = apk ?: return null
        val json = json ?: return null
        if (!apk.isFile || !json.isFile) return null
        val now = Seen(json.lastModified(), apk.lastModified(), apk.length(), null)
        seen?.let { if (it.jsonAt == now.jsonAt && it.apkAt == now.apkAt && it.apkSize == now.apkSize) return it.release }
        // Not readable (the folder's rights, a disk hiccup) is not remembered: correcting the rights changes no date.
        val text = try { if (json.length() > 4096) "" else json.readText() } catch (e: java.io.IOException) { return null }
        val release = try { WireJson.decodeFromString<AppRelease>(text) } catch (e: Exception) { null }?.takeIf {
            it.versionCode >= 1 && NAME.matches(it.versionName) && HASH.matches(it.sha256) && it.size == now.apkSize && it.size > 0
        }
        seen = Seen(now.jsonAt, now.apkAt, now.apkSize, release)
        return release
    }

    /** The published app with its file. */
    fun published(): Pair<AppRelease, File>? {
        val r = release() ?: return null
        return r to (apk ?: return null)
    }

    private companion object {
        val NAME = Regex("[0-9A-Za-z.-]{1,32}")
        val HASH = Regex("[0-9a-f]{64}")
    }
}
