// Runs inside a store's search-results page. Collects product tiles and their visible text.
// It only reads what the page already shows; prices are parsed (and never invented) in Kotlin.
(function () {
  var out = { url: location.href, title: document.title || '', blocked: false, needsStore: false,
              loginWall: false, noResults: false, textSample: '', cards: [], ld: [] };
  try {
    var body = document.body;
    if (!body) return JSON.stringify(out);
    var bodyText = body.innerText || '';
    out.textSample = bodyText.substring(0, 6000);
    var low = (out.title + ' ' + bodyText.substring(0, 20000)).toLowerCase();

    // ---------- JSON-LD structured data ----------
    function walk(o, depth) {
      if (!o || depth > 6) return;
      if (Array.isArray(o)) { for (var i = 0; i < o.length && i < 200; i++) walk(o[i], depth + 1); return; }
      if (typeof o !== 'object') return;
      var t = o['@type']; var types = Array.isArray(t) ? t : [t];
      if (types.indexOf('Product') >= 0 && o.name) {
        var offers = o.offers; if (Array.isArray(offers)) offers = offers[0];
        var price = null, high = null;
        if (offers) {
          price = offers.price || offers.lowPrice || (offers.priceSpecification && offers.priceSpecification.price);
          high = offers.highPrice || null;
        }
        out.ld.push({ name: String(o.name), url: o.url || (offers && offers.url) || '', price: price != null ? String(price) : '',
                      currency: (offers && offers.priceCurrency) || '', size: o.size || o.weight || '' });
      }
      for (var k in o) if (k !== 'offers' && typeof o[k] === 'object') walk(o[k], depth + 1);
      if (o.item) walk(o.item, depth + 1);
    }
    var lds = document.querySelectorAll('script[type="application/ld+json"]');
    for (var i = 0; i < lds.length; i++) { try { walk(JSON.parse(lds[i].textContent), 0); } catch (e) {} }

    // ---------- DOM product tiles ----------
    var priceRe = /\$\s?\d[\d,]*(\.\d{1,2})?|\d+,\d{2}\s?\$|\d{1,2}\s?¢/;
    var all = body.getElementsByTagName('*');
    var priceEls = [];
    for (var j = 0; j < all.length && priceEls.length < 400; j++) {
      var el = all[j];
      var tag = el.tagName;
      if (tag === 'SCRIPT' || tag === 'STYLE' || tag === 'NOSCRIPT' || tag === 'OPTION') continue;
      var t = el.textContent;
      if (!t || t.length > 80 || !priceRe.test(t)) continue;
      var childHas = false;
      for (var c = 0; c < el.children.length; c++) { if (priceRe.test(el.children[c].textContent || '')) { childHas = true; break; } }
      if (!childHas) priceEls.push(el);
    }

    function productLinks(node) {
      var as = node.querySelectorAll('a[href]'); var set = {};
      for (var a = 0; a < as.length; a++) {
        var h = as[a].getAttribute('href') || '';
        if (!h || h.charAt(0) === '#' || h.indexOf('javascript:') === 0) continue;
        set[as[a].href.split('#')[0]] = true;
      }
      if (node.tagName === 'A' && node.href) set[node.href.split('#')[0]] = true;
      return Object.keys(set);
    }
    function nameLine(node) {
      var lines = (node.innerText || '').split('\n');
      for (var l = 0; l < lines.length; l++) { var s = lines[l].trim(); if (s.length >= 4 && /[a-zA-Z]{3}/.test(s) && !priceRe.test(s)) return true; }
      return false;
    }

    var cards = [];
    for (var p = 0; p < priceEls.length; p++) {
      var node = priceEls[p], depth = 0;
      while (node && node !== body && depth < 12) {
        if (productLinks(node).length >= 1 && nameLine(node)) break;
        node = node.parentElement; depth++;
      }
      if (!node || node === body || depth >= 12) continue;
      var links = productLinks(node);
      // grow while the parent still describes exactly this one product
      var up = 0;
      while (node.parentElement && node.parentElement !== body && up < 6) {
        var pl = productLinks(node.parentElement);
        if (pl.length !== links.length || (node.parentElement.innerText || '').length > 1500) break;
        var same = true; for (var q = 0; q < pl.length; q++) if (links.indexOf(pl[q]) < 0) { same = false; break; }
        if (!same) break;
        node = node.parentElement; up++;
      }
      if (cards.indexOf(node) < 0) cards.push(node);
      if (cards.length >= 80) break;
    }

    function cardName(card) {
      var sels = ['[data-testid*="title" i]', '[data-testid*="name" i]', '[class*="title" i]', '[class*="name" i]',
                  'h2', 'h3', 'h4', 'a[title]', '[aria-label]'];
      for (var s = 0; s < sels.length; s++) {
        var els; try { els = card.querySelectorAll(sels[s]); } catch (e) { continue; }
        for (var e2 = 0; e2 < els.length; e2++) {
          var tx = (els[e2].innerText || els[e2].getAttribute('title') || '').trim();
          if (tx.length >= 3 && tx.length <= 200 && !priceRe.test(tx) && /[a-zA-Z]{3}/.test(tx)) return tx.replace(/\s+/g, ' ');
        }
      }
      var img = card.querySelector('img[alt]');
      if (img && img.alt && img.alt.length >= 3) return img.alt.trim();
      var lines = (card.innerText || '').split('\n'), best = '';
      for (var l2 = 0; l2 < lines.length; l2++) { var ln = lines[l2].trim(); if (!priceRe.test(ln) && ln.length > best.length && ln.length <= 200) best = ln; }
      return best;
    }

    for (var k2 = 0; k2 < cards.length; k2++) {
      var card = cards[k2];
      var struck = [];
      var se = card.querySelectorAll('del, s, strike, [class*="was" i], [class*="regular" i], [class*="strike" i], [class*="original" i], [class*="before" i], [class*="crossed" i]');
      for (var z = 0; z < se.length && z < 6; z++) { var st = (se[z].innerText || '').trim(); if (st && st.length < 60) struck.push(st); }
      for (var y = 0; y < priceEls.length; y++) {
        if (!card.contains(priceEls[y])) continue;
        try { var deco = getComputedStyle(priceEls[y]).textDecorationLine || '';
              if (deco.indexOf('line-through') >= 0) struck.push(priceEls[y].textContent.trim()); } catch (e) {}
      }
      var lks = productLinks(card);
      out.cards.push({ name: cardName(card), text: (card.innerText || '').substring(0, 700), href: lks.length ? lks[0] : location.href, struck: struck });
    }

    // Product-looking titles, priced or not (lets the app say "listed, but no online price").
    out.listed = [];
    var seenT = {};
    var tels = body.querySelectorAll('[id*="title" i], [data-testid*="title" i], [data-testid*="name" i], [class*="title" i], [class*="name" i], h2, h3, h4');
    for (var ti = 0; ti < tels.length && out.listed.length < 150; ti++) {
      var tt = (tels[ti].innerText || '').trim().replace(/\s+/g, ' ');
      if (tt.length >= 3 && tt.length <= 150 && !priceRe.test(tt) && !seenT[tt]) { seenT[tt] = 1; out.listed.push(tt); }
    }

    var hasItems = out.cards.length > 0 || out.ld.length > 0;
    out.blocked = !hasItems && /captcha|are you a robot|verify (that )?you('| a)re (a )?human|access denied|request blocked|unusual traffic|press (&|and) hold|pardon our interruption|bot detection|incapsula|attention required|just a moment/.test(low);
    out.needsStore = /(select|choose|set|pick|find) (a |your )?(store|location|pickup location|branch|warehouse)|enter (your )?postal code/.test(low);
    out.loginWall = !hasItems && /(sign|log) ?in (to|for) (see|view|get) (the )?price|members? only|login required/.test(low);
    out.noResults = /no (results|products|items|matches) (were )?found|0 results for|didn['’]?t find any|did not match any|no matches for|we couldn['’]?t find|sorry, we (couldn['’]?t|could not) find/.test(low);
  } catch (err) {
    out.error = String(err);
  }
  return JSON.stringify(out);
})();
