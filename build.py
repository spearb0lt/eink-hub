#!/usr/bin/env python3
"""Build the e-ink hub site.

Outputs (in ./site):
  index.html               e-ink dashboard: GitHub stats + heatmap + repo status, HN, headlines
  daily/<file>.epub        today's "Daily Paper" EPUB (HN + all configured feeds)
  daily/latest.json        pointer the KOReader plugin reads to find today's EPUB
  opds.xml                 OPDS catalog (browse/download the paper from KOReader manually)
  feeds.opml               the same feed list, for importing into an RSS app (Capy Reader)
  feed_config.lua          the same feed list, for KOReader's built-in News Downloader
  data.json                everything above as data, for the E-ink Hub Android app (android/)

Only the RSS-provided summary of each article is used (no article scraping).
Runs with the standard library + feedparser.
"""
import calendar
import concurrent.futures as cf
import datetime as dt
import email.utils
import hashlib
import html
import json
import os
import re
import shutil
import sys
import time
import urllib.error
import urllib.request
import uuid
import zipfile
from pathlib import Path

import feedparser

ROOT = Path(__file__).resolve().parent
CFG = json.loads((ROOT / "config.json").read_text(encoding="utf-8"))
OUT = ROOT / "site"
TZ = dt.timezone(dt.timedelta(minutes=CFG["utc_offset_minutes"]))
TZ_LABEL = CFG["timezone_label"]
UA = "eink-hub/1.0 (+https://github.com/%s/eink-hub)" % CFG["github_user"]
NOW = dt.datetime.now(TZ)
TODAY = NOW.date()
EPUB_NAME = "daily-paper-%s.epub" % TODAY.isoformat()

_CTRL = re.compile(r"[\x00-\x08\x0b\x0c\x0e-\x1f\x7f]")


# ----------------------------------------------------------------- helpers
def log(*a):
    print(*a, file=sys.stderr, flush=True)


def http_get(url, headers=None, data=None, timeout=25, tries=3):
    h = {"User-Agent": UA}
    h.update(headers or {})
    last = None
    for i in range(tries):
        try:
            req = urllib.request.Request(url, data=data, headers=h)
            with urllib.request.urlopen(req, timeout=timeout) as r:
                return r.read()
        except (urllib.error.URLError, TimeoutError, ConnectionError) as e:
            last = e
            if isinstance(e, urllib.error.HTTPError) and e.code in (401, 403, 404):
                break
            time.sleep(1.5 * (i + 1))
    raise RuntimeError("GET %s failed: %s" % (url, last))


def get_json(url, headers=None, data=None):
    return json.loads(http_get(url, headers=headers, data=data))


def esc(s):
    return html.escape(_CTRL.sub("", s or ""), quote=True)


def html_to_text(s):
    """Very small HTML -> plain text (paragraph breaks kept as \n\n)."""
    s = s or ""
    s = re.sub(r"(?is)<(script|style).*?</\1>", " ", s)
    s = re.sub(r"(?i)<br\s*/?>", "\n", s)
    s = re.sub(r"(?i)</?(p|div|li|ul|ol|h\d|blockquote|pre|tr)[^>]*>", "\n\n", s)
    s = re.sub(r"<[^>]+>", "", s)
    s = html.unescape(s)
    s = re.sub(r"[ \t\r\f\v]+", " ", s)
    s = re.sub(r"\n\s*\n\s*(\n\s*)*", "\n\n", s)
    return _CTRL.sub("", s).strip()


def truncate(s, n):
    if len(s) <= n:
        return s
    cut = s[:n].rsplit(" ", 1)[0]
    return cut.rstrip(" ,.;:") + " …"


def paras(text):
    return "".join("<p>%s</p>" % esc(p) for p in text.split("\n\n") if p.strip())


