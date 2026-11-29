# eink-hub

A morning paper and a GitHub dashboard for a 6" Android e-ink reader (Onyx Boox C69), built entirely by GitHub Actions. No server, nothing running in the background on the device.

**Live page:** https://spearb0lt.github.io/eink-hub/

| Output | What it is | Used by |
|---|---|---|
| `index.html` | E-ink dashboard: GitHub stats (stars, forks, commits, contributions, streak), a 26-week contribution heatmap, and the status of recently pushed repos (★, forks, open issues/PRs, latest CI result), plus live Hacker News and the full News list (see *Web page* below). Star and fork counts refresh live from the GitHub API when the page loads. The page reloads every 30 min while idle. | EinkBro, left open on the device |
| `daily/daily-paper-YYYY-MM-DD.epub` | Daily Paper: the top 20 HN stories with their top comments, then every configured feed's items with summaries | KOReader + the `dailypaper` plugin |
| `daily/latest.json` | Pointer to today's EPUB | `dailypaper.koplugin` |
| `opds.xml` | OPDS catalog containing today's issue | KOReader → OPDS catalog |
| `feeds.opml` | The original feeds, in folders | Any RSS reader (Capy Reader: import) |
| `feeds-archive.opml` | The same folders, pointing at the archive feeds below | Any RSS reader (Capy Reader: import) |
| `feeds-archive-labelled.opml` | `feeds-archive.opml` with " (archive)" added to every folder and feed name, for subscribing next to the original feeds | Capy Reader (import) |
| `feeds/<source>.xml` | One RSS feed per source (and `feeds/hacker-news.xml`): everything the source lists now plus everything seen in the last `archive_days` days | Subscribed via `feeds-archive.opml` |
| `archive.json` | The archive itself; each build reads the previous one from the live site | `build.py` |
| `feed_config.lua` | The feed list for KOReader's built-in News Downloader | KOReader |
| `data.json` | Everything above as one JSON file (~70 KB) | The E-ink Hub Android app |

`build.py` uses only the Python standard library plus `feedparser`. It uses only what each RSS feed publishes (title, summary, link); it never scrapes articles.

## News archive and RSS readers (Capy Reader)

A feed only lists its latest items; The Verge and NPR list just 10. An RSS reader therefore misses whatever came and went while it wasn't refreshing, for example while the e-reader slept. Two ways to subscribe:

- **`feeds.opml`, the original feeds.** The reader fetches each publisher directly and gets only what it lists at refresh time.
- **`feeds-archive.opml`, the archive feeds.** Each hourly build reads the previous `archive.json` from the live site, adds every item the feeds list now, and drops items older than `archive_days` (default **30**; `0` keeps everything). It then writes `feeds/<source>.xml`.
  - A reader subscribed to these gets everything from the last 30 days, even after days offline.
  - Hacker News gets an archive feed of every story that reached the top `hn_stories`, with its latest points and comment count.
- **Safety:** if a build can't read the previous archive for any reason other than a 404 (the very first run), it stops. GitHub Pages then keeps serving the last good site, so the archive never gets reset by accident. Set `ARCHIVE_FRESH=1` to start over on purpose.
- **App and web page:** `data.json` carries the same combined set (current items plus archive), so they show it too. The Daily Paper and the static digest still use the 36 h / 8-per-feed slice.

In **Capy Reader**: *Settings › Import › Import from File*, then pick one of the two OPML files; both keep the folders (Hacker News, Tech, AI & Research, World, India). To keep history on the reader too, set *Keep read articles* to 1 month or Forever. Browse a folder or a single feed from the side menu, filter by *Unread / Today / Starred*, and use *Search articles*. Searches can be saved.

## Web page (`index.html` + `web/hub.js`)

The page offers the same Hacker News and News features as the app. `build.py` renders a static digest (top 12 HN stories, plus 36 h and up to 5 items per feed). `web/hub.js` replaces it with the live versions when it can. Without JavaScript, or if a request fails, the digest stays.

