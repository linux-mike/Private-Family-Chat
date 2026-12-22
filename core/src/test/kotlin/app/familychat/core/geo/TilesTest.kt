package app.familychat.core.geo

import app.familychat.protocol.Position
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class TilesTest {
    private val berlin = Position(52.5200, 13.4050)

    @Test fun `a place lies on the tile the map service numbers for it`() {
        // known from the map service's own numbering: Berlin's centre at zoom 10 is tile 550/335
        assertEquals(550, tileX(berlin.lon, 10).toInt()); assertEquals(335, tileY(berlin.lat, 10).toInt())
        assertEquals(0.5, tileX(0.0, 0)); assertEquals(0.5, tileY(0.0, 0), 1e-9)
        assertEquals(0.0, tileX(-180.0, 3)); assertEquals(8.0, tileX(180.0, 3))
    }

    @Test fun `a point on the map is the place it was drawn from`() {
        for (zoom in listOf(2, 10, 17)) {
            assertEquals(berlin.lon, lonOf(tileX(berlin.lon, zoom), zoom), 1e-9)
            assertEquals(berlin.lat, latOf(tileY(berlin.lat, zoom), zoom), 1e-9)
        }
        // the map ends before the poles: beyond that a place is drawn at its edge
        assertEquals(0.0, tileY(89.9, 4), 1e-9); assertEquals(16.0, tileY(-89.9, 4), 1e-9)
    }

    @Test fun `the tiles of a view cover it, with the place in the middle`() {
        val view = tilesFor(berlin.lat, berlin.lon, 15, 600, 300)
        // every pixel of the view is covered once
        for ((px, py) in listOf(0 to 0, 599 to 0, 0 to 299, 599 to 299, 300 to 150)) {
            assertEquals(1, view.count { px >= it.left && px < it.left + TILE_PX && py >= it.top && py < it.top + TILE_PX }, "pixel $px,$py")
        }
        assertTrue(view.size <= 12, "no more tiles than the view needs: ${view.size}")
        val middle = view.single { 300 >= it.left && 300 < it.left + TILE_PX && 150 >= it.top && 150 < it.top + TILE_PX }
        assertEquals(TileId(15, tileX(berlin.lon, 15).toInt(), tileY(berlin.lat, 15).toInt()), middle.id)
        assertTrue(view.all { it.id.z == 15 && it.id.y in 0 until (1 shl 15) && it.id.x in 0 until (1 shl 15) })
    }

    @Test fun `the map goes round the world sideways and ends at the top and the bottom`() {
        val dateLine = tilesFor(0.0, 179.99, 3, 600, 300)
        assertTrue(dateLine.any { it.id.x == 0 } && dateLine.any { it.id.x == 7 }, "both sides of the date line")
        val north = tilesFor(84.0, 0.0, 3, 600, 600)
        assertTrue(north.all { it.id.y >= 0 }); assertTrue(north.any { it.top > 0 && it.id.y == 0 }, "nothing is drawn above the top of the map")
    }

    @Test fun `a tile is asked for at the address the map service gives`() {
        assertEquals("https://tile.openstreetmap.org/15/17602/10748.png", tileAddress("https://tile.openstreetmap.org/{z}/{x}/{y}.png", TileId(15, 17602, 10748)))
    }

    @Test fun `distances are those on the ground`() {
        // Berlin to Hamburg is about 255 km as the crow flies
        val d = distanceMeters(berlin, Position(53.5511, 9.9937))
        assertTrue(abs(d - 255_000) < 3_000, "$d")
        assertEquals(0.0, distanceMeters(berlin, berlin), 1e-6)
        assertTrue(abs(distanceMeters(berlin, Position(52.5200, 13.4051)) - 6.8) < 0.5)
    }

    @Test fun `a live position is sent when it says something new, and now and then anyway`() {
        val t = 1_000_000L
        assertTrue(liveDue(null, 0, t, berlin), "the first one always")
        val near = Position(52.52001, 13.40501)      // a metre or two: the same spot
        val away = Position(52.5210, 13.4050)        // about 110 m
        assertFalse(liveDue(berlin, t, t + 5_000, away), "not more often than every ten seconds")
        assertTrue(liveDue(berlin, t, t + 10_000, away))
        assertFalse(liveDue(berlin, t, t + 30_000, near), "standing still says nothing new")
        assertTrue(liveDue(berlin, t, t + 60_000, near), "but once a minute it says: still here")
    }

    @Test fun `the zoom that shows a circle of uncertainty whole`() {
        assertEquals(16, zoomFor(null)); assertEquals(16, zoomFor(20f))
        assertTrue(zoomFor(2_000f) in 11..13); assertTrue(zoomFor(50_000f) in 6..9)
    }
}
