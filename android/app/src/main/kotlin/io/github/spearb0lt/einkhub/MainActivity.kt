package io.github.spearb0lt.einkhub

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.ConnectivityManager
import android.net.Network
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.os.Handler
import android.os.Looper
import android.content.ComponentName
import android.text.InputType
import android.text.TextUtils
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * One screen, four tabs (Weather, GitHub, Hacker News, News) and a detail page for a story,
 * article or settings. Always renders the saved copy first, then refreshes in the background when
 * online, so it works the same with Wi-Fi off: you see the last data that was fetched, with its
 * age in the status line.
 */
class MainActivity : Activity() {
    private lateinit var status: TextView
    private lateinit var scroll: ScrollView
    private lateinit var content: LinearLayout
    private val tabs = ArrayList<TextView>()

    private var hub: Hub? = null
    private var wx: Weather? = null
    private var tab = 0
    private var inDetail = false
    private val tabScroll = IntArray(4)
    private val handler = Handler(Looper.getMainLooper())
    private val dp get() = resources.displayMetrics.density

    /** While the app is on screen, refresh every 30 minutes (like the web dashboard did). */
    private val tick = object : Runnable {
        override fun run() {
            refresh(force = false)
            handler.postDelayed(this, 30 * 60 * 1000L)
        }
    }

