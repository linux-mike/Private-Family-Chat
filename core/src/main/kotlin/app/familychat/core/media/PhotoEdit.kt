package app.familychat.core.media

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/*
 * What someone did to a photo before sending it: turned it, cut it, drew and wrote on it. Everything is kept as
 * places on the picture as it stands now (turned, not yet cut), from 0 (left, top) to 1 (right, bottom) — so it
 * is the same on the small picture on screen and on the large one that is sent.
 */

data class Pt(val x: Float, val y: Float)

/** Something put on the picture. */
sealed interface Mark { fun turned(): Mark }

/** A line drawn with a finger. [width]: as a part of the picture's shorter side. */
data class Stroke(val points: List<Pt>, val color: Int, val width: Float) : Mark {
    override fun turned() = copy(points = points.map { it.turned() })
}

/** Words on the picture, around [at]. [size]: the height of a line, as a part of the picture's shorter side. [turns]: quarter turns to the right. */
data class Label(val text: String, val at: Pt, val color: Int, val size: Float, val turns: Int = 0) : Mark {
    override fun turned() = copy(at = at.turned(), turns = (turns + 1) % 4)
}

/** A quarter turn to the right: what was at the top left is at the top right. */
private fun Pt.turned() = Pt(1f - y, x)

/** The smallest part of a side a cut may keep: smaller could no longer be grabbed. */
const val MIN_CROP = 0.1f

/** The part of the picture that is kept. */
data class Crop(val left: Float, val top: Float, val right: Float, val bottom: Float) {
    val width get() = right - left
    val height get() = bottom - top

    /** The same cut made valid: a rectangle inside the picture, not smaller than [MIN_CROP]. */
    fun fitted(): Crop {
        fun side(a: Float, b: Float): Pair<Float, Float> {
            var lo = min(a, b).coerceIn(0f, 1f); var hi = max(a, b).coerceIn(0f, 1f)
            if (hi - lo < MIN_CROP) { hi = lo + MIN_CROP; if (hi > 1f) { hi = 1f; lo = 1f - MIN_CROP } }
            return lo to hi
        }
        val (l, r) = side(left, right); val (t, b) = side(top, bottom)
        return Crop(l, t, r, b)
    }

    fun turned() = Crop(1f - bottom, left, 1f - top, right)

    /** The cut after [grip] was dragged by this much of the picture's width and height. */
    fun dragged(grip: Grip, dx: Float, dy: Float): Crop {
        fun lo(v: Float, d: Float, other: Float) = (v + d).coerceIn(0f, other - MIN_CROP)
        fun hi(v: Float, d: Float, other: Float) = (v + d).coerceIn(other + MIN_CROP, 1f)
        return when (grip) {
            Grip.TOP_LEFT -> copy(left = lo(left, dx, right), top = lo(top, dy, bottom))
            Grip.TOP_RIGHT -> copy(right = hi(right, dx, left), top = lo(top, dy, bottom))
            Grip.BOTTOM_LEFT -> copy(left = lo(left, dx, right), bottom = hi(bottom, dy, top))
            Grip.BOTTOM_RIGHT -> copy(right = hi(right, dx, left), bottom = hi(bottom, dy, top))
            Grip.MIDDLE -> {
                val mx = dx.coerceIn(-left, 1f - right); val my = dy.coerceIn(-top, 1f - bottom)
                Crop(left + mx, top + my, right + mx, bottom + my)
            }
        }
    }

    /** Which part of the cut a finger at [p] takes hold of: a corner within [reach], else the whole if inside, else nothing. */
    fun gripAt(p: Pt, reach: Float): Grip? {
        fun near(x: Float, y: Float) = abs(p.x - x) <= reach && abs(p.y - y) <= reach
        return when {
            near(left, top) -> Grip.TOP_LEFT
            near(right, top) -> Grip.TOP_RIGHT
            near(left, bottom) -> Grip.BOTTOM_LEFT
            near(right, bottom) -> Grip.BOTTOM_RIGHT
            p.x in left..right && p.y in top..bottom -> Grip.MIDDLE
            else -> null
        }
    }

