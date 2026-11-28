package io.github.spearb0lt.einkhub

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.view.MotionEvent
import android.view.View
import kotlin.math.min

/**
 * GitHub-style contribution grid in 5 grey levels. Shows as many recent weeks as fit the width
 * (about 35 on a 6" portrait screen). Tap a square to see its date and count.
 */
@SuppressLint("ViewConstructor")
class HeatmapView(
    ctx: Context,
    private val all: List<List<Day>>,
    private val onDay: (Day) -> Unit,
) : View(ctx) {
    private val d = resources.displayMetrics.density
    private val labelW = 18 * d
    private val labelH = 16 * d
    private val gap = 2 * d
    private var pitch = 14 * d
    private var weeks: List<List<Day>> = all
    private val rect = RectF()
    private val fill = Paint().apply { style = Paint.Style.FILL }
    private val stroke = Paint().apply { style = Paint.Style.STROKE; strokeWidth = 1f; color = Color.BLACK }
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.BLACK
        textSize = 11 * resources.displayMetrics.scaledDensity
        typeface = Typeface.SANS_SERIF
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = MeasureSpec.getSize(widthMeasureSpec)
        val avail = width - labelW
        val n = min(all.size, maxOf(1, (avail / (14 * d)).toInt()))
        weeks = all.takeLast(n)
        pitch = min(avail / maxOf(1, n), 24 * d)
        setMeasuredDimension(width, (labelH + 7 * pitch + 2).toInt())
    }

    override fun onDraw(c: Canvas) {
        val cell = pitch - gap
        var lastMonth = ""
        var lastLabelX = -1000f
        weeks.forEachIndexed { wi, w ->
            val x = labelW + wi * pitch
            val first = w.firstOrNull() ?: return@forEachIndexed
            val month = first.date.substring(5, 7)
            if (month != lastMonth) {
                // label a month at the first week that starts in it, if there's room
                val starts = wi == 0 || first.date.substring(8).toInt() <= 7
                if (starts && x - lastLabelX > 26 * d && x + 20 * d < width) {
                    c.drawText(MONTHS[month.toInt() - 1], x, labelH - 4 * d, text)
                    lastLabelX = x
                }
                lastMonth = month
            }
            for (day in w) {
                val y = labelH + day.weekday * pitch
                rect.set(x, y, x + cell, y + cell)
                fill.color = LEVELS[day.level.coerceIn(0, 4)]
                c.drawRect(rect, fill)
                c.drawRect(rect, stroke)
            }
        }
        for ((row, name) in listOf(1 to "M", 3 to "W", 5 to "F")) {
            c.drawText(name, 2 * d, labelH + row * pitch + cell - 2 * d, text)
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (e.action == MotionEvent.ACTION_UP) {
            val wi = ((e.x - labelW) / pitch).toInt()
            val wd = ((e.y - labelH) / pitch).toInt()
            weeks.getOrNull(wi)?.firstOrNull { it.weekday == wd }?.let(onDay)
            performClick()
        }
        return true
    }

    override fun performClick(): Boolean = super.performClick()

    companion object {
        private val LEVELS = intArrayOf(Color.WHITE, 0xFFC8C8C8.toInt(), 0xFF8C8C8C.toInt(), 0xFF4B4B4B.toInt(), Color.BLACK)
        private val MONTHS = arrayOf("Jan", "Feb", "Mar", "Apr", "May", "Jun", "Jul", "Aug", "Sep", "Oct", "Nov", "Dec")
    }
}
