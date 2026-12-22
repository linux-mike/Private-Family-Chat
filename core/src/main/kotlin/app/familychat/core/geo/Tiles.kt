package app.familychat.core.geo

import app.familychat.protocol.Position
import kotlin.math.PI
import kotlin.math.asin
import kotlin.math.atan
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.log2
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sinh
import kotlin.math.sqrt
import kotlin.math.tan

/*
 * The arithmetic of a map made of square pictures ("tiles"), as OpenStreetMap and most other map services cut
 * theirs: at zoom z the world is 2^z tiles wide and high, each [TILE_PX] pixels.
 */

const val TILE_PX = 256
const val MIN_ZOOM = 2
const val MAX_ZOOM = 19
/** Further north or south the map has nothing. */
private const val MAP_EDGE_LAT = 85.05112878

data class TileId(val z: Int, val x: Int, val y: Int)

/** A tile and where its top left corner goes in a view, in pixels from the view's top left corner. */
data class PlacedTile(val id: TileId, val left: Int, val top: Int)

/** Where a longitude lies across the map at [zoom], in tiles from its left edge. */
fun tileX(lon: Double, zoom: Int): Double = (lon + 180.0) / 360.0 * (1 shl zoom)

/** Where a latitude lies down the map at [zoom], in tiles from its top edge. */
fun tileY(lat: Double, zoom: Int): Double {
    val n = (1 shl zoom).toDouble()
    val rad = Math.toRadians(lat.coerceIn(-MAP_EDGE_LAT, MAP_EDGE_LAT))
    return ((1.0 - ln(tan(rad) + 1.0 / cos(rad)) / PI) / 2.0 * n).coerceIn(0.0, n)
}

fun lonOf(x: Double, zoom: Int): Double = x / (1 shl zoom) * 360.0 - 180.0
fun latOf(y: Double, zoom: Int): Double = Math.toDegrees(atan(sinh(PI * (1.0 - 2.0 * y / (1 shl zoom)))))

/**
 * The tiles that cover a view of [width] × [height] pixels with the place in its middle. Sideways the map goes
 * round the world; above its top and below its bottom there is nothing, and nothing is listed there.
 */
fun tilesFor(lat: Double, lon: Double, zoom: Int, width: Int, height: Int): List<PlacedTile> {
    val n = 1 shl zoom
    val left0 = tileX(lon, zoom) * TILE_PX - width / 2.0
    val top0 = tileY(lat, zoom) * TILE_PX - height / 2.0
    val out = ArrayList<PlacedTile>()
    for (ty in floor(top0 / TILE_PX).toInt()..floor((top0 + height - 1) / TILE_PX).toInt()) {
        if (ty < 0 || ty >= n) continue
        for (tx in floor(left0 / TILE_PX).toInt()..floor((left0 + width - 1) / TILE_PX).toInt()) {
            out += PlacedTile(TileId(zoom, Math.floorMod(tx, n), ty), (tx * TILE_PX - left0).roundToInt(), (ty * TILE_PX - top0).roundToInt())
        }
    }
    return out
}

/** The address of a tile, from a pattern such as `https://tile.openstreetmap.org/{z}/{x}/{y}.png`. */
fun tileAddress(pattern: String, id: TileId): String = pattern.replace("{z}", id.z.toString()).replace("{x}", id.x.toString()).replace("{y}", id.y.toString())

/** How far two places are apart on the ground, in metres. */
fun distanceMeters(a: Position, b: Position): Double {
    val dLat = Math.toRadians(b.lat - a.lat)
    val dLon = Math.toRadians(b.lon - a.lon)
    val h = sin(dLat / 2).pow(2) + cos(Math.toRadians(a.lat)) * cos(Math.toRadians(b.lat)) * sin(dLon / 2).pow(2)
    return 2 * 6_371_000.0 * asin(sqrt(h.coerceIn(0.0, 1.0)))
}

private const val LIVE_MIN_MS = 10_000L
private const val LIVE_MAX_MS = 60_000L
private const val LIVE_MOVED_M = 10.0

/**
 * Whether someone who shares where they are should say so again: when they have moved, but not more often than
 * every ten seconds, and once a minute anyway — "still here". [last], [lastAt]: what was sent last, and when.
 */
fun liveDue(last: Position?, lastAt: Long, now: Long, current: Position): Boolean {
    if (last == null) return true
    val since = now - lastAt
    if (since < LIVE_MIN_MS) return false
    return since >= LIVE_MAX_MS || distanceMeters(last, current) >= LIVE_MOVED_M
}

/** The zoom at which a position known to within [accuracy] metres is shown: close, but with its circle of uncertainty whole. */
fun zoomFor(accuracy: Float?): Int {
    if (accuracy == null || !accuracy.isFinite() || accuracy <= 0f) return 16
    return floor(log2(156_543.03 * 120 / accuracy)).toInt().coerceIn(3, 16)
}

/** How many metres one pixel of the map is at a latitude and zoom. */
fun metersPerPixel(lat: Double, zoom: Int): Double = 156_543.03 * cos(Math.toRadians(lat)) / (1 shl zoom)
