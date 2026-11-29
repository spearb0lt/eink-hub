package io.github.spearb0lt.einkhub

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/** Board sections, drawn top to bottom in the user's order under the header. */
enum class Sec(val key: String, val title: String) {
    NOW("now", "Now"),
    DETAILS("details", "Details"),
    HOURLY("hourly", "Hourly"),
    PARTS("parts", "Rest of today"),
    DAILY("daily", "Days"),
}

/** Cells of the Details section. */
enum class Cell(val key: String, val title: String, val caption: String) {
    FEELS("feels", "Feels like", "FEELS LIKE"),
    HUMIDITY("humidity", "Humidity", "HUMIDITY"),
    WIND("wind", "Wind", "WIND"),
    UV("uv", "UV", "UV"),
    HIGH("high", "High", "HIGH"),
    LOW("low", "Low", "LOW"),
    SUNRISE("sunrise", "Sunrise", "SUNRISE"),
    SUNSET("sunset", "Sunset", "SUNSET"),
    RAIN_PCT("rainpct", "Rain chance", "RAIN TODAY"),
    RAIN_SUM("rainsum", "Rain total", "RAIN TOTAL"),
}

/** Values shown per hour. */
enum class HField(val key: String, val title: String, val short: String) {
    ICON("icon", "Icon", ""),
    TEMP("temp", "Temp", "TEMP"),
    FEELS("feels", "Feels like", "FEELS"),
    HUMIDITY("humidity", "Humidity", "HUM"),
    RAIN_PCT("rainpct", "Rain %", "RAIN"),
    RAIN_MM("rainmm", "Rain amount", "AMT"),
    WIND("wind", "Wind", "WIND"),
    UV("uv", "UV", "UV"),
    CLOUD("cloud", "Cloud", "CLOUD"),
}

/** Values shown per day. */
enum class DField(val key: String, val title: String) {
    ICON("icon", "Icon"),
    CONDITION("cond", "Condition"),
    HILO("hilo", "High / low"),
    RAIN_PCT("rainpct", "Rain %"),
    RAIN_MM("rainmm", "Rain amount"),
    WIND("wind", "Wind"),
    SUN("sun", "Sunrise/set"),
    UV("uv", "UV"),
}

enum class HStyle(val key: String, val title: String) {
    STRIP("strip", "Columns"),
    TABLE("table", "Table"),
    GRAPH("graph", "Graph"),
}

/**
 * Everything about how the sleep screen (or desk mode) board looks. Each profile is saved as one
 * JSON string in the weather prefs, so the two never affect each other.
 */
