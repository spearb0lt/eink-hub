package io.github.spearb0lt.einkhub

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.Locale
import java.util.concurrent.Callable
import java.util.concurrent.Executors

/**
 * Live Hacker News, the same lists as news.ycombinator.com (Top/New/Best/Ask/Show/Jobs, up to
 * 500 stories) from the official Firebase API, search over all of HN from Algolia's HN Search API,
 * and complete comment threads (every comment, nested) from Algolia's items endpoint.
 * Everything loaded is saved under files/hn/ so it stays readable offline.
 */
class HnStory(
    val id: Long, val title: String, val url: String, val by: String,
    val points: Int, val comments: Int, val time: Long, val text: String,
) {
    val hnUrl get() = "https://news.ycombinator.com/item?id=$id"
    val link get() = url.ifEmpty { hnUrl }
    val domain: String
        get() = runCatching { URL(url).host.removePrefix("www.") }.getOrDefault("")

    fun toJson(): JSONObject = JSONObject().put("id", id).put("title", title).put("url", url).put("by", by)
        .put("points", points).put("comments", comments).put("time", time).put("text", text)

    companion object {
        fun fromJson(o: JSONObject) = HnStory(
            o.getLong("id"), o.optString("title"), o.optString("url"), o.optString("by"),
            o.optInt("points"), o.optInt("comments"), o.optLong("time"), o.optString("text"),
        )

        /** Official API item; null for deleted/dead items. */
        fun fromFirebase(o: JSONObject): HnStory? {
            if (o.optBoolean("deleted") || o.optBoolean("dead")) return null
            return HnStory(
                o.getLong("id"), o.optString("title"), o.optString("url"), o.optString("by"),
                o.optInt("score"), o.optInt("descendants"), o.optLong("time"), o.optString("text"),
            )
        }

        fun fromAlgoliaHit(o: JSONObject) = HnStory(
            o.optString("objectID").toLongOrNull() ?: o.optLong("story_id"),
            o.optString("title"), o.optString("url").let { if (it == "null") "" else it },
            o.optString("author"), o.optInt("points"), o.optInt("num_comments"), o.optLong("created_at_i"),
            o.optString("story_text").let { if (it == "null") "" else it },
        )
    }
}

/** Story from the hourly data.json (the offline baseline). */
fun Story.toHn() = HnStory(id, title, url, by, points, ncomments, time ?: 0, text)

class HnComment(val by: String, val time: Long, val html: String, val depth: Int)

class HnThread(val story: HnStory, val comments: List<HnComment>, val fetchedAt: Long)

class HnList(val kind: String, val ids: List<Long>, val items: MutableList<HnStory>, val fetchedAt: Long)

class HnSearchPage(val hits: List<HnStory>, val nbPages: Int, val nbHits: Int)

object HackerNews {
    val KINDS = listOf("top" to "Top", "new" to "New", "best" to "Best", "ask" to "Ask", "show" to "Show", "job" to "Jobs")
    const val PAGE = 30
    private const val KEEP_THREADS = 150
    private const val FIREBASE = "https://hacker-news.firebaseio.com/v0"
    private const val ALGOLIA = "https://hn.algolia.com/api/v1"
    private val pool = Executors.newFixedThreadPool(8)

    private fun dir(ctx: Context) = File(ctx.filesDir, "hn").apply { mkdirs() }

    // ------------------------------------------------------------- lists

    fun cachedList(ctx: Context, kind: String): HnList? = runCatching {
        val o = JSONObject(File(dir(ctx), "list_$kind.json").readText())
        val ids = o.getJSONArray("ids").let { a -> (0 until a.length()).map { a.getLong(it) } }
        val items = o.getJSONArray("items").let { a -> (0 until a.length()).map { HnStory.fromJson(a.getJSONObject(it)) } }
        HnList(kind, ids, items.toMutableList(), o.getLong("at"))
    }.getOrNull()

    private fun save(ctx: Context, l: HnList) {
        val o = JSONObject().put("at", l.fetchedAt).put("ids", JSONArray(l.ids))
            .put("items", JSONArray().apply { l.items.forEach { put(it.toJson()) } })
        write(File(dir(ctx), "list_${l.kind}.json"), o.toString())
    }

    /** Blocking: the current list (all ids) plus its first page of stories. */
    fun loadList(ctx: Context, kind: String): HnList {
        val a = JSONArray(get("$FIREBASE/${kind}stories.json"))
        val ids = (0 until a.length()).map { a.getLong(it) }
        val l = HnList(kind, ids, fetchItems(ids.take(PAGE)).toMutableList(), System.currentTimeMillis())
        save(ctx, l)
        return l
    }

