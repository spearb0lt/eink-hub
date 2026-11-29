package io.github.spearb0lt.einkhub

import android.annotation.SuppressLint
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import android.util.DisplayMetrics
import android.view.View
import android.view.WindowManager
import java.io.IOException
import java.time.Instant
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/** Black-and-white weather icons drawn with plain shapes (emoji render grey and blotchy on e-ink). */
object Icons {
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; color = Color.BLACK; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND
    }
    private val white = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL; color = Color.WHITE }
    private val black = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL; color = Color.BLACK }

    /**
     * Draws the icon for WMO [code] centred on (cx, cy) inside a square of side [s].
     * Synchronized: the paints are shared, and the sleep image renders on a worker thread
     * while the UI draws icons on the main thread.
     */
    @Synchronized
    fun draw(c: Canvas, code: Int, isDay: Boolean, cx: Float, cy: Float, s: Float) {
        stroke.strokeWidth = max(2f, s * 0.055f)
        when (Wmo.icon(code)) {
            Wmo.Icon.CLEAR -> if (isDay) sun(c, cx, cy, s) else moon(c, cx, cy, s)
            Wmo.Icon.PARTLY -> {
                if (isDay) sun(c, cx - s * 0.16f, cy - s * 0.14f, s * 0.68f) else moon(c, cx - s * 0.14f, cy - s * 0.14f, s * 0.7f)
                cloud(c, cx + s * 0.06f, cy + s * 0.1f, s * 0.86f)
            }
            Wmo.Icon.CLOUD -> cloud(c, cx, cy, s)
            Wmo.Icon.FOG -> {
                cloud(c, cx, cy - s * 0.14f, s * 0.8f)
                for ((i, w) in listOf(0.62f, 0.78f, 0.5f).withIndex()) {
                    val y = cy + s * (0.16f + i * 0.11f)
                    c.drawLine(cx - s * w / 2, y, cx + s * w / 2, y, stroke)
                }
            }
            Wmo.Icon.DRIZZLE -> {
                cloud(c, cx, cy - s * 0.12f, s * 0.86f)
                for (i in -1..1) for (j in 0..1) {
                    val x = cx + i * s * 0.2f - j * s * 0.04f
                    val y = cy + s * (0.2f + j * 0.13f)
                    c.drawLine(x, y, x - s * 0.02f, y + s * 0.05f, stroke)
                }
            }
            Wmo.Icon.RAIN -> {
                cloud(c, cx, cy - s * 0.12f, s * 0.86f)
                for (i in -1..1) {
                    val x = cx + i * s * 0.2f
                    c.drawLine(x, cy + s * 0.18f, x - s * 0.08f, cy + s * 0.4f, stroke)
                }
            }
            Wmo.Icon.SNOW -> {
                cloud(c, cx, cy - s * 0.12f, s * 0.86f)
                for (i in -1..1) flake(c, cx + i * s * 0.21f, cy + s * (if (i == 0) 0.36f else 0.27f), s * 0.07f)
            }
            Wmo.Icon.STORM -> {
                cloud(c, cx, cy - s * 0.12f, s * 0.86f)
                val p = Path().apply {
                    moveTo(cx + s * 0.04f, cy + s * 0.1f)
                    lineTo(cx - s * 0.1f, cy + s * 0.3f)
                    lineTo(cx, cy + s * 0.3f)
                    lineTo(cx - s * 0.06f, cy + s * 0.46f)
                    lineTo(cx + s * 0.12f, cy + s * 0.24f)
                    lineTo(cx + s * 0.02f, cy + s * 0.24f)
                    close()
                }
                c.drawPath(p, black)
            }
        }
    }

    private fun sun(c: Canvas, cx: Float, cy: Float, s: Float) {
        c.drawCircle(cx, cy, s * 0.17f, white)
        c.drawCircle(cx, cy, s * 0.17f, stroke)
        for (i in 0 until 8) {
            val a = Math.PI * i / 4
            val ca = cos(a).toFloat()
            val sa = sin(a).toFloat()
            c.drawLine(cx + ca * s * 0.26f, cy + sa * s * 0.26f, cx + ca * s * 0.37f, cy + sa * s * 0.37f, stroke)
        }
    }

    private fun moon(c: Canvas, cx: Float, cy: Float, s: Float) {
        val p = Path().apply { addCircle(cx, cy, s * 0.27f, Path.Direction.CW) }
        val cut = Path().apply { addCircle(cx + s * 0.15f, cy - s * 0.1f, s * 0.23f, Path.Direction.CW) }
        p.op(cut, Path.Op.DIFFERENCE)
        c.drawPath(p, black)
    }

    private fun cloud(c: Canvas, cx: Float, cy: Float, s: Float) {
        val p = Path().apply {
            addRoundRect(RectF(cx - s * 0.38f, cy - s * 0.02f, cx + s * 0.38f, cy + s * 0.2f), s * 0.11f, s * 0.11f, Path.Direction.CW)
        }
        for ((x, y, r) in listOf(Triple(-0.17f, 0.0f, 0.17f), Triple(0.06f, -0.08f, 0.23f), Triple(0.25f, 0.05f, 0.14f))) {
            p.op(Path().apply { addCircle(cx + s * x, cy + s * y, s * r, Path.Direction.CW) }, Path.Op.UNION)
        }
        c.drawPath(p, white)
        c.drawPath(p, stroke)
    }

    private fun flake(c: Canvas, x: Float, y: Float, r: Float) {
        for (i in 0 until 3) {
            val a = Math.PI * i / 3
            val dx = (cos(a) * r).toFloat()
            val dy = (sin(a) * r).toFloat()
            c.drawLine(x - dx, y - dy, x + dx, y + dy, stroke)
        }
    }
}

