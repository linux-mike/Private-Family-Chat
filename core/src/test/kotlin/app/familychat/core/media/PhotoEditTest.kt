package app.familychat.core.media

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class PhotoEditTest {
    private fun near(a: Float, b: Float) = assertEquals(a, b, 1e-4f)
    private fun near(a: Pt, b: Pt) { near(a.x, b.x); near(a.y, b.y) }
    private fun near(a: Crop, b: Crop) { near(a.left, b.left); near(a.top, b.top); near(a.right, b.right); near(a.bottom, b.bottom) }

    @Test fun `a picture nothing was done to is unchanged`() {
        assertFalse(PhotoEdit().changed)
        assertTrue(PhotoEdit(turns = 1).changed); assertTrue(PhotoEdit(crop = Crop(0f, 0f, 0.5f, 1f)).changed)
        assertTrue(PhotoEdit(marks = listOf(Stroke(listOf(Pt(0f, 0f), Pt(1f, 1f)), 0xFFFF0000.toInt(), 0.02f))).changed)
        assertFalse(PhotoEdit(turns = 4).changed, "four quarter turns are none")
    }

    @Test fun `a quarter turn takes everything drawn with it`() {
        val line = Stroke(listOf(Pt(0.1f, 0.2f), Pt(0.3f, 0.2f)), 1, 0.02f)
        val word = Label("Hi", Pt(0.1f, 0.2f), 2, 0.08f)
        val turned = PhotoEdit(crop = Crop(0f, 0f, 0.5f, 0.25f), marks = listOf(line, word)).turned()
        assertEquals(1, turned.turns)
        // what was near the top left corner is near the top right one after a turn to the right
        near(Pt(0.8f, 0.1f), (turned.marks[0] as Stroke).points[0]); near(Pt(0.8f, 0.3f), (turned.marks[0] as Stroke).points[1])
        near(Pt(0.8f, 0.1f), (turned.marks[1] as Label).at); assertEquals(1, (turned.marks[1] as Label).turns)
        near(Crop(0.75f, 0f, 1f, 0.5f), turned.crop)
    }

    @Test fun `four quarter turns bring everything back`() {
        val edit = PhotoEdit(crop = Crop(0.1f, 0.2f, 0.7f, 0.9f), marks = listOf(Stroke(listOf(Pt(0.3f, 0.4f)), 1, 0.02f), Label("x", Pt(0.6f, 0.1f), 2, 0.1f)))
        val back = edit.turned().turned().turned().turned()
        assertEquals(0, back.turns % 4); near(edit.crop, back.crop)
        near((edit.marks[0] as Stroke).points[0], (back.marks[0] as Stroke).points[0]); near((edit.marks[1] as Label).at, (back.marks[1] as Label).at)
        assertEquals(0, (back.marks[1] as Label).turns % 4)
    }

    @Test fun `what was done last is undone first`() {
        val a = Stroke(listOf(Pt(0f, 0f)), 1, 0.02f); val b = Label("b", Pt(0.5f, 0.5f), 2, 0.1f)
        val edit = PhotoEdit().with(a).with(b)
        assertEquals(listOf(a, b), edit.marks)
        assertEquals(listOf<Mark>(a), edit.undone().marks); assertEquals(emptyList(), edit.undone().undone().marks)
        assertEquals(PhotoEdit(), PhotoEdit().undone(), "nothing to undo: nothing happens")
    }

    @Test fun `the cut stays inside the picture and keeps a size one can still grab`() {
        near(Crop(0f, 0f, 1f, 1f), Crop(-0.3f, -1f, 1.4f, 2f).fitted())
        val tiny = Crop(0.5f, 0.5f, 0.51f, 0.52f).fitted()
        assertTrue(tiny.right - tiny.left >= MIN_CROP - 1e-4f && tiny.bottom - tiny.top >= MIN_CROP - 1e-4f)
        assertTrue(tiny.left >= 0f && tiny.right <= 1f && tiny.top >= 0f && tiny.bottom <= 1f)
        near(Crop(0.2f, 0.1f, 0.6f, 0.9f), Crop(0.6f, 0.9f, 0.2f, 0.1f).fitted())   // dragged past the other side: still a rectangle
    }

    @Test fun `corners and the middle of the cut are dragged`() {
        val c = Crop(0.2f, 0.2f, 0.8f, 0.8f)
        near(Crop(0.3f, 0.1f, 0.8f, 0.8f), c.dragged(Grip.TOP_LEFT, 0.1f, -0.1f))
        near(Crop(0.2f, 0.2f, 0.9f, 0.7f), c.dragged(Grip.BOTTOM_RIGHT, 0.1f, -0.1f))
        near(Crop(0.3f, 0.3f, 0.9f, 0.9f), c.dragged(Grip.MIDDLE, 0.1f, 0.1f))
        // the whole cut moves only as far as the picture goes, and keeps its size
        near(Crop(0.4f, 0f, 1f, 0.6f), c.dragged(Grip.MIDDLE, 0.9f, -0.9f))
        // a corner cannot cross the opposite one
        val squeezed = c.dragged(Grip.TOP_LEFT, 0.9f, 0.9f)
        near(0.8f - MIN_CROP, squeezed.left); near(0.8f - MIN_CROP, squeezed.top)
    }

    @Test fun `which grip a finger takes`() {
        val c = Crop(0.2f, 0.2f, 0.8f, 0.8f)
        assertEquals(Grip.TOP_LEFT, c.gripAt(Pt(0.22f, 0.18f), reach = 0.08f)); assertEquals(Grip.BOTTOM_RIGHT, c.gripAt(Pt(0.83f, 0.77f), reach = 0.08f))
        assertEquals(Grip.TOP_RIGHT, c.gripAt(Pt(0.8f, 0.2f), reach = 0.08f)); assertEquals(Grip.BOTTOM_LEFT, c.gripAt(Pt(0.2f, 0.8f), reach = 0.08f))
        assertEquals(Grip.MIDDLE, c.gripAt(Pt(0.5f, 0.5f), reach = 0.08f)); assertEquals(null, c.gripAt(Pt(0.05f, 0.5f), reach = 0.08f))
    }

    @Test fun `the cut in pixels, and how large the picture is sent`() {
        assertEquals(PixelRect(0, 0, 400, 300), Crop.FULL.pixels(400, 300))
        assertEquals(PixelRect(100, 75, 200, 150), Crop(0.25f, 0.25f, 0.75f, 0.75f).pixels(400, 300))
        assertEquals(PixelRect(399, 0, 1, 300), Crop(0.9999f, 0f, 1f, 1f).pixels(400, 300), "never an empty picture")
        // sent no larger than the limit, never blown up, and in the shape of the cut
        assertEquals(1600 to 1200, sentSize(4000, 3000, 1600)); assertEquals(800 to 600, sentSize(800, 600, 1600)); assertEquals(1200 to 1600, sentSize(3000, 4000, 1600))
        assertEquals(1 to 1600, sentSize(2, 4000, 1600).let { it.first.coerceAtLeast(1) to it.second })
    }

    @Test fun `how finely a picture must be read so that the cut is still sharp`() {
        // the whole picture: read at the size it is sent; a quarter of it: read twice as fine, up to what memory allows
        assertEquals(1600, readSide(Crop.FULL, 4000, 3000, 1600, limit = 4096))
        assertEquals(3200, readSide(Crop(0f, 0f, 0.5f, 0.5f), 4000, 3000, 1600, limit = 4096))
        assertEquals(2133, readSide(Crop(0f, 0f, 0.5f, 1f), 4000, 3000, 1600, limit = 4096), "the left half of a wide picture is a tall one")
        assertEquals(4096, readSide(Crop(0f, 0f, 0.1f, 0.1f), 4000, 3000, 1600, limit = 4096))
    }
}

