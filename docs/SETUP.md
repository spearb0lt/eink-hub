# E-ink Hub: complete setup guide

This guide rebuilds the whole setup without any AI help: the GitHub site, the E-ink Hub Android app, weather on the BOOX sleep screen, Capy Reader with the original and the archive feeds, KOReader, offline Wikipedia, and the puzzle apps. It was written from a setup that runs on an Onyx BOOX C69 (Android 11, 758 × 1024, BOOX firmware 3.2.2) driven from a Windows 11 PC. Every value below is the one used there.

For what each feature does, see [`README.md`](../README.md). This file is about **how to set it up**.

## Contents

1. [What you get](#1-what-you-get)
2. [What you need](#2-what-you-need)
3. [The site: fork, configure, publish](#3-the-site-fork-configure-publish)
4. [The E-ink Hub Android app](#4-the-e-ink-hub-android-app)
5. [Weather, and weather on the BOOX sleep screen](#5-weather-and-weather-on-the-boox-sleep-screen)
6. [Capy Reader: original feeds, archive feeds, or both](#6-capy-reader-original-feeds-archive-feeds-or-both)
7. [KOReader: Daily Paper, News Downloader, OPDS](#7-koreader-daily-paper-news-downloader-opds)
8. [Kiwix: offline Wikipedia and docs](#8-kiwix-offline-wikipedia-and-docs)
9. [Simon Tatham's Puzzles and Forkyz](#9-simon-tathams-puzzles-and-forkyz)
10. [The web page](#10-the-web-page)
11. [Gotchas and troubleshooting](#11-gotchas-and-troubleshooting)
12. [Undo](#12-undo)

---

## 1. What you get

| Piece | Where it runs | What it gives you |
|---|---|---|
| `build.py` + `.github/workflows/build.yml` | GitHub Actions, hourly | Publishes the site at `https://<user>.github.io/eink-hub/`: dashboard, Daily Paper EPUB, OPDS, `data.json`, the original and archive OPML files, and the 30-day archive feeds |
| `web/hub.js` | Any browser, including EinkBro on the reader | Live Hacker News (lists, search, threads) and the full News list (categories, per-source limit, search) |
| `android/` (E-ink Hub app) | The reader | GitHub, HN, News and Weather tabs; offline copy; Desk mode; the weather image on the sleep screen; lock screen and desk layout editors |
| `koreader/dailypaper.koplugin` | KOReader on the reader | Downloads today's Daily Paper EPUB |
| Capy Reader (third-party RSS app) | The reader | RSS reading with folders, filters and search, fed by the original feeds and/or the archive feeds |
| Kiwix (third-party) | The reader | Offline Wikipedia, DevDocs and Stack Exchange |

## 2. What you need

**PC**
- Git, plus **adb** (Google's platform-tools: `https://dl.google.com/android/repository/platform-tools-latest-windows.zip`). In this guide, `adb` means the full path to `adb.exe`.
- Python 3.12 or newer, to build the site locally (CI does it anyway): `python -m venv .venv`, then `.venv/Scripts/pip install -r requirements.txt` (only `feedparser`).
- Only if you build the app yourself: JDK 17 and Android SDK 35 (platform `android-35`, build-tools 35.0.0). Gradle comes from the wrapper (`android/gradlew`, Gradle 8.10.2).
- Optional: GitHub CLI (`gh`), for secrets and re-running workflows.

**Reader**
- Android 8 or newer for the app; Android 10 or newer for the sleep-screen image. The sleep-screen part is specific to BOOX.
- USB debugging enabled. On this BOOX: *Apps → menu (top right) → App management → USB Debug Mode*. Connect a data cable, run `adb devices -l`, and tap **Allow** on the reader. The line must say `device`, not `unauthorized`.
- Download **arm64-v8a** APKs: `adb shell getprop ro.product.cpu.abilist` lists `arm64-v8a` first.

**Git Bash only:** prefix adb commands that use `/sdcard/...` paths with `MSYS_NO_PATHCONV=1`. Otherwise Git Bash rewrites the path.

---

## 3. The site: fork, configure, publish

1. **Fork** the repository (or create your own from it). It must be public for free GitHub Pages.
2. **Edit `config.json`.** These are the values used here:

   | Key | Value used | Meaning |
   |---|---|---|
   | `github_user` | your GitHub login | Whose stats the dashboard shows |
   | `site_url` | `https://<user>.github.io/eink-hub` | Used in links, OPDS, the app, and the archive (each build reads `<site_url>/archive.json`) |
   | `utc_offset_minutes` / `timezone_label` | `330` / `IST` | Times on the dashboard and in the paper |
   | `hn_stories` / `hn_comments_per_story` | `20` / `3` | Hacker News stories in `data.json` and the paper |
   | `dashboard_repos` | `12` | Repositories shown on the dashboard |
   | `feed_item_limit` / `feed_max_age_hours` | `8` / `36` | The Daily Paper and static digest: at most 8 items per feed, from the last 36 h |
   | `app_feed_item_limit` / `app_feed_max_age_hours` | `0` / `0` | `data.json` (app and web page): `0` means no cap and no age limit |
   | `archive_days` | `30` | How long the archive keeps items that a feed no longer lists (`0` = forever) |
   | `sections` | see the table below | Categories and their feeds |

   Feeds used (category, title, URL):

   | Category | Title | Feed URL |
   |---|---|---|
   | Tech | Ars Technica | `https://feeds.arstechnica.com/arstechnica/index` |
   | Tech | The Verge | `https://www.theverge.com/rss/index.xml` |
   | Tech | TechCrunch | `https://techcrunch.com/feed/` |
   | Tech | Lobsters | `https://lobste.rs/rss` |
   | AI & Research | Hugging Face Blog | `https://huggingface.co/blog/feed.xml` |
   | AI & Research | MIT Technology Review | `https://www.technologyreview.com/feed/` |
   | World | BBC World | `https://feeds.bbci.co.uk/news/world/rss.xml` |
   | World | NPR News | `https://feeds.npr.org/1001/rss.xml` |
   | World | Al Jazeera | `https://www.aljazeera.com/xml/rss/all.xml` |
   | India | The Hindu | `https://www.thehindu.com/news/national/feeder/default.rss` |
   | India | NDTV India | `https://feeds.feedburner.com/ndtvnews-india-news` |

   `feeds.opml` also adds Hacker News: `https://hnrss.org/frontpage?points=100`. The archive has its own HN feed (see §6).

3. **Turn on GitHub Pages:** *Settings → Pages → Source: GitHub Actions*.
4. **Optional secret** `GH_STATS_TOKEN`: a classic personal access token with `read:user`, so private contributions count. Without it, the built-in `GITHUB_TOKEN` is used.
5. **Run it:** *Actions → build → Run workflow*. It also runs on every push and hourly at minute 17.
6. **Check** that these exist under your `site_url`:

   | File | Use |
   |---|---|
   | `index.html`, `hub.js` | Dashboard and web page |
   | `daily/latest.json`, `daily/daily-paper-YYYY-MM-DD.epub` | Daily Paper |
   | `opds.xml` | OPDS catalog for KOReader |
   | `data.json` | Data for the Android app and the web page |
   | `feeds.opml` | **Original** feeds, in folders |
   | `feeds-archive.opml` | **Archive** feeds, same folder names |
   | `feeds-archive-labelled.opml` | Archive feeds with ` (archive)` added to every folder and feed name, for using next to the originals |
   | `feeds/<source>.xml`, `feeds/hacker-news.xml` | The 12 archive feeds |
   | `archive.json` | The archive itself (read by the next build) |
   | `feed_config.lua` | KOReader News Downloader feed list |

**How the archive works:** each build downloads the previous `archive.json` from the live site. It adds every item the feeds list now, drops items older than `archive_days`, and publishes again.

**About the first run and failures:**
- On the very first run, `archive.json` doesn't exist yet. The 404 is expected, and the build starts the archive empty.
- On any later run, if `archive.json` can't be read, the build **stops on purpose**. Pages then keeps serving the last good site and archive.
- To start the archive over deliberately, run the build with the environment variable `ARCHIVE_FRESH=1`.

**Known GitHub glitch:** a run can fail in the *deploy-pages* step with `Fetching artifact metadata failed ... No artifacts named "github-pages"`. That's a GitHub-side glitch. Re-run the failed job (*Actions → the run → Re-run failed jobs*, or `gh run rerun <run-id> --failed`).

**Build locally (optional):**

```bash
.venv/Scripts/python.exe build.py      # with GITHUB_TOKEN set (for example $(gh auth token)) for the GitHub stats
```

The output goes to `site/`, which git ignores.

---

## 4. The E-ink Hub Android app

**Option A: the CI-built APK.**
- `.github/workflows/android.yml` builds on every change under `android/`. It publishes `eink-hub.apk` to the release **`app-latest`**, but only when the repository secrets `EINKHUB_KEYSTORE_B64` (the keystore, base64-encoded) and `EINKHUB_KEYSTORE_PASS` are set. Without them, the APK is debug-signed and only kept as a workflow artifact.
- Download it from `https://github.com/<user>/eink-hub/releases/download/app-latest/eink-hub.apk`. The reference reader uses `spearb0lt`.
- Install: `adb install -r eink-hub.apk`.

**Option B: build it yourself.**

0. **Tools on Windows, no admin rights.** This is the exact set used here, all in `%LOCALAPPDATA%\android-build`. Run the commands in Git Bash:

   | Tool | Download | SHA-256 |
   |---|---|---|
   | JDK 17 (Eclipse Temurin 17.0.21.1+2, zip) | `https://github.com/adoptium/temurin17-binaries/releases/download/jdk-17.0.21.1%2B2/OpenJDK17U-jdk_x64_windows_hotspot_17.0.21.1_2.zip` | `eafba0944f777abdc74d5aad16049c9b5a1275b6ce99e2939ba9f7f3e6f08c87` |
   | Android command-line tools | `https://dl.google.com/android/repository/commandlinetools-win-15859902_latest.zip` | `90ae805d20434428bffcb699c290860f19bb5f66a67e6b330067e3de801fb04a` |
   | Gradle 8.10.2 (only to create the wrapper; the repo already has it) | `https://services.gradle.org/distributions/gradle-8.10.2-bin.zip` | published next to it as `.sha256` |

   ```bash
   B="$LOCALAPPDATA/android-build"; mkdir -p "$B/dl" && cd "$B/dl"
   curl -fLo jdk17.zip "<JDK URL>" && curl -fLo cmdtools.zip "<command-line tools URL>"
   sha256sum jdk17.zip cmdtools.zip                       # compare with the table
   cd "$B" && unzip -q dl/jdk17.zip -d . && mv jdk-17* jdk17
   mkdir -p sdk/cmdline-tools && unzip -q dl/cmdtools.zip -d sdk/cmdline-tools && mv sdk/cmdline-tools/cmdline-tools sdk/cmdline-tools/latest
   ```

   Install SDK platform 35 and build-tools 35.0.0. `sdkmanager.bat` **fails if the path has a space**, for example a user folder named `Jane Doe`. Use the short 8.3 path. To get it, run `cmd /c 'for %I in ("%LOCALAPPDATA%") do @echo %~sI'` in **PowerShell** (not Git Bash), then add `\android-build`:

   ```bash
   S='C:\Users\JANEDO~1\AppData\Local\android-build'      # your short path
   export JAVA_HOME="$S\\jdk17"
   yes | cmd //c "$S\\sdk\\cmdline-tools\\latest\\bin\\sdkmanager.bat --sdk_root=$S\\sdk --licenses" >/dev/null
   cmd //c "$S\\sdk\\cmdline-tools\\latest\\bin\\sdkmanager.bat --sdk_root=$S\\sdk platforms;android-35 build-tools;35.0.0"
   ```

   `android/local.properties`, with forward slashes (backslashes need escaping in this file): `sdk.dir=C:/Users/<you>/AppData/Local/android-build/sdk`.

1. Create a signing key once, and **back it up**. Every later build must use the same key, or it won't install over the existing app.

   ```bash
   keytool -genkeypair -v -keystore eink-hub-release.jks -alias einkhub -keyalg RSA -keysize 2048 -validity 10000
   ```

   The build reads the alias `einkhub` by default. Set `EINKHUB_KEY_ALIAS` to use another one. The key password must equal the store password, because the build uses one password for both.

   The key used here was made non-interactively with a hex password, a PKCS12 store and RSA 3072. A password starting with `-` breaks keytool, which reads it as an option, so use hex.

   ```bash
   PASS=$(python -c "import secrets;print(secrets.token_hex(20))")
   printf 'EINKHUB_KEYSTORE_PASS=%s\n' "$PASS" > keystore-password.txt
   keytool -genkeypair -keystore eink-hub-release.jks -storetype PKCS12 -alias einkhub -keyalg RSA -keysize 3072 \
     -validity 10000 -storepass "$PASS" -keypass "$PASS" -dname "CN=<you> eink-hub"
   ```

   Keep `eink-hub-release.jks` and `keystore-password.txt` somewhere private, such as a private repository or a password manager. **Never commit them to this public repository**; `.gitignore` already excludes `*.jks`.

2. Build:

   ```bash
   export JAVA_HOME=<path to JDK 17>
   export EINKHUB_KEYSTORE=<path>/eink-hub-release.jks
   export EINKHUB_KEYSTORE_PASS=<password>        # or: export $(cat keystore-password.txt)
   cd android && ./gradlew assembleRelease --no-daemon
   adb install -r app/build/outputs/apk/release/app-release.apk
   ```

   `android/local.properties` must contain `sdk.dir=<path to the Android SDK>`. This file is git-ignored.

3. For CI, put the same key into the secrets: `base64 -w0 eink-hub-release.jks` goes into `EINKHUB_KEYSTORE_B64`, plus `EINKHUB_KEYSTORE_PASS`.

You can't install an older `versionCode` over a newer one (Android refuses). Uninstall first if you must go back; that clears the app's saved data.

---

## 5. Weather, and weather on the BOOX sleep screen

**Weather in the app**
1. Open E-ink Hub. Go to **Weather → Choose location** (or *Settings → Search for a place*), type a city, tap **Search**, and pick a result. This needs Wi-Fi. Results come from Open-Meteo's geocoding; no account or key is needed.
2. *Weather → Settings* has:
   - Forecast days (3/5/7/10/14) and hours (6/12/24/48) for the Weather tab.
   - Units: °C with km/h, or °F with mph.
   - *Look*: Weather tab alignment, and a 24- or 12-hour clock everywhere.
   - *Updates*: **Automatic** or **Only on Refresh**. The app never switches Wi-Fi on itself; the *Wi-Fi settings* button opens Android's Wi-Fi panel.
   - *Desk mode keep-awake*: Off, While charging, or Always.

**Sleep-screen image (BOOX only, Android 10+)**

After each weather refresh, the app redraws **`Pictures/00-eink-weather.png`** at screen size. BOOX shows the selected lock-screen picture every time the reader sleeps, and it re-reads the file each time. So you select it **once**, and from then on the sleep screen always shows the last fetched weather.

1. In *Weather → Settings → Sleep screen*, set **On**, then tap **Redraw now**. This creates the file. The app must create it itself: Android 11 lets an app overwrite only files it created. **Don't** `adb push` a file with that name, or the app can't update it later. If a file with that name already exists and the app didn't make it, delete it first:

   ```bash
   MSYS_NO_PATHCONV=1 adb shell rm -f /sdcard/Pictures/00-eink-weather.png
   ```

2. **Reboot the reader once.** BOOX's wallpaper list is cached and only picked up the new picture after a reboot.
3. Tap **BOOX wallpapers** in the same settings section. It opens `com.onyx/.common.screen.ui.WallpaperActivity`: *Wallpaper Settings*, *Local* tab.
4. Find **`00-eink-weather`**. The list is sorted by date added, not by name: here it was on page 17 of 20, so swipe through the pages.
5. Tap it, tap **Settings** at the bottom, then choose **Lock-screen Screensaver**.
6. Press power to test. The sleep screen should show the weather.

If you delete the file later, the app makes a new one. Select it again (steps 2–5).

**Layouts** (*Settings → Look → Lock screen layout ›* / *Desk layout ›*): each editor has a live preview above the options. All the options are listed in the README. The lock screen on the reference reader used:
- Sections Now, Details, Hourly and Rest of today on; Days off.
- Big temperature on the left.
- Hourly: Graph, 12 h ahead, one entry every 1 h, with fields Icon, Temp, Humidity and Rain %.
- Details cells: Feels like, Humidity, Wind, UV, High, Low, Sunrise, Sunset.

---

## 6. Capy Reader: original feeds, archive feeds, or both

Capy Reader (`com.capyreader.app`, version used: 2026.11.1217, from F-Droid or `https://github.com/jocmp/capyreader`) with a **Local** account. No sign-in is needed.

### Which feeds?

- **Original feeds** (`feeds.opml`): Capy fetches each publisher directly. It only gets what the feed lists at that moment (The Verge and NPR: 10 items). Articles published and dropped while the reader is asleep or offline are missed. Capy keeps whatever it has downloaded.
- **Archive feeds** (`feeds-archive.opml`): the hourly build collects every item and keeps 30 days. Capy catches up on everything after being offline for up to 30 days.
  - Each item has a text summary of up to 900 characters; use *Extract Full Content* for the full article.
  - Items are up to about 1 h behind the publisher.
  - They depend on the site being up.
- **Both** (what the reference reader uses): import the originals and `feeds-archive-labelled.opml`. The archive set then sits in its own folders named `… (archive)`. Every article appears twice: once in its original feed, once in its archive feed.

### Settings used

*Settings → Account*:
- Refresh Feeds: **Every 2 hours**
- Refresh on Wi-Fi only: **off**

*Settings → Advanced*:
- Keep read articles: **3 months**. That's longer than the archive's 30 days, so nothing is lost by keeping both.

### Adding the original feeds

The reference reader added the 12 original feeds one at a time through Capy's share option, from the PC. This is why they have no folders:

```bash
adb shell am start -a android.intent.action.SEND -t text/plain --es android.intent.extra.TEXT <feed-url> -n com.capyreader.app/.AddLinkActivity
```

Do this for each URL in the feed table in §3, plus `https://hnrss.org/frontpage?points=100`. Alternatively, import `feeds.opml` with the steps below; you then get folders.

### Importing an OPML file (archive feeds, or the originals with folders)

On this BOOX, Android's file picker has three quirks:
- It **can't open the Download folder**: tapping the folder does nothing.
- It doesn't recognise `.opml` files.
- It ignored adb-injected taps on files. A finger tap on the reader works.

What works:

1. Download the file on the PC, for example `feeds-archive-labelled.opml` from your `site_url`.
2. Copy it to the **root** of the reader's storage with an **`.xml`** extension (Capy's picker accepts `text/xml`, `text/x-opml` and `application/*`):

   ```bash
   MSYS_NO_PATHCONV=1 adb push feeds-archive-labelled.opml /sdcard/eink-hub-archive-feeds.xml
   ```

3. In Capy: *☰ → Settings (gear) → Account → **Import from File***.
4. In the picker: *☰ → **C69_M_STAR*** (the reader's internal storage; the name is the device model). Switch to list view if needed, scroll to the files below the folders, and **tap the `.xml` file with your finger**.
5. Capy imports it. Opening ☰ shows the folders: *Hacker News (archive)*, *Tech (archive)*, *AI & Research (archive)*, *World (archive)*, *India (archive)*. Each holds that category's feeds. Capy refreshes all 12 feeds right away.

### Using it
- **Choose what to see:** ☰ → a folder, or a single feed inside it. *Today* shows only today's articles.
- **Filters:** the bottom bar switches between Starred (★), Unread (●) and All.
- **Search:** 🔍 at the top searches the list you're in, so open a folder first to search one topic. Saved searches appear under *Searches* in ☰.
- **Remove a set:** open a feed, then *⋮ → Unsubscribe → Unsubscribe*. This deletes that feed's articles in Capy.

### Why the archive feeds have their own item IDs
Capy uses an item's `guid` as the article ID; it falls back to the link when there's no `guid`. When two feeds share an ID, the article belongs to whichever feed refreshed last. Its code does `INSERT … ON CONFLICT(id) DO UPDATE SET feed_id = excluded.feed_id`.

That's why archive items carry their own guid, `eink-hub:<first 24 hex chars of the SHA-1 of the item's link>`. The title is used for items without a link, and HN items get `eink-hub:hn-<story id>`. The archive copies then never collide with the original feeds. They also avoid NDTV's `#publisher=newsstand` link fragments, which left the NDTV archive feed empty in Capy when links were used as guids.

If you imported the archive feeds before this change (commit `67d7f99`), unsubscribe them and import again; otherwise each article shows twice inside the archive folders.

---

## 7. KOReader: Daily Paper, News Downloader, OPDS

KOReader F-Droid build `org.koreader.launcher.fdroid`, v2026.07.1, arm64-v8a.

- **Daily Paper plugin:** copy `koreader/dailypaper.koplugin` from this repo to `/sdcard/koreader/plugins/dailypaper.koplugin` on the reader, and set `SITE` in `main.lua` to your `site_url`.
  - On start or resume, it fetches `daily/latest.json` and downloads today's EPUB into `/sdcard/Books/Daily Paper/`. It keeps 7 issues, checks at most every 20 minutes, and never switches Wi-Fi on.
  - It's a plugin because the F-Droid build ignores user patches (`koreader/patches/`).
- **News Downloader:** copy `feed_config.lua` from the site to `/sdcard/koreader/news/feed_config.lua`.
- **OPDS:** in KOReader, add a catalog with the URL `<site_url>/opds.xml`.

---

## 8. Kiwix: offline Wikipedia and docs

Kiwix `org.kiwix.kiwixmobile.standalone` 4.0.1, the arm64 build from the GitHub releases (`https://github.com/kiwix/kiwix-android/releases`). Its ZIM files live in **`/sdcard/Kiwix/`**.

1. Download the ZIMs from `https://download.kiwix.org/zim/` together with their `.sha256` files, and verify them on the PC:

   ```bash
   f=wikipedia_en_top_nopic_2026-09.zim
   curl -LO https://download.kiwix.org/zim/wikipedia/$f
   curl -LO https://download.kiwix.org/zim/wikipedia/$f.sha256
   echo "$(cut -d' ' -f1 $f.sha256)  $f" | sha256sum -c -
   ```

2. Push them, and check the hash again on the reader:

   ```bash
   MSYS_NO_PATHCONV=1 adb push $f /sdcard/Kiwix/$f
   MSYS_NO_PATHCONV=1 adb shell sha256sum /sdcard/Kiwix/$f
   ```

3. Let Kiwix read all storage once:

   ```bash
   adb shell appops set org.kiwix.kiwixmobile.standalone MANAGE_EXTERNAL_STORAGE allow
   ```

4. In Kiwix, go to **Library** and **swipe down** to rescan. New files only show up after that.

Files on the reference reader (about 4.3 GB):

| Folder on download.kiwix.org | Files |
|---|---|
| `wikipedia/` | `wikipedia_en_top_nopic_2026-09.zim` (2.7 GB, "Best of Wikipedia", 50,000 articles, text only), `wikipedia_en_top_mini_2026-09.zim` (297 MB, same articles, intro only), `wikipedia_en_computer_nopic_2026-09.zim` (517 MB) |
| `devdocs/` | `devdocs_en_{bash,c,cpp,git,numpy,pandas,python,pytorch,scikit-learn}_2026-10.zim` |
| `stack_exchange/` | `ai.stackexchange.com_en_all_2026-10.zim`, `cs.stackexchange.com_en_all_2026-10.zim`, `datascience.stackexchange.com_en_all_2026-10.zim` |

Check free space first with `adb shell df -h /data`. The full English Wikipedia (`wikipedia_en_all_*`) is 13–119 GB, too big for this reader.

---

## 9. Simon Tatham's Puzzles and Forkyz

Both come from the F-Droid repo. The SHA-256 values were checked against F-Droid's `index-v2.json`:

| App | Package | Version code | APK URL | SHA-256 |
|---|---|---|---|---|
| Simon Tatham's Puzzles | `name.boyle.chris.sgtpuzzles` | 149 (2025-09-12) | `https://f-droid.org/repo/name.boyle.chris.sgtpuzzles_149.apk` | `6b36d5537984523c57984a784156eb853a92c940fded286483687484f3d652e4` |
| Forkyz (crosswords) | `app.crossword.yourealwaysbe.forkyz` | 8700000 (87) | `https://f-droid.org/repo/app.crossword.yourealwaysbe.forkyz_8700000.apk` | `6abd2d03323ef93f18fa446ed1026372dec568301f85a0d9dcfd5c3b3a45c864` |

```bash
curl -LO <APK URL>
sha256sum <file>          # must match the table
adb install <file>
```

For the current version code and hash, see `https://f-droid.org/api/v1/packages/<package>` and the `index-v2.json` entry.

- **Puzzles** opens in a dark theme; look in its settings (gear) for a light one, which reads better on e-ink.
- **Forkyz** starts empty: tap **+** to download crosswords.

---

## 10. The web page

Open `site_url` in any browser; on the reader, EinkBro works.
- Hacker News: lists, search and threads.
- News: categories, items per source (5/10/25/All), search, and tap a source to show only it.
- Your choices are remembered per browser.
- Without JavaScript, the page shows the static digest.

---

## 11. Gotchas and troubleshooting

| Symptom | Cause and fix |
|---|---|
| Sleep screen doesn't change | The picture wasn't selected as *Lock-screen Screensaver* (§5), or the file isn't the app's (the app's *Settings → Sleep screen* shows "Last write failed"). Delete the file, *Redraw now*, reboot, and select it again. |
| `00-eink-weather` missing in BOOX Wallpaper Settings | The list is cached: reboot. The list is sorted by date added, so check the later pages. |
| Capy shows an archive feed with "Nothing here" | Check the feed opens in a browser; then *☰ → refresh*. Items need unique guids (see §6). |
| Capy shows each article twice inside an *(archive)* folder | Archive feeds imported before `67d7f99`: unsubscribe and import again (§6). |
| File picker won't open Download, or doesn't list the file | Put the file at the storage root with an `.xml` extension, and tap it with your finger (§6). |
| Build stops with `archive: could not read …` | Intended. The previous archive couldn't be downloaded, so the build refused to overwrite it. Re-run later, or deliberately use `ARCHIVE_FRESH=1`. |
| deploy-pages fails with "artifact metadata" | GitHub glitch: *Re-run failed jobs*. |
| App update says "signatures do not match" | It was built with a different key. Use the original keystore, or uninstall first (loses the app's data). |
| Reader never sleeps | Check `adb shell settings get system screen_off_timeout`: `600000` = 10 min; `2147483647` = about 24 days. Set the sleep time in BOOX settings. Desk mode with keep-awake *Always* also keeps the screen on while it's open. |

---

## 12. Undo

- **App:**
  1. In BOOX Wallpaper Settings, choose another *Lock-screen Screensaver* first. Otherwise the last weather picture stays as the sleep screen.
  2. Delete the picture: `MSYS_NO_PATHCONV=1 adb shell rm -f /sdcard/Pictures/00-eink-weather.png`.
  3. Uninstall: `adb uninstall io.github.spearb0lt.einkhub`.
- **Capy feeds:** unsubscribe per feed (§6). To remove Capy itself: `adb uninstall com.capyreader.app`.
- **Kiwix files:** `MSYS_NO_PATHCONV=1 adb shell rm /sdcard/Kiwix/<file>.zim`.
- **Puzzles and Forkyz:** `adb uninstall name.boyle.chris.sgtpuzzles` and `adb uninstall app.crossword.yourealwaysbe.forkyz`.
- **Archive:** set `archive_days`, or delete it by running a build with `ARCHIVE_FRESH=1`.

Nothing in this guide needs root, an unlocked bootloader, or changes to system files.
