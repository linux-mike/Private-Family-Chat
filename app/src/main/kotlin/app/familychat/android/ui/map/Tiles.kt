package app.familychat.android.ui.map

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.util.LruCache
import app.familychat.android.BuildConfig
import app.familychat.core.geo.TILE_PX
import app.familychat.core.geo.TileId
import app.familychat.core.geo.tileAddress
import app.familychat.core.geo.tilesFor
import app.familychat.protocol.MAX_MAP_BYTES
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import okhttp3.Cache
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/*
 * The pictures a map is made of come from OpenStreetMap's own servers, which are paid for by donations and have
 * rules (https://operations.osmfoundation.org/policies/tiles/). This file keeps them: the address as given, a name
 * of the app's own on every request, a cache on the phone that goes by what the server says about each picture,
 * never "skip the cache", only the pictures a person is looking at, and at most four requests at a time.
 */

/** Who is asking, as the map service wants to be told: the app by its own name and version, never a library's. */
fun mapUserAgent(): String = "FamilyChat/${BuildConfig.VERSION_NAME.takeWhile { it.isDigit() || it == '.' }} (${BuildConfig.APPLICATION_ID})"

fun tileRequest(pattern: String, id: TileId, userAgent: String): Request =
    Request.Builder().url(tileAddress(pattern, id)).header("User-Agent", userAgent).build()

private const val CACHE_BYTES = 64L * 1024 * 1024
private const val RETRY_AFTER_MS = 30_000L
private const val MAX_TILE_BYTES = 2 * 1024 * 1024

private const val MAX_PARALLEL = 4

/** [fetcher]: stands in for the map service in tests. */
class TileSource(context: Context, private val pattern: String = BuildConfig.MAP_TILES, private val userAgent: String = mapUserAgent(),
                 private val fetcher: ((TileId) -> Bitmap?)? = null) {
    private val client by lazy {
        OkHttpClient.Builder()
            .cache(Cache(File(context.cacheDir, "map-tiles"), CACHE_BYTES))   // kept and asked again as the server's answer says
            .connectTimeout(10, TimeUnit.SECONDS).readTimeout(15, TimeUnit.SECONDS).build()
    }
    private val memory = LruCache<TileId, Bitmap>(64)
    /** The map service asks for few requests at a time; everything else waits its turn here. */
    private val gate = Semaphore(MAX_PARALLEL)
    /** What a map shows right now, and what a picture for a message is being made of: only that is fetched. */
    @Volatile private var onScreen: Set<TileId> = emptySet()
    private val kept: MutableSet<TileId> = ConcurrentHashMap.newKeySet()
    private val loading = ConcurrentHashMap<TileId, Deferred<Bitmap?>>()
    private val failed = ConcurrentHashMap<TileId, Long>()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** Goes up whenever a picture has arrived: what draws a map reads it, and so draws again. */
    val arrived = MutableStateFlow(0)

    fun cached(id: TileId): Bitmap? = memory.get(id)

    /** A map shows these now: they are fetched, and what was asked for before and has not been started is let go. */
    fun show(ids: Collection<TileId>) {
        onScreen = ids.toSet()
        for (id in ids) want(id)
    }

    /** Asks for a picture that is on screen now. One that could not be had is not asked for again at once. */
    private fun want(id: TileId): Deferred<Bitmap?>? {
        if (memory.get(id) != null) return null
        val since = failed[id]
        if (since != null && System.currentTimeMillis() - since < RETRY_AFTER_MS) return null
        return loading.computeIfAbsent(id) {
            scope.async {
                val got = try {
                    gate.withPermit {
                        // its turn has come: is anyone still looking at it?
                        if (id !in onScreen && id !in kept) return@withPermit null
                        val picture = if (fetcher != null) fetcher.invoke(id) else fetch(id)
                        if (picture != null) { memory.put(id, picture); failed.remove(id) } else failed[id] = System.currentTimeMillis()
                        picture
                    }
                } finally {
                    loading.remove(id)
                }
                if (got != null) arrived.update { n -> n + 1 }
                got
            }
        }
    }

    /** One picture, for the picture of a place that goes into a message. */
    suspend fun get(id: TileId): Bitmap? {
        kept += id
        try { return cached(id) ?: want(id)?.await() ?: cached(id) } finally { kept -= id }
    }

    private fun fetch(id: TileId): Bitmap? = try {
        client.newCall(tileRequest(pattern, id, userAgent)).execute().use { r ->
            if (!r.isSuccessful) null
            else r.body.source().let { src -> if (src.request(MAX_TILE_BYTES + 1L)) null else src.readByteArray() }?.let { BitmapFactory.decodeByteArray(it, 0, it.size, HALF_SIZE) }
        }
    } catch (e: IOException) { null } catch (e: IllegalArgumentException) { null }
}

/** A map has no see-through parts: its pictures are kept in half the memory. */
private val HALF_SIZE = BitmapFactory.Options().apply { inPreferredConfig = Bitmap.Config.RGB_565 }

/** The picture as a JPEG of at most [maxBytes]: with less detail first, smaller if that is not enough. Null if it cannot be done. */
fun jpegWithin(picture: Bitmap, maxBytes: Int): ByteArray? {
    var current = picture
    repeat(4) {
        for (quality in intArrayOf(75, 60, 45, 30)) {
            val out = ByteArrayOutputStream()
            if (current.compress(Bitmap.CompressFormat.JPEG, quality, out) && out.size() in 1..maxBytes) return out.toByteArray()
        }
        current = Bitmap.createScaledBitmap(current, (current.width * 3 / 4).coerceAtLeast(1), (current.height * 3 / 4).coerceAtLeast(1), true)
    }
    return null
}

const val SNAPSHOT_WIDTH = 560
const val SNAPSHOT_HEIGHT = 280
const val SNAPSHOT_ZOOM = 15

/**
 * A small picture of the map with the place in its middle, to travel inside the message: whoever looks at the
 * message then asks no map server for anything. Null if the map could not be had (no connection).
 */
suspend fun mapSnapshot(source: TileSource, lat: Double, lon: Double, zoom: Int = SNAPSHOT_ZOOM): ByteArray? = coroutineScope {
    val tiles = tilesFor(lat, lon, zoom, SNAPSHOT_WIDTH, SNAPSHOT_HEIGHT)
    val pictures = tiles.map { t -> async { source.get(t.id) } }.awaitAll()
    if (pictures.any { it == null }) return@coroutineScope null
    withContext(Dispatchers.Default) {   // drawing and squeezing a picture is not work for the thread the screen is drawn on
        val picture = Bitmap.createBitmap(SNAPSHOT_WIDTH, SNAPSHOT_HEIGHT, Bitmap.Config.RGB_565)
        val canvas = Canvas(picture)
        tiles.forEachIndexed { i, t -> canvas.drawBitmap(pictures[i]!!, t.left.toFloat(), t.top.toFloat(), null) }
        jpegWithin(picture, MAX_MAP_BYTES)
    }
}

@Suppress("unused") private const val TILE = TILE_PX
