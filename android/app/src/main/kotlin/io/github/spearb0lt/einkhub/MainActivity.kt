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
import android.text.Html
import android.text.InputType
import android.text.TextUtils
import android.text.method.LinkMovementMethod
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
private const val NEWS_PAGE = 150

class MainActivity : Activity() {
    private lateinit var status: TextView
    private lateinit var scroll: ScrollView
    private lateinit var content: LinearLayout
    private lateinit var pinned: LinearLayout
    private var previewBmp: android.graphics.Bitmap? = null
    private val tabs = ArrayList<TextView>()

    private var hub: Hub? = null
    private var wx: Weather? = null
    private var tab = 0
    private var inDetail = false
    private val tabScroll = IntArray(4)
    private val handler = Handler(Looper.getMainLooper())

    // Hacker News tab (live lists, search, full threads; see HackerNews.kt)
    private var hnKind = "top"
    private var hnList: HnList? = null
    private var hnLoading = false
    private var hnError: String? = null
    private var hnAttempt = HashMap<String, Long>()
    private var hnQuery = ""
    private var hnByDate = false
    private val hnResults = ArrayList<HnStory>()
    private var hnPage = 0
    private var hnPages = 0
    private var hnHits = 0
    private var hnOfflineSearch = false
    private var hnThreadId = 0L
    private var hnThreadShown = 80
    private var hnThreadLoading = 0L

    // News tab: category ("" = all), max items per source (0 = all), search, one source only
    private val ui by lazy { getSharedPreferences("ui", MODE_PRIVATE) }
    private var newsCat = ""
    private var newsLimit = 0
    private var newsQuery = ""
    private var newsSource = ""
    // display paging only (all items are in the data): rows rendered so far / allowed / hidden
    private var newsShown = NEWS_PAGE
    private var newsKey = ""
    private var newsRows = 0
    private var newsHidden = 0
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
        hnKind = ui.getString("hnKind", "top") ?: "top"
        newsCat = ui.getString("newsCat", "") ?: ""
        newsLimit = ui.getInt("newsLimit2", 0)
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
        // the HN tab's live list is separate from data.json; Refresh reloads it too
        // (on reconnect / the 30-min tick a re-render lets the HN list reload itself if it's stale)
        if (tab == 2 && !inDetail && hnQuery.isEmpty()) { if (force) hnLoad(force = true) else rerenderHn() }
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