/** A weather icon as a view, for the in-app Weather tab. */
@SuppressLint("ViewConstructor")
class IconView(ctx: Context, private val code: Int, private val isDay: Boolean, private val sizePx: Int) : View(ctx) {
    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) = setMeasuredDimension(sizePx, sizePx)
    override fun onDraw(c: Canvas) = Icons.draw(c, code, isDay, width / 2f, height / 2f, min(width, height).toFloat())
}

/**
 * The full-page weather board, drawn from a [Layout]: header, then the enabled sections in the
 * user's order. Desk mode draws it live (optionally with a clock); the sleep-screen image is the
 * same board rendered into a bitmap. Laid out for 758 px wide and scaled to the canvas. A section
 * that doesn't fit in the space left is shortened (tables, day lists) or left off.
 * Dark boards are drawn normally and inverted by the caller with [invert].
 */
object Board {
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.BLACK }
    private val line = Paint().apply { color = Color.BLACK; style = Paint.Style.FILL }
    private val bar = Paint().apply { color = 0xFFB0B0B0.toInt(); style = Paint.Style.FILL }
    private val pen = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; color = Color.BLACK; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND
    }
    private val dot = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.BLACK; style = Paint.Style.FILL }
    private const val GREY = 0xFF4A4A4A.toInt()

    /** Inverts a finished drawing: black on white becomes white on black. */
    val invert = ColorMatrixColorFilter(ColorMatrix(floatArrayOf(
        -1f, 0f, 0f, 0f, 255f,
        0f, -1f, 0f, 0f, 255f,
        0f, 0f, -1f, 0f, 255f,
        0f, 0f, 0f, 1f, 0f,
    )))

    private fun font(size: Float, bold: Boolean, serif: Boolean) {
        text.textSize = size
        text.typeface = Typeface.create(if (serif) Typeface.SERIF else Typeface.SANS_SERIF, if (bold) Typeface.BOLD else Typeface.NORMAL)
    }

    private fun width(s: String, size: Float, bold: Boolean = false, serif: Boolean = false): Float {
        font(size, bold, serif)
        text.letterSpacing = 0f
        return text.measureText(s)
    }

    private fun t(
        c: Canvas, s: String, x: Float, y: Float, size: Float, bold: Boolean = false,
        align: Paint.Align = Paint.Align.LEFT, serif: Boolean = false, maxW: Float = 0f,
        color: Int = Color.BLACK, spacing: Float = 0f, halo: Boolean = false,
    ) {
        font(size, bold, serif)
        text.textAlign = align
        text.color = color
        text.letterSpacing = spacing
        var out = s
        if (maxW > 0 && text.measureText(out) > maxW) {
            while (out.length > 1 && text.measureText("$out…") > maxW) out = out.dropLast(1)
            out = "$out…"
        }
        if (halo) {
            // white outline first, so the text stays readable over lines it crosses
            text.style = Paint.Style.STROKE
            text.strokeWidth = size * 0.28f
            text.color = Color.WHITE
            c.drawText(out, x, y, text)
            text.style = Paint.Style.FILL
            text.color = color
        }
        c.drawText(out, x, y, text)
        text.color = Color.BLACK
        text.letterSpacing = 0f
    }

    /** Shared state for one drawing pass. */
    private class P(
        val c: Canvas, val w: Int, val k: Float, val wx: Weather, val now: Long, val lay: Layout, val clock24: Boolean,
    ) {
        val m = 30 * k
        val right get() = w - m
        val hm get() = if (clock24) "HH:mm" else "h:mm a"
        val hourLabel get() = if (clock24) "HH:mm" else "h a"
        val today: DayW? get() = wx.upcomingDays(now, 1).firstOrNull()
    }

    /** Synchronized: the paints are shared and boards render on both the main and a worker thread. */
    @Synchronized
    fun draw(c: Canvas, w: Int, h: Int, wx: Weather?, now: Long, lay: Layout, clock24: Boolean, footer: String, place: Place?) {
        c.drawColor(Color.WHITE)
        val k = w / 758f
        val m = 30 * k
        var y: Float
        val d = Date(now)
        val clock = if (lay.isDesk) lay.clock else 0

        when (clock) {
            2 -> {
                if (clock24) {
                    t(c, SimpleDateFormat("HH:mm", Locale.US).format(d), w / 2f, 150 * k, 150 * k, bold = true, align = Paint.Align.CENTER)
                } else {
                    val hmS = SimpleDateFormat("h:mm", Locale.US).format(d)
                    val ap = SimpleDateFormat("a", Locale.US).format(d)
                    val bw = width(hmS, 150 * k, bold = true)
                    val aw = width(ap, 40 * k, bold = true)
                    val x = (w - bw - 12 * k - aw) / 2
                    t(c, hmS, x, 150 * k, 150 * k, bold = true)
                    t(c, ap, x + bw + 12 * k, 150 * k, 40 * k, bold = true)
                }
                t(c, SimpleDateFormat("EEEE, d MMMM", Locale.US).format(d), w / 2f, 200 * k, 32 * k, align = Paint.Align.CENTER, serif = true)
                y = 225 * k
                c.drawRect(m, y, w - m, y + 3 * k, line)
                y += 50 * k
            }
            1 -> {
                val tm = SimpleDateFormat(if (clock24) "HH:mm" else "h:mm a", Locale.US).format(d)
                t(c, tm, m, 72 * k, 64 * k, bold = true)
                t(c, SimpleDateFormat("EEE d MMM", Locale.US).format(d), w - m, 72 * k, 28 * k, align = Paint.Align.RIGHT, serif = true)
                y = 96 * k
                c.drawRect(m, y, w - m, y + 3 * k, line)
                y += 48 * k
            }
            else -> y = 58 * k
        }

        val bottom = if (lay.footer) h - 56 * k else h - 12 * k
        if (wx == null) {
            val msg = if (place == null) "Choose a location in E-ink Hub › Weather" else "No weather saved yet for ${place.label}"
            t(c, msg, w / 2f, y + 60 * k, 30 * k, align = Paint.Align.CENTER, serif = true, maxW = w - 2 * m)
        } else {
            val p = P(c, w, k, wx, now, lay, clock24)
            y = header(p, y, showDate = lay.showDate && clock == 0)
            var first = true
            for (s in lay.order) {
                if (s !in lay.enabled) continue
                val avail = bottom - y
                val gap = if (first) 0f else 14 * k
                if (avail - gap < 40 * k) break
                if (!first) c.drawRect(m, y + gap / 2 - 1.5f * k, w - m, y + gap / 2 + 1.5f * k, line)
                val used = when (s) {
                    Sec.NOW -> nowBlock(p, y + gap, avail - gap)
                    Sec.DETAILS -> details(p, y + gap, avail - gap)
                    Sec.HOURLY -> hourly(p, y + gap, avail - gap)
                    Sec.PARTS -> parts(p, y + gap, avail - gap)
                    Sec.DAILY -> daily(p, y + gap, avail - gap)
                }
                if (used > 0) {
                    y += gap + used
                    first = false
                }
            }
        }
        if (lay.footer) {
            c.drawRect(m, h - 52 * k, w - m, h - 51 * k, line)
            t(c, footer, w / 2f, h - 20 * k, 20 * k, align = Paint.Align.CENTER, maxW = w - 2 * m)
        }
    }

    // ------------------------------------------------------------------ header

    private fun header(p: P, y0: Float, showDate: Boolean): Float {
        val k = p.k
        val c = p.c
        var y = y0
        val dateStr = Fmt.local(p.now / 1000, p.wx, "EEE d MMM")
        when (p.lay.align) {
            WeatherStore.ALIGN_CENTER -> {
                t(c, p.wx.place.name, p.w / 2f, y, 34 * k, bold = true, serif = true, align = Paint.Align.CENTER, maxW = p.w - 2 * p.m)
                if (showDate) {
                    y += 32 * k
                    t(c, dateStr, p.w / 2f, y, 23 * k, align = Paint.Align.CENTER, color = GREY)
                }
            }
            WeatherStore.ALIGN_RIGHT -> {
                t(c, p.wx.place.name, p.right, y, 34 * k, bold = true, serif = true, align = Paint.Align.RIGHT,
                    maxW = p.w - 2 * p.m - (if (showDate) 170 * k else 0f))
                if (showDate) t(c, dateStr, p.m, y, 25 * k, color = GREY)
            }
            else -> {
                t(c, p.wx.place.name, p.m, y, 34 * k, bold = true, serif = true, maxW = p.w - 2 * p.m - (if (showDate) 170 * k else 0f))
                if (showDate) t(c, dateStr, p.right, y, 25 * k, align = Paint.Align.RIGHT, color = GREY)
            }
        }
        return y + 14 * k
    }

    // ------------------------------------------------------------------ sections (each returns height used, 0 = skipped)

    private fun nowBlock(p: P, y: Float, avail: Float): Float {
        val k = p.k
        val icon = 172 * k
        val need = icon + 10 * k
        if (avail < need) return 0f
        val temp = Fmt.temp(p.wx.temp)
        val label = Wmo.label(p.wx.code)
        val textW = max(width(temp, 126 * k, bold = true), if (p.lay.condition) width(label, 34 * k, serif = true) else 0f)
        val gap = 22 * k
        val blockW = min(icon + gap + textW, p.w - 2 * p.m)
        val x0 = when (p.lay.align) {
            WeatherStore.ALIGN_LEFT -> p.m
            WeatherStore.ALIGN_RIGHT -> p.right - blockW
            else -> (p.w - blockW) / 2
        }
        Icons.draw(p.c, p.wx.code, p.wx.isDay, x0 + icon / 2, y + icon / 2 + 2 * k, icon)
        val tx = x0 + icon + gap
        if (p.lay.condition) {
            t(p.c, temp, tx, y + 118 * k, 126 * k, bold = true)
            t(p.c, label, tx, y + 160 * k, 34 * k, serif = true, maxW = p.right - tx)
        } else {
            t(p.c, temp, tx, y + 132 * k, 126 * k, bold = true)
        }
        return need
    }

    private fun cellValue(p: P, cell: Cell): String {
        val wx = p.wx
        val d = p.today
        return when (cell) {
            Cell.FEELS -> Fmt.temp(wx.feels)
            Cell.HUMIDITY -> Fmt.pct(wx.humidity)
            Cell.WIND -> "${Fmt.num(wx.wind)} ${wx.windUnit} ${Fmt.compass(wx.windDir)}".trim()
            Cell.UV -> d?.let { Fmt.num(it.uv) } ?: "–"
            Cell.HIGH -> d?.let { Fmt.temp(it.max) } ?: "–"
            Cell.LOW -> d?.let { Fmt.temp(it.min) } ?: "–"
            Cell.SUNRISE -> d?.takeIf { it.sunrise > 0 }?.let { Fmt.local(it.sunrise, wx, p.hm) } ?: "–"
            Cell.SUNSET -> d?.takeIf { it.sunset > 0 }?.let { Fmt.local(it.sunset, wx, p.hm) } ?: "–"
            Cell.RAIN_PCT -> d?.let { Fmt.pct(it.pop) } ?: "–"
            Cell.RAIN_SUM -> d?.let { "${Fmt.amount(it.precipSum)} ${wx.precipUnit}" } ?: "–"
        }
    }

    private fun details(p: P, y0: Float, avail: Float): Float {
        val k = p.k
        val cells = Cell.values().filter { it in p.lay.cells }
        if (cells.isEmpty()) return 0f
        val cols = when {
            cells.size <= 4 -> cells.size
            cells.size <= 6 -> 3
            else -> 4
        }
        val rowH = 74 * k
        val rows = cells.chunked(cols)
        val fit = min(rows.size, (avail / rowH).toInt())
        if (fit <= 0) return 0f
        var y = y0
        for (row in rows.take(fit)) {
            val cw = (p.w - 2 * p.m) / cols
            row.forEachIndexed { i, cell ->
                val cx = p.m + cw * (i + 0.5f)
                t(p.c, cell.caption, cx, y + 24 * k, 16 * k, align = Paint.Align.CENTER, color = GREY, spacing = 0.08f, maxW = cw - 8 * k)
                t(p.c, cellValue(p, cell), cx, y + 59 * k, 28 * k, bold = true, align = Paint.Align.CENTER, maxW = cw - 8 * k)
            }
            y += rowH
        }
        return y - y0
    }

    private fun hourValue(p: P, f: HField, hr: Hour): String = when (f) {
        HField.ICON -> ""
        HField.TEMP -> Fmt.temp(hr.temp)
        HField.FEELS -> Fmt.temp(hr.feels)
        HField.HUMIDITY -> Fmt.pct(hr.humidity)
        HField.RAIN_PCT -> Fmt.pct(hr.pop)
        HField.RAIN_MM -> Fmt.amount(hr.precip)
        HField.WIND -> Fmt.num(hr.wind)
        HField.UV -> Fmt.num(hr.uv)
        HField.CLOUD -> Fmt.pct(hr.cloud)
    }

    /** Short grey word after a value in the column style, so "81%" can't be mistaken for rain. */
    private fun hourCaption(p: P, f: HField): String = when (f) {
        HField.FEELS -> "feels"
        HField.HUMIDITY -> "hum"
        HField.RAIN_PCT -> "rain"
        HField.RAIN_MM -> p.wx.precipUnit
        HField.WIND -> p.wx.windUnit
        HField.UV -> "uv"
        HField.CLOUD -> "cloud"
        else -> ""
    }

    /** Table column headings. */
    private fun hourHeading(p: P, f: HField): String = when (f) {
        HField.RAIN_MM -> p.wx.precipUnit.uppercase(Locale.US)
        HField.WIND -> p.wx.windUnit.uppercase(Locale.US)
        else -> f.short
    }

    private fun hourList(p: P): List<Hour> {
        val step = max(1, p.lay.step)
        return p.wx.upcomingHours(p.now, p.lay.hours).filterIndexed { i, _ -> i % step == 0 }
    }

    private fun hourly(p: P, y: Float, avail: Float): Float {
        val list = hourList(p)
        if (list.isEmpty()) {
            if (avail < 50 * p.k) return 0f
            t(p.c, "The saved hourly forecast has run out; it refreshes when online.", p.m, y + 32 * p.k, 22 * p.k, maxW = p.w - 2 * p.m)
            return 48 * p.k
        }
        return when (p.lay.hstyle) {
            HStyle.STRIP -> strip(p, list, y, avail)
            HStyle.TABLE -> table(p, list, y, avail)
            HStyle.GRAPH -> graph(p, list, y, avail)
        }
    }

    /**
     * Columns of hours with values stacked under each. Tries roomy to compact sizes and up to 9
     * columns per row, so every requested hour fits before anything is cut.
     */
    private fun strip(p: P, list: List<Hour>, y0: Float, avail: Float): Float {
        val k = p.k
        val fields = HField.values().filter { it in p.lay.hfields && it != HField.ICON }
        val icon = HField.ICON in p.lay.hfields
        val n = list.size
        fun cellH(s: Float) = (34 * k + (if (icon) 66 * k else 0f) + fields.size * 31 * k + 10 * k) * s
        var scale = 0.72f
        var cols = min(n, 9)
        search@ for (s in listOf(1f, 0.86f, 0.72f)) {
            for (maxCols in 6..9) {
                val rows = (n + maxCols - 1) / maxCols
                if (rows * cellH(s) <= avail) {
                    scale = s
                    cols = (n + rows - 1) / rows
                    break@search
                }
            }
        }
        val h = cellH(scale)
        val rowsNeeded = (n + cols - 1) / cols
        val fit = min(rowsNeeded, (avail / h).toInt())
        if (fit <= 0) return 0f
        // narrow columns: captions once in a left gutter, plain numbers in the cells
        val gutterMode = (p.w - 2 * p.m) / cols < 100 * k && fields.any { it != HField.TEMP }
        val gutter = if (gutterMode) 58 * k else 0f
        val cw = (p.w - 2 * p.m - gutter) / cols
        var y = y0
        for (row in list.chunked(cols).take(fit)) {
            if (gutterMode) {
                var gy = y + 28 * k * scale + (if (icon) 66 * k * scale else 0f)
                for (f in fields) {
                    gy += 31 * k * scale
                    t(p.c, if (f == HField.TEMP) "TEMP" else hourHeading(p, f), p.m, gy - 3 * k, 13 * k, color = GREY,
                        spacing = 0.04f, maxW = gutter - 4 * k)
                }
            }
            row.forEachIndexed { i, hr ->
                val cx = p.m + gutter + cw * (i + 0.5f)
                var yy = y + 28 * k * scale
                t(p.c, Fmt.local(hr.time, p.wx, p.hourLabel), cx, yy, 21 * k * scale, align = Paint.Align.CENTER, color = GREY, maxW = cw - 2 * k)
                if (icon) {
                    Icons.draw(p.c, hr.code, hr.isDay, cx, yy + 38 * k * scale, 58 * k * scale)
                    yy += 66 * k * scale
                }
                for (f in fields) {
                    yy += 31 * k * scale
                    val v = hourValue(p, f, hr)
                    if (f == HField.TEMP) {
                        t(p.c, v, cx, yy, 28 * k * scale, bold = true, align = Paint.Align.CENTER)
                    } else if (gutterMode) {
                        t(p.c, v.removeSuffix("%"), cx, yy, 22 * k * scale, bold = true, align = Paint.Align.CENTER, maxW = cw - 2 * k)
                    } else {
                        // value + small caption, centred together
                        val cap = hourCaption(p, f)
                        val vs = 22 * k * scale
                        val cs = 14 * k * scale
                        val vw = width(v, vs, bold = true)
                        val capW = width(cap, cs) + 4 * k
                        val x = cx - (vw + capW) / 2
                        t(p.c, v, x, yy, vs, bold = true)
                        t(p.c, cap, x + vw + 4 * k, yy, cs, color = GREY)
                    }
                }
            }
            y += h
        }
        return y - y0
    }

    /**
     * One row per hour. If the rows don't fit, they get shorter (down to a compact size); if that
     * still isn't enough, the hours are split into two tables side by side.
     */
    private fun table(p: P, list: List<Hour>, y0: Float, avail: Float): Float {
        val k = p.k
        val fields = HField.values().filter { it in p.lay.hfields && it != HField.ICON }
        val icon = HField.ICON in p.lay.hfields
        val headH = 28 * k
        val n = list.size
        val full = 46 * k
        val compact = 32 * k
        val single = min(full, (avail - headH) / n)
        if (single >= compact) {
            return tableBlock(p, list, p.m, p.w - 2 * p.m, y0, single, fields, icon, headH)
        }
        val half = (n + 1) / 2
        val split = min(full, (avail - headH) / half)
        if (fields.size <= 5 && split >= 30 * k) {
            val gap = 22 * k
            val bw = (p.w - 2 * p.m - gap) / 2
            val a = tableBlock(p, list.take(half), p.m, bw, y0, split, fields, icon, headH)
            val b = tableBlock(p, list.drop(half), p.m + bw + gap, bw, y0, split, fields, icon, headH)
            p.c.drawRect(p.m + bw + gap / 2 - 0.5f * k, y0, p.m + bw + gap / 2 + 0.5f * k, y0 + max(a, b), bar)
            return max(a, b)
        }
        // too many hours or fields for the space: compact rows, cut at the bottom
        val fit = ((avail - headH) / compact).toInt()
        if (fit <= 0) return 0f
        return tableBlock(p, list.take(fit), p.m, p.w - 2 * p.m, y0, compact, fields, icon, headH)
    }

    private fun tableBlock(
        p: P, list: List<Hour>, x0: Float, bw: Float, y0: Float, rowH: Float,
        fields: List<HField>, icon: Boolean, headH: Float,
    ): Float {
        val k = p.k
        val narrow = bw < 500 * k
        val timeW = when {
            narrow -> if (p.clock24) 70 * k else 66 * k
            p.clock24 -> 96 * k
            else -> 104 * k
        }
        val iconW = if (icon) (if (narrow) 40 * k else 56 * k) else 0f
        val colW = if (fields.isEmpty()) 0f else (bw - timeW - iconW) / fields.size
        val vs = min(if (narrow) 21 * k else 24 * k, rowH * 0.52f)
        var y = y0
        t(p.c, "TIME", x0, y + 20 * k, 14 * k, color = GREY, spacing = 0.08f)
        fields.forEachIndexed { i, f ->
            t(p.c, hourHeading(p, f), x0 + timeW + iconW + colW * (i + 0.5f), y + 20 * k, if (narrow) 12 * k else 14 * k,
                align = Paint.Align.CENTER, color = GREY, spacing = if (narrow) 0f else 0.06f, maxW = colW)
        }
        y += headH
        for (hr in list) {
            val mid = y + rowH / 2
            t(p.c, Fmt.local(hr.time, p.wx, p.hourLabel), x0, mid + vs * 0.36f, vs, bold = true, maxW = timeW - 4 * k)
            if (icon) Icons.draw(p.c, hr.code, hr.isDay, x0 + timeW + iconW / 2, mid, min(iconW - 6 * k, rowH * 0.86f))
            fields.forEachIndexed { i, f ->
                t(p.c, hourValue(p, f, hr), x0 + timeW + iconW + colW * (i + 0.5f), mid + vs * 0.36f,
                    vs, bold = f == HField.TEMP, align = Paint.Align.CENTER, maxW = colW - 2 * k)
            }
            y += rowH
            p.c.drawRect(x0, y - 1 * k, x0 + bw, y, bar)
        }
        return y - y0
    }

    /**
     * Temperature line (feels-like dashed), rain-chance bars, icons on top, and a labelled value
     * row under the hours for each other field picked (humidity, rain amount, wind, UV, cloud).
     * Shrinks the plot, then drops icons, then the last rows if space runs out.
     */
    private fun graph(p: P, list: List<Hour>, y0: Float, avail: Float): Float {
        val k = p.k
        val sel = p.lay.hfields
        var icon = HField.ICON in sel
        val rain = HField.RAIN_PCT in sel
        val feels = HField.FEELS in sel
        val rowFields = listOf(HField.RAIN_PCT, HField.HUMIDITY, HField.RAIN_MM, HField.WIND, HField.UV, HField.CLOUD)
            .filter { it in sel }.toMutableList()
        val labelH = 30 * k
        val bars = rain && list.any { it.pop > 0 }
        val rainH = if (bars) 40 * k else 0f
        val timeH = 28 * k
        val dataH = 27 * k
        var plotH = 110 * k
        fun need() = (if (icon) 46 * k else 0f) + labelH + plotH + rainH + timeH + rowFields.size * dataH + 4 * k
        if (need() > avail) plotH = max(70 * k, plotH - (need() - avail))
        if (need() > avail) icon = false
        while (need() > avail && rowFields.isNotEmpty()) rowFields.removeAt(rowFields.size - 1)
        if (need() > avail) return 0f

        val n = list.size
        val gutter = if (rowFields.isNotEmpty()) 62 * k else 0f
        val left = p.m + gutter
        val colW = (p.right - left) / n
        val every = if (colW < 40 * k) 2 else 1
        val temps = (list.map { it.temp } + (if (feels) list.map { it.feels } else emptyList())).filter { !it.isNaN() }
        val lo = temps.minOrNull() ?: 0.0
        val hi = temps.maxOrNull() ?: 1.0
        val span = max(1.0, hi - lo)
        val top = y0 + (if (icon) 46 * k else 0f)
        val plotTop = top + labelH
        fun px(i: Int) = left + colW * (i + 0.5f)
        fun py(v: Double) = plotTop + 8 * k + ((hi - v) / span * (plotH - 16 * k)).toFloat()

        if (icon) list.forEachIndexed { i, hr ->
            if (i % every == 0) Icons.draw(p.c, hr.code, hr.isDay, px(i), y0 + 22 * k, min(40 * k, colW * every * 0.9f))
        }
        fun plotLine(values: List<Double>, width: Float, dashed: Boolean) {
            pen.strokeWidth = width
            pen.pathEffect = if (dashed) DashPathEffect(floatArrayOf(9 * k, 7 * k), 0f) else null
            val path = Path()
            var started = false
            values.forEachIndexed { i, v ->
                if (v.isNaN()) return@forEachIndexed
                if (!started) { path.moveTo(px(i), py(v)); started = true } else path.lineTo(px(i), py(v))
            }
            p.c.drawPath(path, pen)
            pen.pathEffect = null
        }
        if (feels) plotLine(list.map { it.feels }, 2 * k, dashed = true)
        plotLine(list.map { it.temp }, 3 * k, dashed = false)
        list.forEachIndexed { i, hr ->
            if (hr.temp.isNaN()) return@forEachIndexed
            p.c.drawCircle(px(i), py(hr.temp), 5 * k, dot)
            if (i % every == 0) t(p.c, Fmt.temp(hr.temp), px(i), py(hr.temp) - 12 * k, 21 * k, bold = true, align = Paint.Align.CENTER, halo = true)
        }
        if (feels) {
            // legend, top right of the plot
            val ly = top + 16 * k
            t(p.c, "feels like", p.right, ly, 15 * k, align = Paint.Align.RIGHT, color = GREY)
            val lw = width("feels like", 15 * k)
            pen.strokeWidth = 2 * k
            pen.pathEffect = DashPathEffect(floatArrayOf(6 * k, 4 * k), 0f)
            p.c.drawLine(p.right - lw - 40 * k, ly - 5 * k, p.right - lw - 8 * k, ly - 5 * k, pen)
            pen.pathEffect = null
        }
        var y = plotTop + plotH
        if (bars) {
            // grey bars for rain chance (the exact numbers are in the RAIN row below)
            val base = y + rainH - 6 * k
            list.forEachIndexed { i, hr ->
                if (hr.pop > 0) {
                    val bh = (rainH - 10 * k) * hr.pop / 100f
                    p.c.drawRect(px(i) - colW * 0.3f, base - bh, px(i) + colW * 0.3f, base, bar)
                }
            }
            p.c.drawRect(left, base, p.right, base + 1 * k, line)
            y += rainH
        }
        list.forEachIndexed { i, hr ->
            if (i % every == 0) t(p.c, Fmt.local(hr.time, p.wx, p.hourLabel), px(i), y + 21 * k, 17 * k,
                align = Paint.Align.CENTER, color = GREY, maxW = colW * every - 2 * k)
        }
        y += timeH
        // value rows under the hours
        for (f in rowFields) {
            val base = y + 20 * k
            t(p.c, hourHeading(p, f), p.m, base, 13 * k, color = GREY, spacing = 0.04f, maxW = gutter - 4 * k)
            list.forEachIndexed { i, hr ->
                if (i % every == 0) {
                    val v = hourValue(p, f, hr).removeSuffix("%")
                    t(p.c, v, px(i), base, 18 * k, bold = true, align = Paint.Align.CENTER, maxW = colW * every - 2 * k)
                }
            }
            y += dataH
            p.c.drawRect(left, y - 1 * k, p.right, y, bar)
        }
        return y - y0 + 4 * k
    }

    /** Morning / afternoon / evening / night for the rest of today (from the hourly forecast). */
    private fun parts(p: P, y: Float, avail: Float): Float {
        val k = p.k
        val need = 168 * k
        if (avail < need) return 0f
        val wx = p.wx
        val today = Instant.ofEpochMilli(p.now).atOffset(wx.zone).toLocalDate()
        val upcoming = wx.upcomingHours(p.now, 36)
        fun inPart(h: Hour, dayOffset: Long, from: Int, to: Int): Boolean {
            val at = Instant.ofEpochSecond(h.time).atOffset(wx.zone)
            return at.toLocalDate() == today.plusDays(dayOffset) && at.hour >= from && at.hour < to
        }
        val defs = listOf(
            Triple("MORNING", 0L, 6 to 12), Triple("AFTERNOON", 0L, 12 to 18),
            Triple("EVENING", 0L, 18 to 24), Triple("TONIGHT", 1L, 0 to 6),
        )
        val parts = defs.mapNotNull { (name, off, range) ->
            val hs = upcoming.filter { inPart(it, off, range.first, range.second) }
            if (hs.isEmpty()) null else name to hs
        }
        if (parts.isEmpty()) return 0f
        val cw = (p.w - 2 * p.m) / parts.size
        parts.forEachIndexed { i, (name, hs) ->
            val cx = p.m + cw * (i + 0.5f)
            val code = hs.maxOf { it.code }
            val ts = hs.map { it.temp }.filter { !it.isNaN() }
            val range = if (ts.isEmpty()) "–" else {
                val a = Math.round(ts.min())
                val b = Math.round(ts.max())
                if (a == b) "$a°" else "$a–$b°"
            }
            val pop = hs.maxOf { it.pop }
            t(p.c, name, cx, y + 24 * k, 16 * k, align = Paint.Align.CENTER, color = GREY, spacing = 0.08f, maxW = cw - 6 * k)
            Icons.draw(p.c, code, hs.any { it.isDay }, cx, y + 68 * k, 60 * k)
            t(p.c, range, cx, y + 128 * k, 27 * k, bold = true, align = Paint.Align.CENTER, maxW = cw - 6 * k)
            if (pop > 0) t(p.c, "$pop% rain", cx, y + 156 * k, 18 * k, align = Paint.Align.CENTER, color = GREY)
        }
        return need
    }

    private fun daily(p: P, y0: Float, avail: Float): Float {
        val k = p.k
        val lay = p.lay
        val all = p.wx.upcomingDays(p.now, lay.days + 1)
        val days = (if (lay.fromToday) all else all.drop(1)).take(lay.days)
        if (days.isEmpty()) return 0f
        val extras = listOf(DField.RAIN_MM, DField.WIND, DField.SUN, DField.UV).filter { it in lay.dfields }
        val rowH = (if (extras.isEmpty()) 60 * k else 84 * k)
        val fit = min(days.size, (avail / rowH).toInt())
        if (fit <= 0) return 0f
        val icon = DField.ICON in lay.dfields
        val cond = DField.CONDITION in lay.dfields
        val hilo = DField.HILO in lay.dfields
        val pct = DField.RAIN_PCT in lay.dfields
        var y = y0
        for ((idx, d) in days.take(fit).withIndex()) {
            val base = y + 40 * k
            val name = if (idx == 0 && lay.fromToday) "Today" else Fmt.local(d.time, p.wx, "EEE d")
            t(p.c, name, p.m, base, 27 * k, bold = true, maxW = 136 * k)
            var x = p.m + 144 * k
            if (icon) {
                Icons.draw(p.c, d.code, true, x + 24 * k, base - 10 * k, 48 * k)
                x += 58 * k
            }
            // right block: [rain%] at the edge, hi/lo before it
            var r = p.right
            if (pct) {
                t(p.c, if (d.pop > 0) "${d.pop}%" else "", r, base, 21 * k, align = Paint.Align.RIGHT, color = GREY)
                r -= 64 * k
            }
            if (hilo) {
                val s = "${Fmt.temp(d.max)} / ${Fmt.temp(d.min)}"
                t(p.c, s, r, base, 27 * k, bold = true, align = Paint.Align.RIGHT)
                r -= width(s, 27 * k, bold = true) + 14 * k
            }
            if (cond) t(p.c, Wmo.label(d.code), x, base - 1 * k, 22 * k, serif = true, maxW = max(0f, r - x))
            if (extras.isNotEmpty()) {
                val bits = extras.mapNotNull { f ->
                    when (f) {
                        DField.RAIN_MM -> "rain ${Fmt.amount(d.precipSum)} ${p.wx.precipUnit}"
                        DField.WIND -> "wind ${Fmt.num(d.windMax)} ${p.wx.windUnit}"
                        DField.SUN -> if (d.sunrise > 0) "sun ${Fmt.local(d.sunrise, p.wx, p.hm)}–${Fmt.local(d.sunset, p.wx, p.hm)}" else null
                        DField.UV -> "UV ${Fmt.num(d.uv)}"
                        else -> null
                    }
                }
                t(p.c, bits.joinToString("  ·  "), p.m + 144 * k, base + 28 * k, 19 * k, color = GREY, maxW = p.right - p.m - 144 * k)
            }
            y += rowH
        }
        return y - y0
    }
}

