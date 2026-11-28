# eink-hub

A morning paper and a GitHub dashboard for a 6" Android e-ink reader (Onyx Boox C69), built entirely by GitHub Actions. No server, nothing running in the background on the device.

**Live page:** https://spearb0lt.github.io/eink-hub/

| Output | What it is | Used by |
|---|---|---|
| `index.html` | E-ink dashboard: GitHub stats (stars, forks, commits, contributions, streak), a 26-week contribution heatmap, and the status of recently pushed repos (★, forks, open issues/PRs, latest CI result), plus Hacker News and headlines. Star and fork counts refresh live from the GitHub API when the page loads. The page reloads itself every 30 min. | EinkBro, left open on the device |
| `daily/daily-paper-YYYY-MM-DD.epub` | Daily Paper: the top 20 HN stories with their top comments, then every configured feed's items with summaries | KOReader + the `dailypaper` plugin |
| `daily/latest.json` | Pointer to today's EPUB | `dailypaper.koplugin` |
| `opds.xml` | OPDS catalog containing today's issue | KOReader → OPDS catalog |
| `feeds.opml` | The feed list | Capy Reader (import) |
| `feed_config.lua` | The feed list for KOReader's built-in News Downloader | KOReader |

`build.py` uses only the Python standard library plus `feedparser`. It uses only what each RSS feed publishes (title, summary, link); it never scrapes articles.

## Design choices for e-ink

- Pure black and white with 5-step grayscale heatmap cells, no animation, and no web fonts. JavaScript is optional and ES5-only, so it works in the device's 2021-era Android WebView (Chrome 93).
- The EPUB is plain EPUB 3 with an NCX fallback, small enough to download in a second or two.
- The KOReader plugin never turns on Wi-Fi by itself. It checks at most every 20 minutes, on start and on resume, and keeps the last 7 issues.

## Setup (fork it)

1. Edit `config.json`: your GitHub user, `site_url`, your feeds and UTC offset.
2. In repo Settings → Pages, set Source to **GitHub Actions**.
3. Optional: add a secret `GH_STATS_TOKEN` (a PAT with `read:user`) to include private contribution counts. Otherwise the built-in `GITHUB_TOKEN` is used.
4. Copy `koreader/dailypaper.koplugin` to `koreader/plugins/` on the device and edit `SITE` in `main.lua`.

The workflow runs hourly. GitHub disables schedules in public repos after 60 days without repository activity, so the workflow makes an empty keep-alive commit when the last commit is 45 days old.

Run locally: `pip install -r requirements.txt && GITHUB_TOKEN=$(gh auth token) python build.py`, then open `site/index.html`.
