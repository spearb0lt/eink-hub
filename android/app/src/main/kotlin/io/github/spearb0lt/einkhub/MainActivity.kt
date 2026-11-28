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
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.TextUtils
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * One screen, three tabs (GitHub, Hacker News, News) and a detail page for a story or article.
 * Always renders the saved copy first, then refreshes in the background when online, so it works
 * the same with Wi-Fi off: you see the last data that was fetched, with its age in the status line.
 */
class MainActivity : Activity() {
    private lateinit var status: TextView
    private lateinit var scroll: ScrollView
    private lateinit var content: LinearLayout
    private val tabs = ArrayList<TextView>()

    private var hub: Hub? = null
    private var tab = 0
    private var inDetail = false
    private val tabScroll = IntArray(3)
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
        tab = getPreferences(MODE_PRIVATE).getInt("tab", 0).coerceIn(0, 2)
        buildChrome()
        RefreshJob.schedule(this)
        hub = Store.load(this)
        renderList()
    }

    override fun onResume() {
        super.onResume()
        Sync.listener = ::onSynced
        // the background job may have saved newer data while we were paused
        val saved = Store.load(this)
        if (saved != null && changed(saved)) {
            hub = saved
            if (!inDetail) renderList(keepScroll = true)
        }
        updateStatus()
        handler.post(tick)
        runCatching { getSystemService(ConnectivityManager::class.java)?.registerDefaultNetworkCallback(netCallback) }
    }

    override fun onPause() {
        super.onPause()
        Sync.listener = null
        handler.removeCallbacksAndMessages(null)
        runCatching { getSystemService(ConnectivityManager::class.java)?.unregisterNetworkCallback(netCallback) }
        getPreferences(MODE_PRIVATE).edit().putInt("tab", tab).apply()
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
        val last = Store.prefs(this).getLong("ok", 0)
        if (!force && System.currentTimeMillis() - last < 15 * 60 * 1000L) {
            updateStatus()
            return
        }
        if (!Sync.isRunning) Sync.startAsync(this)
        updateStatus(syncing = true)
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
        listOf("GitHub", "Hacker News", "News").forEachIndexed { i, name ->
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
        if (h == null) {
            add(tv("Nothing saved yet.", 18f, bold = true, serif = true), top = 24)
            add(tv("Turn on Wi-Fi and tap Refresh. After the first download everything here stays readable offline.", 15f), top = 8)
        } else when (tab) {
            0 -> renderGitHub(h)
            1 -> renderHn(h)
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

    // ------------------------------------------------------------------ detail pages

    private fun showDetail(fill: () -> Unit) {
        tabScroll[tab] = scroll.scrollY
        inDetail = true
        content.removeAllViews()
        styleTabs()
        add(button("‹  Back") { onBackPressedCompat() }.apply { gravity = Gravity.CENTER }, top = 2, w = WRAP_CONTENT, h = px(40))
        fill()
        scroll.post { scroll.scrollTo(0, 0) }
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