/**
 * Writes the board to Pictures/00-eink-weather.png. Select that picture once in BOOX
 * Wallpaper Settings › Lock-screen Screensaver; BOOX reads the file each time the reader goes to
 * sleep, so rewriting it in place keeps the sleep screen current without re-selecting it.
 */
object SleepImage {
    const val NAME = "00-eink-weather.png"
    private const val DIR = "Pictures/"

    fun screenSize(ctx: Context): Pair<Int, Int> {
        val dm = DisplayMetrics()
        @Suppress("DEPRECATION")
        (ctx.getSystemService(Context.WINDOW_SERVICE) as WindowManager).defaultDisplay.getRealMetrics(dm)
        return min(dm.widthPixels, dm.heightPixels) to max(dm.widthPixels, dm.heightPixels)
    }

    fun render(ctx: Context, wx: Weather?, lay: Layout = Layout.load(ctx, Layout.SLEEP)): Bitmap {
        val (w, h) = screenSize(ctx)
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val now = System.currentTimeMillis()
        val clock24 = WeatherStore.clock24(ctx)
        val hm = if (clock24) "EEE HH:mm" else "EEE h:mm a"
        val updated = wx?.let { "Updated " + SimpleDateFormat(hm, Locale.US).format(Date(it.fetchedAt)) + "  ·  " } ?: ""
        Board.draw(Canvas(bmp), w, h, wx, now, lay, clock24, "${updated}Sleeping — press power to wake", WeatherStore.place(ctx))
        return finish(bmp, lay.dark)
    }

