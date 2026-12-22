package app.familychat.android.ui.map

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SmallFloatingActionButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.familychat.android.R
import app.familychat.core.geo.MAX_ZOOM
import app.familychat.core.geo.MIN_ZOOM
import app.familychat.core.geo.TILE_PX
import app.familychat.core.geo.latOf
import app.familychat.core.geo.lonOf
import app.familychat.core.geo.metersPerPixel
import app.familychat.core.geo.tileX
import app.familychat.core.geo.tileY
import app.familychat.core.geo.tilesFor
import app.familychat.protocol.Position
import kotlin.math.ceil
import kotlin.math.roundToInt

/** What a map shows: the place in its middle, and how close. */
@Stable
class MapState(lat: Double, lon: Double, zoom: Int) {
    var lat by mutableDoubleStateOf(lat)
    var lon by mutableDoubleStateOf(lon)
    var zoom by mutableIntStateOf(zoom.coerceIn(MIN_ZOOM, MAX_ZOOM))
    fun moveTo(p: Position, zoom: Int = this.zoom) { lat = p.lat; lon = p.lon; this.zoom = zoom.coerceIn(MIN_ZOOM, MAX_ZOOM) }
    fun zoomBy(steps: Int) { zoom = (zoom + steps).coerceIn(MIN_ZOOM, MAX_ZOOM) }
    /** The map was pushed by so many tiles sideways and down. */
    fun pushed(dx: Double, dy: Double) {
        val n = (1 shl zoom).toDouble()
        lon = ((lonOf(tileX(lon, zoom) - dx, zoom) + 540.0) % 360.0) - 180.0
        lat = latOf((tileY(lat, zoom) - dy).coerceIn(0.0, n), zoom)
    }
}

/** A person on the map, and a place on it: colours that stand out on the map's own. */
val MAP_DOT = Color(0xFF1D4ED8)
val MAP_PIN = Color(0xFFD32F2F)

/** Something marked on a map: where a person is ([dot], with how well that is known), or a place chosen. */
class MapMark(val position: Position, val dot: Boolean)

/**
 * A map one can push around and zoom, of pictures from the map service. Whose map it is always stands on it.
 * Zooming also has buttons: not everyone can pinch.
 */
@Composable
fun TileMap(state: MapState, source: TileSource, modifier: Modifier = Modifier, marks: List<MapMark> = emptyList(), onPushed: () -> Unit = {}) {
    val arrived by source.arrived.collectAsStateWithLifecycle()
    val context = LocalContext.current
    // a tile is drawn larger on a sharp screen: its letters would be too small to read otherwise
    val scale = (LocalDensity.current.density * 0.8f).coerceAtLeast(1f)
    val pinch = remember { floatArrayOf(1f) }
    // the map is light whatever the app's own colours are: its marks have colours of their own
    val dotColor = MAP_DOT
    val pinColor = MAP_PIN
    Box(modifier.clipToBounds().background(MaterialTheme.colorScheme.surfaceVariant)) {
        Canvas(Modifier.fillMaxSize()
            .pointerInput(Unit) {
                detectTransformGestures { _, pan, zoom, _ ->
                    // one finger pushes the map; two zoom it, and that is not "pushed somewhere else"
                    if (zoom == 1f && pan != Offset.Zero) { state.pushed(pan.x / (TILE_PX * scale).toDouble(), pan.y / (TILE_PX * scale).toDouble()); onPushed() }
                    pinch[0] *= zoom
                    if (pinch[0] > 1.6f) { state.zoomBy(1); pinch[0] = 1f } else if (pinch[0] < 0.625f) { state.zoomBy(-1); pinch[0] = 1f }
                }
            }
            .pointerInput(Unit) { detectTapGestures(onDoubleTap = { state.zoomBy(1) }) }) {
            @Suppress("UNUSED_EXPRESSION") arrived   // drawn again when a picture has come
            val side = ceil(TILE_PX * scale).toInt()
            val tiles = tilesFor(state.lat, state.lon, state.zoom, (size.width / scale).toInt() + 1, (size.height / scale).toInt() + 1)
            source.show(tiles.map { it.id })
            for (t in tiles) {
                val picture = source.cached(t.id) ?: continue
                drawImage(picture.asImageBitmap(), dstOffset = IntOffset((t.left * scale).roundToInt(), (t.top * scale).roundToInt()),
                    dstSize = IntSize(side, side), filterQuality = FilterQuality.Medium)
            }
            for (m in marks) mark(m, state, scale, if (m.dot) dotColor else pinColor)
        }
        Column(Modifier.align(Alignment.CenterEnd).padding(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            SmallFloatingActionButton(onClick = { state.zoomBy(1) }) { Icon(Icons.Filled.Add, stringResource(R.string.map_zoom_in)) }
            SmallFloatingActionButton(onClick = { state.zoomBy(-1) }) { Icon(Icons.Filled.Remove, stringResource(R.string.map_zoom_out)) }
        }
        Text(stringResource(R.string.map_attribution), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.align(Alignment.BottomStart).padding(4.dp).clip(RoundedCornerShape(4.dp)).background(MaterialTheme.colorScheme.surface.copy(alpha = 0.8f))
                .clickable(role = Role.Button) {
                    try { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://www.openstreetmap.org/copyright")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
                    catch (e: ActivityNotFoundException) { /* no browser on this phone */ }
                }.padding(horizontal = 6.dp, vertical = 3.dp))
    }
}

private fun DrawScope.mark(m: MapMark, state: MapState, scale: Float, color: Color) {
    val n = (1 shl state.zoom).toDouble()
    var dx = tileX(m.position.lon, state.zoom) - tileX(state.lon, state.zoom)
    if (dx > n / 2) dx -= n else if (dx < -n / 2) dx += n   // the short way round the world
    val at = Offset((size.width / 2 + dx * TILE_PX * scale).toFloat(),
        (size.height / 2 + (tileY(m.position.lat, state.zoom) - tileY(state.lat, state.zoom)) * TILE_PX * scale).toFloat())
    if (m.dot) {
        m.position.accuracy?.let { a ->
            val r = (a / metersPerPixel(m.position.lat, state.zoom) * scale).toFloat()
            if (r > 12.dp.toPx()) drawCircle(color.copy(alpha = 0.18f), r, at)
        }
        drawCircle(Color.White, 10.dp.toPx(), at)
        drawCircle(color, 7.dp.toPx(), at)
    } else {
        // a pin standing on the place
        val r = 11.dp.toPx()
        val head = Offset(at.x, at.y - 2.4f * r)
        drawPath(Path().apply { moveTo(at.x, at.y); lineTo(head.x - r * 0.8f, head.y + r * 0.6f); lineTo(head.x + r * 0.8f, head.y + r * 0.6f); close() }, color)
        drawCircle(color, r, head)
        drawCircle(Color.White, r * 0.4f, head)
    }
}
