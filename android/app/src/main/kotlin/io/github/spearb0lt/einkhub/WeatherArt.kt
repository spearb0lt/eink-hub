package io.github.spearb0lt.einkhub

import android.annotation.SuppressLint
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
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
 */
object Board {
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.BLACK }
    private val line = Paint().apply { color = Color.BLACK; style = Paint.Style.FILL }

    private fun t(c: Canvas, s: String, x: Float, y: Float, size: Float, bold: Boolean = false, align: Paint.Align = Paint.Align.LEFT, serif: Boolean = false, maxW: Float = 0f) {
        text.textSize = size
        text.typeface = Typeface.create(if (serif) Typeface.SERIF else Typeface.SANS_SERIF, if (bold) Typeface.BOLD else Typeface.NORMAL)
        text.textAlign = align
        var out = s
        if (maxW > 0 && text.measureText(out) > maxW) {
            while (out.length > 1 && text.measureText("$out…") > maxW) out = out.dropLast(1)
            out = "$out…"
        }
        c.drawText(out, x, y, text)
    }

    /**
     * @param clock true for desk mode (big live clock on top), false for the sleep-screen image.
     * @param footer the status line at the bottom.
     */
    fun draw(c: Canvas, w: Int, h: Int, wx: Weather?, now: Long, hoursN: Int, daysN: Int, clock: Boolean, footer: String, place: Place?) {
        c.drawColor(Color.WHITE)
        val k = w / 758f
        val m = 30 * k
        var y: Float

        if (clock) {
            val d = Date(now)
            t(c, SimpleDateFormat("HH:mm", Locale.US).format(d), w / 2f, 150 * k, 150 * k, bold = true, align = Paint.Align.CENTER)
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
            t(c, footer, w / 2f, h - 24 * k, 20 * k, align = Paint.Align.CENTER, maxW = w - 2 * m)
            return
        }

        // place + date
        val dateStr = Fmt.local(now / 1000, wx, "EEE d MMM")
        t(c, wx.place.name, m, y, 34 * k, bold = true, serif = true, maxW = w - 2 * m - (if (clock) 0f else 170 * k))
        if (!clock) t(c, dateStr, w - m, y, 28 * k, align = Paint.Align.RIGHT)
        y += 18 * k

        // current conditions
        val icon = 190 * k
        Icons.draw(c, wx.code, wx.isDay, m + icon / 2, y + icon / 2 + 4 * k, icon)
        val tx = m + icon + 24 * k
        t(c, Fmt.temp(wx.temp), tx, y + 128 * k, 132 * k, bold = true)
        t(c, Wmo.label(wx.code), tx, y + 176 * k, 34 * k, serif = true, maxW = w - tx - m)
        y += icon + 34 * k
        val details = listOfNotNull(
            "Feels ${Fmt.temp(wx.feels)}",
            if (wx.humidity >= 0) "Humidity ${wx.humidity}%" else null,
            "Wind ${Math.round(wx.wind)} ${wx.windUnit} ${Fmt.compass(wx.windDir)}".trim(),
        ).joinToString("  ·  ")
        t(c, details, m, y, 25 * k, maxW = w - 2 * m)
        wx.upcomingDays(now, 1).firstOrNull()?.let { d ->
            y += 36 * k
            val sun = if (d.sunrise > 0) "  ·  Sunrise ${Fmt.local(d.sunrise, wx, "HH:mm")}  ·  Sunset ${Fmt.local(d.sunset, wx, "HH:mm")}" else ""
            t(c, "High ${Fmt.temp(d.max)}  Low ${Fmt.temp(d.min)}$sun", m, y, 25 * k, maxW = w - 2 * m)
        }
        y += 22 * k
        c.drawRect(m, y, w - m, y + 3 * k, line)

        // hourly strip: 6 columns spread over the chosen number of hours
        val step = max(1, hoursN / 6)
        val hours = wx.upcomingHours(now, hoursN).filterIndexed { i, _ -> i % step == 0 }.take(6)
        if (hours.isNotEmpty()) {
            val colW = (w - 2 * m) / 6f
            hours.forEachIndexed { i, hr ->
                val cx = m + colW * (i + 0.5f)
                t(c, Fmt.local(hr.time, wx, "HH:mm"), cx, y + 42 * k, 23 * k, align = Paint.Align.CENTER)
                Icons.draw(c, hr.code, hr.isDay, cx, y + 88 * k, 64 * k)
                t(c, Fmt.temp(hr.temp), cx, y + 154 * k, 30 * k, bold = true, align = Paint.Align.CENTER)
                if (hr.pop > 0) t(c, "${hr.pop}%", cx, y + 184 * k, 21 * k, align = Paint.Align.CENTER)
            }
            y += 200 * k
            c.drawRect(m, y, w - m, y + 3 * k, line)
        } else {
            t(c, "Hourly forecast has run out; it refreshes when online.", m, y + 44 * k, 23 * k, maxW = w - 2 * m)
            y += 66 * k
        }

        // daily rows, as many as fit above the footer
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
        val updated = wx?.let { "Updated " + SimpleDateFormat("EEE HH:mm", Locale.US).format(Date(it.fetchedAt)) + "  ·  " } ?: ""
        Board.draw(
            Canvas(bmp), w, h, wx, now, WeatherStore.hours(ctx), WeatherStore.days(ctx),
            clock = false, footer = "${updated}Sleeping — press power to wake", place = WeatherStore.place(ctx),
        )
        return bmp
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