    /** For the layout editors: the sleep image as it would be written, or desk mode with its clock. */
    fun renderPreview(ctx: Context, wx: Weather?, lay: Layout): Bitmap {
        if (!lay.isDesk) return render(ctx, wx, lay)
        val (w, h) = screenSize(ctx)
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val footer = wx?.let { "Weather updated ${Ago.of(it.fetchedAt)}  ·  tap to refresh  ·  Back to leave" } ?: "Tap to refresh  ·  Back to leave"
        Board.draw(Canvas(bmp), w, h, wx, System.currentTimeMillis(), lay, WeatherStore.clock24(ctx), footer, WeatherStore.place(ctx))
        return finish(bmp, lay.dark)
    }

    private fun finish(bmp: Bitmap, dark: Boolean): Bitmap {
        if (!dark) return bmp
        val out = Bitmap.createBitmap(bmp.width, bmp.height, Bitmap.Config.ARGB_8888)
        Canvas(out).drawBitmap(bmp, 0f, 0f, Paint().apply { colorFilter = Board.invert })
        bmp.recycle()
        return out
    }

    /** Returns the file path written (for display), or throws. Needs Android 10+ (MediaStore RELATIVE_PATH). */
    fun write(ctx: Context, wx: Weather?): String {
        if (Build.VERSION.SDK_INT < 29) throw IOException("needs Android 10 or newer")
        val bmp = render(ctx, wx)
        val cr = ctx.contentResolver
        val coll = MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        // Without storage permissions an app only sees its own files, so a hit is always ours.
        var uri: Uri? = null
        var path = "/sdcard/$DIR$NAME"
        cr.query(
            coll, arrayOf(MediaStore.Images.Media._ID, MediaStore.Images.Media.RELATIVE_PATH, MediaStore.Images.Media.DISPLAY_NAME),
            "${MediaStore.Images.Media.DISPLAY_NAME}=?", arrayOf(NAME), null,
        )?.use { cur ->
            while (cur.moveToNext()) {
                if (cur.getString(1) == DIR) {
                    uri = ContentUris.withAppendedId(coll, cur.getLong(0))
                    break
                }
            }
        }
        val fresh = uri == null
        if (fresh) {
            val v = ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, NAME)
                put(MediaStore.Images.Media.MIME_TYPE, "image/png")
                put(MediaStore.Images.Media.RELATIVE_PATH, DIR)
                put(MediaStore.Images.Media.IS_PENDING, 1)
            }
            uri = cr.insert(coll, v) ?: throw IOException("could not create $NAME")
        }
        val u = uri!!
        cr.openOutputStream(u, "wt")?.use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
            ?: throw IOException("could not open $NAME")
        bmp.recycle()
        if (fresh) cr.update(u, ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) }, null, null)
        cr.query(u, arrayOf(MediaStore.Images.Media.DISPLAY_NAME), null, null, null)?.use {
            if (it.moveToFirst()) path = "/sdcard/$DIR" + it.getString(0)
        }
        WeatherStore.prefs(ctx).edit().putString("img_path", path).putLong("img_at", System.currentTimeMillis()).apply()
        return path
    }
}
