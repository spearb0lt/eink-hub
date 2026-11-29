package io.github.spearb0lt.einkhub

import android.content.Context
import android.content.SharedPreferences
import android.os.Handler
import android.os.Looper
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.time.Instant
import java.time.ZoneOffset
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean

// Weather from Open-Meteo (free, no API key, no Google services). The last good response is kept
// in the app's private storage, so the Weather tab, desk mode and the sleep-screen image all keep
// showing the last fetched data while offline.

class Place(val name: String, val region: String, val lat: Double, val lon: Double) {
    val label get() = if (region.isBlank()) name else "$name, $region"

    fun toJson(): JSONObject = JSONObject().put("name", name).put("region", region).put("lat", lat).put("lon", lon)

    fun same(o: Place) = Math.abs(lat - o.lat) < 0.01 && Math.abs(lon - o.lon) < 0.01

    companion object {
        fun fromJson(o: JSONObject) = Place(o.optString("name"), o.optString("region"), o.optDouble("lat"), o.optDouble("lon"))
    }
}

/** The in-app Weather tab's look (the sleep screen and desk mode each have a [Layout]). */
class BoardStyle(val align: Int, val clock24: Boolean) {
    /** Clock times like sunrise. */
    val hm get() = if (clock24) "HH:mm" else "h:mm a"

    /** Hour labels in the hourly forecast. */
    val hourLabel get() = if (clock24) "HH:mm" else "h a"
}

/** One forecast hour. Missing values are NaN (numbers) or -1 (percentages). */
class Hour(
    val time: Long, val temp: Double, val pop: Int, val code: Int, val isDay: Boolean,
    val feels: Double = Double.NaN, val humidity: Int = -1, val precip: Double = Double.NaN,
    val wind: Double = Double.NaN, val uv: Double = Double.NaN, val cloud: Int = -1,
)

class DayW(
    val time: Long, val code: Int, val max: Double, val min: Double, val pop: Int,
    val sunrise: Long, val sunset: Long, val uv: Double,
    val precipSum: Double = Double.NaN, val windMax: Double = Double.NaN,
)

class Weather(
    /** Saved-data version (see WeatherSync.DATA_VERSION); older copies lack some hourly fields. */
    val version: Int,
    val place: Place,
    val fahrenheit: Boolean,
    /** When this copy was downloaded (ms). */
    val fetchedAt: Long,
    /** Seconds east of UTC at the place, so times show in the place's local time. */
    val offset: Int,
    val time: Long, val temp: Double, val feels: Double, val humidity: Int,
    val wind: Double, val windDir: Int, val code: Int, val isDay: Boolean, val precip: Double,
    val hours: List<Hour>, val days: List<DayW>,
) {
    val zone: ZoneOffset get() = ZoneOffset.ofTotalSeconds(offset)
    val tempUnit get() = if (fahrenheit) "°F" else "°C"
    val windUnit get() = if (fahrenheit) "mph" else "km/h"
    val precipUnit get() = if (fahrenheit) "in" else "mm"

    /** Hours from the current one onwards; older ones are dropped so a stale copy never shows past hours. */
    fun upcomingHours(now: Long, n: Int): List<Hour> = hours.filter { it.time + 3600 > now / 1000 }.take(n)

    /** Days from today (at the place) onwards. */
    fun upcomingDays(now: Long, n: Int): List<DayW> {
        val today = Instant.ofEpochMilli(now).atOffset(zone).toLocalDate()
        return days.filter { !Instant.ofEpochSecond(it.time).atOffset(zone).toLocalDate().isBefore(today) }.take(n)
    }
}

/** Settings and the offline copy. */
object WeatherStore {
    const val FILE = "weather.json"
    const val KEEP_OFF = 0
    const val KEEP_CHARGING = 1
    const val KEEP_ALWAYS = 2

    fun prefs(ctx: Context): SharedPreferences = ctx.getSharedPreferences("weather", Context.MODE_PRIVATE)

    fun place(ctx: Context): Place? = prefs(ctx).getString("place", null)?.let {
        runCatching { Place.fromJson(JSONObject(it)) }.getOrNull()
    }

    /** Selects a place and remembers it in the saved list (most recent first, at most 6). */
    fun setPlace(ctx: Context, p: Place) {
        val list = listOf(p) + saved(ctx).filterNot { it.same(p) }
        prefs(ctx).edit()
            .putString("place", p.toJson().toString())
            .putString("saved", JSONArray().apply { list.take(6).forEach { put(it.toJson()) } }.toString())
            .apply()
    }

