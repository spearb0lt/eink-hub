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

    /** Draws the icon for WMO [code] centred on (cx, cy) inside a square of side [s]. */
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
 * The full-page weather board. Desk mode draws it live (with a clock); the sleep-screen image is
 * the same board rendered once into a bitmap. Laid out for 758 px wide and scaled to the canvas.
 * [BoardStyle] picks the alignment of the big temperature, which sections show, the clock format
 * and light/dark (dark is applied by the caller by inverting the finished drawing).
 */
object Board {
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.BLACK }
    private val line = Paint().apply { color = Color.BLACK; style = Paint.Style.FILL }
    private const val LABEL_GREY = 0xFF4A4A4A.toInt()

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
        color: Int = Color.BLACK, spacing: Float = 0f,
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
        c.drawText(out, x, y, text)
        text.color = Color.BLACK
        text.letterSpacing = 0f
    }

    /** A row of equal cells, each a small grey caption over a bold value. Returns the new y. */
    private fun stats(c: Canvas, cells: List<Pair<String, String>>, left: Float, right: Float, y: Float, k: Float): Float {
        if (cells.isEmpty()) return y
        val cw = (right - left) / cells.size
        cells.forEachIndexed { i, (label, value) ->
            val cx = left + cw * (i + 0.5f)
            t(c, label, cx, y + 22 * k, 17 * k, align = Paint.Align.CENTER, color = LABEL_GREY, spacing = 0.08f, maxW = cw - 8 * k)
            t(c, value, cx, y + 58 * k, 28 * k, bold = true, align = Paint.Align.CENTER, maxW = cw - 8 * k)
        }
        return y + 76 * k
    }

    /**
     * @param clock true for desk mode (big live clock on top), false for the sleep-screen image.
     * @param footer the status line at the bottom.
     */
    fun draw(
        c: Canvas, w: Int, h: Int, wx: Weather?, now: Long, hoursN: Int, daysN: Int,
        clock: Boolean, footer: String, place: Place?, st: BoardStyle,
    ) {
        c.drawColor(Color.WHITE)
        val k = w / 758f
        val m = 30 * k
        var y: Float

        if (clock) {
            val d = Date(now)
            if (st.clock24) {
                t(c, SimpleDateFormat("HH:mm", Locale.US).format(d), w / 2f, 150 * k, 150 * k, bold = true, align = Paint.Align.CENTER)
            } else {
                // big h:mm with a small AM/PM beside it, centred as one unit
                val hm = SimpleDateFormat("h:mm", Locale.US).format(d)
                val ap = SimpleDateFormat("a", Locale.US).format(d)
                val bw = width(hm, 150 * k, bold = true)
                val aw = width(ap, 40 * k, bold = true)
                val x = (w - bw - 12 * k - aw) / 2
                t(c, hm, x, 150 * k, 150 * k, bold = true)
                t(c, ap, x + bw + 12 * k, 150 * k, 40 * k, bold = true)
            }
            t(c, SimpleDateFormat("EEEE, d MMMM", Locale.US).format(d), w / 2f, 200 * k, 32 * k, align = Paint.Align.CENTER, serif = true)
            y = 225 * k
            c.drawRect(m, y, w - m, y + 3 * k, line)
            y += 52 * k
        } else {
            y = 62 * k
        }

        if (wx == null) {
            val msg = if (place == null) "Choose a location in E-ink Hub › Weather" else "No weather saved yet for ${place.label}"
            t(c, msg, w / 2f, y + 60 * k, 30 * k, align = Paint.Align.CENTER, serif = true, maxW = w - 2 * m)
            t(c, footer, w / 2f, h - 20 * k, 20 * k, align = Paint.Align.CENTER, maxW = w - 2 * m)
            return
        }

        // header: place (and the date on the sleep screen, where there is no clock)
        val dateStr = Fmt.local(now / 1000, wx, "EEE d MMM")
        when (st.align) {
            WeatherStore.ALIGN_CENTER -> {
                t(c, wx.place.name, w / 2f, y, 34 * k, bold = true, serif = true, align = Paint.Align.CENTER, maxW = w - 2 * m)
                if (!clock) {
                    y += 34 * k
                    t(c, dateStr, w / 2f, y, 24 * k, align = Paint.Align.CENTER, color = LABEL_GREY)
                }
            }
            WeatherStore.ALIGN_RIGHT -> {
                t(c, wx.place.name, w - m, y, 34 * k, bold = true, serif = true, align = Paint.Align.RIGHT, maxW = w - 2 * m - (if (clock) 0f else 170 * k))
                if (!clock) t(c, dateStr, m, y, 26 * k)
            }
            else -> {
                t(c, wx.place.name, m, y, 34 * k, bold = true, serif = true, maxW = w - 2 * m - (if (clock) 0f else 170 * k))
                if (!clock) t(c, dateStr, w - m, y, 26 * k, align = Paint.Align.RIGHT)
            }
        }
        y += 16 * k

        // big icon + temperature, as one block placed left, centre or right
        val icon = 176 * k
        val gap = 22 * k
        val temp = Fmt.temp(wx.temp)
        val label = Wmo.label(wx.code)
        val textW = max(width(temp, 128 * k, bold = true), width(label, 34 * k, serif = true))
        val blockW = min(icon + gap + textW, w - 2 * m)
        val x0 = when (st.align) {
            WeatherStore.ALIGN_LEFT -> m
            WeatherStore.ALIGN_RIGHT -> w - m - blockW
            else -> (w - blockW) / 2
        }
        Icons.draw(c, wx.code, wx.isDay, x0 + icon / 2, y + icon / 2 + 4 * k, icon)
        val tx = x0 + icon + gap
        t(c, temp, tx, y + 122 * k, 128 * k, bold = true)
        t(c, label, tx, y + 166 * k, 34 * k, serif = true, maxW = w - tx - m)
        y += icon + 14 * k

        // details as two rows of captioned cells (room to breathe instead of one dotted line)
        if (st.details) {
            val today = wx.upcomingDays(now, 1).firstOrNull()
            val row1 = listOfNotNull(
                "FEELS LIKE" to Fmt.temp(wx.feels),
                if (wx.humidity >= 0) "HUMIDITY" to "${wx.humidity}%" else null,
                "WIND" to "${Math.round(wx.wind)} ${wx.windUnit} ${Fmt.compass(wx.windDir)}".trim(),
                today?.uv?.takeIf { !it.isNaN() }?.let { "UV" to Math.round(it).toString() },
            )
            y = stats(c, row1, m, w - m, y, k)
            if (today != null) {
                val row2 = listOfNotNull(
                    "HIGH" to Fmt.temp(today.max),
                    "LOW" to Fmt.temp(today.min),
                    if (today.sunrise > 0) "SUNRISE" to Fmt.local(today.sunrise, wx, st.hm) else null,
                    if (today.sunset > 0) "SUNSET" to Fmt.local(today.sunset, wx, st.hm) else null,
                )
                y = stats(c, row2, m, w - m, y, k)
            }
            y += 6 * k
        }
        c.drawRect(m, y, w - m, y + 3 * k, line)

        // hourly strip: 6 columns spread over the chosen number of hours
        if (st.hourly) {
            val step = max(1, hoursN / 6)
            val hours = wx.upcomingHours(now, hoursN).filterIndexed { i, _ -> i % step == 0 }.take(6)
            if (hours.isNotEmpty()) {
                val colW = (w - 2 * m) / 6f
                hours.forEachIndexed { i, hr ->
                    val cx = m + colW * (i + 0.5f)
                    t(c, Fmt.local(hr.time, wx, st.hourLabel), cx, y + 38 * k, 22 * k, align = Paint.Align.CENTER, color = LABEL_GREY)
                    Icons.draw(c, hr.code, hr.isDay, cx, y + 84 * k, 60 * k)
                    t(c, Fmt.temp(hr.temp), cx, y + 146 * k, 29 * k, bold = true, align = Paint.Align.CENTER)
                    if (hr.pop > 0) t(c, "${hr.pop}%", cx, y + 174 * k, 20 * k, align = Paint.Align.CENTER)
                }
                y += 188 * k
            } else {
                t(c, "Hourly forecast has run out; it refreshes when online.", m, y + 44 * k, 23 * k, maxW = w - 2 * m)
                y += 66 * k
            }
            c.drawRect(m, y, w - m, y + 3 * k, line)
        }

        // daily rows, as many as fit above the footer
        if (st.daily) {
            val rowH = 62 * k
            val footerTop = h - 56 * k
            val fit = max(0, ((footerTop - y - 8 * k) / rowH).toInt())
            val days = wx.upcomingDays(now, min(daysN, fit))
            y += 8 * k
            for (d in days) {
                val mid = y + rowH / 2
                t(c, Fmt.local(d.time, wx, "EEE d"), m, mid + 10 * k, 28 * k, bold = true)
                Icons.draw(c, d.code, true, m + 200 * k, mid, 52 * k)
                t(c, Wmo.label(d.code), m + 244 * k, mid + 9 * k, 23 * k, serif = true, maxW = 210 * k)
                t(c, "${Fmt.temp(d.max)} / ${Fmt.temp(d.min)}", w - m - 92 * k, mid + 10 * k, 28 * k, bold = true, align = Paint.Align.RIGHT)
                if (d.pop > 0) t(c, "${d.pop}%", w - m, mid + 9 * k, 22 * k, align = Paint.Align.RIGHT)
                y += rowH
            }
        }

        c.drawRect(m, h - 52 * k, w - m, h - 51 * k, line)
        t(c, footer, w / 2f, h - 20 * k, 20 * k, align = Paint.Align.CENTER, maxW = w - 2 * m)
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

    fun render(ctx: Context, wx: Weather?): Bitmap {
        val (w, h) = screenSize(ctx)
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val now = System.currentTimeMillis()
        val hm = if (WeatherStore.style(ctx).clock24) "EEE HH:mm" else "EEE h:mm a"
        val updated = wx?.let { "Updated " + SimpleDateFormat(hm, Locale.US).format(Date(it.fetchedAt)) + "  ·  " } ?: ""
        val st = WeatherStore.style(ctx)
        Board.draw(
            Canvas(bmp), w, h, wx, now, WeatherStore.hours(ctx), WeatherStore.days(ctx),
            clock = false, footer = "${updated}Sleeping — press power to wake", place = WeatherStore.place(ctx), st = st,
        )
        if (!st.dark) return bmp
        val dark = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        Canvas(dark).drawBitmap(bmp, 0f, 0f, Paint().apply { colorFilter = Board.invert })
        bmp.recycle()
        return dark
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
