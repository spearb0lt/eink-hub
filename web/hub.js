/* E-ink Hub web page: live Hacker News and the full News list.
 *
 * Plain ES5 (no let/const, arrows, template strings or fetch) so it runs in the reader's
 * 2021-era Android WebView. Everything here is an enhancement: without JavaScript, or if a
 * request fails, the page keeps the digest that build.py rendered into #hn-static/#news-static.
 *
 * HN lists: official Firebase API (top/new/best/ask/show/job stories, 30 at a time).
 * HN search and full threads: Algolia HN Search API (typoTolerance=false, like the app).
 * News: site/data.json, which carries every item each feed currently lists.
 */
(function () {
  'use strict';

  var HN_API = 'https://hacker-news.firebaseio.com/v0/';
  var ALGOLIA = 'https://hn.algolia.com/api/v1/';
  var PAGE = 30;            // HN stories per load
  var NEWS_PAGE = 150;      // news rows drawn per "Show more"
  var THREAD_PAGE = 200;    // comments drawn per "Show more"
  var KINDS = [['top', 'Top'], ['new', 'New'], ['best', 'Best'], ['ask', 'Ask'], ['show', 'Show'], ['job', 'Jobs']];
  var RANGES = [[0, 'Any time'], [86400, 'Past day'], [604800, 'Past week'], [2592000, 'Past month'], [31536000, 'Past year']];

  // ------------------------------------------------------------------ helpers

  function $(id) { return document.getElementById(id); }

  /** el('a', {href: u, text: 't', cls: 'x', onclick: f}, [children]) */
  function el(tag, attrs, kids) {
    var e = document.createElement(tag), k, i, c;
    if (attrs) {
      for (k in attrs) {
        if (!attrs.hasOwnProperty(k) || attrs[k] === null || attrs[k] === undefined) continue;
        if (k === 'cls') e.className = attrs[k];
        else if (k === 'text') e.textContent = attrs[k];
        else if (k.slice(0, 2) === 'on') e.addEventListener(k.slice(2), attrs[k]);
        else e.setAttribute(k, attrs[k]);
      }
    }
    if (kids) {
      for (i = 0; i < kids.length; i++) {
        c = kids[i];
        if (c === null || c === undefined || c === false) continue;
        e.appendChild(typeof c === 'string' ? document.createTextNode(c) : c);
      }
    }
    return e;
  }

  function get(url, ok, fail) {
    var x = new XMLHttpRequest();
    x.open('GET', url);
    x.timeout = 20000;
    x.onload = function () {
      if (x.status !== 200) { if (fail) fail('HTTP ' + x.status); return; }
      var d;
      try { d = JSON.parse(x.responseText); } catch (e) { if (fail) fail('bad response'); return; }
      ok(d);
    };
    x.onerror = function () { if (fail) fail('network error'); };
    x.ontimeout = function () { if (fail) fail('timed out'); };
    x.send();
  }

  /** Per-browser preferences; storage can be missing or blocked, so every access is guarded. */
  var store = {
    get: function (k, d) {
      try { var v = window.localStorage.getItem('hub.' + k); return v === null ? d : JSON.parse(v); } catch (e) { return d; }
    },
    set: function (k, v) {
      try { window.localStorage.setItem('hub.' + k, JSON.stringify(v)); } catch (e) { /* ignore */ }
    }
  };

  function ago(sec) {
    if (!sec) return '';
    var m = Math.floor((Date.now() / 1000 - sec) / 60);
    if (m < 1) return 'just now';
    if (m < 60) return m + ' min ago';
    if (m < 48 * 60) return Math.floor(m / 60) + ' h ago';
    return Math.floor(m / 1440) + ' d ago';
  }

  function domain(u) {
    var m = /^https?:\/\/(?:www\.)?([^\/:?#]+)/i.exec(u || '');
    return m ? m[1] : '';
  }

  function plural(n, one, many) { return n + ' ' + (n === 1 ? one : many); }

  function trim(s) { return (s || '').replace(/^\s+|\s+$/g, ''); }

  /** A row of buttons; the selected one is drawn inverted. opts: [[value, label], ...] */
  function seg(opts, selected, onPick) {
    var row = el('div', { cls: 'seg' });
    opts.forEach(function (o) {
      var on = o[0] === selected;
      row.appendChild(el('button', {
        type: 'button', cls: on ? 'on' : null, text: o[1],
        onclick: function () { if (!on) onPick(o[0]); }
      }));
    });
    return row;
  }

  function searchBar(value, placeholder, onGo) {
    var input = el('input', { type: 'search', placeholder: placeholder, autocomplete: 'off' });
    input.value = value || '';
    var form = el('form', { cls: 'search' }, [input, el('button', { type: 'submit', text: 'Search' })]);
    if (value) form.appendChild(el('button', { type: 'button', text: 'Clear', onclick: function () { onGo(''); } }));
    form.addEventListener('submit', function (e) {
      e.preventDefault();
      input.blur();
      onGo(trim(input.value));
    });
    return form;
  }

  function moreButton(label, onClick) {
    return el('button', { type: 'button', cls: 'more', text: label, onclick: onClick });
  }

  // ------------------------------------------------------------------ safe HTML (HN text/comments)

  // HN text is HTML. Parse it in an inert document (no scripts run, nothing loads) and copy over
  // only text and a few formatting tags; links keep only http(s) hrefs.
  var inert = document.implementation.createHTMLDocument('');
  var ALLOWED = { P: 1, A: 1, I: 1, EM: 1, B: 1, STRONG: 1, PRE: 1, CODE: 1, BR: 1 };

  function copyNodes(from, to) {
    for (var n = from.firstChild; n; n = n.nextSibling) {
      if (n.nodeType === 3) {
        to.appendChild(document.createTextNode(n.nodeValue));
      } else if (n.nodeType === 1) {
        if (ALLOWED[n.tagName]) {
          var e = document.createElement(n.tagName.toLowerCase());
          if (n.tagName === 'A') {
            var h = n.getAttribute('href') || '';
            if (/^https?:\/\//i.test(h)) { e.setAttribute('href', h); e.setAttribute('rel', 'nofollow noopener'); }
          }
          copyNodes(n, e);
          to.appendChild(e);
        } else {
          copyNodes(n, to);
        }
      }
    }
  }

  function safeHtml(html, into) {
    var box = inert.createElement('div');
    box.innerHTML = html || '';
    copyNodes(box, into);
    return into;
  }

  // ------------------------------------------------------------------ Hacker News

  var hn = {
    kind: store.get('hnKind', 'top'),
    ids: null, next: 0, items: [],
    q: '', byDate: store.get('hnByDate', false), range: store.get('hnRange', 0),
    hits: [], page: 0, pages: 0, total: 0,
    loading: false, err: null, token: 0
  };

  function storyFromFirebase(it) {
    return { id: it.id, title: it.title || '(untitled)', url: it.url || '', points: it.score || 0,
             n: it.descendants || 0, by: it.by || '', time: it.time || 0 };
  }

  function storyFromAlgolia(h) {
    return { id: +h.objectID, title: h.title || '(untitled)', url: h.url || '', points: h.points || 0,
             n: h.num_comments || 0, by: h.author || '', time: h.created_at_i || 0 };
  }

  function hnLoadList() {
    var t = ++hn.token;
    hn.ids = null; hn.next = 0; hn.items = []; hn.err = null; hn.loading = true;
    renderHn();
    get(HN_API + hn.kind + 'stories.json', function (ids) {
      if (t !== hn.token) return;
      hn.ids = ids || [];
      hnMore(t);
    }, function (e) {
      if (t !== hn.token) return;
      hn.loading = false; hn.err = e;
      renderHn();
    });
  }

  function hnMore(t) {
    var batch = hn.ids.slice(hn.next, hn.next + PAGE);
    if (!batch.length) { hn.loading = false; renderHn(); return; }
    hn.loading = true;
    renderHn();
    var got = [], left = batch.length;
    batch.forEach(function (id, i) {
      get(HN_API + 'item/' + id + '.json', function (it) { got[i] = it; done(); }, function () { done(); });
    });
    function done() {
      if (--left > 0 || t !== hn.token) return;
      hn.next += batch.length;
      got.forEach(function (it) { if (it && !it.deleted && !it.dead) hn.items.push(storyFromFirebase(it)); });
      hn.loading = false;
      renderHn();
    }
  }

  function hnSearch(q, page) {
    var t = ++hn.token;
    hn.q = q; hn.err = null;
    if (!q) { hn.hits = []; hn.loading = false; if (!hn.ids) hnLoadList(); else renderHn(); return; }
    if (!page) { hn.hits = []; hn.page = 0; hn.pages = 0; hn.total = 0; }
    hn.loading = true;
    renderHn();
    var url = ALGOLIA + (hn.byDate ? 'search_by_date' : 'search') +
      '?tags=story&typoTolerance=false&hitsPerPage=' + PAGE + '&page=' + (page || 0) +
      '&query=' + encodeURIComponent(q);
    if (hn.range) url += '&numericFilters=' + encodeURIComponent('created_at_i>' + (Math.floor(Date.now() / 1000) - hn.range));
    get(url, function (d) {
      if (t !== hn.token) return;
      (d.hits || []).forEach(function (h) { hn.hits.push(storyFromAlgolia(h)); });
      hn.page = d.page || 0; hn.pages = d.nbPages || 0; hn.total = d.nbHits || 0;
      hn.loading = false;
      renderHn();
    }, function (e) {
      if (t !== hn.token) return;
      hn.loading = false; hn.err = e;
      renderHn();
    });
  }

  function storyItem(s) {
    var hnUrl = 'https://news.ycombinator.com/item?id=' + s.id;
    var bits = [];
    if (s.points) bits.push(plural(s.points, 'point', 'points'));
    var meta = el('div', { cls: 'meta' }, [bits.join(' · ')]);
    meta.appendChild(document.createTextNode(bits.length ? ' · ' : ''));
    meta.appendChild(el('a', { href: '#item/' + s.id, text: plural(s.n, 'comment', 'comments') }));
    var tail = [domain(s.url), ago(s.time), s.by ? 'by ' + s.by : ''].filter(Boolean).join(' · ');
    if (tail) meta.appendChild(document.createTextNode(' · ' + tail));
    return el('li', null, [el('a', { href: s.url || hnUrl, text: s.title }), meta]);
  }

  function renderHn() {
    var box = $('hn-app');
    if (!box) return;
    box.innerHTML = '';
    box.appendChild(seg(KINDS, hn.q ? '' : hn.kind, function (k) {
      hn.kind = k; hn.q = ''; store.set('hnKind', k); hnLoadList();
    }));
    box.appendChild(searchBar(hn.q, 'Search all of Hacker News', function (q) { hnSearch(q, 0); }));

    var list, status, more = null;
    if (hn.q) {
      box.appendChild(seg([[false, 'Most relevant'], [true, 'Newest first']], hn.byDate, function (v) {
        hn.byDate = v; store.set('hnByDate', v); hnSearch(hn.q, 0);
      }));
      box.appendChild(seg(RANGES, hn.range, function (v) {
        hn.range = v; store.set('hnRange', v); hnSearch(hn.q, 0);
      }));
      list = hn.hits;
      status = hn.loading && !list.length ? 'Searching…' :
        plural(hn.total, 'story', 'stories') + ' for “' + hn.q + '”' + (hn.total > list.length ? ', showing ' + list.length : '');
      if (hn.page + 1 < hn.pages && list.length < hn.total) {
        var leftS = hn.total - list.length;
        more = moreButton(hn.loading ? 'Loading…' : 'Load ' + Math.min(PAGE, leftS) + ' more (' + leftS + ' left)', function () {
          if (!hn.loading) hnSearch(hn.q, hn.page + 1);
        });
      }
    } else {
      list = hn.items;
      var label = KINDS.filter(function (k) { return k[0] === hn.kind; })[0][1];
      status = hn.loading && !list.length ? 'Loading ' + label + ' stories…' :
        label + ': ' + list.length + (hn.ids ? ' of ' + hn.ids.length : '') + ' stories, live from news.ycombinator.com';
      if (hn.ids && hn.next < hn.ids.length) {
        var leftL = hn.ids.length - hn.next;
        more = moreButton(hn.loading ? 'Loading…' : 'Load ' + Math.min(PAGE, leftL) + ' more (' + leftL + ' left)', function () {
          if (!hn.loading) hnMore(hn.token);
        });
      }
    }
    if (hn.err) status = 'Couldn’t load: ' + hn.err + (list.length ? '' : '. The list below is from the last build.');
    box.appendChild(el('p', { cls: 'small', text: status }));

    var stat = $('hn-static');
    if (stat) stat.style.display = list.length || (hn.loading && !hn.err) ? 'none' : '';
    if (list.length) {
      var ol = el('ol');
      list.forEach(function (s) { ol.appendChild(storyItem(s)); });
      box.appendChild(ol);
    }
    if (more) box.appendChild(more);
  }

  // ------------------------------------------------------------------ HN thread view (#item/<id>)

  var thread = { id: 0, flat: [], shown: 0, scrollY: 0 };

  function flatten(children, depth, out) {
    (children || []).forEach(function (c) {
      out.push({ c: c, depth: depth });
      flatten(c.children, depth + 1, out);
    });
    return out;
  }

  function showThread(id) {
    var main = $('main'), view = $('thread');
    if (!view || !main) return;
    if (main.style.display !== 'none') thread.scrollY = window.pageYOffset || 0;
    main.style.display = 'none';
    view.style.display = '';
    view.innerHTML = '';
    view.appendChild(el('button', { type: 'button', cls: 'back', text: '‹ Back', onclick: closeThread }));
    view.appendChild(el('p', { cls: 'small', text: 'Loading the full thread…' }));
    window.scrollTo(0, 0);
    thread.id = id;
    get(ALGOLIA + 'items/' + id, function (d) {
      if (thread.id !== id) return;
      thread.flat = flatten(d.children, 0, []);
      thread.shown = 0;
      renderThread(d);
    }, function (e) {
      if (thread.id !== id) return;
      view.lastChild.textContent = 'Couldn’t load the thread (' + e + '). ';
      view.lastChild.appendChild(el('a', { href: 'https://news.ycombinator.com/item?id=' + id, text: 'Open it on news.ycombinator.com' }));
    });
  }

  function renderThread(d) {
    var view = $('thread');
    view.innerHTML = '';
    view.appendChild(el('button', { type: 'button', cls: 'back', text: '‹ Back', onclick: closeThread }));
    var hnUrl = 'https://news.ycombinator.com/item?id=' + d.id;
    view.appendChild(el('h1', { cls: 'ttl' }, [d.url ? el('a', { href: d.url, text: d.title || '' }) : (d.title || '')]));
    var total = thread.flat.length;
    view.appendChild(el('div', { cls: 'meta' }, [
      [d.points ? plural(d.points, 'point', 'points') : '', plural(total, 'comment', 'comments'), domain(d.url),
       ago(d.created_at_i), d.author ? 'by ' + d.author : ''].filter(Boolean).join(' · ') + ' · ',
      el('a', { href: hnUrl, text: 'on HN' })
    ]));
    if (d.text) view.appendChild(safeHtml(d.text, el('div', { cls: 'body' })));
    view.appendChild(el('h2', { text: total ? 'Comments' : 'No comments yet' }));
    var list = el('div', { id: 'comments' });
    view.appendChild(list);
    moreComments(list);
  }

  function moreComments(list) {
    var view = $('thread');
    var old = $('thread-more');
    if (old) old.parentNode.removeChild(old);
    var end = Math.min(thread.flat.length, thread.shown + THREAD_PAGE);
    for (var i = thread.shown; i < end; i++) {
      var c = thread.flat[i].c, depth = thread.flat[i].depth;
      var box = el('div', { cls: 'c' });
      box.style.marginLeft = (Math.min(depth, 8) * 14) + 'px';
      if (!c.author && !c.text) {
        box.appendChild(el('div', { cls: 'h', text: '[deleted]' }));
      } else {
        box.appendChild(el('div', { cls: 'h', text: (c.author || '?') + (c.created_at_i ? ' · ' + ago(c.created_at_i) : '') }));
        box.appendChild(safeHtml(c.text, el('div', { cls: 'body' })));
      }
      list.appendChild(box);
    }
    thread.shown = end;
    var left = thread.flat.length - end;
    if (left > 0) {
      var b = moreButton('Show ' + Math.min(THREAD_PAGE, left) + ' more comments (' + left + ' left)', function () { moreComments(list); });
      b.id = 'thread-more';
      view.appendChild(b);
    }
  }

  function closeThread() {
    if (/^#item\//.test(location.hash)) {
      // came from the list on this page: go back so the browser's Back stays in sync
      if (window.history.length > 1 && thread.fromPage) window.history.back();
      else location.hash = '';
    }
  }

  function route() {
    var m = /^#item\/(\d+)$/.exec(location.hash);
    if (m) {
      showThread(+m[1]);
      return;
    }
    thread.id = 0;
    var main = $('main'), view = $('thread');
    if (view) { view.style.display = 'none'; view.innerHTML = ''; }
    if (main && main.style.display === 'none') {
      main.style.display = '';
      window.scrollTo(0, thread.scrollY);
    }
  }

  // ------------------------------------------------------------------ News (all items from data.json)

  var news = { data: null, cat: store.get('newsCat', ''), lim: store.get('newsLim', 0), q: '', src: '', shown: NEWS_PAGE };

  function loadNews() {
    var box = $('news-app');
    if (!box) return;
    box.innerHTML = '';
    box.appendChild(el('p', { cls: 'small', text: 'Loading every saved news item…' }));
    get('data.json?t=' + Math.floor(Date.now() / 60000), function (d) {
      news.data = d;
      if (news.cat && !d.sections.some(function (s) { return s.name === news.cat; })) news.cat = '';
      var st = $('news-static');
      if (st) st.style.display = 'none';
      renderNews();
    }, function (e) {
      box.innerHTML = '';
      box.appendChild(el('p', { cls: 'small', text: 'Couldn’t load the full news list (' + e + '), so this is the build’s digest.' }));
    });
  }

  function matches(item, words) {
    if (!words.length) return true;
    var hay = (item.title + ' ' + (item.summary || '')).toLowerCase();
    for (var i = 0; i < words.length; i++) if (hay.indexOf(words[i]) < 0) return false;
    return true;
  }

  function renderNews() {
    var box = $('news-app'), d = news.data;
    box.innerHTML = '';
    var cats = [['', 'All']].concat(d.sections.map(function (s) { return [s.name, s.name]; }));
    box.appendChild(seg(cats, news.cat, function (v) {
      news.cat = v; news.src = ''; news.shown = NEWS_PAGE; store.set('newsCat', v); renderNews();
    }));
    box.appendChild(el('div', { cls: 'row' }, [
      el('span', { cls: 'lbl', text: 'Per source' }),
      seg([[5, '5'], [10, '10'], [25, '25'], [0, 'All']], news.lim, function (v) {
        news.lim = v; news.shown = NEWS_PAGE; store.set('newsLim', v); renderNews();
      })
    ]));
    box.appendChild(searchBar(news.q, 'Search news titles and summaries', function (q) {
      news.q = q; news.shown = NEWS_PAGE; renderNews();
    }));

    var words = news.q.toLowerCase().split(/\s+/).filter(Boolean);
    // groups of [sectionName, feedTitle, items]
    var groups = [], total = 0;
    d.sections.forEach(function (s) {
      if (news.cat && s.name !== news.cat) return;
      s.feeds.forEach(function (f) {
        if (news.src && f.title !== news.src) return;
        var items = f.items.filter(function (it) { return matches(it, words); });
        // the per-source limit trims the browsing view; a search shows every match
        if (news.lim && !words.length) items = items.slice(0, news.lim);
        if (items.length) { groups.push([s.name, f.title, items]); total += items.length; }
      });
    });

    var where = news.src || news.cat || 'all categories';
    var head = el('p', { cls: 'small' }, [
      plural(total, 'item', 'items') + (words.length ? ' matching “' + news.q + '”' : '') + ' in ' + where + '. '
    ]);
    if (news.src) head.appendChild(el('button', { type: 'button', cls: 'link', text: 'Show all sources', onclick: function () {
      news.src = ''; news.shown = NEWS_PAGE; renderNews();
    } }));
    box.appendChild(head);

    var drawn = 0, lastSection = '';
    for (var g = 0; g < groups.length && drawn < news.shown; g++) {
      var sec = groups[g][0], title = groups[g][1], items = groups[g][2];
      if (sec !== lastSection && !news.cat) box.appendChild(el('h3', { cls: 'sec', text: sec }));
      lastSection = sec;
      (function (feedTitle) {
        box.appendChild(el('button', {
          type: 'button', cls: 'srcbtn', text: feedTitle + ' · ' + items.length,
          title: 'Show only ' + feedTitle,
          onclick: function () { news.src = feedTitle; news.shown = NEWS_PAGE; renderNews(); window.scrollTo(0, $('news').offsetTop); }
        }));
      })(title);
      var ul = el('ul');
      for (var i = 0; i < items.length && drawn < news.shown; i++, drawn++) {
        var it = items[i];
        var li = el('li', null, [
          el('a', { href: it.link, text: it.title }),
          it.ts ? el('span', { cls: 'meta', text: ' ' + ago(+it.ts) }) : null
        ]);
        if (it.summary) {
          var det = el('details', null, [el('summary', { text: 'Summary' })]);
          trim(it.summary).split(/\n\s*\n/).forEach(function (p) { if (trim(p)) det.appendChild(el('p', { text: trim(p) })); });
          li.appendChild(det);
        }
        ul.appendChild(li);
      }
      box.appendChild(ul);
    }
    if (total > drawn) {
      box.appendChild(moreButton('Show ' + Math.min(NEWS_PAGE, total - drawn) + ' more (' + (total - drawn) + ' left)', function () {
        news.shown += NEWS_PAGE; renderNews();
      }));
    }
    if (d.errors && d.errors.length) box.appendChild(el('p', { cls: 'small', text: 'Feeds that failed in the last build: ' + d.errors.join('; ') }));
  }

  // ------------------------------------------------------------------ start

  // Reload for fresh data every 30 min, but only when idle on the list (never mid-thread or mid-search).
  var lastInput = Date.now();
  ['click', 'keydown', 'scroll', 'touchstart'].forEach(function (ev) {
    document.addEventListener(ev, function () { lastInput = Date.now(); }, true);
  });
  setInterval(function () {
    if (location.hash || hn.q || news.q || Date.now() - lastInput < 10 * 60 * 1000) return;
    location.reload();
  }, 30 * 60 * 1000);

  // links to #item/<id> clicked on this page: remember that Back can use history
  document.addEventListener('click', function (e) {
    var a = e.target && e.target.closest ? e.target.closest('a') : null;
    if (a && /^#item\/\d+$/.test(a.getAttribute('href') || '')) thread.fromPage = true;
  }, true);

  window.addEventListener('hashchange', route);
  hnLoadList();
  loadNews();
  route();
})();