        // layout editors pin a live preview here so it stays visible while you scroll the options
        pinned = LinearLayout(this).apply {
            visibility = View.GONE
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, px(6), 0, px(6))
        }
        root.addView(pinned)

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
        unpin()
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

    // ------------------------------------------------------------------ Hacker News

    /** Same lists as news.ycombinator.com, loaded 30 at a time, plus search over all of HN. */
    private fun renderHn(h: Hub) {
        val kinds = HackerNews.KINDS
        val sel = if (hnQuery.isEmpty()) kinds.indexOfFirst { it.first == hnKind } else -1
        kinds.chunked(3).forEachIndexed { r, row ->
            add(choices(row.mapIndexed { j, (_, label) -> label to r * 3 + j }, sel) { i ->
                hnKind = kinds[i].first
                hnQuery = ""
                hnError = null
                hnList = HackerNews.cachedList(this, hnKind)
                ui.edit().putString("hnKind", hnKind).apply()
                tabScroll[2] = 0
                renderList()
            }, top = if (r == 0) 4 else 6)
        }
        add(searchBar(hnQuery, "Search all of Hacker News") { q -> hnSearch(q) }, top = 8)
        if (hnQuery.isNotEmpty()) renderHnSearch(h) else renderHnList(h)
    }

    private fun renderHnList(h: Hub) {
        val label = HackerNews.KINDS.first { it.first == hnKind }.second
        val list = hnList?.takeIf { it.kind == hnKind } ?: HackerNews.cachedList(this, hnKind)?.also { hnList = it }
        val online = Sync.isOnline(this)
        // auto-load: no list yet or older than 10 min, at most one attempt a minute
        val now = System.currentTimeMillis()
        if (online && !hnLoading && (list == null || now - list.fetchedAt > 10 * 60 * 1000L) &&
            now - (hnAttempt[hnKind] ?: 0) > 60_000) handler.post { hnLoad(force = false) }

        if (list == null) {
            val note = when {
                hnLoading -> "Loading $label stories…"
                !online -> "$label stories aren't saved yet. Connect to Wi-Fi once and they stay readable offline."
                hnError != null -> "Couldn't load: $hnError"
                else -> "Loading $label stories…"
            }
            add(tv(note, 14f), top = 10)
            if (hnKind == "top" && h.hn.isNotEmpty()) {
                heading("Saved by the last build · top ${h.hn.size}")
                h.hn.forEachIndexed { i, s -> storyRow(i + 1, s.toHn(), s.comments) }
            }
            return
        }
        val status = StringBuilder("$label · ${list.items.size} of ${list.ids.size} loaded · list from ${clock(list.fetchedAt)}")
        if (hnLoading) status.append(" · updating…") else if (!online) status.append(" · offline, saved copy")
        else if (hnError != null) status.append(" · update failed: $hnError")
        add(tv(status, 12.5f), top = 8)
        val baseline = h.hn.associateBy { it.id }
        list.items.forEachIndexed { i, s -> storyRow(i + 1, s, baseline[s.id]?.comments ?: emptyList()) }
        val left = list.ids.size - list.items.size
        if (left > 0) {
            val text = when {
                hnLoading -> "Loading…"
                !online -> "$left more need Wi-Fi"
                else -> "Load ${minOf(HackerNews.PAGE, left)} more ($left left)"
            }
            add(button(text) { if (!hnLoading && Sync.isOnline(this)) hnLoadMore() }, top = 10, h = px(46))
        } else if (list.ids.isNotEmpty()) {
            add(tv("End of the list (${list.ids.size} stories, the same as the website).", 12.5f), top = 10)
        }
    }

    private fun renderHnSearch(h: Hub) {
        val head = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        head.addView(tv("“$hnQuery”", 17f, bold = true, serif = true), LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        head.addView(button("Clear") { hnQuery = ""; renderList() }, LinearLayout.LayoutParams(WRAP_CONTENT, px(40)))
        add(head, top = 8)
        if (!hnOfflineSearch) {
            add(choices(listOf("Most relevant" to 0, "Newest first" to 1), if (hnByDate) 1 else 0) { i ->
                hnByDate = i == 1
                hnSearch(hnQuery)
            }, top = 6)
        }
        val note = when {
            hnLoading && hnResults.isEmpty() -> "Searching…"
            hnOfflineSearch -> "Offline: searched only stories saved on this reader. ${hnResults.size} match(es)."
            hnError != null && hnResults.isEmpty() -> "Search failed: $hnError"
            else -> "$hnHits stories on Hacker News match · showing ${hnResults.size}"
        }
        add(tv(note, 12.5f), top = 6)
        hnResults.forEachIndexed { i, s -> storyRow(i + 1, s, emptyList()) }
        if (!hnOfflineSearch && hnResults.isNotEmpty() && hnPage + 1 < hnPages) {
            add(button(if (hnLoading) "Loading…" else "Load 30 more results") { if (!hnLoading) hnSearchMore() }, top = 10, h = px(46))
        }
    }

    private fun storyRow(rank: Int, s: HnStory, savedComments: List<Comment>) {
        val box = vbox()
        box.addView(tv("$rank. ${s.title}", 18f, serif = true))
        box.addView(tv(hnStoryMeta(s), 13f))
        box.setOnClickListener { openHnStory(s, savedComments) }
        add(box)
        add(rule(1))
    }

    private fun hnStoryMeta(s: HnStory) = listOfNotNull(
        "${s.points} points", "${s.comments} comments", s.domain.ifEmpty { null },
        s.time.takeIf { it > 0 }?.let { storyAge(it * 1000) }, s.by.ifEmpty { null }?.let { "by $it" },
    ).joinToString(" · ")

    /** "3 h ago" for recent stories, a date for old ones (search reaches back to 2007). */
    private fun storyAge(ms: Long): String =
        if (System.currentTimeMillis() - ms < 30L * 24 * 3600 * 1000) ago(ms)
        else SimpleDateFormat("d MMM yyyy", Locale.US).format(Date(ms))

    /** Run [work] off the main thread and hand the result back on it (survives onPause's handler purge). */
    private fun <T> bg(work: () -> T, done: (Result<T>) -> Unit) {
        Thread { val r = runCatching(work); runOnUiThread { if (!isFinishing) done(r) } }.start()
    }

    private fun rerenderHn() {
        if (tab == 2 && !inDetail) {
            tabScroll[2] = scroll.scrollY
            renderList(keepScroll = true)
        }
    }

    private fun hnLoad(force: Boolean) {
        if (hnLoading || (!force && !Sync.isOnline(this))) return
        val kind = hnKind
        hnLoading = true
        hnAttempt[kind] = System.currentTimeMillis()
        bg({ HackerNews.loadList(applicationContext, kind) }) { r ->
            hnLoading = false
            r.onSuccess { if (it.kind == hnKind) hnList = it; hnError = null }
                .onFailure { hnError = it.message ?: it.javaClass.simpleName }
            rerenderHn()
        }
        rerenderHn()
    }

    private fun hnLoadMore() {
        val l = hnList ?: return
        hnLoading = true
        bg({ HackerNews.loadMore(applicationContext, l) }) { r ->
            hnLoading = false
            r.onSuccess { if (it.kind == hnKind) hnList = it; hnError = null }
                .onFailure { hnError = it.message ?: it.javaClass.simpleName }
            rerenderHn()
        }
        rerenderHn()
    }

    private fun hnSearch(q: String) {
        hnQuery = q.trim()
        hnResults.clear()
        hnPage = 0
        hnPages = 0
        hnHits = 0
        hnError = null
        tabScroll[2] = 0
        if (hnQuery.isEmpty()) { renderList(); return }
        hnOfflineSearch = !Sync.isOnline(this)
        if (hnOfflineSearch) {
            hnResults.addAll(HackerNews.searchSaved(this, hnQuery, hub?.hn?.map { it.toHn() } ?: emptyList()))
            renderList()
            return
        }
        hnLoading = true
        val (query, byDate) = hnQuery to hnByDate
        bg({ HackerNews.search(query, byDate, 0) }) { r ->
            hnLoading = false
            if (query != hnQuery || byDate != hnByDate) return@bg
            r.onSuccess { hnResults.addAll(it.hits); hnPages = it.nbPages; hnHits = it.nbHits }
                .onFailure { hnError = it.message ?: it.javaClass.simpleName }
            rerenderHn()
        }
        renderList()
    }

    private fun hnSearchMore() {
        hnLoading = true
        val (query, byDate, page) = Triple(hnQuery, hnByDate, hnPage + 1)
        bg({ HackerNews.search(query, byDate, page) }) { r ->
            hnLoading = false
            if (query != hnQuery || byDate != hnByDate) return@bg
            r.onSuccess { hnResults.addAll(it.hits); hnPage = page; hnPages = it.nbPages }
                .onFailure { hnError = it.message ?: it.javaClass.simpleName }
            rerenderHn()
        }
        rerenderHn()
    }

    // ------------------------------------------------------------------ News

    /** Category, items per source, one-source view and search, all over the saved copy (works offline). */
    private fun renderNews(h: Hub) {
        val key = "$newsCat|$newsLimit|$newsQuery|$newsSource"
        if (key != newsKey) { newsKey = key; newsShown = NEWS_PAGE }
        newsRows = 0
        newsHidden = 0
        val cats = listOf("All") + h.sections.map { it.name }
        val selCat = if (newsCat.isEmpty()) 0 else cats.indexOf(newsCat).coerceAtLeast(0)
        cats.chunked(3).forEachIndexed { r, row ->
            add(choices(row.mapIndexed { j, n -> n to r * 3 + j }, selCat) { i ->
                newsCat = if (i == 0) "" else cats[i]
                newsSource = ""
                ui.edit().putString("newsCat", newsCat).apply()
                renderList()
            }, top = if (r == 0) 4 else 6)
        }
        val lim = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        lim.addView(tv("Per source", 13f, bold = true), LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { marginEnd = px(8) })
        lim.addView(choices(listOf("5" to 5, "10" to 10, "25" to 25, "All" to 0), newsLimit) { v ->
            newsLimit = v
            ui.edit().putInt("newsLimit2", v).apply()
            tabScroll[3] = scroll.scrollY
            renderList(keepScroll = true)
        }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        add(lim, top = 6)
        add(searchBar(newsQuery, "Search saved news") { q -> newsQuery = q.trim(); renderList() }, top = 8)

        val secs = h.sections.filter { newsCat.isEmpty() || it.name == newsCat }
        val feeds = secs.flatMap { s -> s.feeds.map { s to it } }.filter { newsSource.isEmpty() || it.second.title == newsSource }
        val where = (if (newsSource.isNotEmpty()) newsSource else newsCat.ifEmpty { "all categories" })

        if (newsSource.isNotEmpty() || newsQuery.isNotEmpty()) {
            val head = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
            val what = if (newsQuery.isNotEmpty()) "“$newsQuery” in $where" else "Only $newsSource"
            head.addView(tv(what, 16f, bold = true, serif = true), LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
            head.addView(button("Show all") { newsQuery = ""; newsSource = ""; renderList() }, LinearLayout.LayoutParams(WRAP_CONTENT, px(40)))
            add(head, top = 10)
        }

        if (newsQuery.isNotEmpty()) {
            val terms = newsQuery.lowercase(Locale.ROOT).split(Regex("\\s+")).filter { it.isNotEmpty() }
            val hits = feeds.flatMap { (_, f) -> f.items.map { f.title to it } }.filter { (_, it) ->
                val hay = (it.title + " " + it.summary).lowercase(Locale.ROOT)
                terms.all { t -> t in hay }
            }.sortedByDescending { it.second.ts ?: 0 }
            add(tv("${hits.size} match(es), newest first.", 12.5f), top = 4)
            for ((src, item) in hits) newsRow(src, item, showSource = true)
            moreNewsButton()
            return
        }

        var lastSec = ""
        for ((sec, f) in feeds) {
            if (f.items.isEmpty()) continue
            val shown = if (newsLimit == 0 || newsSource.isNotEmpty()) f.items else f.items.take(newsLimit)
            if (newsRows >= newsShown) { newsHidden += shown.size; continue } // past this page: no empty headers
            if (sec.name != lastSec) { heading(sec.name); lastSec = sec.name }
            add(tv("${f.title} · ${f.items.size}", 14f, bold = true).apply {
                setPadding(0, px(6), 0, px(6))
                setOnClickListener { newsSource = if (newsSource == f.title) "" else f.title; renderList() }
            }, top = 6)
            for (item in shown) newsRow(f.title, item, showSource = false)
            if (shown.size < f.items.size && newsHidden == 0) {
                add(button("All ${f.items.size} from ${f.title}") { newsSource = f.title; renderList() }, top = 6, h = px(42))
            }
        }
        moreNewsButton()
        add(tv("Tap a source name to show only that source. Every item each feed currently lists is saved; a feed can't give more than its publisher lists.", 12f), top = 12)
        if (h.errors.isNotEmpty()) add(tv("Feeds that failed in the last build: " + h.errors.joinToString("; "), 12f), top = 8)
    }

    /** Rows beyond the current page are counted, not drawn: ~1,000 views at once would stall the reader. */
    private fun moreNewsButton() {
        if (newsHidden == 0) return
        add(button("Show ${minOf(NEWS_PAGE, newsHidden)} more ($newsHidden left)") {
            newsShown += NEWS_PAGE
            tabScroll[3] = scroll.scrollY
            renderList(keepScroll = true)
        }, top = 10, h = px(46))
    }

    private fun newsRow(source: String, item: Item, showSource: Boolean) {
        if (newsRows >= newsShown) { newsHidden++; return }
        newsRows++
        val box = vbox()
        box.addView(tv(item.title, 17f, serif = true))
        val meta = listOfNotNull(source.takeIf { showSource }, item.ts?.let { storyAge(it * 1000) }).joinToString(" · ")
        if (meta.isNotEmpty()) box.addView(tv(meta, 12.5f))
        box.setOnClickListener { openItem(source, item) }
        add(box)
        add(rule(1))
    }

    /** Text box + Search button; the keyboard's search key works too. */
    private fun searchBar(initial: String, hint: String, onSearch: (String) -> Unit): View {
        val row = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        val field = EditText(this).apply {
            setText(initial)
            this.hint = hint
            textSize = 16f
            setTextColor(Color.BLACK)
            setHintTextColor(0xFF555555.toInt())
            isSingleLine = true
            inputType = InputType.TYPE_CLASS_TEXT
            imeOptions = EditorInfo.IME_ACTION_SEARCH
            background = box(Color.WHITE)
            setPadding(px(10), 0, px(10), 0)
        }
        fun go() {
            getSystemService(InputMethodManager::class.java)?.hideSoftInputFromWindow(field.windowToken, 0)
            onSearch(field.text.toString())
        }
        field.setOnEditorActionListener { _, action, _ -> if (action == EditorInfo.IME_ACTION_SEARCH) { go(); true } else false }
        row.addView(field, LinearLayout.LayoutParams(0, px(44), 1f).apply { marginEnd = px(6) })
        row.addView(button("Search") { go() }, LinearLayout.LayoutParams(WRAP_CONTENT, px(44)))
        return row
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
        add(tv("Lock screen and Desk mode each have their own layout: sections and their order, hourly rows, " +
            "days, fields, colours. Each editor shows a live preview.", 13.5f), top = 2)
        val editors = LinearLayout(this)
        editors.addView(button("Lock screen layout ›") { openLayout(Layout.SLEEP) },
            LinearLayout.LayoutParams(0, px(48), 1f).apply { marginEnd = px(6) })
        editors.addView(button("Desk layout ›") { openLayout(Layout.DESK) }, LinearLayout.LayoutParams(0, px(48), 1f))
        add(editors, top = 8)
        add(tv("Weather tab: big temperature", 14f, bold = true), top = 12)
        add(choices(listOf("Left" to WeatherStore.ALIGN_LEFT, "Centre" to WeatherStore.ALIGN_CENTER, "Right" to WeatherStore.ALIGN_RIGHT),
            WeatherStore.style(this).align) {
            WeatherStore.set(this, "align", it); openWeatherSettings(keep = true)
        }, top = 4)
        add(tv("Clock (everywhere)", 14f, bold = true), top = 10)
        add(choices(listOf("24-hour" to 1, "12-hour" to 0), if (WeatherStore.clock24(this)) 1 else 0) {
            WeatherStore.set(this, "clock24", it == 1); redrawSleepImage(); openWeatherSettings(keep = true)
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
        add(button("Edit lock screen layout ›") { openLayout(Layout.SLEEP) }, top = 8, h = px(44))

        heading("Desk mode")
        add(tv("Keep the reader awake while Desk mode is open", 14f, bold = true), top = 2)
        add(choices(listOf("Off" to WeatherStore.KEEP_OFF, "While charging" to WeatherStore.KEEP_CHARGING, "Always" to WeatherStore.KEEP_ALWAYS),
            WeatherStore.keepAwake(this)) {
            WeatherStore.set(this, "keep_awake", it); openWeatherSettings(keep = true)
        }, top = 4)
        add(tv("Off follows the reader's own sleep timeout. Desk mode redraws the clock each minute and the weather every 30 minutes.", 12.5f), top = 6)
        val deskRow = LinearLayout(this)
        deskRow.addView(button("Open Desk mode") { startActivity(Intent(this, DeskActivity::class.java)) },
            LinearLayout.LayoutParams(0, px(44), 1f).apply { marginEnd = px(6) })
        deskRow.addView(button("Desk layout ›") { openLayout(Layout.DESK) }, LinearLayout.LayoutParams(0, px(44), 1f))
        add(deskRow, top = 10)
    }

    // ------------------------------------------------------------------ layout editor

    private fun openLayout(profile: String, keep: Boolean = false): Unit = showDetail(keep) {
        val lay = Layout.load(this, profile)
        val desk = lay.isDesk
        fun save() {
            lay.save(this)
            if (!desk) redrawSleepImage()
            openLayout(profile, keep = true)
        }
        pinPreview(lay)
        add(tv(if (desk) "Desk layout" else "Lock screen layout", 21f, bold = true, serif = true), top = 8)
        add(tv((if (desk) "Shown by Desk mode." else "Drawn onto the BOOX sleep screen after each refresh and after every change here.") +
            " Anything that doesn't fit is shortened or left off; the preview shows exactly what you get.", 12.5f), top = 4)

        heading("Sections, top to bottom")
        add(tv("Tap a name to show or hide it; arrows change the order.", 12.5f), top = 2)
        for ((i, sec) in lay.order.withIndex()) {
            val on = sec in lay.enabled
            val row = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
            row.addView(button((if (on) "✓  " else "") + sec.title) {
                if (on) lay.enabled.remove(sec) else lay.enabled.add(sec); save()
            }.apply { inverted(on) }, LinearLayout.LayoutParams(0, px(42), 1f))
            row.addView(button("▲") { lay.move(sec, -1); save() }.apply { isEnabled = i > 0; alpha = if (i > 0) 1f else 0.3f },
                LinearLayout.LayoutParams(px(50), px(42)).apply { marginStart = px(6) })
            row.addView(button("▼") { lay.move(sec, 1); save() }.apply { isEnabled = i < lay.order.size - 1; alpha = if (i < lay.order.size - 1) 1f else 0.3f },
                LinearLayout.LayoutParams(px(50), px(42)).apply { marginStart = px(6) })
            add(row, top = 6)
        }

        heading("Now")
        add(tv("Big temperature", 14f, bold = true), top = 2)
        add(choices(listOf("Left" to WeatherStore.ALIGN_LEFT, "Centre" to WeatherStore.ALIGN_CENTER, "Right" to WeatherStore.ALIGN_RIGHT), lay.align) {
            lay.align = it; save()
        }, top = 4)
        add(tv("Condition text (e.g. \"Partly cloudy\")", 14f, bold = true), top = 10)
        add(choices(listOf("Show" to 1, "Hide" to 0), if (lay.condition) 1 else 0) { lay.condition = it == 1; save() }, top = 4)

        heading("Details")
        add(tv("Pick the cells to show (up to 4 per row).", 12.5f), top = 2)
        add(multi(Cell.values().map { it.title to (it in lay.cells) }, 3) { i ->
            val c = Cell.values()[i]
            if (c in lay.cells) lay.cells.remove(c) else lay.cells.add(c); save()
        }, top = 4)

        heading("Hourly")
        add(tv("Style", 14f, bold = true), top = 2)
        add(choices(HStyle.values().map { it.title to it.ordinal }, lay.hstyle.ordinal) { lay.hstyle = HStyle.values()[it]; save() }, top = 4)
        add(tv("How far ahead", 14f, bold = true), top = 10)
        add(choices(listOf(3, 6, 9, 12, 18, 24).map { "$it h" to it }, lay.hours) { lay.hours = it; save() }, top = 4)
        add(tv("One entry every", 14f, bold = true), top = 10)
        add(choices(listOf(1, 2, 3).map { "$it h" to it }, lay.step) { lay.step = it; save() }, top = 4)
        add(tv("Show for each hour", 14f, bold = true), top = 10)
        add(multi(HField.values().map { it.title to (it in lay.hfields) }, 3) { i ->
            val f = HField.values()[i]
            if (f in lay.hfields) lay.hfields.remove(f) else lay.hfields.add(f); save()
        }, top = 4)
        add(tv(when (lay.hstyle) {
            HStyle.STRIP -> "Columns: values stacked under each hour. Shrinks and uses up to 9 columns per row so all hours fit."
            HStyle.TABLE -> "Table: one row per hour, a column per field. Rows get shorter to fit; if needed the hours split into two tables side by side (up to 5 fields)."
            HStyle.GRAPH -> "Graph: temperature line (feels-like dashed), rain-chance bars, icons, and a value row under the hours for humidity, rain amount, wind, UV and cloud."
        } + " Entries: ${(lay.hours + lay.step - 1) / lay.step}.", 12.5f), top = 6)

        heading("Rest of today")
        add(tv("Morning, afternoon, evening and tonight (after midnight): the worst weather, temperature range and highest rain chance of each part still ahead. " +
            "Turn it on in Sections above.", 12.5f), top = 2)

        heading("Days")
        add(tv("Start with", 14f, bold = true), top = 2)
        add(choices(listOf("Today" to 1, "Tomorrow" to 0), if (lay.fromToday) 1 else 0) { lay.fromToday = it == 1; save() }, top = 4)
        add(tv("How many days", 14f, bold = true), top = 10)
        add(choices(listOf(1, 2, 3, 4, 5, 7, 10).map { it.toString() to it }, lay.days) { lay.days = it; save() }, top = 4)
        add(tv("1 with \"Today\" shows only today. To show no days, hide Days in Sections.", 12.5f), top = 4)
        add(tv("Show for each day", 14f, bold = true), top = 10)
        add(multi(DField.values().map { it.title to (it in lay.dfields) }, 3) { i ->
            val f = DField.values()[i]
            if (f in lay.dfields) lay.dfields.remove(f) else lay.dfields.add(f); save()
        }, top = 4)

        heading("Page")
        add(tv("Colours", 14f, bold = true), top = 2)
        add(choices(listOf("Light" to 0, "Dark" to 1), if (lay.dark) 1 else 0) { lay.dark = it == 1; save() }, top = 4)
        if (desk) {
            add(tv("Clock", 14f, bold = true), top = 10)
            add(choices(listOf("Large" to 2, "Small" to 1, "Off" to 0), lay.clock) { lay.clock = it; save() }, top = 4)
        }
        add(tv(if (desk) "Date next to the place (when the clock is off)" else "Date next to the place", 14f, bold = true), top = 10)
        add(choices(listOf("Show" to 1, "Hide" to 0), if (lay.showDate) 1 else 0) { lay.showDate = it == 1; save() }, top = 4)
        add(tv("Footer line (update time" + (if (desk) ", tap hint)" else ", \"press power to wake\")"), 14f, bold = true), top = 10)
        add(choices(listOf("Show" to 1, "Hide" to 0), if (lay.footer) 1 else 0) { lay.footer = it == 1; save() }, top = 4)

        add(button("Reset this layout to defaults") {
            Layout.reset(this, profile)
            if (!desk) redrawSleepImage()
            openLayout(profile, keep = true)
        }, top = 18, h = px(44))
        if (desk) add(button("Open Desk mode") { startActivity(Intent(this, DeskActivity::class.java)) }, top = 8, h = px(44))
    }

    /** Shows a live preview of [lay] above the scrolling options. Tap it for full size. */
    private fun pinPreview(lay: Layout) {
        val (w, h) = SleepImage.screenSize(this)
        val bmp = SleepImage.renderPreview(this, WeatherStore.load(this), lay)
        val old = previewBmp
        previewBmp = bmp
        pinned.removeAllViews()
        pinned.visibility = View.VISIBLE
        val ivH = px(236)
        val iv = android.widget.ImageView(this).apply {
            setImageBitmap(bmp)
            scaleType = android.widget.ImageView.ScaleType.FIT_XY
            background = box(Color.WHITE)
            setPadding(px(2), px(2), px(2), px(2))
            setOnClickListener { fullPreview(bmp) }
        }
        pinned.addView(iv, LinearLayout.LayoutParams(ivH * w / h, ivH))
        val side = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(px(12), 0, 0, 0) }
        side.addView(tv("Preview", 17f, bold = true, serif = true))
        side.addView(tv(if (lay.isDesk) "Desk mode, with the clock as it will look." else
            "Exactly what the sleep screen shows (redrawn after each change).", 13f).apply { setPadding(0, px(4), 0, 0) })
        if (wx == null) side.addView(tv("No weather saved yet, so the preview is empty. Refresh once online.", 13f).apply { setPadding(0, px(6), 0, 0) })
        side.addView(button("Full size") { fullPreview(bmp) }, LinearLayout.LayoutParams(MATCH_PARENT, px(42)).apply { topMargin = px(10) })
        pinned.addView(side, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        if (old != null && old !== bmp) handler.post { if (!old.isRecycled && old !== previewBmp) old.recycle() }
    }

    private fun unpin() {
        if (!::pinned.isInitialized) return
        pinned.removeAllViews()
        pinned.visibility = View.GONE
        previewBmp?.let { b -> previewBmp = null; handler.post { if (!b.isRecycled) b.recycle() } }
    }

    private fun fullPreview(bmp: android.graphics.Bitmap) {
        if (bmp.isRecycled) return
        val d = android.app.Dialog(this, android.R.style.Theme_Black_NoTitleBar_Fullscreen)
        val iv = android.widget.ImageView(this).apply {
            setImageBitmap(bmp)
            scaleType = android.widget.ImageView.ScaleType.FIT_CENTER
            setBackgroundColor(Color.WHITE)
            setOnClickListener { d.dismiss() }
        }
        d.setContentView(iv)
        d.show()
        toast("Tap to close")
    }

    /** Several independent on/off buttons in rows of [cols]; "on" is drawn inverted. */
    private fun multi(opts: List<Pair<String, Boolean>>, cols: Int, onToggle: (Int) -> Unit): View {
        val grid = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        opts.withIndex().chunked(cols).forEachIndexed { r, chunk ->
            val row = LinearLayout(this)
            for (j in 0 until cols) {
                val item = chunk.getOrNull(j)
                val lp = LinearLayout.LayoutParams(0, px(42), 1f).apply { if (j > 0) marginStart = px(6) }
                if (item == null) {
                    row.addView(View(this), lp)
                    continue
                }
                val (i, opt) = item
                row.addView(button(opt.first) { onToggle(i) }.apply { inverted(opt.second); setPadding(px(2), 0, px(2), 0); textSize = 13.5f }, lp)
            }
            grid.addView(row, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { if (r > 0) topMargin = px(6) })
        }
        return grid
    }

    private fun TextView.inverted(on: Boolean) {
        background = box(if (on) Color.BLACK else Color.WHITE)
        setTextColor(if (on) Color.WHITE else Color.BLACK)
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
        unpin()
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

    /**
     * A story with its whole discussion. Online: every comment (nested), saved for offline.
     * Offline: the saved thread if it was opened before, else the build's top comments.
     */
    private fun openHnStory(s: HnStory, savedComments: List<Comment>, keep: Boolean = false): Unit = showDetail(keep) {
        if (hnThreadId != s.id) hnThreadShown = 80
        hnThreadId = s.id
        add(tv(s.title, 22f, bold = true, serif = true), top = 10)
        add(tv(hnStoryMeta(s), 13f), top = 4)
        if (s.text.isNotBlank()) add(htmlText(s.text, 17f), top = 8)
        val row = LinearLayout(this)
        if (s.url.isNotEmpty()) row.addView(button("Open link") { open(s.url) }, LinearLayout.LayoutParams(0, px(44), 1f).apply { marginEnd = px(6) })
        row.addView(button("On news.ycombinator.com") { open(s.hnUrl) }, LinearLayout.LayoutParams(0, px(44), 1f))
        add(row, top = 10)

        val t = HackerNews.cachedThread(this, s.id)
        val online = Sync.isOnline(this)
        val stale = t == null || System.currentTimeMillis() - t.fetchedAt > 30 * 60 * 1000L
        if (online && stale && hnThreadLoading != s.id && s.id > 0) {
            hnThreadLoading = s.id
            bg({ HackerNews.loadThread(applicationContext, s.id) }) { r ->
                hnThreadLoading = 0
                if (inDetail && hnThreadId == s.id) {
                    r.onFailure { toast("Couldn't load comments: ${it.message}") }
                    openHnStory(s, savedComments, keep = true)
                }
            }
        }
        if (t != null) {
            heading("All ${t.comments.size} comments")
            val upd = if (hnThreadLoading == s.id) " · updating…" else ""
            add(tv("Saved ${clock(t.fetchedAt)} (${ago(t.fetchedAt)}), readable offline$upd", 12.5f), top = 2)
            if (t.comments.isEmpty()) add(tv("No comments yet.", 15f), top = 6)
            t.comments.take(hnThreadShown).forEach { comment(it) }
            val left = t.comments.size - hnThreadShown
            if (left > 0) add(button("Show ${minOf(80, left)} more comments ($left left)") {
                hnThreadShown += 80
                openHnStory(s, savedComments, keep = true)
            }, top = 10, h = px(46))
        } else if (hnThreadLoading == s.id) {
            heading("Comments")
            add(tv("Loading all ${s.comments} comments…", 15f), top = 6)
        } else {
            heading("Comments")
            if (savedComments.isNotEmpty()) {
                add(tv("Offline: the top ${savedComments.size} comments saved by the last build. Open this story once with Wi-Fi to save the full thread.", 13f), top = 4)
                savedComments.forEach { c -> comment(HnComment(c.by, 0, TextUtils.htmlEncode(c.text).replace("\n\n", "<p>"), 0)) }
            } else {
                add(tv("This thread isn't saved yet. Open it once with Wi-Fi and it stays readable offline.", 15f), top = 6)
            }
        }
    }

    private fun openStory(s: Story) = openHnStory(s.toHn(), s.comments)

    /** One comment, indented by reply depth with a rule on the left. */
    private fun comment(c: HnComment) {
        val row = LinearLayout(this).apply { setPadding(px(minOf(c.depth, 8) * 12), px(10), 0, px(2)) }
        if (c.depth > 0) row.addView(View(this).apply { setBackgroundColor(Color.BLACK) },
            LinearLayout.LayoutParams(px(2), MATCH_PARENT).apply { marginEnd = px(8) })
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        col.addView(tv(listOfNotNull(c.by, c.time.takeIf { it > 0 }?.let { ago(it * 1000) }).joinToString(" · "), 13f, bold = true))
        col.addView(htmlText(c.html, 16f))
        row.addView(col, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        add(row)
    }

    /** HN text is HTML (<p>, <a>, <i>, <code>); links stay tappable. */
    private fun htmlText(html: String, sp: Float) = tv(
        Html.fromHtml(html, Html.FROM_HTML_MODE_LEGACY).trimEnd(), sp, serif = true,
    ).apply {
        movementMethod = LinkMovementMethod.getInstance()
        setLinkTextColor(Color.BLACK)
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
