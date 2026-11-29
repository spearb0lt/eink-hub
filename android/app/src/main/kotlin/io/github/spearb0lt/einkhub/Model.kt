package io.github.spearb0lt.einkhub

import org.json.JSONArray
import org.json.JSONObject

// Mirrors site/data.json written by build.py (version "v": 1).

class Repo(
    val name: String, val url: String, val desc: String, val lang: String,
    var stars: Int, var forks: Int, val issues: Int, val prs: Int, val commits: Int,
    val pushed: Long?, val archived: Boolean, val ci: String,
)

class Day(val date: String, val count: Int, val level: Int, val weekday: Int)

class GitHub(
    val login: String, val name: String, val url: String,
    var followers: Int, val repoCount: Int, var stars: Int, var forks: Int,
    val commitsYear: Int, val prsYear: Int, val issuesYear: Int, val contribYear: Int, val privateYear: Int,
    val streak: Int, val longest: Int,
    val weeks: List<List<Day>>, val repos: List<Repo>,
) {
    /** When star/fork/follower counts were last overridden by a live GitHub API call (ms), 0 = never. */
    var liveAt = 0L
}

class Comment(val by: String, val text: String)

class Story(
    val title: String, val url: String, val domain: String, val points: Int, val ncomments: Int,
    val by: String, val time: Long?, val text: String, val comments: List<Comment>, val hnUrl: String,
    val id: Long = 0,
)

class Item(val title: String, val link: String, val summary: String, val ts: Long?)
class Feed(val title: String, val items: List<Item>)
class Section(val name: String, val feeds: List<Feed>)

class Hub(
    val builtEpoch: Long, val tzLabel: String, val paperUrl: String,
    val github: GitHub?, val hn: List<Story>, val sections: List<Section>, val errors: List<String>,
)

object Parse {
    private inline fun <T> JSONArray?.list(f: (Int) -> T): List<T> =
        if (this == null) emptyList() else (0 until length()).map(f)

    private fun JSONObject.longOrNull(k: String): Long? = if (isNull(k)) null else optLong(k)

    fun hub(text: String): Hub {
        val o = JSONObject(text)
        require(o.optInt("v") == 1) { "unknown data.json version" }
        val g = o.optJSONObject("github")
        return Hub(
            builtEpoch = o.getLong("built_epoch"),
            tzLabel = o.optString("tz_label"),
            paperUrl = o.optJSONObject("paper")?.optString("url") ?: "",
            github = g?.let(::github),
            hn = o.optJSONArray("hn").list { i ->
                val s = o.getJSONArray("hn").getJSONObject(i)
                Story(
                    s.optString("title"), s.optString("url"), s.optString("domain"), s.optInt("points"),
                    s.optInt("ncomments"), s.optString("by"), s.longOrNull("time"), s.optString("text"),
                    s.optJSONArray("comments").list { j ->
                        val c = s.getJSONArray("comments").getJSONObject(j)
                        Comment(c.optString("by"), c.optString("text"))
                    },
                    s.optString("hn_url"),
                    s.optLong("id"),
                )
            },
            sections = o.optJSONArray("sections").list { i ->
                val sec = o.getJSONArray("sections").getJSONObject(i)
                Section(sec.optString("name"), sec.optJSONArray("feeds").list { j ->
                    val f = sec.getJSONArray("feeds").getJSONObject(j)
                    Feed(f.optString("title"), f.optJSONArray("items").list { k ->
                        val it = f.getJSONArray("items").getJSONObject(k)
                        Item(it.optString("title"), it.optString("link"), it.optString("summary"), it.longOrNull("ts"))
                    })
                })
            },
            errors = o.optJSONArray("errors").list { o.getJSONArray("errors").getString(it) },
        )
    }

    private fun github(g: JSONObject) = GitHub(
        login = g.getString("login"), name = g.optString("name"), url = g.optString("url"),
        followers = g.optInt("followers"), repoCount = g.optInt("repo_count"),
        stars = g.optInt("stars"), forks = g.optInt("forks"),
        commitsYear = g.optInt("commits_year"), prsYear = g.optInt("prs_year"), issuesYear = g.optInt("issues_year"),
        contribYear = g.optInt("contrib_year"), privateYear = g.optInt("private_year"),
        streak = g.optInt("streak"), longest = g.optInt("longest"),
        weeks = g.optJSONArray("weeks").list { i ->
            g.getJSONArray("weeks").getJSONArray(i).let { w ->
                w.list { j -> w.getJSONArray(j).let { d -> Day(d.getString(0), d.getInt(1), d.getInt(2), d.getInt(3)) } }
            }
        },
        repos = g.optJSONArray("repos").list { i ->
            val r = g.getJSONArray("repos").getJSONObject(i)
            Repo(
                r.optString("name"), r.optString("url"), r.optString("desc"), r.optString("lang"),
                r.optInt("stars"), r.optInt("forks"), r.optInt("issues"), r.optInt("prs"), r.optInt("commits"),
                r.longOrNull("pushed"), r.optBoolean("archived"), r.optString("ci"),
            )
        },
    )

    /** Overlay live counts (written by Sync from the public GitHub API) if they are newer than the build. */
    fun applyLive(h: Hub, live: JSONObject) {
        val g = h.github ?: return
        val at = live.optLong("at")
        if (at <= h.builtEpoch * 1000 || live.optString("login") != g.login) return
        g.stars = live.optInt("stars", g.stars)
        g.forks = live.optInt("forks", g.forks)
        g.followers = live.optInt("followers", g.followers)
        live.optJSONObject("repos")?.let { rs ->
            for (r in g.repos) rs.optJSONArray(r.name)?.let { r.stars = it.getInt(0); r.forks = it.getInt(1) }
        }
        g.liveAt = at
    }
}