    fun saved(ctx: Context): List<Place> = runCatching {
        val a = JSONArray(prefs(ctx).getString("saved", "[]"))
        (0 until a.length()).map { Place.fromJson(a.getJSONObject(it)) }
    }.getOrDefault(emptyList())

    fun forget(ctx: Context, p: Place) {
        val list = saved(ctx).filterNot { it.same(p) }
        prefs(ctx).edit().putString("saved", JSONArray().apply { list.forEach { put(it.toJson()) } }.toString()).apply()
    }

    const val ALIGN_LEFT = 0
    const val ALIGN_CENTER = 1
    const val ALIGN_RIGHT = 2

    /** How the board (Weather tab, desk mode, sleep screen) looks. */
    fun style(ctx: Context): BoardStyle {
        val p = prefs(ctx)
        return BoardStyle(align = p.getInt("align", ALIGN_CENTER), clock24 = clock24(ctx))
    }

    fun clock24(ctx: Context) = prefs(ctx).getBoolean("clock24", true)

    /**
     * Automatic refresh (on open, on reconnect, every 30 min on screen, hourly job). Off = only the
     * Refresh button fetches. Either way the app never switches Wi-Fi on; it only uses a network
     * that is already connected.
     */
    fun autoRefresh(ctx: Context) = prefs(ctx).getBoolean("auto", true)

    fun days(ctx: Context) = prefs(ctx).getInt("days", 7)
    fun hours(ctx: Context) = prefs(ctx).getInt("hours", 12)
    fun fahrenheit(ctx: Context) = prefs(ctx).getBoolean("fahrenheit", false)
    fun sleepImage(ctx: Context) = prefs(ctx).getBoolean("sleep_image", true)
    fun keepAwake(ctx: Context) = prefs(ctx).getInt("keep_awake", KEEP_OFF)

    fun set(ctx: Context, key: String, value: Any) {
        val e = prefs(ctx).edit()
        when (value) {
            is Int -> e.putInt(key, value)
            is Boolean -> e.putBoolean(key, value)
            else -> e.putString(key, value.toString())
        }
        e.apply()
    }

    /** The saved copy, or null if nothing was fetched yet (or it was for a different place/unit). */
    fun load(ctx: Context): Weather? = try {
        Store.read(ctx, FILE)?.let { WeatherParse.parse(JSONObject(it)) }
    } catch (e: Exception) {
        null
    }
}

object WeatherParse {
    private fun JSONArray?.doubles(i: Int) = if (this == null || i >= length() || isNull(i)) Double.NaN else optDouble(i)
    private fun JSONArray?.ints(i: Int) = if (this == null || i >= length() || isNull(i)) -1 else optInt(i)
    private fun JSONArray?.longs(i: Int) = if (this == null || i >= length() || isNull(i)) 0L else optLong(i)