    /** The cut on a picture of this many pixels: never empty. */
    fun pixels(width: Int, height: Int): PixelRect {
        val l = (left * width).roundToInt().coerceIn(0, width - 1)
        val t = (top * height).roundToInt().coerceIn(0, height - 1)
        val r = (right * width).roundToInt().coerceIn(l + 1, width)
        val b = (bottom * height).roundToInt().coerceIn(t + 1, height)
        return PixelRect(l, t, r - l, b - t)
    }

    companion object { val FULL = Crop(0f, 0f, 1f, 1f) }
}

enum class Grip { TOP_LEFT, TOP_RIGHT, BOTTOM_LEFT, BOTTOM_RIGHT, MIDDLE }

data class PixelRect(val left: Int, val top: Int, val width: Int, val height: Int)

data class PhotoEdit(val turns: Int = 0, val crop: Crop = Crop.FULL, val marks: List<Mark> = emptyList()) {
    /** Whether anything was done to the picture at all. */
    val changed: Boolean get() = turns % 4 != 0 || crop != Crop.FULL || marks.isNotEmpty()

    /** A quarter turn to the right; what is drawn and cut turns with the picture. */
    fun turned() = PhotoEdit((turns + 1) % 4, crop.turned(), marks.map { it.turned() })
    fun with(mark: Mark) = copy(marks = marks + mark)
    fun undone() = if (marks.isEmpty()) this else copy(marks = marks.dropLast(1))
}

/** The size a picture of [width] × [height] is sent at: its longer side at most [maxSide], never enlarged. */
fun sentSize(width: Int, height: Int, maxSide: Int): Pair<Int, Int> {
    val scale = min(1f, maxSide.toFloat() / max(width, height))
    return max(1, (width * scale).roundToInt()) to max(1, (height * scale).roundToInt())
}

/**
 * How long the longer side of the whole picture must be when it is read, so that what the cut keeps still has
 * [maxSide] on its longer side — but not more than [limit], which is what fits into memory.
 */
fun readSide(crop: Crop, width: Int, height: Int, maxSide: Int, limit: Int): Int {
    val kept = max(crop.width * width, crop.height * height).coerceAtLeast(1f)
    return (maxSide * max(width, height) / kept).toInt().coerceIn(1, limit)
}

/**
 * Where a picture sits on the screen: the part [shown] of it, at [left], [top] and [width] × [height] in the box.
 * Places on the screen and places on the whole picture (0 to 1) are turned into each other here.
 */
data class Frame(val left: Float, val top: Float, val width: Float, val height: Float, val shown: Crop) {
    /** How large the whole picture would be at this scale. */
    val wholeWidth: Float get() = width / shown.width
    val wholeHeight: Float get() = height / shown.height

    /** The place on the whole picture under a finger; beside the shown part: the nearest place on its edge. */
    fun toPicture(x: Float, y: Float): Pt = Pt(
        (shown.left + (x - left) / width * shown.width).coerceIn(shown.left, shown.right),
        (shown.top + (y - top) / height * shown.height).coerceIn(shown.top, shown.bottom),
    )

    fun toScreen(p: Pt): Pair<Float, Float> = (left + (p.x - shown.left) / shown.width * width) to (top + (p.y - shown.top) / shown.height * height)
}

/** The part [shown] of a picture of [pictureWidth] × [pictureHeight], as large as fits into the box, in its middle. */
fun frameFor(boxWidth: Float, boxHeight: Float, pictureWidth: Int, pictureHeight: Int, shown: Crop): Frame {
    val w = (pictureWidth * shown.width).coerceAtLeast(1f); val h = (pictureHeight * shown.height).coerceAtLeast(1f)
    val scale = min(boxWidth / w, boxHeight / h)
    return Frame((boxWidth - w * scale) / 2, (boxHeight - h * scale) / 2, w * scale, h * scale, shown)
}