    /**
     * After the reader wakes, Wi-Fi reconnects a few seconds after this screen is already showing.
     * Refresh the moment a network comes up instead of waiting for the next 30-minute tick.
     */
    private val netCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            handler.postDelayed({ refresh(force = false) }, 1500)
        }

        override fun onLost(network: Network) {
            handler.postDelayed({ updateStatus() }, 500)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // "tab4": tab indexes changed when Weather became the first tab
        tab = getPreferences(MODE_PRIVATE).getInt("tab4", 0).coerceIn(0, 3)
        buildChrome()
        RefreshJob.schedule(this)
        hub = Store.load(this)
        wx = WeatherStore.load(this)
        renderList()
    }

    override fun onResume() {
        super.onResume()
        Sync.listener = ::onSynced
        WeatherSync.listener = ::onWeather
        // the background job may have saved newer data while we were paused
        val saved = Store.load(this)
        if (saved != null && changed(saved)) {
            hub = saved
            if (!inDetail) renderList(keepScroll = true)
        }
        val w = WeatherStore.load(this)
        if (w?.fetchedAt != wx?.fetchedAt) {
            wx = w
            if (!inDetail && tab == 0) renderList(keepScroll = true)
        }
        updateStatus()
        handler.post(tick)
        runCatching { getSystemService(ConnectivityManager::class.java)?.registerDefaultNetworkCallback(netCallback) }
    }

    override fun onPause() {
        super.onPause()
        Sync.listener = null
        WeatherSync.listener = null
        handler.removeCallbacksAndMessages(null)
        runCatching { getSystemService(ConnectivityManager::class.java)?.unregisterNetworkCallback(netCallback) }
        getPreferences(MODE_PRIVATE).edit().putInt("tab4", tab).apply()
    }

    private fun changed(h: Hub): Boolean {
        val cur = hub ?: return true
        return h.builtEpoch != cur.builtEpoch || h.github?.liveAt != cur.github?.liveAt
    }

    // ------------------------------------------------------------------ refresh

    private fun refresh(force: Boolean) {
        if (!Sync.isOnline(this)) {
            updateStatus()
            if (force) toast("Offline. Showing the saved copy; it refreshes when Wi-Fi is on.")
            return
        }
        var started = false
        // weather: on open, on reconnect, every 30 min on screen, and on Refresh
        if (WeatherStore.place(this) != null && (force || (WeatherStore.autoRefresh(this) && WeatherSync.isStale(this, 15 * 60 * 1000L)))) {
            if (!WeatherSync.isRunning) WeatherSync.startAsync(this)
            started = true
        }
        val last = Store.prefs(this).getLong("ok", 0)
        if (force || System.currentTimeMillis() - last >= 15 * 60 * 1000L) {
            if (!Sync.isRunning) Sync.startAsync(this)
            started = true
        }
        updateStatus(syncing = started)
    }

    private fun onWeather(ok: Boolean) {
        if (ok) {
            wx = WeatherStore.load(this)
            if (!inDetail && tab == 0) renderList(keepScroll = true)
        }
        updateStatus()
    }

    private fun onSynced(ok: Boolean) {
        if (ok) {
            val saved = Store.load(this)
            if (saved != null && changed(saved)) {
                hub = saved
                if (!inDetail) renderList(keepScroll = true)
            }
        }
        updateStatus()
    }

    private fun updateStatus(syncing: Boolean = false) {
        if (tab == 0) {
            weatherStatus()
            return
        }
        val p = Store.prefs(this)
        val ok = p.getLong("ok", 0)
        val fail = p.getLong("fail", 0)
        val h = hub
        val s = StringBuilder()
        if (h == null) s.append("No saved data yet") else s.append("Built ${clock(h.builtEpoch * 1000)} ${h.tzLabel}")
        if (ok > 0) s.append(" · fetched ${clock(ok)} (${ago(ok)})")
        when {
            syncing -> s.append(" · refreshing…")
            !Sync.isOnline(this) -> s.append(if (h == null) " · offline" else " · offline, showing saved copy")
            fail > ok -> s.append(" · last refresh failed: ").append(p.getString("err", "?"))
        }
        status.text = s
    }

    private fun weatherStatus() {
        val p = WeatherStore.prefs(this)
        val ok = p.getLong("ok", 0)
        val fail = p.getLong("fail", 0)
        val w = wx
        val s = StringBuilder()
        if (WeatherStore.place(this) == null) s.append("No location chosen yet")
        else if (w == null) s.append("No weather saved yet")
        else s.append("Weather fetched ${clock(w.fetchedAt)} (${ago(w.fetchedAt)})")
        when {
            WeatherSync.isRunning -> s.append(" · refreshing…")
            !Sync.isOnline(this) -> s.append(if (w == null) " · offline" else " · offline, showing saved copy")
            fail > ok -> s.append(" · last refresh failed: ").append(p.getString("err", "?"))
        }
        status.text = s
    }

    // ------------------------------------------------------------------ chrome

    private fun buildChrome() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.WHITE)
            setPadding(px(10), px(6), px(10), px(4))
        }

        val top = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        top.addView(tv("E-ink Hub", 21f, bold = true, serif = true), LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        top.addView(button("Paper") { openPaper() }, LinearLayout.LayoutParams(WRAP_CONTENT, px(40)).apply { marginEnd = px(6) })
        top.addView(button("Refresh") { refresh(force = true) }, LinearLayout.LayoutParams(WRAP_CONTENT, px(40)))
        root.addView(top)

        status = tv("", 12.5f).apply { setPadding(0, px(3), 0, px(5)) }
        root.addView(status)

        val tabRow = LinearLayout(this)
        listOf("Weather", "GitHub", "HN", "News").forEachIndexed { i, name ->
            val t = tv(name, 15f, bold = true).apply {
                gravity = Gravity.CENTER
                setOnClickListener { selectTab(i) }
            }
            tabs.add(t)
            tabRow.addView(t, LinearLayout.LayoutParams(0, px(42), 1f).apply { if (i > 0) marginStart = px(-2) })
        }
        root.addView(tabRow)

        scroll = ScrollView(this).apply {
            overScrollMode = View.OVER_SCROLL_NEVER
            isVerticalFadingEdgeEnabled = false
            isSmoothScrollingEnabled = false
            isScrollbarFadingEnabled = false
        }
        content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(px(2), px(4), px(2), px(16))
        }
        scroll.addView(content)
        root.addView(scroll, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))

        // paging instead of dragging: one clean e-ink refresh per screenful
        val pager = LinearLayout(this).apply { setPadding(0, px(4), 0, 0) }
        pager.addView(button("▲  Page up") { page(-1) }, LinearLayout.LayoutParams(0, px(44), 1f).apply { marginEnd = px(6) })
        pager.addView(button("▼  Page down") { page(1) }, LinearLayout.LayoutParams(0, px(44), 1f))
        root.addView(pager)

        setContentView(root)
        styleTabs()
    }

    private fun styleTabs() {
        tabs.forEachIndexed { i, t ->
            val on = i == tab && !inDetail
            t.background = box(if (on) Color.BLACK else Color.WHITE)
            t.setTextColor(if (on) Color.WHITE else Color.BLACK)
        }
    }

    private fun selectTab(i: Int) {
        if (!inDetail) tabScroll[tab] = scroll.scrollY
        tab = i
        inDetail = false
        renderList(keepScroll = true)
        updateStatus()
    }

    private fun page(dir: Int) {
        val step = scroll.height - px(36)
        scroll.scrollTo(0, (scroll.scrollY + dir * step).coerceAtLeast(0))
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.action == KeyEvent.ACTION_DOWN) {
            when (event.keyCode) {
                KeyEvent.KEYCODE_PAGE_DOWN, KeyEvent.KEYCODE_DPAD_DOWN -> { page(1); return true }
                KeyEvent.KEYCODE_PAGE_UP, KeyEvent.KEYCODE_DPAD_UP -> { page(-1); return true }
            }
        }
        return super.dispatchKeyEvent(event)
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (inDetail) {
            inDetail = false
            renderList(keepScroll = true)
        } else {
            @Suppress("DEPRECATION")
            super.onBackPressed()
        }
    }

    // ------------------------------------------------------------------ list pages

    private fun renderList(keepScroll: Boolean = false) {
        content.removeAllViews()
        styleTabs()
        val h = hub
        if (tab == 0) {
            renderWeather()
        } else if (h == null) {
            add(tv("Nothing saved yet.", 18f, bold = true, serif = true), top = 24)
            add(tv("Turn on Wi-Fi and tap Refresh. After the first download everything here stays readable offline.", 15f), top = 8)
        } else when (tab) {
            1 -> renderGitHub(h)
            2 -> renderHn(h)
            else -> renderNews(h)
        }
        val y = if (keepScroll) tabScroll[tab] else 0
        scroll.post { scroll.scrollTo(0, y) }
    }

    private fun renderGitHub(h: Hub) {
        val g = h.github
        if (g == null) {
            add(tv("GitHub stats were unavailable in the last build.", 15f), top = 16)
            return
        }
        add(tv("@${g.login}", 19f, bold = true, serif = true).link(g.url), top = 4)
        val tiles = listOf(
            g.stars to "Stars", g.forks to "Forks", g.commitsYear to "Commits 1y",
            g.contribYear to "Contribs 1y", g.followers to "Followers", g.repoCount to "Public repos",
        )
        tiles.chunked(3).forEach { row ->
            val line = LinearLayout(this)
            row.forEachIndexed { i, (v, label) ->
                val tile = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    gravity = Gravity.CENTER
                    background = box(Color.WHITE)
                    setPadding(0, px(5), 0, px(5))
                    addView(tv(v.toString(), 25f, bold = true).apply { gravity = Gravity.CENTER })
                    addView(tv(label.uppercase(Locale.US), 11f).apply { gravity = Gravity.CENTER })
                }
                line.addView(tile, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { if (i > 0) marginStart = px(6) })
            }
            add(line, top = 6)
        }
        val priv = if (g.privateYear > 0) " (+${g.privateYear} private)" else ""
        val live = if (g.liveAt > 0) "Stars, forks and followers live as of ${clock(g.liveAt)}." else "Counts as of the build."
        add(tv("Streak ${g.streak} d · longest ${g.longest} d · last year ${g.prsYear} PRs, ${g.issuesYear} issues$priv. $live", 13f), top = 6)

        heading("Contributions")
        add(HeatmapView(this, g.weeks) { d ->
            toast("${d.date}: ${d.count} contribution${if (d.count == 1) "" else "s"}")
        }, top = 2)
        add(tv("Tap a square for its date and count.", 12f), top = 2)

        heading("Repos · recently pushed")
        for (r in g.repos) {
            val box = vbox()
            box.addView(tv(r.name + if (r.archived) "  (archived)" else "", 17f, bold = true))
            box.addView(tv("★ ${r.stars}   forks ${r.forks}   issues ${r.issues}   PRs ${r.prs}   CI ${r.ci}", 14f))
            val meta = listOf(r.lang.ifEmpty { "—" }, "${r.commits} commits", r.pushed?.let { "pushed ${ago(it * 1000)}" })
            box.addView(tv(meta.filterNotNull().joinToString(" · "), 13f))
            if (r.desc.isNotBlank()) box.addView(tv(r.desc, 13f, serif = true).apply { maxLines = 2; ellipsize = TextUtils.TruncateAt.END })
            add(box.link(r.url))
            add(rule(1))
        }
    }

    private fun renderHn(h: Hub) {
        heading("Hacker News · top ${h.hn.size}")
        h.hn.forEachIndexed { i, s ->
            val box = vbox()
            box.addView(tv("${i + 1}. ${s.title}", 18f, serif = true))
            box.addView(tv(hnMeta(s), 13f))
            box.setOnClickListener { openStory(s) }
            add(box)
            add(rule(1))
        }
    }

    private fun renderNews(h: Hub) {
        for (sec in h.sections) {
            if (sec.feeds.all { it.items.isEmpty() }) continue
            heading(sec.name)
            for (f in sec.feeds) {
                if (f.items.isEmpty()) continue
                add(tv(f.title, 14f, bold = true), top = 8)
                for (item in f.items) {
                    val box = vbox()
                    box.addView(tv(item.title, 17f, serif = true))
                    item.ts?.let { box.addView(tv(ago(it * 1000), 12.5f)) }
                    box.setOnClickListener { openItem(f.title, item) }
                    add(box)
                    add(rule(1))
                }
            }
        }
        if (h.errors.isNotEmpty()) add(tv("Feeds that failed in the last build: " + h.errors.joinToString("; "), 12f), top = 12)
    }

    // ------------------------------------------------------------------ weather

    private fun renderWeather() {
        val place = WeatherStore.place(this)
        if (place == null) {
            add(tv("Weather", 20f, bold = true, serif = true), top = 10)
            add(tv("Choose a location to start. Forecasts come from Open-Meteo (no account or key) and stay readable offline. " +
                "After each refresh the app can also draw the weather onto the BOOX sleep screen.", 15f), top = 6)
            add(button("Choose location") { openPlaceSearch() }, top = 14, h = px(46))
            return
        }
        val head = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        head.addView(tv(place.label, 17f, bold = true, serif = true).apply { maxLines = 2; ellipsize = TextUtils.TruncateAt.END },
            LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        head.addView(button("Desk") { startActivity(Intent(this, DeskActivity::class.java)) },
            LinearLayout.LayoutParams(WRAP_CONTENT, px(40)).apply { marginStart = px(6) })
        head.addView(button("Settings") { openWeatherSettings() },
            LinearLayout.LayoutParams(WRAP_CONTENT, px(40)).apply { marginStart = px(6) })
        add(head, top = 4)

        val w = wx
        if (w == null || !w.place.same(place)) {
            val msg = if (Sync.isOnline(this)) "Fetching weather… (tap Refresh if nothing appears)"
            else "No weather saved for this place yet. Turn on Wi-Fi and tap Refresh."
            add(tv(msg, 15f), top = 14)
            if (!Sync.isOnline(this)) add(button("Wi-Fi settings") { openWifiSettings() }, top = 10, h = px(44))
            return
        }
        val now = System.currentTimeMillis()
        val st = WeatherStore.style(this)

        // big icon + temperature as one block: left, centre or right (Settings > Look)
        val cur = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL or when (st.align) {
                WeatherStore.ALIGN_LEFT -> Gravity.START
                WeatherStore.ALIGN_RIGHT -> Gravity.END
                else -> Gravity.CENTER_HORIZONTAL
            }
        }
        cur.addView(IconView(this, w.code, w.isDay, px(104)))
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(px(14), 0, 0, 0) }
        col.addView(tv(Fmt.temp(w.temp) + w.tempUnit.drop(1), 46f, bold = true))
        col.addView(tv(Wmo.label(w.code), 19f, serif = true))
        cur.addView(col, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
        add(cur, top = 8)

        val today = w.upcomingDays(now, 1).firstOrNull()
        add(statRow(listOfNotNull(
            "FEELS LIKE" to Fmt.temp(w.feels),
            if (w.humidity >= 0) "HUMIDITY" to "${w.humidity}%" else null,
            "WIND" to "${Math.round(w.wind)} ${w.windUnit} ${Fmt.compass(w.windDir)}".trim(),
            today?.uv?.takeIf { !it.isNaN() }?.let { "UV" to Math.round(it).toString() },
        )), top = 12)
        if (today != null) add(statRow(listOfNotNull(
            "HIGH" to Fmt.temp(today.max),
            "LOW" to Fmt.temp(today.min),
            if (today.sunrise > 0) "SUNRISE" to Fmt.local(today.sunrise, w, st.hm) else null,
            if (today.sunset > 0) "SUNSET" to Fmt.local(today.sunset, w, st.hm) else null,
        )), top = 10)
        val rain = if (w.precip > 0) " · ${w.precip} ${if (w.fahrenheit) "in" else "mm"} rain now" else ""
        add(tv("Conditions as of ${Fmt.local(w.time, w, st.hm)} local time$rain.", 12.5f).apply { gravity = Gravity.CENTER }, top = 10)

        val hours = w.upcomingHours(now, WeatherStore.hours(this))
        heading("Next ${WeatherStore.hours(this)} hours")
        if (hours.isEmpty()) add(tv("The saved hourly forecast has run out. It refreshes when Wi-Fi is on.", 14f), top = 4)
        hours.chunked(6).forEach { row ->
            val line = LinearLayout(this)
            for (i in 0 until 6) {
                val cell = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL }
                row.getOrNull(i)?.let { hr ->
                    cell.addView(tv(Fmt.local(hr.time, w, st.hourLabel), 12.5f).apply { gravity = Gravity.CENTER })
                    cell.addView(IconView(this, hr.code, hr.isDay, px(38)))
                    cell.addView(tv(Fmt.temp(hr.temp), 16f, bold = true).apply { gravity = Gravity.CENTER })
                    cell.addView(tv(if (hr.pop > 0) "${hr.pop}%" else " ", 12f).apply { gravity = Gravity.CENTER })
                }
                line.addView(cell, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
            }
            add(line, top = 6)
        }

        val days = w.upcomingDays(now, WeatherStore.days(this))
        heading("Next ${days.size} days")
        if (days.isEmpty()) add(tv("The saved daily forecast has run out. It refreshes when Wi-Fi is on.", 14f), top = 4)
        for (d in days) {
            val row = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL; minimumHeight = px(46) }
            row.addView(tv(Fmt.local(d.time, w, "EEE d"), 15f, bold = true), LinearLayout.LayoutParams(px(64), WRAP_CONTENT))
            row.addView(IconView(this, d.code, true, px(34)))
            row.addView(tv(Wmo.label(d.code), 14f, serif = true).apply { setPadding(px(8), 0, 0, 0); maxLines = 1; ellipsize = TextUtils.TruncateAt.END },
                LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
            row.addView(tv("${Fmt.temp(d.max)} / ${Fmt.temp(d.min)}", 15f, bold = true))
            row.addView(tv(if (d.pop > 0) "${d.pop}%" else "", 12.5f).apply { gravity = Gravity.END },
                LinearLayout.LayoutParams(px(44), WRAP_CONTENT))
            add(row)
            add(rule(1))
        }
        add(tv("Weather data by Open-Meteo.com (CC BY 4.0).", 11.5f), top = 10)
    }

    private fun openWeatherSettings(keep: Boolean = false): Unit = showDetail(keep) {
        val place = WeatherStore.place(this)
        add(tv("Weather settings", 21f, bold = true, serif = true), top = 10)

        heading("Location")
        add(tv(place?.label ?: "None chosen", 16f, bold = true), top = 2)
        add(button("Search for a place") { openPlaceSearch() }, top = 8, h = px(44))
        val saved = WeatherStore.saved(this).filterNot { place != null && it.same(place) }
        if (saved.isNotEmpty()) {
            add(tv("Saved places (tap to switch)", 13f), top = 12)
            for (p in saved) {
                val row = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL; minimumHeight = px(44) }
                row.addView(tv(p.label, 16f, serif = true).apply { setOnClickListener { usePlace(p) } },
                    LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
                row.addView(button("Forget") { WeatherStore.forget(this, p); openWeatherSettings(keep = true) },
                    LinearLayout.LayoutParams(WRAP_CONTENT, px(36)))
                add(row)
                add(rule(1))
            }
        }

        heading("Forecast")
        add(tv("Days to show", 14f, bold = true), top = 2)
        add(choices(listOf(3, 5, 7, 10, 14).map { it.toString() to it }, WeatherStore.days(this)) {
            WeatherStore.set(this, "days", it); redrawSleepImage(); openWeatherSettings(keep = true)
        }, top = 4)
        add(tv("Hours to show", 14f, bold = true), top = 10)
        add(choices(listOf(6, 12, 24, 48).map { it.toString() to it }, WeatherStore.hours(this)) {
            WeatherStore.set(this, "hours", it); redrawSleepImage(); openWeatherSettings(keep = true)
        }, top = 4)
        add(tv("Units", 14f, bold = true), top = 10)
        add(choices(listOf("°C, km/h" to 0, "°F, mph" to 1), if (WeatherStore.fahrenheit(this)) 1 else 0) {
            WeatherStore.set(this, "fahrenheit", it == 1)
            // the saved copy keeps showing in its own units until the next successful fetch
            if (Sync.isOnline(this)) refresh(force = true) else toast("Offline. New units apply at the next refresh.")
            openWeatherSettings(keep = true)
        }, top = 4)
        add(tv("All 16 days and 72 hours are saved on each refresh, so the forecast keeps going for days without Wi-Fi.", 12.5f), top = 6)

        heading("Look")
        add(tv("Big temperature", 14f, bold = true), top = 2)
        add(choices(listOf("Left" to WeatherStore.ALIGN_LEFT, "Centre" to WeatherStore.ALIGN_CENTER, "Right" to WeatherStore.ALIGN_RIGHT),
            WeatherStore.style(this).align) {
            WeatherStore.set(this, "align", it); redrawSleepImage(); openWeatherSettings(keep = true)
        }, top = 4)
        add(tv("Show on sleep screen and desk (tap to toggle)", 14f, bold = true), top = 10)
        add(toggles(listOf("Details" to "show_details", "Hourly" to "show_hourly", "Daily" to "show_daily")), top = 4)
        add(tv("Hiding a section leaves room for more forecast days.", 12.5f), top = 4)
        add(tv("Clock", 14f, bold = true), top = 10)
        add(choices(listOf("24-hour" to 1, "12-hour" to 0), if (WeatherStore.style(this).clock24) 1 else 0) {
            WeatherStore.set(this, "clock24", it == 1); redrawSleepImage(); openWeatherSettings(keep = true)
        }, top = 4)
        add(tv("Sleep screen and desk colours", 14f, bold = true), top = 10)
        add(choices(listOf("Light" to 0, "Dark" to 1), if (WeatherStore.style(this).dark) 1 else 0) {
            WeatherStore.set(this, "dark", it == 1); redrawSleepImage(); openWeatherSettings(keep = true)
        }, top = 4)

        heading("Updates")
        add(choices(listOf("Automatic" to 1, "Only on Refresh" to 0), if (WeatherStore.autoRefresh(this)) 1 else 0) {
            WeatherStore.set(this, "auto", it == 1); openWeatherSettings(keep = true)
        }, top = 2)
        add(tv("Automatic fetches on open, when Wi-Fi reconnects, every 30 minutes on screen and hourly in the background, " +
            "but only over a connection that is already on. The app never switches Wi-Fi on by itself; " +
            "use the button below or the BOOX quick settings when you want it.", 12.5f), top = 6)
        add(button("Wi-Fi settings") { openWifiSettings() }, top = 8, h = px(44))

        heading("Sleep screen")
        val on = WeatherStore.sleepImage(this)
        add(choices(listOf("On" to 1, "Off" to 0), if (on) 1 else 0) {
            WeatherStore.set(this, "sleep_image", it == 1)
            if (it == 1) redrawSleepImage()
            openWeatherSettings(keep = true)
        }, top = 2)
        val wp = WeatherStore.prefs(this)
        val path = wp.getString("img_path", null)
        val info = StringBuilder("After every weather refresh the app redraws ${SleepImage.NAME} in Pictures. ")
            .append("Pick it once in BOOX Wallpaper Settings › Lock-screen Screensaver and the reader shows the latest weather whenever it sleeps.")
        if (path != null) info.append("\n\nLast written ${ago(wp.getLong("img_at", 0))}: $path")
        wp.getString("img_err", null)?.let { info.append("\n\nLast write failed: $it") }
        add(tv(info, 13.5f), top = 6)
        val row = LinearLayout(this)
        row.addView(button("Redraw now") { redrawSleepImage(toastWhenDone = true) },
            LinearLayout.LayoutParams(0, px(44), 1f).apply { marginEnd = px(6) })
        row.addView(button("BOOX wallpapers") { openBooxWallpapers() }, LinearLayout.LayoutParams(0, px(44), 1f))
        add(row, top = 8)

        heading("Desk mode")
        add(tv("Keep the reader awake while Desk mode is open", 14f, bold = true), top = 2)
        add(choices(listOf("Off" to WeatherStore.KEEP_OFF, "While charging" to WeatherStore.KEEP_CHARGING, "Always" to WeatherStore.KEEP_ALWAYS),
            WeatherStore.keepAwake(this)) {
            WeatherStore.set(this, "keep_awake", it); openWeatherSettings(keep = true)
        }, top = 4)
        add(tv("Off follows the reader's own sleep timeout. Desk mode redraws the clock each minute and the weather every 30 minutes.", 12.5f), top = 6)
        add(button("Open Desk mode") { startActivity(Intent(this, DeskActivity::class.java)) }, top = 10, h = px(44))
    }

    private fun openPlaceSearch(): Unit = showDetail {
        add(tv("Find a place", 21f, bold = true, serif = true), top = 10)
        add(tv("Type a city, town or area, then Search. Needs Wi-Fi.", 13.5f), top = 4)
        val input = EditText(this).apply {
            setSingleLine()
            textSize = 18f
            setTextColor(Color.BLACK)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_WORDS
            imeOptions = EditorInfo.IME_ACTION_SEARCH
            background = box(Color.WHITE)
            setPadding(px(10), px(8), px(10), px(8))
        }
        val results = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val go = {
            val q = input.text.toString().trim()
            if (q.length >= 2) {
                getSystemService(InputMethodManager::class.java)?.hideSoftInputFromWindow(input.windowToken, 0)
                searchPlaces(q, results)
            }
        }
        input.setOnEditorActionListener { _, id, _ -> if (id == EditorInfo.IME_ACTION_SEARCH) { go(); true } else false }
        add(input, top = 10)
        add(button("Search") { go() }, top = 8, h = px(44))
        add(results, top = 6)
        input.requestFocus()
    }

    private fun searchPlaces(q: String, into: LinearLayout) {
        into.removeAllViews()
        if (!Sync.isOnline(this)) {
            into.addView(tv("Offline. Turn on Wi-Fi to search.", 15f))
            return
        }
        into.addView(tv("Searching…", 15f))
        Thread {
            val r = runCatching { WeatherSync.search(q) }
            handler.post {
                into.removeAllViews()
                r.onFailure { into.addView(tv("Search failed: ${it.message}", 15f)) }
                r.onSuccess { list ->
                    if (list.isEmpty()) into.addView(tv("No places found for “$q”.", 15f))
                    for (p in list) {
                        val row = vbox()
                        row.addView(tv(p.name, 17f, bold = true, serif = true))
                        row.addView(tv(p.region.ifBlank { "%.2f, %.2f".format(Locale.US, p.lat, p.lon) }, 13f))
                        row.setOnClickListener { usePlace(p) }
                        into.addView(row)
                        into.addView(View(this).apply { setBackgroundColor(Color.BLACK) }, LinearLayout.LayoutParams(MATCH_PARENT, px(1)))
                    }
                }
            }
        }.start()
    }

    private fun usePlace(p: Place) {
        WeatherStore.setPlace(this, p)
        wx = WeatherStore.load(this)?.takeIf { it.place.same(p) }
        tab = 0
        inDetail = false
        renderList()
        refresh(force = true)
    }

    /** Re-renders the sleep-screen image from the saved copy (no network needed). */
    private fun redrawSleepImage(toastWhenDone: Boolean = false) {
        if (!WeatherStore.sleepImage(this)) return
        val app = applicationContext
        Thread {
            val r = runCatching { SleepImage.write(app, WeatherStore.load(app)) }
            r.onFailure { WeatherStore.prefs(app).edit().putString("img_err", it.message ?: it.javaClass.simpleName).apply() }
            r.onSuccess { WeatherStore.prefs(app).edit().remove("img_err").apply() }
            if (toastWhenDone) handler.post {
                toast(r.fold({ "Sleep screen updated: $it" }, { "Failed: ${it.message}" }))
            }
        }.start()
    }

    private fun openBooxWallpapers() {
        val explicit = Intent().setComponent(ComponentName("com.onyx", "com.onyx.common.screen.ui.WallpaperActivity"))
        try {
            startActivity(explicit)
        } catch (e: Exception) {
            try {
                startActivity(Intent(Intent.ACTION_SET_WALLPAPER))
            } catch (e2: Exception) {
                toast("Couldn't open the wallpaper settings on this device")
            }
        }
    }

    /** Captioned value cells side by side (the Weather tab's details). */
    private fun statRow(cells: List<Pair<String, String>>): View {
        val row = LinearLayout(this)
        for ((label, value) in cells) {
            val cell = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL }
            cell.addView(tv(label, 10.5f).apply { gravity = Gravity.CENTER; letterSpacing = 0.08f; setTextColor(0xFF4A4A4A.toInt()) })
            cell.addView(tv(value, 17f, bold = true).apply { gravity = Gravity.CENTER; maxLines = 1; ellipsize = TextUtils.TruncateAt.END })
            row.addView(cell, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        }
        return row
    }

    /** Independent on/off buttons for boolean settings; "on" is drawn inverted. */
    private fun toggles(opts: List<Pair<String, String>>): View {
        val row = LinearLayout(this)
        val p = WeatherStore.prefs(this)
        opts.forEachIndexed { i, (label, key) ->
            val on = p.getBoolean(key, true)
            val b = button(label) {
                WeatherStore.set(this, key, !on); redrawSleepImage(); openWeatherSettings(keep = true)
            }.apply {
                background = box(if (on) Color.BLACK else Color.WHITE)
                setTextColor(if (on) Color.WHITE else Color.BLACK)
            }
            row.addView(b, LinearLayout.LayoutParams(0, px(42), 1f).apply { if (i > 0) marginStart = px(6) })
        }
        return row
    }

    /** Opens Android's Wi-Fi panel/settings so you switch Wi-Fi on yourself. */
    private fun openWifiSettings() {
        val panel = if (Build.VERSION.SDK_INT >= 29) Intent(Settings.Panel.ACTION_WIFI) else null
        for (i in listOfNotNull(panel, Intent(Settings.ACTION_WIFI_SETTINGS))) {
            try {
                startActivity(i)
                return
            } catch (e: Exception) {
                // try the next one
            }
        }
        toast("Couldn't open Wi-Fi settings")
    }

    /** A row of toggle buttons; the selected one is drawn inverted. */
    private fun choices(opts: List<Pair<String, Int>>, selected: Int, onPick: (Int) -> Unit): View {
        val row = LinearLayout(this)
        opts.forEachIndexed { i, (label, value) ->
            val on = value == selected
            val b = button(label) { if (!on) onPick(value) }.apply {
                background = box(if (on) Color.BLACK else Color.WHITE)
                setTextColor(if (on) Color.WHITE else Color.BLACK)
                setPadding(px(4), 0, px(4), 0)
            }
            row.addView(b, LinearLayout.LayoutParams(0, px(42), 1f).apply { if (i > 0) marginStart = px(6) })
        }
        return row
    }

    // ------------------------------------------------------------------ detail pages

    /** [keepScroll]: re-rendering the same page (e.g. after a settings tap) stays where it was. */
    private fun showDetail(keepScroll: Boolean = false, fill: () -> Unit) {
        val y = if (keepScroll && inDetail) scroll.scrollY else 0
        if (!inDetail) tabScroll[tab] = scroll.scrollY
        inDetail = true
        content.removeAllViews()
        styleTabs()
        add(button("‹  Back") { onBackPressedCompat() }.apply { gravity = Gravity.CENTER }, top = 2, w = WRAP_CONTENT, h = px(40))
        fill()
        scroll.post { scroll.scrollTo(0, y) }
    }

    private fun onBackPressedCompat() {
        @Suppress("DEPRECATION")
        onBackPressed()
    }

    private fun openStory(s: Story) = showDetail {
        add(tv(s.title, 22f, bold = true, serif = true), top = 10)
        add(tv(hnMeta(s) + if (s.by.isNotEmpty()) " · by ${s.by}" else "", 13f), top = 4)
        paragraphs(s.text)
        val row = LinearLayout(this)
        row.addView(button("Open link") { open(s.url) }, LinearLayout.LayoutParams(0, px(44), 1f).apply { marginEnd = px(6) })
        row.addView(button("HN discussion") { open(s.hnUrl) }, LinearLayout.LayoutParams(0, px(44), 1f))
        add(row, top = 10)
        heading("Top comments (saved for offline)")
        if (s.comments.isEmpty()) add(tv("No comments were saved for this story.", 15f), top = 4)
        for (c in s.comments) {
            add(tv(c.by, 14f, bold = true), top = 10)
            paragraphs(c.text, size = 16f)
            add(rule(1), top = 8)
        }
    }

    private fun openItem(source: String, item: Item) = showDetail {
        add(tv(source + (item.ts?.let { " · ${ago(it * 1000)}" } ?: ""), 13f, bold = true), top = 10)
        add(tv(item.title, 22f, bold = true, serif = true), top = 4)
        if (item.summary.isBlank()) add(tv("The feed published no summary for this item.", 15f), top = 8)
        paragraphs(item.summary)
        add(button("Open full article") { open(item.link) }, top = 12, h = px(44))
        add(tv("The summary above is saved offline; the full article needs Wi-Fi.", 12f), top = 6)
    }

    private fun paragraphs(text: String, size: Float = 17f) {
        text.split("\n\n").map { it.trim() }.filter { it.isNotEmpty() }.forEach {
            add(tv(it, size, serif = true), top = 8)
        }
    }

    // ------------------------------------------------------------------ actions

    private fun open(url: String) {
        if (url.isBlank()) return
        if (!Sync.isOnline(this)) toast("Offline. The page will load once Wi-Fi is on.")
        try {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
        } catch (e: ActivityNotFoundException) {
            toast("No browser installed")
        }
    }

    /** KOReader + the dailypaper plugin download today's EPUB on start, so just launch it. */
    private fun openPaper() {
        val launch = listOf("org.koreader.launcher.fdroid", "org.koreader.launcher")
            .firstNotNullOfOrNull { packageManager.getLaunchIntentForPackage(it) }
        if (launch != null) {
            startActivity(launch)
        } else {
            hub?.paperUrl?.let(::open) ?: toast("KOReader not installed")
        }
    }

    // ------------------------------------------------------------------ helpers

    private fun hnMeta(s: Story) = listOfNotNull(
        "${s.points} points", "${s.ncomments} comments", s.domain.ifEmpty { null }, s.time?.let { ago(it * 1000) },
    ).joinToString(" · ")

    private fun px(v: Int) = (v * dp + 0.5f).toInt()

    private fun tv(text: CharSequence, sp: Float, bold: Boolean = false, serif: Boolean = false) = TextView(this).apply {
        this.text = text
        textSize = sp
        setTextColor(Color.BLACK)
        typeface = Typeface.create(if (serif) Typeface.SERIF else Typeface.SANS_SERIF, if (bold) Typeface.BOLD else Typeface.NORMAL)
        setLineSpacing(0f, 1.12f)
    }

    private fun box(fillColor: Int) = GradientDrawable().apply {
        setColor(fillColor)
        setStroke(px(2), Color.BLACK)
    }

    private fun button(label: String, onClick: () -> Unit) = tv(label, 15f, bold = true).apply {
        gravity = Gravity.CENTER
        setPadding(px(12), 0, px(12), 0)
        background = box(Color.WHITE)
        setOnClickListener { onClick() }
    }

    private fun vbox() = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        minimumHeight = px(44)
        setPadding(0, px(7), 0, px(7))
    }

    private fun <T : View> T.link(url: String): T = apply { setOnClickListener { open(url) } }

    private fun rule(heightDp: Int) = View(this).apply { setBackgroundColor(Color.BLACK) }.also { it.tag = heightDp }

    private fun heading(text: String) {
        add(rule(3), top = 16)
        add(tv(text.uppercase(Locale.US), 14f, bold = true).apply { letterSpacing = 0.06f }, top = 4, bottom = 4)
    }

    private fun add(v: View, top: Int = 0, bottom: Int = 0, w: Int = MATCH_PARENT, h: Int = WRAP_CONTENT): View {
        val height = (v.tag as? Int)?.let { px(it).coerceAtLeast(1) } ?: h
        content.addView(v, LinearLayout.LayoutParams(w, height).apply { topMargin = px(top); bottomMargin = px(bottom) })
        return v
    }

    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()

    private fun clock(ms: Long): String {
        val age = System.currentTimeMillis() - ms
        val fmt = if (age in 0 until 20 * 3600 * 1000L) "HH:mm" else "EEE d MMM HH:mm"
        return SimpleDateFormat(fmt, Locale.US).format(Date(ms))
    }

    private fun ago(ms: Long): String {
        val m = (System.currentTimeMillis() - ms) / 60000
        return when {
            m < 1 -> "just now"
            m < 60 -> "$m min ago"
            m < 48 * 60 -> "${m / 60} h ago"
            else -> "${m / 1440} d ago"
        }
    }
}