    /** [saved] is {"place":…, "fahrenheit":…, "fetched":…, "api":<Open-Meteo response>}. */
    fun parse(saved: JSONObject): Weather {
        val api = saved.getJSONObject("api")
        val c = api.getJSONObject("current")
        val h = api.optJSONObject("hourly")
        val d = api.optJSONObject("daily")
        val ht = h?.optJSONArray("time")
        val dt = d?.optJSONArray("time")
        return Weather(
            version = saved.optInt("v", 1),
            place = Place.fromJson(saved.getJSONObject("place")),
            fahrenheit = saved.optBoolean("fahrenheit"),
            fetchedAt = saved.optLong("fetched"),
            offset = api.optInt("utc_offset_seconds"),
            time = c.optLong("time"),
            temp = c.optDouble("temperature_2m"),
            feels = c.optDouble("apparent_temperature"),
            humidity = c.optInt("relative_humidity_2m", -1),
            wind = c.optDouble("wind_speed_10m"),
            windDir = c.optInt("wind_direction_10m", -1),
            code = c.optInt("weather_code"),
            isDay = c.optInt("is_day", 1) == 1,
            precip = c.optDouble("precipitation", 0.0),
            hours = (0 until (ht?.length() ?: 0)).map { i ->
                Hour(
                    ht.longs(i), h!!.optJSONArray("temperature_2m").doubles(i),
                    h.optJSONArray("precipitation_probability").ints(i), h.optJSONArray("weather_code").ints(i),
                    h.optJSONArray("is_day").ints(i) != 0,
                    feels = h.optJSONArray("apparent_temperature").doubles(i),
                    humidity = h.optJSONArray("relative_humidity_2m").ints(i),
                    precip = h.optJSONArray("precipitation").doubles(i),
                    wind = h.optJSONArray("wind_speed_10m").doubles(i),
                    uv = h.optJSONArray("uv_index").doubles(i),
                    cloud = h.optJSONArray("cloud_cover").ints(i),
                )
            },
            days = (0 until (dt?.length() ?: 0)).map { i ->
                DayW(
                    dt.longs(i), d!!.optJSONArray("weather_code").ints(i),
                    d.optJSONArray("temperature_2m_max").doubles(i), d.optJSONArray("temperature_2m_min").doubles(i),
                    d.optJSONArray("precipitation_probability_max").ints(i),
                    d.optJSONArray("sunrise").longs(i), d.optJSONArray("sunset").longs(i),
                    d.optJSONArray("uv_index_max").doubles(i),
                    precipSum = d.optJSONArray("precipitation_sum").doubles(i),
                    windMax = d.optJSONArray("wind_speed_10m_max").doubles(i),
                )
            },
        )
    }
}

object WeatherSync {
    /** Set by the visible screen; always invoked on the main thread. */
    var listener: ((ok: Boolean) -> Unit)? = null

    private val running = AtomicBoolean(false)
    private val main = Handler(Looper.getMainLooper())
    val isRunning get() = running.get()

    fun startAsync(ctx: Context) {
        val app = ctx.applicationContext
        Thread { run(app) }.start()
    }

    /** Bumped when the request asks for new fields, so an older saved copy is refetched once. */
    const val DATA_VERSION = 2

    /** True if the saved copy is missing, older than [maxAgeMs], from an older app, or for another place/unit. */
    fun isStale(ctx: Context, maxAgeMs: Long): Boolean {
        val p = WeatherStore.place(ctx) ?: return false
        val w = WeatherStore.load(ctx) ?: return true
        if (w.version < DATA_VERSION) return true
        return !w.place.same(p) || w.fahrenheit != WeatherStore.fahrenheit(ctx) ||
            System.currentTimeMillis() - w.fetchedAt > maxAgeMs
    }

    /**
     * Blocking. Returns null when there is nothing to do (no place chosen) or a refresh is already
     * running. Always fetches 16 days and 72 hours, so a copy taken today still has future days and
     * hours to show after several offline days; the settings only choose how many are displayed.
     */
    fun run(ctx: Context): Boolean? {
        val place = WeatherStore.place(ctx) ?: return null
        if (!running.compareAndSet(false, true)) return null
        val p = WeatherStore.prefs(ctx)
        val f = WeatherStore.fahrenheit(ctx)
        val ok = try {
            val url = "https://api.open-meteo.com/v1/forecast" +
                "?latitude=${place.lat}&longitude=${place.lon}" +
                "&current=temperature_2m,relative_humidity_2m,apparent_temperature,is_day,precipitation,weather_code,wind_speed_10m,wind_direction_10m" +
                "&hourly=temperature_2m,apparent_temperature,relative_humidity_2m,precipitation_probability,precipitation," +
                "weather_code,wind_speed_10m,uv_index,cloud_cover,is_day" +
                "&daily=weather_code,temperature_2m_max,temperature_2m_min,precipitation_probability_max,precipitation_sum," +
                "wind_speed_10m_max,sunrise,sunset,uv_index_max" +
                "&timezone=auto&timeformat=unixtime&forecast_days=16&forecast_hours=72" +
                (if (f) "&temperature_unit=fahrenheit&wind_speed_unit=mph&precipitation_unit=inch" else "")
            val api = JSONObject(get(url))
            val saved = JSONObject().put("v", DATA_VERSION).put("place", place.toJson()).put("fahrenheit", f)
                .put("fetched", System.currentTimeMillis()).put("api", api)
            val w = WeatherParse.parse(saved) // validate before replacing the saved copy
            Store.write(ctx, WeatherStore.FILE, saved.toString())
            p.edit().putLong("ok", System.currentTimeMillis()).remove("err").apply()
            if (WeatherStore.sleepImage(ctx)) runCatching { SleepImage.write(ctx, w) }
                .onFailure { p.edit().putString("img_err", it.message ?: it.javaClass.simpleName).apply() }
                .onSuccess { p.edit().remove("img_err").apply() }
            true
        } catch (e: Exception) {
            p.edit().putLong("fail", System.currentTimeMillis()).putString("err", e.message ?: e.javaClass.simpleName).apply()
            false
        } finally {
            running.set(false)
        }
        main.post { listener?.invoke(ok) }
        return ok
    }