class Layout(
    val profile: String,
    var order: MutableList<Sec>,
    var enabled: MutableSet<Sec>,
    var align: Int,
    var condition: Boolean,
    var cells: MutableSet<Cell>,
    var hours: Int,
    var step: Int,
    var hstyle: HStyle,
    var hfields: MutableSet<HField>,
    var days: Int,
    var fromToday: Boolean,
    var dfields: MutableSet<DField>,
    var dark: Boolean,
    var showDate: Boolean,
    var footer: Boolean,
    /** Desk mode only: 0 off, 1 small, 2 large. */
    var clock: Int,
) {
    val isDesk get() = profile == DESK

    fun toJson(): JSONObject = JSONObject()
        .put("order", JSONArray(order.map { it.key }))
        .put("enabled", JSONArray(enabled.map { it.key }))
        .put("align", align).put("condition", condition)
        .put("cells", JSONArray(cells.map { it.key }))
        .put("hours", hours).put("step", step).put("hstyle", hstyle.key)
        .put("hfields", JSONArray(hfields.map { it.key }))
        .put("days", days).put("fromToday", fromToday)
        .put("dfields", JSONArray(dfields.map { it.key }))
        .put("dark", dark).put("showDate", showDate).put("footer", footer).put("clock", clock)

    fun save(ctx: Context) {
        WeatherStore.prefs(ctx).edit().putString("layout.$profile", toJson().toString()).apply()
    }

    /** Moves [s] one place up (-1) or down (+1) in the section order. */
    fun move(s: Sec, dir: Int) {
        val i = order.indexOf(s)
        val j = i + dir
        if (i < 0 || j !in order.indices) return
        order[i] = order[j]
        order[j] = s
    }

    companion object {
        const val SLEEP = "sleep"
        const val DESK = "desk"

        private fun <E> keys(a: JSONArray?, all: Array<E>, key: (E) -> String): List<E> {
            if (a == null) return emptyList()
            val ks = (0 until a.length()).map { a.optString(it) }
            return ks.mapNotNull { k -> all.firstOrNull { key(it) == k } }
        }

        fun load(ctx: Context, profile: String): Layout {
            val d = defaults(ctx, profile)
            val raw = WeatherStore.prefs(ctx).getString("layout.$profile", null) ?: return d
            return try {
                val o = JSONObject(raw)
                // sections missing from a saved order (added in a later version) go at the end
                val order = keys(o.optJSONArray("order"), Sec.values()) { it.key }.toMutableList()
                Sec.values().forEach { if (it !in order) order.add(it) }
                Layout(
                    profile = profile,
                    order = order,
                    enabled = keys(o.optJSONArray("enabled"), Sec.values()) { it.key }.toMutableSet(),
                    align = o.optInt("align", d.align),
                    condition = o.optBoolean("condition", d.condition),
                    cells = keys(o.optJSONArray("cells"), Cell.values()) { it.key }.toMutableSet(),
                    hours = o.optInt("hours", d.hours),
                    step = o.optInt("step", d.step),
                    hstyle = HStyle.values().firstOrNull { it.key == o.optString("hstyle") } ?: d.hstyle,
                    hfields = keys(o.optJSONArray("hfields"), HField.values()) { it.key }.toMutableSet(),
                    days = o.optInt("days", d.days),
                    fromToday = o.optBoolean("fromToday", d.fromToday),
                    dfields = keys(o.optJSONArray("dfields"), DField.values()) { it.key }.toMutableSet(),
                    dark = o.optBoolean("dark", d.dark),
                    showDate = o.optBoolean("showDate", d.showDate),
                    footer = o.optBoolean("footer", d.footer),
                    clock = o.optInt("clock", d.clock),
                )
            } catch (e: Exception) {
                d
            }
        }

        /**
         * Defaults. The sleep screen starts from the 1.3 settings (alignment, dark, shown
         * sections) so updating doesn't change what you already chose.
         */
        fun defaults(ctx: Context, profile: String): Layout {
            val p = WeatherStore.prefs(ctx)
            val desk = profile == DESK
            val enabled = mutableSetOf(Sec.NOW, Sec.DETAILS, Sec.HOURLY, Sec.DAILY)
            if (!desk) {
                if (!p.getBoolean("show_details", true)) enabled.remove(Sec.DETAILS)
                if (!p.getBoolean("show_hourly", true)) enabled.remove(Sec.HOURLY)
                if (!p.getBoolean("show_daily", true)) enabled.remove(Sec.DAILY)
            }
            return Layout(
                profile = profile,
                order = Sec.values().toMutableList(),
                enabled = enabled,
                align = if (desk) WeatherStore.ALIGN_CENTER else p.getInt("align", WeatherStore.ALIGN_CENTER),
                condition = true,
                cells = if (desk) mutableSetOf(Cell.FEELS, Cell.HUMIDITY, Cell.HIGH, Cell.LOW)
                else mutableSetOf(Cell.FEELS, Cell.HUMIDITY, Cell.WIND, Cell.UV, Cell.HIGH, Cell.LOW, Cell.SUNRISE, Cell.SUNSET),
                hours = 12,
                step = 2,
                hstyle = HStyle.STRIP,
                hfields = mutableSetOf(HField.ICON, HField.TEMP, HField.RAIN_PCT),
                days = if (desk) 3 else 5,
                fromToday = true,
                dfields = mutableSetOf(DField.ICON, DField.CONDITION, DField.HILO, DField.RAIN_PCT),
                dark = if (desk) false else p.getBoolean("dark", false),
                showDate = true,
                footer = true,
                clock = if (desk) 2 else 0,
            )
        }

        fun reset(ctx: Context, profile: String) {
            WeatherStore.prefs(ctx).edit().remove("layout.$profile").apply()
        }
    }
}
