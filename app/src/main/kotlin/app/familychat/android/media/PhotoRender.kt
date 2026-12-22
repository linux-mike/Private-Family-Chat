package app.familychat.android.media

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Typeface
import app.familychat.core.media.Crop
import app.familychat.core.media.Label
import app.familychat.core.media.Mark
import app.familychat.core.media.PhotoEdit
import app.familychat.core.media.Stroke
import kotlin.math.min

/**
 * Draws what was drawn and written on a picture. The canvas shows the whole picture (turned, not cut) at
 * [width] × [height]: the same code draws on the screen while editing and on the picture that is sent.
 */
fun drawMarks(canvas: Canvas, marks: List<Mark>, width: Float, height: Float) {
    val short = min(width, height)
    val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    for (m in marks) when (m) {
        is Stroke -> {
            paint.reset(); paint.isAntiAlias = true
            paint.color = m.color; paint.strokeWidth = m.width * short
            paint.strokeCap = Paint.Cap.ROUND; paint.strokeJoin = Paint.Join.ROUND
            val first = m.points.firstOrNull() ?: continue
            if (m.points.size == 1) {
                paint.style = Paint.Style.FILL
                canvas.drawCircle(first.x * width, first.y * height, m.width * short / 2, paint)
            } else {
                paint.style = Paint.Style.STROKE
                val path = Path().apply {
                    moveTo(first.x * width, first.y * height)
                    for (p in m.points.drop(1)) lineTo(p.x * width, p.y * height)
                }
                canvas.drawPath(path, paint)
            }
        }
        is Label -> {
            paint.reset(); paint.isAntiAlias = true
            paint.style = Paint.Style.FILL; paint.color = m.color
            paint.textSize = m.size * short; paint.textAlign = Paint.Align.CENTER
            paint.typeface = Typeface.DEFAULT_BOLD
            // a soft dark edge: light words stay readable on a light picture
            paint.setShadowLayer(m.size * short * 0.08f, 0f, 0f, 0x99000000.toInt())
            val lines = m.text.lines()
            val line = paint.fontSpacing
            canvas.save()
            canvas.translate(m.at.x * width, m.at.y * height)
            canvas.rotate(90f * m.turns)
            // the block of lines is centred on its place
            var y = -(lines.size - 1) * line / 2 - (paint.descent() + paint.ascent()) / 2
            for (l in lines) { canvas.drawText(l, 0f, y, paint); y += line }
            canvas.restore()
        }
    }
}

/** The picture as it is sent: [source] (upright) turned, drawn and written on, and cut. [source] itself is not changed. */
fun renderEdit(source: Bitmap, edit: PhotoEdit): Bitmap {
    val turns = ((edit.turns % 4) + 4) % 4
    val turned = if (turns == 0) source
        else Bitmap.createBitmap(source, 0, 0, source.width, source.height, Matrix().apply { postRotate(90f * turns) }, true)
    if (edit.marks.isEmpty() && edit.crop == Crop.FULL) return turned
    val r = edit.crop.pixels(turned.width, turned.height)
    val out = Bitmap.createBitmap(r.width, r.height, Bitmap.Config.ARGB_8888)
    Canvas(out).apply {
        translate(-r.left.toFloat(), -r.top.toFloat())
        drawBitmap(turned, 0f, 0f, null)
        drawMarks(this, edit.marks, turned.width.toFloat(), turned.height.toFloat())
    }
    if (turned !== source) turned.recycle()
    return out
}