class FrameTest {
    private fun near(a: Float, b: Float) = assertEquals(a, b, 1e-3f)

    @Test fun `a picture is shown as large as fits, in the middle`() {
        // a wide picture in a tall box: full width, bars above and below
        val f = frameFor(boxWidth = 400f, boxHeight = 800f, pictureWidth = 200, pictureHeight = 100, shown = Crop.FULL)
        near(0f, f.left); near(300f, f.top); near(400f, f.width); near(200f, f.height)
        // a tall picture in a wide box: full height
        val g = frameFor(800f, 400f, 100, 200, Crop.FULL)
        near(300f, g.left); near(0f, g.top); near(200f, g.width); near(400f, g.height)
    }

    @Test fun `a place on the screen is a place on the picture, and back`() {
        val f = frameFor(400f, 800f, 200, 100, Crop.FULL)
        val p = f.toPicture(100f, 350f); near(0.25f, p.x); near(0.25f, p.y)
        val (x, y) = f.toScreen(Pt(0.25f, 0.25f)); near(100f, x); near(350f, y)
        // a finger beside the picture still lands on its edge, not outside it
        val out = f.toPicture(-50f, 2000f); near(0f, out.x); near(1f, out.y)
    }

    @Test fun `when only the kept part is shown, places still mean the whole picture`() {
        // the right half of a 200 x 100 picture is a square: shown 400 x 400 in the middle of the box
        val f = frameFor(400f, 800f, 200, 100, Crop(0.5f, 0f, 1f, 1f))
        near(400f, f.width); near(400f, f.height); near(0f, f.left); near(200f, f.top)
        val p = f.toPicture(0f, 200f); near(0.5f, p.x); near(0f, p.y)          // the top left corner of what is shown
        val q = f.toPicture(400f, 600f); near(1f, q.x); near(1f, q.y)
        val (x, y) = f.toScreen(Pt(0.75f, 0.5f)); near(200f, x); near(400f, y)
        // the whole picture would be this large on the screen: what is drawn on it is drawn to that scale
        near(800f, f.wholeWidth); near(400f, f.wholeHeight)
    }
}