- **Hacker News:**
  - Lists: Top, New, Best, Ask, Show and Jobs, live from the official HN API. They load 30 at a time with **Load more**, down to the end of the list.
  - Search: covers all of HN through Algolia (`typoTolerance=false`, so "rust" doesn't match "Russia"). Sort by *Most relevant* or *Newest first*, and limit to any time, the past day, week, month or year.
  - Threads: tap *N comments* to open the full nested thread on the page (`#item/<id>`), 200 comments at a time. The browser's Back returns to the list where you left it.
  - Safety: HN's comment HTML is copied through an inert document. Only text, paragraphs, italics, bold, code and http(s) links are kept; scripts, event handlers, images and frames are dropped.
- **News:** every item in `data.json`.
  - Filters: category (All or a section), items per source (5, 10, 25 or All; the default is All), and search over titles and summaries. Search shows every match.
  - Sources: tap a source name to show only that source.
  - Summaries open in place.
  - Paging: 150 rows at a time with **Show more**.
- **Remembered choices:** the HN list, sort, date range, news category and per-source limit are kept in the browser's local storage.
- **Reloading:** every 30 minutes, only while you're idle (no input for 10 minutes). It never reloads during a thread or a search. Without JavaScript, a `<noscript>` meta refresh reloads every 30 minutes.

## Android app (`android/`)

A native Kotlin app (no third-party libraries, ~55 KB APK, Android 8+) that shows the same GitHub dashboard, Hacker News and feeds, and **keeps working offline**:

- On open, it shows the last saved `data.json` right away, then refreshes in the background if online and the copy is over 15 minutes old. While it's on screen it refreshes every 30 minutes. A JobScheduler job refreshes hourly whenever the device is online.
- The status line always says when the data was built and fetched, and whether you're offline.
- HN stories open to their top comments, and feed items to their RSS summaries. Both are saved, so they're readable without Wi-Fi.
- Contribution heatmap: tap a square for its date and count. Star, fork and follower counts are overlaid live from the public GitHub API on each refresh.
- E-ink friendly: black on white, no animations or ripples, Page up/down buttons, no smooth scrolling.
- **Paper** launches KOReader, where the `dailypaper` plugin fetches today's EPUB.

### Hacker News and News (app 1.5)

- **HN, the same lists as the website:**
  - Top, New, Best, Ask, Show and Jobs come from the official HN API (Top and New have 500 stories, Best 200).
  - Stories load 30 at a time with **Load more**, down to the end of the list.
- **HN search covers all of Hacker News**, with *Most relevant* or *Newest first*. It uses Algolia's HN Search API with exact matching (`typoTolerance=false`).
- **Full threads:** opening a story loads **every comment**, nested, from `hn.algolia.com/api/v1/items/<id>`. The thread is saved, and the app keeps the last 150 threads you opened.
- **HN offline:**
  - Lists you loaded and threads you opened stay readable.
  - Search then covers only the stories saved on the reader, and the screen says so.
  - Without a saved list, Top falls back to the 20 stories in `data.json`.
- **News:**
  - `data.json` carries **every item each feed currently lists**, with no age limit and no cap (`app_feed_item_limit` and `app_feed_max_age_hours` are `0`; set a number to limit them). That's about 1,100 items and 270 KB, 82 KB gzipped; Hugging Face's feed alone lists its whole archive, about 900 posts. The Daily Paper and the web dashboard still use the 36 h / 8-per-feed digest.
  - The app defaults to **All** per source. It draws 150 rows at a time with **Show more**, which pages the screen only.
  - In the app, pick a category (All, Tech, AI & Research, World, India) and items per source (5, 10, 25 or All).
  - Tap a source name to show only that source.
  - Search covers titles and summaries. It works offline because it searches the saved copy.
  - A feed can't give more than its publisher lists: The Verge and NPR publish only their latest 10.

### Weather (app 1.2)

The **Weather** tab gets its data directly from [Open-Meteo](https://open-meteo.com) on the device. It needs no API key, no account and no Google services.

- **Location:** choose it with an in-app city search (Open-Meteo geocoding). The app remembers up to 6 places, so you can switch between them.
- **What it shows:** current conditions, today's high/low, sunrise and sunset, an hourly forecast (6/12/24/48 hours) and a daily forecast (3/5/7/10/14 days). Units can be °C with km/h or °F with mph. Icons are drawn as plain black shapes.
- **When it refreshes:** when you open the app, when Wi-Fi reconnects, every 30 minutes while it's on screen, on **Refresh**, and from the hourly background job. It skips the fetch if the saved copy is less than 15 minutes old (45 minutes for the job).
- **Offline:** you always see the last fetch, with how old it is. Each fetch saves 16 days and 72 hours, so past hours drop off but the forecast keeps going for days without Wi-Fi.
- **Look (app 1.3):**
  - Place the big temperature on the left, in the centre (default) or on the right.
  - Show or hide the Details, Hourly and Daily sections on the sleep screen and in desk mode. Hiding one leaves room for more forecast days.
  - Choose a 24-hour or 12-hour clock.
  - Choose a light or dark board.
  - Details appear as captioned cells: feels like, humidity, wind, UV, high, low, sunrise, sunset.
- **Layout editors (app 1.4):** *Settings › Look › Lock screen layout* and *Desk layout* are separate. Each has a live preview pinned above the options; tap the preview for full size.
  - **Sections:** show or hide each one and reorder it with ▲▼: Now, Details, Hourly, Rest of today, Days.
  - **Now:** temperature left, centre or right. Show or hide the condition text.
  - **Details:** any of feels like, humidity, wind, UV, high, low, sunrise, sunset, rain chance and rain total for today.
  - **Hourly:** 3–24 h ahead, one entry every 1, 2 or 3 h.
    - Fields: icon, temperature, feels like, humidity, rain %, rain amount, wind, UV, cloud.
    - *Columns:* values stacked under each hour. Sizes shrink and rows hold up to 9 columns, so all requested hours fit.
    - *Table:* a row per hour and a column per field. Rows get shorter to fit; if that isn't enough, the hours split into two tables side by side (up to 5 fields).
    - *Graph:* a temperature line, feels-like as a dashed line, rain-chance bars and icons. Humidity, rain amount, wind, UV and cloud each get a labelled value row under the hours.
  - **Rest of today:** morning, afternoon, evening and tonight. Each shows the worst weather, the temperature range and the highest rain chance.
  - **Days:** 1–10 days, starting today or tomorrow. 1 starting today shows only today.
    - Fields: icon, condition, high/low, rain %, rain amount, wind, sunrise/sunset, UV.
  - **Page:** light or dark, date on or off, footer on or off. Desk mode also has a large, small or no clock.
  - Anything that doesn't fit is shortened or left off; the preview shows the result.
- **Updates:** *Automatic*, or *Only on Refresh*. The app never switches Wi-Fi on; it only uses a connection that's already up. A **Wi-Fi settings** button opens Android's Wi-Fi panel.
- **Desk mode:** a full-screen clock and weather board. By default the reader sleeps on its normal timeout. You can set **Keep awake** to *while charging* or *always*.
- **Sleep screen:** after each fetch the app redraws `Pictures/00-eink-weather.png` at screen size.
  - Select that picture **once** in BOOX *Wallpaper Settings › Lock-screen Screensaver*.
  - BOOX reads the file every time the reader sleeps, so the sleep screen always shows the last fetched weather.
  - The app rewrites the file in place through MediaStore, which only works because the app owns the file. If you delete the file, the app creates it again; select it again after BOOX's picker lists it, which may take a reboot.

Build: `cd android && ./gradlew assembleRelease` (JDK 17, Android SDK 35). Release signing reads `EINKHUB_KEYSTORE`, `EINKHUB_KEYSTORE_PASS` and `EINKHUB_KEY_ALIAS` from the environment. `.github/workflows/android.yml` builds on every change under `android/`. It publishes to the `app-latest` release only when the secrets `EINKHUB_KEYSTORE_B64` and `EINKHUB_KEYSTORE_PASS` are set, so CI APKs share the local signing key.

## Design choices for e-ink

- Pure black and white with 5-step grayscale heatmap cells, no animation, and no web fonts. JavaScript is optional and ES5-only, so it works in the device's 2021-era Android WebView (Chrome 93).
- The EPUB is plain EPUB 3 with an NCX fallback, small enough to download in a second or two.
- The KOReader plugin never turns on Wi-Fi by itself. It checks at most every 20 minutes, on start and on resume, and keeps the last 7 issues.

## Setup (fork it)

The complete, step-by-step setup of everything (site, app, sleep screen, Capy Reader, KOReader, Kiwix, puzzles), with the exact settings used, is in **[docs/SETUP.md](docs/SETUP.md)**. The short version:

1. Edit `config.json`: your GitHub user, `site_url`, your feeds and UTC offset.
2. In repo Settings → Pages, set Source to **GitHub Actions**.
3. Optional: add a secret `GH_STATS_TOKEN` (a PAT with `read:user`) to include private contribution counts. Otherwise the built-in `GITHUB_TOKEN` is used.
4. Copy `koreader/dailypaper.koplugin` to `koreader/plugins/` on the device and edit `SITE` in `main.lua`.

The workflow runs hourly. GitHub disables schedules in public repos after 60 days without repository activity, so the workflow makes an empty keep-alive commit when the last commit is 45 days old.

Run locally: `pip install -r requirements.txt && GITHUB_TOKEN=$(gh auth token) python build.py`, then open `site/index.html`.
