package com.arzumani.hmdroid

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import androidx.core.graphics.createBitmap
import androidx.core.graphics.withTranslation
import java.util.Locale
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.round
import kotlin.math.sin

/** One line of words on a meme, in the drawing's own measure ([MemeDrawing.WIDTH] across). [x] and [y] are its center as a share of the picture. */
internal data class MemeLine(val key: Int, val text: String = "", val x: Float = .5f, val y: Float = .5f, val size: Float = 56f, val color: Int = 0, val turn: Float = 0f) {
    val empty get() = text.isBlank()

    companion object {
        val SIZES = 24f..96f
        /** Three at most, as on the web and the iPhone. It opens with the first two. */
        const val MOST = 3
        val START = listOf(MemeLine(0, y = .1f), MemeLine(1, y = .9f))
        /** The web's ten, in its order. */
        val COLORS = listOf(R.string.color_white to 0xffffffff, R.string.color_black to 0xff000000, R.string.color_red to 0xffe53935, R.string.color_orange to 0xfffb8c00, R.string.color_yellow to 0xfffdd835,
            R.string.color_green to 0xff43a047, R.string.color_teal to 0xff00acc1, R.string.color_blue to 0xff1e88e5, R.string.color_purple to 0xff5e35b1, R.string.color_pink to 0xffd81b60)
        /** Level and upright are what a hand means when it is nearly there. Degrees. */
        fun snapped(turn: Float): Float { val near = round(turn / 90) * 90; return if (abs(turn - near) < 4) near + 0f else turn }
    }
}

/** The rows of a line, wrapped against the level width: otherwise a turn would rearrange the words. */
internal fun memeRows(text: String, width: Float, across: (String) -> Float): List<String> {
    val rows = mutableListOf<String>(); var row = ""
    text.uppercase(Locale.ROOT).split(Regex("\\s+")).filter { it.isNotEmpty() }.forEach { word ->
        val next = if (row.isEmpty()) word else "$row $word"
        if (row.isNotEmpty() && across(next) > width) { rows += row; row = word } else row = next
    }
    return if (row.isEmpty()) rows else rows + row
}

/** The words the web's way: capitals in a heavy narrow face, outlined in black, since white words on a light picture cannot be read otherwise. */
internal object MemeDrawing {
    const val WIDTH = 800f
    private const val LEADING = 1.1f
    private val face: Typeface by lazy { Typeface.create(Typeface.create("sans-serif-condensed", Typeface.NORMAL), 900, false) }
    private fun paint(size: Float) = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = face; textSize = size; textAlign = Paint.Align.CENTER; strokeJoin = Paint.Join.ROUND }

    fun height(picture: Bitmap): Float = max(1f, round(WIDTH * picture.height / picture.width))
    private fun rows(line: MemeLine, paint: Paint) = memeRows(line.text, WIDTH - 40, paint::measureText)
    /** What a line covers before it is turned. */
    fun box(line: MemeLine): Pair<Float, Float> {
        val paint = paint(line.size); val rows = rows(line, paint)
        return (rows.maxOfOrNull(paint::measureText) ?: 0f) + line.size * .4f to rows.size * line.size * LEADING + line.size * .3f
    }
    /** The nearest line whose box, a finger's width wider, holds the point. */
    fun hit(lines: List<MemeLine>, x: Float, y: Float, height: Float): Int? = lines.indices.filter { !lines[it].empty }.mapNotNull { at ->
        val line = lines[at]; val (wide, tall) = box(line); val turn = Math.toRadians(line.turn.toDouble())
        val dx = x - line.x * WIDTH; val dy = y - line.y * height
        val across = dx * cos(turn) + dy * sin(turn); val down = dy * cos(turn) - dx * sin(turn)
        if (abs(across) < wide / 2 + 24 && abs(down) < tall / 2 + 24) at to hypot(dx, dy) else null
    }.minByOrNull { it.second }?.first

    /** Onto a canvas [WIDTH] across. */
    fun draw(lines: List<MemeLine>, canvas: Canvas, height: Float) = lines.filter { !it.empty }.forEach { line ->
        val paint = paint(line.size); val rows = rows(line, paint)
        canvas.withTranslation(line.x * WIDTH, line.y * height) {
            rotate(line.turn)
            val capital = android.graphics.Rect().also { paint.getTextBounds("H", 0, 1, it) }.height()
            var y = -(rows.size - 1) * line.size * LEADING / 2 + capital / 2f
            rows.forEach { row ->
                paint.style = Paint.Style.STROKE; paint.strokeWidth = max(3f, line.size / 6); paint.color = android.graphics.Color.BLACK; drawText(row, 0f, y, paint)
                paint.style = Paint.Style.FILL; paint.color = MemeLine.COLORS[line.color].second.toInt(); drawText(row, 0f, y, paint)
                y += line.size * LEADING
            }
        }
    }

    /** The finished picture: at the web's size, or up to half as large again where the picture has it. */
    fun png(picture: Bitmap, lines: List<MemeLine>): ByteArray {
        val scale = (picture.width / WIDTH).coerceIn(1f, 1.5f); val height = height(picture)
        val image = createBitmap((WIDTH * scale).toInt(), max(1, (height * scale).toInt()))
        val canvas = Canvas(image); canvas.drawColor(android.graphics.Color.WHITE)
        canvas.drawBitmap(picture, null, android.graphics.RectF(0f, 0f, image.width.toFloat(), image.height.toFloat()), Paint(Paint.FILTER_BITMAP_FLAG))
        canvas.scale(scale, scale); draw(lines, canvas, height)
        return java.io.ByteArrayOutputStream().also { check(image.compress(Bitmap.CompressFormat.PNG, 100, it)) }.toByteArray()
    }
    fun plain(color: Long): Bitmap = createBitmap(800, 800).apply { eraseColor(color.toInt()) }
}