def ago(ts):
    if not ts:
        return ""
    secs = (NOW - ts).total_seconds()
    if secs < 3600:
        return "%dm ago" % max(1, secs // 60)
    if secs < 86400:
        return "%dh ago" % (secs // 3600)
    days = int(secs // 86400)
    if days < 60:
        return "%dd ago" % days
    return ts.strftime("%b %Y")


def parse_iso(s):
    if not s:
        return None
    return dt.datetime.fromisoformat(s.replace("Z", "+00:00")).astimezone(TZ)


# ----------------------------------------------------------------- Hacker News
HN = "https://hacker-news.firebaseio.com/v0"


def hn_item(i):
    try:
        return get_json("%s/item/%d.json" % (HN, i))
    except Exception as e:
        log("hn item", i, e)
        return None


def fetch_hn():
    ids = get_json(HN + "/topstories.json")[: CFG["hn_stories"]]
    with cf.ThreadPoolExecutor(12) as ex:
        stories = [s for s in ex.map(hn_item, ids) if s and s.get("type") == "story"]
        want = []
        for s in stories:
            want.extend((s["id"], k) for k in (s.get("kids") or [])[: CFG["hn_comments_per_story"] + 2])
        comments = dict(zip(want, ex.map(lambda t: hn_item(t[1]), want)))
    out = []
    for s in stories:
        cs = []
        for k in (s.get("kids") or [])[: CFG["hn_comments_per_story"] + 2]:
            c = comments.get((s["id"], k))
            if c and not c.get("deleted") and not c.get("dead") and c.get("text"):
                cs.append({"by": c.get("by", "?"), "text": truncate(html_to_text(c["text"]), 1200)})
            if len(cs) >= CFG["hn_comments_per_story"]:
                break
        out.append({
            "id": s["id"],
            "title": s.get("title", ""),
            "url": s.get("url") or "https://news.ycombinator.com/item?id=%d" % s["id"],
            "domain": re.sub(r"^www\.", "", urllib.request.urlparse(s.get("url") or "https://news.ycombinator.com").netloc),
            "points": s.get("score", 0),
            "ncomments": s.get("descendants", 0),
            "by": s.get("by", ""),
            "time": s.get("time"),
            "text": truncate(html_to_text(s.get("text", "")), 1500),
            "comments": cs,
            "hn_url": "https://news.ycombinator.com/item?id=%d" % s["id"],
        })
    return out


# ----------------------------------------------------------------- RSS
def fetch_feed(feed):
    try:
        raw = http_get(feed["url"], headers={"Accept": "application/rss+xml, application/atom+xml, */*"})
    except Exception as e:
        log("feed", feed["title"], e)
        return feed["title"], [], str(e)
    d = feedparser.parse(raw)
    # the app gets every item the feed lists (0 = no age limit / no cap); the paper/dashboard take a slice
    max_age = CFG.get("app_feed_max_age_hours", 0)
    cutoff = time.time() - max_age * 3600 if max_age else 0
    items = []
    for e in d.entries:
        tt = e.get("published_parsed") or e.get("updated_parsed")
        ts = calendar.timegm(tt) if tt else None
        if ts and ts < cutoff:
            continue
        body = ""
        if e.get("summary"):
            body = e.summary
        elif e.get("content"):
            body = e.content[0].get("value", "")
        items.append({
            "title": html_to_text(e.get("title", "(untitled)")),
            "link": e.get("link", ""),
            "ts": dt.datetime.fromtimestamp(ts, TZ) if ts else None,
            "summary": truncate(html_to_text(body), 900),
        })
        if CFG.get("app_feed_item_limit", 0) and len(items) >= CFG["app_feed_item_limit"]:
            break
    return feed["title"], items, None


def fetch_sections():
    feeds = [(sec["name"], f) for sec in CFG["sections"] for f in sec["feeds"]]
    with cf.ThreadPoolExecutor(8) as ex:
        results = list(ex.map(lambda t: fetch_feed(t[1]), feeds))
    sections = {}
    errors = []
    for (sec, _f), (title, items, err) in zip(feeds, results):
        sections.setdefault(sec, []).append((title, items))
        if err:
            errors.append("%s: %s" % (title, err))
    return [(s["name"], sections.get(s["name"], [])) for s in CFG["sections"]], errors


# ----------------------------------------------------------------- GitHub
GQL = """
query($login: String!) {
  user(login: $login) {
    name login url
    followers { totalCount }
    repositories(ownerAffiliations: OWNER, privacy: PUBLIC, isFork: false, first: 100,
                 orderBy: {field: PUSHED_AT, direction: DESC}) {
      totalCount
      nodes {
        name url description stargazerCount forkCount pushedAt isArchived
        primaryLanguage { name }
        issues(states: OPEN) { totalCount }
        pullRequests(states: OPEN) { totalCount }
        defaultBranchRef { name target { ... on Commit { history { totalCount } } } }
      }
    }
    contributionsCollection {
      totalCommitContributions totalPullRequestContributions totalIssueContributions
      totalPullRequestReviewContributions restrictedContributionsCount
      contributionCalendar {
        totalContributions
        weeks { contributionDays { date contributionCount contributionLevel weekday } }
      }
    }
  }
}
"""


def fetch_github():
    token = os.environ.get("GITHUB_TOKEN") or os.environ.get("GH_TOKEN")
    if not token:
        log("github: no token, skipping")
        return None
    auth = {"Authorization": "bearer " + token, "Content-Type": "application/json"}
    data = json.dumps({"query": GQL, "variables": {"login": CFG["github_user"]}}).encode()
    r = get_json("https://api.github.com/graphql", headers=auth, data=data)
    if r.get("errors"):
        raise RuntimeError("graphql: %s" % r["errors"])
    u = r["data"]["user"]
    repos = u["repositories"]["nodes"]
    for rp in repos:
        ref = rp.get("defaultBranchRef") or {}
        rp["commits"] = (((ref.get("target") or {}).get("history")) or {}).get("totalCount", 0)
        rp["branch"] = ref.get("name")
        rp["pushed"] = parse_iso(rp["pushedAt"])

    def ci(rp):
        if not rp["branch"]:
            return "–"
        try:
            j = get_json("https://api.github.com/repos/%s/%s/actions/runs?per_page=1&status=completed&branch=%s"
                         % (CFG["github_user"], rp["name"], rp["branch"]),
                         headers={"Authorization": "bearer " + token, "Accept": "application/vnd.github+json"})
        except Exception as e:
            log("ci", rp["name"], e)
            return "?"
        runs = j.get("workflow_runs") or []
        if not runs:
            return "–"
        run = runs[0]
        return run.get("conclusion") or run.get("status") or "?"

    top = repos[: CFG["dashboard_repos"]]
    with cf.ThreadPoolExecutor(6) as ex:
        for rp, status in zip(top, ex.map(ci, top)):
            rp["ci"] = status

    cc = u["contributionsCollection"]
    days = [d for w in cc["contributionCalendar"]["weeks"] for d in w["contributionDays"]]
    # streaks (a day with 0 contributions today doesn't break the current streak yet)
    cur = 0
    for i, d in enumerate(reversed(days)):
        if d["contributionCount"] > 0:
            cur += 1
        elif i == 0:
            continue
        else:
            break
    longest = run = 0
    for d in days:
        run = run + 1 if d["contributionCount"] > 0 else 0
        longest = max(longest, run)
    return {
        "login": u["login"], "name": u.get("name") or u["login"], "url": u["url"],
        "followers": u["followers"]["totalCount"],
        "repo_count": u["repositories"]["totalCount"],
        "stars": sum(r["stargazerCount"] for r in repos),
        "forks": sum(r["forkCount"] for r in repos),
        "commits_year": cc["totalCommitContributions"],
        "prs_year": cc["totalPullRequestContributions"],
        "issues_year": cc["totalIssueContributions"],
        "contrib_year": cc["contributionCalendar"]["totalContributions"],
        "private_year": cc["restrictedContributionsCount"],
        "weeks": cc["contributionCalendar"]["weeks"],
        "streak": cur, "longest": longest,
        "repos": top,
    }


# ----------------------------------------------------------------- dashboard HTML
LEVEL = {"NONE": 0, "FIRST_QUARTILE": 1, "SECOND_QUARTILE": 2, "THIRD_QUARTILE": 3, "FOURTH_QUARTILE": 4}

CSS = """
*{box-sizing:border-box}
html{-webkit-text-size-adjust:100%}
body{margin:0;padding:10px 12px 40px;background:#fff;color:#000;font:17px/1.35 Georgia,'Noto Serif',serif}
a{color:#000}
h1{font-size:22px;margin:0}
h2{font:bold 15px/1.2 sans-serif;letter-spacing:.08em;text-transform:uppercase;border-top:3px solid #000;
   padding-top:6px;margin:18px 0 8px}
.top{display:flex;justify-content:space-between;align-items:baseline;border-bottom:1px solid #000;padding-bottom:6px}
.small{font:13px sans-serif}
.tiles{display:grid;grid-template-columns:repeat(3,1fr);gap:6px}
.tile{border:2px solid #000;padding:6px;text-align:center}
.tile b{display:block;font:bold 26px/1.1 sans-serif}
.tile span{font:12px sans-serif;text-transform:uppercase}
.heat{border-collapse:separate;border-spacing:2px;margin:8px auto 0}
.heat td{width:10px;height:10px;padding:0;border:1px solid #000}
.l0{background:#fff}.l1{background:#ccc}.l2{background:#888}.l3{background:#444}.l4{background:#000}
table.repos{width:100%;border-collapse:collapse;font:14px sans-serif}
.repos th{text-align:left;border-bottom:2px solid #000;padding:3px 2px;font-size:12px}
.repos td{border-bottom:1px solid #000;padding:5px 2px;vertical-align:top}
.repos td.n{text-align:right;white-space:nowrap}
ol,ul{margin:0;padding-left:22px}
li{margin:0 0 9px}
.meta{font:13px sans-serif}
.src{font:bold 13px sans-serif;margin:10px 0 4px}
.foot{margin-top:24px;border-top:1px solid #000;padding-top:8px;font:13px sans-serif}
.seg{display:flex;flex-wrap:wrap;gap:6px;margin:8px 0}
.seg button,.search button,.more,.back{font:bold 14px sans-serif;border:2px solid #000;background:#fff;color:#000;
   padding:8px 11px;min-height:40px;border-radius:0;-webkit-appearance:none}
.seg button.on{background:#000;color:#fff}
.search{display:flex;gap:6px;margin:8px 0}
.search input{flex:1;min-width:0;font:16px sans-serif;border:2px solid #000;padding:8px;border-radius:0;-webkit-appearance:none}
.more{display:block;width:100%;margin:12px 0}
.row{display:flex;align-items:center;gap:8px;flex-wrap:wrap}
.lbl{font:bold 13px sans-serif}
.sec{font:bold 14px sans-serif;letter-spacing:.06em;text-transform:uppercase;border-top:1px solid #000;padding-top:6px;margin:16px 0 4px}
.srcbtn{display:block;font:bold 13px sans-serif;background:none;border:0;padding:6px 0;margin:6px 0 2px;color:#000;text-decoration:underline}
.link{font:13px sans-serif;background:none;border:0;padding:0;color:#000;text-decoration:underline}
details{margin:2px 0 0}
details summary{font:13px sans-serif;cursor:pointer}
details p{margin:4px 0;font-size:15px}
.ttl{font-size:21px;margin:12px 0 6px}
.body{margin:6px 0}
.body p{margin:6px 0}
.body pre{white-space:pre-wrap;font-size:13px}
.c{border-left:2px solid #000;padding:2px 0 2px 8px;margin:12px 0}
.c .h{font:bold 13px sans-serif}
.c .body{font-size:16px}
"""


def render_github(g):
    if not g:
        return "<h2>GitHub</h2><p class='small'>GitHub stats unavailable (no token).</p>"
    tiles = [("stars", g["stars"], "Stars"), ("forks", g["forks"], "Forks"), ("commits", g["commits_year"], "Commits (1y)"),
             ("contrib", g["contrib_year"], "Contribs (1y)"), ("followers", g["followers"], "Followers"),
             ("repos", g["repo_count"], "Public repos")]
    t = "".join("<div class='tile'><b id='t-%s'>%s</b><span>%s</span></div>" % (k, v, l) for k, v, l in tiles)
    # heatmap: rows = weekday (0=Sun), columns = weeks; show the last 26 weeks so cells stay tappable-size on 6"
    weeks = g["weeks"][-26:]
    rows = []
    for wd in range(7):
        cells = []
        for w in weeks:
            d = next((x for x in w["contributionDays"] if x["weekday"] == wd), None)
            if d is None:
                cells.append("<td style='border:0'></td>")
            else:
                cells.append("<td class='l%d' title='%s: %d'></td>" % (LEVEL.get(d["contributionLevel"], 0), d["date"], d["contributionCount"]))
        rows.append("<tr>%s</tr>" % "".join(cells))
    heat = "<table class='heat'>%s</table>" % "".join(rows)
    trs = []
    for r in g["repos"]:
        trs.append(
            "<tr><td><a href='%s'>%s</a>%s<div class='meta'>%s · %s commits · %s</div></td>"
            "<td class='n' id='s-%s'>%d</td><td class='n' id='f-%s'>%d</td><td class='n'>%d/%d</td><td class='n'>%s</td></tr>"
            % (esc(r["url"]), esc(r["name"]), " (archived)" if r["isArchived"] else "",
               esc((r.get("primaryLanguage") or {}).get("name") or "—"), r["commits"], ago(r["pushed"]),
               esc(r["name"]), r["stargazerCount"], esc(r["name"]), r["forkCount"],
               r["issues"]["totalCount"], r["pullRequests"]["totalCount"], esc(r["ci"])))
    table = ("<table class='repos'><tr><th>Repo (recently pushed)</th><th>★</th><th>Forks</th><th>Iss/PR</th><th>CI</th></tr>%s</table>"
             % "".join(trs))
    priv = (" (+%d private)" % g["private_year"]) if g["private_year"] else ""
    return ("<h2>GitHub · <a href='%s'>@%s</a></h2><div class='tiles'>%s</div>"
            "<p class='small'>Streak: <b>%d</b> days · longest <b>%d</b> · last year: %d PRs, %d issues%s"
            " · <span id='live'>counts as of build</span></p>%s%s"
            % (esc(g["url"]), esc(g["login"]), t, g["streak"], g["longest"], g["prs_year"], g["issues_year"], priv, heat, table))


LIVE_JS = """
<script>
(function(){
  var u=%s;
  function get(url,cb){var x=new XMLHttpRequest();x.open('GET',url);x.onload=function(){if(x.status==200)cb(JSON.parse(x.responseText));};x.send();}
  get('https://api.github.com/users/'+u+'/repos?per_page=100&type=owner',function(rs){
    var s=0,f=0;
    rs.forEach(function(r){if(r.fork)return;s+=r.stargazers_count;f+=r.forks_count;
      var a=document.getElementById('s-'+r.name),b=document.getElementById('f-'+r.name);
      if(a)a.textContent=r.stargazers_count;if(b)b.textContent=r.forks_count;});
    var ts=document.getElementById('t-stars'),tf=document.getElementById('t-forks');
    if(ts)ts.textContent=s;if(tf)tf.textContent=f;
    var l=document.getElementById('live');if(l){var d=new Date();l.textContent='stars/forks live @ '+('0'+d.getHours()).slice(-2)+':'+('0'+d.getMinutes()).slice(-2);}
  });
  get('https://api.github.com/users/'+u,function(p){var e=document.getElementById('t-followers');if(e)e.textContent=p.followers;});
})();
</script>
"""


def render_dashboard(g, hn, sections, errors):
    hn_items = "".join(
        "<li><a href='%s'>%s</a><div class='meta'>%d pts · <a href='%s'>%d comments</a> · %s</div></li>"
        % (esc(s["url"]), esc(s["title"]), s["points"], esc(s["hn_url"]), s["ncomments"], esc(s["domain"]))
        for s in hn[:12])
    # Static digest = the no-JavaScript fallback. web/hub.js replaces both lists with live HN and
    # the full news list from data.json (categories, per-source limit, search) when it can.
    sec_html = []
    for name, feeds in sections:
        blocks = []
        for title, items in feeds:
            if not items:
                continue
            lis = "".join("<li><a href='%s'>%s</a>%s</li>" % (
                esc(i["link"]), esc(i["title"]), (" <span class='meta'>%s</span>" % ago(i["ts"])) if i["ts"] else "")
                for i in items[:5])
            blocks.append("<div class='src'>%s</div><ul>%s</ul>" % (esc(title), lis))
        if blocks:
            sec_html.append("<h3 class='sec'>%s</h3>%s" % (esc(name), "".join(blocks)))
    err = ("<p>Feeds that failed this run: %s</p>" % esc("; ".join(errors))) if errors else ""
    return """<!doctype html>
<html lang="en"><head><meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1">
<noscript><meta http-equiv="refresh" content="1800"></noscript>
<title>E-ink Hub</title><style>%s</style></head><body>
<div id="main">
<div class="top"><h1>%s</h1><span class="small">built %s %s</span></div>
%s
<section id="hn"><h2>Hacker News</h2><div id="hn-app"></div><ol id="hn-static">%s</ol></section>
<section id="news"><h2>News</h2><div id="news-app"></div><div id="news-static">%s</div></section>
<div class="foot">
<p><a href="daily/%s">Today's Daily Paper (EPUB)</a> · <a href="opds.xml">OPDS</a> ·
<a href="feeds.opml">OPML (original feeds)</a> · <a href="feeds-archive.opml">OPML (archive feeds)</a></p>
%s<p>Reloads every 30 min while idle. Built by GitHub Actions · <a href="https://github.com/%s/eink-hub">source</a></p>
</div>
</div>
<div id="thread" style="display:none"></div>
%s
<script src="hub.js?v=%d"></script>
</body></html>""" % (CSS, NOW.strftime("%a %d %b %Y"), NOW.strftime("%H:%M"), TZ_LABEL,
                     render_github(g), hn_items, "".join(sec_html), EPUB_NAME, err,
                     CFG["github_user"], LIVE_JS % json.dumps(CFG["github_user"]), int(NOW.timestamp()))


# ----------------------------------------------------------------- data.json (Android app)
def build_data(g, hn, sections, errors):
    """One JSON file with everything the app shows; it caches this for offline use."""
    gh = None
    if g:
        gh = {k: g[k] for k in ("login", "name", "url", "followers", "repo_count", "stars", "forks", "commits_year",
                                "prs_year", "issues_year", "contrib_year", "private_year", "streak", "longest")}
        # calendar: one list per week of [date, count, level 0-4, weekday 0=Sun]
        gh["weeks"] = [[[d["date"], d["contributionCount"], LEVEL.get(d["contributionLevel"], 0), d["weekday"]]
                        for d in w["contributionDays"]] for w in g["weeks"]]
        gh["repos"] = [{
            "name": r["name"], "url": r["url"], "desc": r.get("description") or "",
            "lang": (r.get("primaryLanguage") or {}).get("name") or "",
            "stars": r["stargazerCount"], "forks": r["forkCount"],
            "issues": r["issues"]["totalCount"], "prs": r["pullRequests"]["totalCount"],
            "commits": r["commits"], "pushed": int(r["pushed"].timestamp()) if r["pushed"] else None,
            "archived": r["isArchived"], "ci": r["ci"],
        } for r in g["repos"]]
    return {
        "v": 1,
        "built_at": NOW.isoformat(timespec="seconds"), "built_epoch": int(NOW.timestamp()),
        "tz_label": TZ_LABEL, "utc_offset_minutes": CFG["utc_offset_minutes"],
        "paper": {"file": EPUB_NAME, "url": "%s/daily/%s" % (CFG["site_url"], EPUB_NAME)},
        "github": gh,
        "hn": hn,
        "sections": [{"name": name, "feeds": [{"title": title, "items": [{
            "title": i["title"], "link": i["link"], "summary": i["summary"],
            "ts": int(i["ts"].timestamp()) if i["ts"] else None} for i in items]} for title, items in feeds]}
            for name, feeds in sections],
        "errors": errors,
    }


# ----------------------------------------------------------------- EPUB
EPUB_CSS = """
body{font-family:serif;line-height:1.4;margin:0 2%}
h1{font-size:1.5em;margin:.3em 0 .6em}
h2{font-size:1.15em;margin:1.4em 0 .2em;border-top:1px solid #000;padding-top:.5em}
p{margin:.35em 0;text-indent:0}
.meta{font-family:sans-serif;font-size:.8em}
.cmt{margin:.5em 0 .5em 1em;padding-left:.6em;border-left:2px solid #000;font-size:.92em}
.cmt .by{font-family:sans-serif;font-size:.8em;font-weight:bold}
ol li,ul li{margin-bottom:.35em}
"""


def xhtml(title, body):
    return ("<?xml version='1.0' encoding='utf-8'?>\n<!DOCTYPE html>\n"
            "<html xmlns='http://www.w3.org/1999/xhtml' xmlns:epub='http://www.idpf.org/2007/ops' lang='en' xml:lang='en'>"
            "<head><meta charset='utf-8'/><title>%s</title><link rel='stylesheet' type='text/css' href='style.css'/></head>"
            "<body>%s</body></html>" % (esc(title), body))


def build_epub(path, hn, sections):
    chapters = []  # (id, title, body)
    # front page / contents
    toc_items = ["<li><a href='hn.xhtml'>Hacker News (%d)</a></li>" % len(hn)]
    for i, (name, feeds) in enumerate(sections):
        n = sum(len(it) for _, it in feeds)
        if n:
            toc_items.append("<li><a href='s%d.xhtml'>%s (%d)</a></li>" % (i, esc(name), n))
    front = ("<h1>Daily Paper</h1><p class='meta'>%s · built %s %s</p><ol>%s</ol>"
             "<h2>Top on Hacker News</h2><ol>%s</ol>"
             % (NOW.strftime("%A, %d %B %Y"), NOW.strftime("%H:%M"), TZ_LABEL, "".join(toc_items),
                "".join("<li><a href='hn.xhtml#hn%d'>%s</a></li>" % (s["id"], esc(s["title"])) for s in hn[:10])))
    chapters.append(("front", "Front page", front))
    # HN
    parts = ["<h1>Hacker News</h1>"]
    for s in hn:
        parts.append("<h2 id='hn%d'>%s</h2><p class='meta'>%d points · %d comments · %s · by %s</p>"
                     % (s["id"], esc(s["title"]), s["points"], s["ncomments"], esc(s["domain"]), esc(s["by"])))
        if s["text"]:
            parts.append(paras(s["text"]))
        parts.append("<p class='meta'><a href='%s'>Open link</a> · <a href='%s'>Discussion</a></p>" % (esc(s["url"]), esc(s["hn_url"])))
        for c in s["comments"]:
            parts.append("<div class='cmt'><p class='by'>%s</p>%s</div>" % (esc(c["by"]), paras(c["text"])))
    chapters.append(("hn", "Hacker News", "".join(parts)))
    # sections
    for i, (name, feeds) in enumerate(sections):
        if not sum(len(it) for _, it in feeds):
            continue
        parts = ["<h1>%s</h1>" % esc(name)]
        for title, items in feeds:
            for it in items:
                parts.append("<h2>%s</h2><p class='meta'>%s%s</p>%s<p class='meta'><a href='%s'>Read full article</a></p>" % (
                    esc(it["title"]), esc(title), (" · " + it["ts"].strftime("%d %b %H:%M")) if it["ts"] else "",
                    paras(it["summary"]), esc(it["link"])))
        chapters.append(("s%d" % i, name, "".join(parts)))

    book_id = "urn:uuid:%s" % uuid.uuid5(uuid.NAMESPACE_URL, CFG["site_url"] + "/" + TODAY.isoformat())
    title = "Daily Paper %s" % TODAY.strftime("%d %b %Y")
    modified = dt.datetime.now(dt.timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ")
    manifest = "".join("<item id='%s' href='%s.xhtml' media-type='application/xhtml+xml'/>" % (c[0], c[0]) for c in chapters)
    spine = "".join("<itemref idref='%s'/>" % c[0] for c in chapters)
    opf = ("<?xml version='1.0' encoding='utf-8'?>"
           "<package xmlns='http://www.idpf.org/2007/opf' version='3.0' unique-identifier='bid' xml:lang='en'>"
           "<metadata xmlns:dc='http://purl.org/dc/elements/1.1/'>"
           "<dc:identifier id='bid'>%s</dc:identifier><dc:title>%s</dc:title><dc:language>en</dc:language>"
           "<dc:creator>eink-hub</dc:creator><dc:date>%s</dc:date><meta property='dcterms:modified'>%s</meta></metadata>"
           "<manifest><item id='nav' href='nav.xhtml' media-type='application/xhtml+xml' properties='nav'/>"
           "<item id='ncx' href='toc.ncx' media-type='application/x-dtbncx+xml'/>"
           "<item id='css' href='style.css' media-type='text/css'/>%s</manifest>"
           "<spine toc='ncx'>%s</spine></package>") % (book_id, esc(title), TODAY.isoformat(), modified, manifest, spine)
    nav = xhtml("Contents", "<nav epub:type='toc' id='toc'><h1>Contents</h1><ol>%s</ol></nav>" % "".join(
        "<li><a href='%s.xhtml'>%s</a></li>" % (c[0], esc(c[1])) for c in chapters))
    ncx = ("<?xml version='1.0' encoding='utf-8'?><ncx xmlns='http://www.daisy.org/z3986/2005/ncx/' version='2005-1'>"
           "<head><meta name='dtb:uid' content='%s'/></head><docTitle><text>%s</text></docTitle><navMap>%s</navMap></ncx>"
           % (book_id, esc(title), "".join(
               "<navPoint id='np%d' playOrder='%d'><navLabel><text>%s</text></navLabel><content src='%s.xhtml'/></navPoint>"
               % (n + 1, n + 1, esc(c[1]), c[0]) for n, c in enumerate(chapters))))
    container = ("<?xml version='1.0' encoding='utf-8'?><container version='1.0' xmlns='urn:oasis:names:tc:opendocument:xmlns:container'>"
                 "<rootfiles><rootfile full-path='OEBPS/content.opf' media-type='application/oebps-package+xml'/></rootfiles></container>")
    path.parent.mkdir(parents=True, exist_ok=True)
    with zipfile.ZipFile(path, "w") as z:
        z.writestr(zipfile.ZipInfo("mimetype"), "application/epub+zip", compress_type=zipfile.ZIP_STORED)
        z.writestr("META-INF/container.xml", container, compress_type=zipfile.ZIP_DEFLATED)
        z.writestr("OEBPS/content.opf", opf, compress_type=zipfile.ZIP_DEFLATED)
        z.writestr("OEBPS/nav.xhtml", nav, compress_type=zipfile.ZIP_DEFLATED)
        z.writestr("OEBPS/toc.ncx", ncx, compress_type=zipfile.ZIP_DEFLATED)
        z.writestr("OEBPS/style.css", EPUB_CSS, compress_type=zipfile.ZIP_DEFLATED)
        for cid, ctitle, body in chapters:
            z.writestr("OEBPS/%s.xhtml" % cid, xhtml(ctitle, body), compress_type=zipfile.ZIP_DEFLATED)
    return title


# ----------------------------------------------------------------- OPDS / OPML / KOReader feed config
def build_opds(title):
    upd = dt.datetime.now(dt.timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ")
    return ("<?xml version='1.0' encoding='utf-8'?>\n"
            "<feed xmlns='http://www.w3.org/2005/Atom' xmlns:dc='http://purl.org/dc/terms/'>"
            "<id>%s/opds.xml</id><title>E-ink Hub</title><updated>%s</updated>"
            "<link rel='self' href='%s/opds.xml' type='application/atom+xml;profile=opds-catalog;kind=acquisition'/>"
            "<entry><id>%s/daily/%s</id><title>%s</title><updated>%s</updated><author><name>eink-hub</name></author>"
            "<dc:language>en</dc:language><content type='text'>Hacker News + RSS digest</content>"
            "<link rel='http://opds-spec.org/acquisition' href='daily/%s' type='application/epub+zip'/></entry>"
            "</feed>") % (CFG["site_url"], upd, CFG["site_url"], CFG["site_url"], EPUB_NAME, esc(title), upd, EPUB_NAME)


def build_opml():
    outl = []
    outl.append("<outline text='Hacker News' title='Hacker News'>"
                "<outline type='rss' text='HN front page (100+ points)' title='HN front page (100+ points)' "
                "xmlUrl='https://hnrss.org/frontpage?points=100' htmlUrl='https://news.ycombinator.com/'/></outline>")
    for sec in CFG["sections"]:
        inner = "".join("<outline type='rss' text='%s' title='%s' xmlUrl='%s'/>" % (esc(f["title"]), esc(f["title"]), esc(f["url"]))
                        for f in sec["feeds"])
        outl.append("<outline text='%s' title='%s'>%s</outline>" % (esc(sec["name"]), esc(sec["name"]), inner))
    return ("<?xml version='1.0' encoding='utf-8'?>\n<opml version='2.0'><head><title>eink-hub feeds</title></head>"
            "<body>%s</body></opml>\n" % "".join(outl))


def build_feed_config():
    lines = ["return {--do NOT change this line",
             " -- Generated by eink-hub/build.py from config.json. Format: see KOReader's News Downloader help.",
             ' { "https://hnrss.org/frontpage?points=100", limit = 15, download_full_article = true, include_images = false, enable_filter = false, max_age = "2d" },']
    for sec in CFG["sections"]:
        lines.append(" -- %s" % sec["name"])
        for f in sec["feeds"]:
            lines.append(' { "%s", limit = 6, download_full_article = false, include_images = false, max_age = "2d" }, -- %s'
                         % (f["url"].replace('"', ""), f["title"]))
    lines.append("}--do NOT change this line")
    return "\n".join(lines) + "\n"


# ----------------------------------------------------------------- news archive (archive feeds for RSS readers)
# Feeds only list their latest items (The Verge and NPR: 10). Each hourly build merges what the feeds list
# now into the archive published by the previous build and drops items older than archive_days, so a reader
# subscribed to the archive feeds (feeds-archive.opml) gets everything, even after days offline.
# The archive lives on the published site (archive.json): no commits, no external storage.

def slug(s):
    return re.sub(r"[^a-z0-9]+", "-", s.lower()).strip("-") or "feed"


def feed_slugs():
    """Stable file name per configured feed: feeds/<slug>.xml (deduplicated if two titles collide)."""
    out, used = {}, set()
    for sec in CFG["sections"]:
        for f in sec["feeds"]:
            s = base = slug(f["title"])
            n = 2
            while s in used:
                s = "%s-%d" % (base, n)
                n += 1
            used.add(s)
            out[f["url"]] = s
    return out


def load_archive():
    """The archive the previous build published. 404 = first build with an archive: start empty.
    Any other failure stops the build, so a deploy can never replace a good archive with an empty one
    (GitHub Pages then keeps serving the last good site)."""
    if os.environ.get("ARCHIVE_FRESH") == "1":
        log("archive: ARCHIVE_FRESH=1, starting empty")
        return {}
    url = "%s/archive.json?t=%d" % (CFG["site_url"], int(time.time()))
    last = None
    for i in range(3):
        try:
            req = urllib.request.Request(url, headers={"User-Agent": UA})
            with urllib.request.urlopen(req, timeout=30) as r:
                data = json.loads(r.read())
            if data.get("v") != 1:
                raise ValueError("unknown archive version %r" % data.get("v"))
            return data
        except urllib.error.HTTPError as e:
            if e.code == 404:
                log("archive: none published yet, starting empty")
                return {}
            last = e
        except Exception as e:  # network trouble or a damaged file
            last = e
        time.sleep(3 * (i + 1))
    raise SystemExit("archive: could not read %s (%s); stopping so the published archive is kept" % (url, last))


def _when(it):
    """Age reference: the item's own date, else when the build first saw it."""
    return it["ts"] or it["seen"]


def merge_archive(sections, hn, prev):
    """Returns (sections with every current + archived item, hn archive items, archive dict to publish)."""
    keep = CFG.get("archive_days", 30)
    now = int(NOW.timestamp())
    cutoff = now - keep * 86400 if keep else 0
    url_of = {f["title"]: f["url"] for sec in CFG["sections"] for f in sec["feeds"]}
    old_feeds = prev.get("feeds", {})
    new_feeds = {}
    merged_sections = []
    for name, feeds in sections:
        merged = []
        for title, items in feeds:
            url = url_of.get(title, title)
            old = {it["key"]: it for it in old_feeds.get(url, {}).get("items", [])}
            out = {}
            for i in items:  # everything the feed lists now is always kept
                key = i["link"] or i["title"]
                ts = int(i["ts"].timestamp()) if i["ts"] else None
                seen = old[key]["seen"] if key in old else now
                out[key] = {"key": key, "title": i["title"], "link": i["link"], "summary": i["summary"], "ts": ts, "seen": seen}
            for key, it in old.items():  # older items the feed no longer lists, within archive_days
                if key not in out and _when(it) >= cutoff:
                    out[key] = it
            rows = sorted(out.values(), key=_when, reverse=True)
            new_feeds[url] = {"title": title, "section": name, "items": rows}
            merged.append((title, [{"title": r["title"], "link": r["link"], "summary": r["summary"],
                                    "ts": dt.datetime.fromtimestamp(r["ts"], TZ) if r["ts"] else None}
                                   for r in rows]))
        merged_sections.append((name, merged))

    # Hacker News: every story that reached the top list, with its latest points/comments
    old_hn = {it["id"]: it for it in prev.get("hn", [])}
    hn_out = {}
    for s in hn:
        rec = {k: s.get(k) for k in ("id", "title", "url", "domain", "points", "ncomments", "by", "time", "hn_url")}
        rec["seen"] = old_hn[s["id"]]["seen"] if s["id"] in old_hn else now
        hn_out[s["id"]] = rec
    for sid, it in old_hn.items():
        if sid not in hn_out and (it.get("time") or it["seen"]) >= cutoff:
            hn_out[sid] = it
    hn_rows = sorted(hn_out.values(), key=lambda r: r.get("time") or r["seen"], reverse=True)

    archive = {"v": 1, "updated": now, "keep_days": keep, "feeds": new_feeds, "hn": hn_rows}
    log("archive: %d news items, %d HN stories (keep %s days)"
        % (sum(len(f["items"]) for f in new_feeds.values()), len(hn_rows), keep or "all"))
    return merged_sections, hn_rows, archive


def archive_guid(key):
    """Own guid per archived item: readers such as Capy use the guid as the article's ID, so reusing the
    original link would merge an archive copy with the same article from the original feed (and some
    links carry '#fragments' that readers handle badly). A hash is stable, unique and plain."""
    return "eink-hub:" + hashlib.sha1(key.encode("utf-8")).hexdigest()[:24]


def rss_doc(title, link, desc, self_url, entries):
    """RSS 2.0. entries: (title, link, guid, epoch, description)."""
    items = "".join(
        "<item><title>%s</title><link>%s</link><guid isPermaLink='false'>%s</guid><pubDate>%s</pubDate>"
        "<description>%s</description></item>"
        % (esc(t), esc(l), esc(g), email.utils.formatdate(ts, usegmt=True), esc(d)) for t, l, g, ts, d in entries)
    return ("<?xml version='1.0' encoding='utf-8'?>\n"
            "<rss version='2.0' xmlns:atom='http://www.w3.org/2005/Atom'><channel>"
            "<title>%s</title><link>%s</link><description>%s</description>"
            "<atom:link href='%s' rel='self' type='application/rss+xml'/>"
            "<lastBuildDate>%s</lastBuildDate>%s</channel></rss>\n"
            % (esc(title), esc(link), esc(desc), esc(self_url), email.utils.formatdate(NOW.timestamp(), usegmt=True), items))


def write_archive_feeds(archive):
    """feeds/<slug>.xml per source + feeds/hacker-news.xml, and feeds-archive.opml pointing at them."""
    base = CFG["site_url"]
    keep = archive["keep_days"]
    span = "the last %d days" % keep if keep else "everything seen"
    fdir = OUT / "feeds"
    fdir.mkdir(exist_ok=True)
    slugs = feed_slugs()
    outl = []
    hn_url = "%s/feeds/hacker-news.xml" % base
    (fdir / "hacker-news.xml").write_text(rss_doc(
        "Hacker News top stories", "https://news.ycombinator.com/",
        "Every story that reached the HN top %d in %s (eink-hub archive)." % (CFG["hn_stories"], span), hn_url,
        [(s["title"], s.get("url") or s["hn_url"], "eink-hub:hn-%d" % s["id"], s.get("time") or s["seen"],
          "%s points · %s comments · %s\nDiscussion: %s" % (s.get("points", 0), s.get("ncomments", 0), s.get("domain") or "",
                                                           s["hn_url"])) for s in archive["hn"]]), encoding="utf-8")
    outl.append("<outline text='Hacker News' title='Hacker News'><outline type='rss' text='Hacker News top stories' "
                "title='Hacker News top stories' xmlUrl='%s' htmlUrl='https://news.ycombinator.com/'/></outline>" % esc(hn_url))
    for sec in CFG["sections"]:
        inner = []
        for f in sec["feeds"]:
            a = archive["feeds"].get(f["url"], {"items": []})
            furl = "%s/feeds/%s.xml" % (base, slugs[f["url"]])
            (fdir / ("%s.xml" % slugs[f["url"]])).write_text(rss_doc(
                f["title"], f["url"], "%s: everything it listed in %s (eink-hub archive)." % (f["title"], span), furl,
                [(r["title"], r["link"], archive_guid(r["key"]), r["ts"] or r["seen"], r["summary"]) for r in a["items"]]), encoding="utf-8")
            inner.append("<outline type='rss' text='%s' title='%s' xmlUrl='%s'/>" % (esc(f["title"]), esc(f["title"]), esc(furl)))
        outl.append("<outline text='%s' title='%s'>%s</outline>" % (esc(sec["name"]), esc(sec["name"]), "".join(inner)))
    opml = ("<?xml version='1.0' encoding='utf-8'?>\n<opml version='2.0'><head><title>eink-hub archive feeds (%s)</title></head>"
            "<body>%s</body></opml>\n" % (esc(span), "".join(outl)))
    (OUT / "feeds-archive.opml").write_text(opml, encoding="utf-8")
    # Same feeds with " (archive)" on every folder and feed name, for subscribing next to the original feeds
    # without the two sets sharing folder names (readers such as Capy Reader create folders by name).
    labelled = re.sub(r"<outline (type='rss' )?text='([^']*)' title='([^']*)'",
                      lambda m: "<outline %stext='%s (archive)' title='%s (archive)'" % (m.group(1) or "", m.group(2), m.group(3)),
                      opml)
    (OUT / "feeds-archive-labelled.opml").write_text(labelled, encoding="utf-8")
    (OUT / "archive.json").write_text(json.dumps(archive, ensure_ascii=False, separators=(",", ":")), encoding="utf-8")


# ----------------------------------------------------------------- main
def main():
    OUT.mkdir(exist_ok=True)
    (OUT / ".nojekyll").write_text("")
    prev_archive = load_archive()  # first, so a failure stops before anything is built
    with cf.ThreadPoolExecutor(3) as ex:
        f_hn = ex.submit(fetch_hn)
        f_sec = ex.submit(fetch_sections)
        f_gh = ex.submit(fetch_github)
        hn = f_hn.result()
        sections, errors = f_sec.result()
        try:
            g = f_gh.result()
        except Exception as e:  # dashboard still builds without GitHub
            log("github failed:", e)
            g = None
    log("hn stories:", len(hn), "| feed items:", sum(len(i) for _, fs in sections for _, i in fs), "| feed errors:", len(errors))
    # Daily Paper + web dashboard: only the last feed_max_age_hours, at most feed_item_limit per feed
    paper_cut = NOW - dt.timedelta(hours=CFG["feed_max_age_hours"])
    paper = [(name, [(t, [i for i in items if i["ts"] is None or i["ts"] >= paper_cut][: CFG["feed_item_limit"]])
                     for t, items in feeds]) for name, feeds in sections]
    # app, website and archive feeds: everything the feeds list now + what the archive kept
    full, _hn_archive, archive = merge_archive(sections, hn, prev_archive)
    title = build_epub(OUT / "daily" / EPUB_NAME, hn, paper)
    (OUT / "daily" / "latest.json").write_text(json.dumps({
        "date": TODAY.isoformat(), "file": EPUB_NAME, "title": title,
        "url": "%s/daily/%s" % (CFG["site_url"], EPUB_NAME), "built_at": NOW.isoformat(timespec="seconds"),
    }, indent=1), encoding="utf-8")
    (OUT / "index.html").write_text(render_dashboard(g, hn, paper, errors), encoding="utf-8")
    shutil.copyfile(ROOT / "web" / "hub.js", OUT / "hub.js")
    (OUT / "data.json").write_text(json.dumps(build_data(g, hn, full, errors), ensure_ascii=False,
                                              separators=(",", ":")), encoding="utf-8")
    (OUT / "opds.xml").write_text(build_opds(title), encoding="utf-8")
    (OUT / "feeds.opml").write_text(build_opml(), encoding="utf-8")
    write_archive_feeds(archive)
    (OUT / "feed_config.lua").write_text(build_feed_config(), encoding="utf-8")
    log("wrote", OUT)


if __name__ == "__main__":
    main()