    /** City search via Open-Meteo's geocoding API. Blocking; call from a worker thread. */
    fun search(query: String): List<Place> {
        val q = URLEncoder.encode(query.trim(), "UTF-8")
        val o = JSONObject(get("https://geocoding-api.open-meteo.com/v1/search?name=$q&count=10&language=en&format=json"))
        val r = o.optJSONArray("results") ?: return emptyList()
        return (0 until r.length()).map { i ->
            val x = r.getJSONObject(i)
            val region = listOf(x.optString("admin1"), x.optString("country"))
                .filter { it.isNotBlank() }.distinct().joinToString(", ")
            Place(x.optString("name"), region, x.getDouble("latitude"), x.getDouble("longitude"))
        }
    }

    private fun get(url: String): String {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 15_000
        c.readTimeout = 30_000
        c.setRequestProperty("User-Agent", "eink-hub-android/1.2")
        try {
            val code = c.responseCode
            if (code != 200) throw IOException("HTTP $code from ${URL(url).host}")
            return c.inputStream.bufferedReader().use { it.readText() }
        } finally {
            c.disconnect()
        }
    }
}

/** WMO weather codes as used by Open-Meteo. */
object Wmo {
    enum class Icon { CLEAR, PARTLY, CLOUD, FOG, DRIZZLE, RAIN, SNOW, STORM }

    fun label(code: Int): String = when (code) {
        0 -> "Clear"
        1 -> "Mainly clear"
        2 -> "Partly cloudy"
        3 -> "Overcast"
        45, 48 -> "Fog"
        51 -> "Light drizzle"
        53 -> "Drizzle"
        55 -> "Heavy drizzle"
        56, 57 -> "Freezing drizzle"
        61 -> "Light rain"
        63 -> "Rain"
        65 -> "Heavy rain"
        66, 67 -> "Freezing rain"
        71 -> "Light snow"
        73 -> "Snow"
        75 -> "Heavy snow"
        77 -> "Snow grains"
        80 -> "Light showers"
        81 -> "Showers"
        82 -> "Heavy showers"
        85, 86 -> "Snow showers"
        95 -> "Thunderstorm"
        96, 99 -> "Thunderstorm, hail"
        else -> "—"
    }

    fun icon(code: Int): Icon = when (code) {
        0, 1 -> Icon.CLEAR
        2 -> Icon.PARTLY
        3 -> Icon.CLOUD
        45, 48 -> Icon.FOG
        51, 53, 55, 56, 57 -> Icon.DRIZZLE
        61, 63, 65, 66, 67, 80, 81, 82 -> Icon.RAIN
        71, 73, 75, 77, 85, 86 -> Icon.SNOW
        95, 96, 99 -> Icon.STORM
        else -> Icon.CLOUD
    }
}

object Fmt {
    fun temp(v: Double) = if (v.isNaN()) "–" else "${Math.round(v)}°"
    fun pct(v: Int) = if (v < 0) "–" else "$v%"
    fun num(v: Double) = if (v.isNaN()) "–" else Math.round(v).toString()

    /** Rain amounts: one decimal below 10, whole numbers above. */
    fun amount(v: Double) = when {
        v.isNaN() -> "–"
        v == 0.0 -> "0"
        v < 10 -> String.format(Locale.US, "%.1f", v)
        else -> Math.round(v).toString()
    }

    fun compass(deg: Int): String {
        if (deg < 0) return ""
        val names = arrayOf("N", "NE", "E", "SE", "S", "SW", "W", "NW")
        return names[((deg + 22) % 360) / 45]
    }

    fun local(epochSec: Long, w: Weather, pattern: String): String =
        java.time.format.DateTimeFormatter.ofPattern(pattern, Locale.US)
            .format(Instant.ofEpochSecond(epochSec).atOffset(w.zone))
}
