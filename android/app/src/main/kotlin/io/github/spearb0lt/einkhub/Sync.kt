package io.github.spearb0lt.einkhub

import android.content.Context
import android.content.SharedPreferences
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Handler
import android.os.Looper
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.atomic.AtomicBoolean

/** Offline cache: the last good data.json plus live GitHub counts, in the app's private storage. */
object Store {
    const val DATA = "data.json"
    const val LIVE = "live.json"

    private fun f(ctx: Context, name: String) = File(ctx.filesDir, name)

    fun read(ctx: Context, name: String): String? = f(ctx, name).takeIf { it.isFile }?.readText()

    /** Write to a temp file and rename, so a half-written download can never replace the saved copy. */
    fun write(ctx: Context, name: String, text: String) {
        val tmp = f(ctx, "$name.tmp")
        tmp.writeText(text)
        if (!tmp.renameTo(f(ctx, name))) throw IOException("could not save $name")
    }

    fun prefs(ctx: Context): SharedPreferences = ctx.getSharedPreferences("sync", Context.MODE_PRIVATE)

    fun load(ctx: Context): Hub? = try {
        read(ctx, DATA)?.let { text ->
            Parse.hub(text).also { h ->
                read(ctx, LIVE)?.let { runCatching { Parse.applyLive(h, JSONObject(it)) } }
            }
        }
    } catch (e: Exception) {
        null
    }
}

object Sync {
    const val SITE = "https://spearb0lt.github.io/eink-hub"

    /** Set by the visible activity; always invoked on the main thread. */
    var listener: ((ok: Boolean) -> Unit)? = null

    private val running = AtomicBoolean(false)
    private val main = Handler(Looper.getMainLooper())

    val isRunning get() = running.get()

    fun isOnline(ctx: Context): Boolean {
        val cm = ctx.getSystemService(ConnectivityManager::class.java) ?: return false
        val net = cm.activeNetwork ?: return false
        return cm.getNetworkCapabilities(net)?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true
    }

    fun startAsync(ctx: Context) {
        val app = ctx.applicationContext
        Thread { run(app) }.start()
    }

    /** Blocking. Returns null if a refresh was already in progress. Called from a worker thread or the job. */
    fun run(ctx: Context): Boolean? {
        if (!running.compareAndSet(false, true)) return null
        val p = Store.prefs(ctx)
        val ok = try {
            // the query string changes every minute, so the GitHub Pages CDN can't hand back a stale copy
            val text = get("$SITE/data.json?t=${System.currentTimeMillis() / 60000}")
            val hub = Parse.hub(text) // validate before replacing the saved copy
            Store.write(ctx, Store.DATA, text)
            p.edit().putLong("ok", System.currentTimeMillis()).remove("err").apply()
            hub.github?.login?.let { runCatching { live(ctx, it) } }
            true
        } catch (e: Exception) {
            p.edit().putLong("fail", System.currentTimeMillis())
                .putString("err", e.message ?: e.javaClass.simpleName).apply()
            false
        } finally {
            running.set(false)
        }
        main.post { listener?.invoke(ok) }
        return ok
    }

    /** Live star/fork/follower counts from the public GitHub API (no token; 60 requests/hour per IP). */
    private fun live(ctx: Context, login: String) {
        val repos = JSONArray(get("https://api.github.com/users/$login/repos?per_page=100&type=owner"))
        var stars = 0
        var forks = 0
        val map = JSONObject()
        for (i in 0 until repos.length()) {
            val r = repos.getJSONObject(i)
            if (r.optBoolean("fork") || r.optBoolean("private")) continue
            stars += r.optInt("stargazers_count")
            forks += r.optInt("forks_count")
            map.put(r.getString("name"), JSONArray().put(r.optInt("stargazers_count")).put(r.optInt("forks_count")))
        }
        val user = JSONObject(get("https://api.github.com/users/$login"))
        Store.write(ctx, Store.LIVE, JSONObject()
            .put("at", System.currentTimeMillis()).put("login", login)
            .put("stars", stars).put("forks", forks).put("followers", user.optInt("followers"))
            .put("repos", map).toString())
    }

    private fun get(url: String): String {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 15_000
        c.readTimeout = 30_000
        c.setRequestProperty("User-Agent", "eink-hub-android/1.0")
        if ("api.github.com" in url) c.setRequestProperty("Accept", "application/vnd.github+json")
        try {
            val code = c.responseCode
            if (code != 200) throw IOException("HTTP $code from ${URL(url).host}")
            return c.inputStream.bufferedReader().use { it.readText() }
        } finally {
            c.disconnect()
        }
    }
}