    /** Blocking: the next page of the same list (keeps the ranking the list had when it was loaded). */
    fun loadMore(ctx: Context, l: HnList): HnList {
        val have = l.items.map { it.id }.toHashSet()
        val next = l.ids.filter { it !in have }.take(PAGE)
        val more = HnList(l.kind, l.ids, (l.items + fetchItems(next)).toMutableList(), l.fetchedAt)
        save(ctx, more)
        return more
    }

    private fun fetchItems(ids: List<Long>): List<HnStory> =
        ids.map { id -> pool.submit(Callable { runCatching { HnStory.fromFirebase(JSONObject(get("$FIREBASE/item/$id.json"))) }.getOrNull() }) }
            .mapNotNull { it.get() }

    // ------------------------------------------------------------- search

    /** Blocking: one page (30) of stories matching [query], by relevance or newest first. */
    fun search(query: String, byDate: Boolean, page: Int): HnSearchPage {
        val path = if (byDate) "search_by_date" else "search"
        // typoTolerance=false: "rust" must not match "Russian" (Algolia's default fuzzy matching)
        val o = JSONObject(get("$ALGOLIA/$path?tags=story&typoTolerance=false&hitsPerPage=$PAGE&page=$page&query=" +
            URLEncoder.encode(query, "UTF-8")))
        val hits = o.getJSONArray("hits").let { a -> (0 until a.length()).map { HnStory.fromAlgoliaHit(a.getJSONObject(it)) } }
        return HnSearchPage(hits, o.optInt("nbPages"), o.optInt("nbHits"))
    }

    /** Offline search: every story saved in any list, plus the build's top stories. */
    fun searchSaved(ctx: Context, query: String, baseline: List<HnStory>): List<HnStory> {
        val terms = query.lowercase(Locale.ROOT).split(Regex("\\s+")).filter { it.isNotEmpty() }
        val all = LinkedHashMap<Long, HnStory>()
        KINDS.forEach { (k, _) -> cachedList(ctx, k)?.items?.forEach { all[it.id] = it } }
        baseline.forEach { all.putIfAbsent(it.id, it) }
        return all.values.filter { s ->
            val hay = (s.title + " " + s.text + " " + s.domain).lowercase(Locale.ROOT)
            terms.all { it in hay }
        }.sortedByDescending { it.time }
    }

    // ------------------------------------------------------------- threads

    fun cachedThread(ctx: Context, id: Long): HnThread? = runCatching {
        val f = File(dir(ctx), "t_$id.json")
        parseThread(JSONObject(f.readText()), f.lastModified())
    }.getOrNull()

    /** Blocking: the whole discussion, every comment, saved for offline reading. */
    fun loadThread(ctx: Context, id: Long): HnThread {
        val text = get("$ALGOLIA/items/$id")
        val t = parseThread(JSONObject(text), System.currentTimeMillis())
        write(File(dir(ctx), "t_$id.json"), text)
        dir(ctx).listFiles { f -> f.name.startsWith("t_") }?.sortedByDescending { it.lastModified() }
            ?.drop(KEEP_THREADS)?.forEach { it.delete() }
        return t
    }

    private fun parseThread(o: JSONObject, at: Long): HnThread {
        val out = ArrayList<HnComment>()
        fun walk(arr: JSONArray?, depth: Int) {
            if (arr == null) return
            for (i in 0 until arr.length()) {
                val c = arr.getJSONObject(i)
                val text = c.optString("text").let { if (it == "null") "" else it }
                val by = c.optString("author").let { if (it == "null") "" else it }
                // deleted comments have no author/text; keep their replies in place
                if (text.isNotEmpty()) out.add(HnComment(by.ifEmpty { "[deleted]" }, c.optLong("created_at_i"), text, depth))
                walk(c.optJSONArray("children"), depth + 1)
            }
        }
        walk(o.optJSONArray("children"), 0)
        val story = HnStory(
            o.getLong("id"), o.optString("title").let { if (it == "null") "" else it },
            o.optString("url").let { if (it == "null") "" else it },
            o.optString("author").let { if (it == "null") "" else it }, o.optInt("points"), out.size,
            o.optLong("created_at_i"), o.optString("text").let { if (it == "null") "" else it },
        )
        return HnThread(story, out, at)
    }

    // ------------------------------------------------------------- io

    private fun write(f: File, text: String) {
        val tmp = File(f.parentFile, f.name + ".tmp")
        tmp.writeText(text)
        if (!tmp.renameTo(f)) throw IOException("could not save ${f.name}")
    }

    private fun get(url: String): String {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 15_000
        c.readTimeout = 30_000
        c.setRequestProperty("User-Agent", "eink-hub-android")
        try {
            val code = c.responseCode
            if (code != 200) throw IOException("HTTP $code from ${URL(url).host}")
            return c.inputStream.bufferedReader().use { it.readText() }
        } finally {
            c.disconnect()
        }
    }
}
