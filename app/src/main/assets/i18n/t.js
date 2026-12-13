/* Pause It languages: the page follows the phone's language. English is written in the page itself;
   for es, fr, de, pt, nl and he a word list (i18n/xx.js) is loaded and the page's text is swapped as it shows.
   Exact lines first, then patterns with {0} holes, whose parts are swapped too. */
(function(){
  var have = ["es","fr","de","pt","he","nl"], q = "";
  try { q = new URLSearchParams(location.search).get("lang") || ""; } catch(e) {}
  var lang = q;
  if (!lang) { try { if (window.Android && Android.lang) lang = Android.lang(); } catch(e) {} }
  if (!lang) { try { lang = localStorage.getItem("pauseLang") || ""; } catch(e) {} }
  if (!lang) lang = (navigator.languages && navigator.languages[0]) || navigator.language || "en";
  lang = String(lang).toLowerCase().split(/[-_]/)[0];
  if (lang === "iw") lang = "he";
  if (have.indexOf(lang) < 0) { window.I18N_LANG = ""; return; }
  window.I18N_LANG = lang;
  var root = document.documentElement;
  root.setAttribute("lang", lang);
  if (lang === "he") root.setAttribute("dir", "rtl");
  window.__i18nStart = function(D){
    var E = D.exact || {}, T = [], done = {}, cache = {};
    Object.keys(D.templates || {}).forEach(function(k){
      var lit = k.replace(/\{\d+\}/g, ""), order = [];
      var src = "^" + k.split(/(\{\d+\})/).map(function(p){ var m = /^\{(\d+)\}$/.exec(p); if (m) { order.push(+m[1]); return "(.*?)"; } return p.replace(/[.*+?^${}()|[\]\\]/g, "\\$&"); }).join("") + "$";
      T.push({ re: new RegExp(src), order: order, out: D.templates[k], len: lit.length });
    });
    T.sort(function(a, b){ return b.len - a.len; });
    Object.keys(E).forEach(function(k){ done[E[k]] = 1; });
    function one(s, depth){
      if (!s) return s;
      if (E.hasOwnProperty(s)) return E[s];
      var up = s.charAt(0).toUpperCase() + s.slice(1);
      if (up !== s && E.hasOwnProperty(up)) { var r = E[up]; return r.charAt(0).toLowerCase() + r.slice(1); }
      if (depth > 3) return s;
      for (var i = 0, m; i < T.length * 2; i++) {
        // a time with no AM/PM leaves its space at the end ("until 21:30 "), so try that too
        m = i < T.length ? T[i].re.exec(s) : T[i - T.length].re.exec(s + " ");
        if (!m) continue;
        i = i % T.length;
        var parts = {}; T[i].order.forEach(function(n, j){ parts[n] = m[j + 1]; });
        return T[i].out.replace(/\{(\d+)\}/g, function(_, n){ var v = parts[n]; return v == null ? "" : tr(v, depth + 1); });
      }
      return s;
    }
    function tr(s, depth){
      var t = s.trim(); if (!t || done[t] || /^[\d\s:.,+%·–\-\/]*$/.test(t)) return s;
      var key = t, r = cache.hasOwnProperty(key) ? cache[key] : (cache[key] = one(t, depth || 0));
      if (r === t) return s;
      r = r.replace(/ +([.,])/g, "$1").replace(/  +/g, " ").trim();
      done[r] = 1;
      var a = s.match(/^\s*/)[0], b = s.match(/\s*$/)[0];
      return a + r + b;
    }
    window.__t = function(s){ return tr(String(s)); };
    var ATTR = ["placeholder", "aria-label", "data-t", "title"];
    function skip(n){ for (var p = n; p && p.nodeType === 1; p = p.parentNode) { if (p.classList && p.classList.contains("notr")) return true; var tg = p.tagName; if (tg === "SCRIPT" || tg === "STYLE" || tg === "TEXTAREA") return true; } return false; }
    function text(n){ if (!n.parentNode || skip(n.parentNode)) return; var v = tr(n.data); if (v !== n.data) n.data = v; }
    function attrs(e){ if (skip(e)) return; ATTR.forEach(function(a){ var v = e.getAttribute(a); if (v) { var w = tr(v); if (w !== v) e.setAttribute(a, w); } }); }
    function walk(n){
      if (n.nodeType === 3) { text(n); return; }
      if (n.nodeType !== 1) return;
      attrs(n);
      if (n.tagName === "SCRIPT" || n.tagName === "STYLE") return;
      for (var c = n.firstChild; c; c = c.nextSibling) walk(c);
    }
    new MutationObserver(function(list){
      list.forEach(function(m){
        if (m.type === "characterData") text(m.target);
        else if (m.type === "attributes") attrs(m.target);
        else m.addedNodes.forEach(walk);
      });
    }).observe(root, { childList: true, subtree: true, characterData: true, attributes: true, attributeFilter: ATTR });
    walk(root);
    document.addEventListener("DOMContentLoaded", function(){ walk(document.body); document.title = tr(document.title); });
    window.I18N_DAYS = D.days || null;
  };
  document.write('<script src="i18n/' + lang + '.js"><\/script>');
})();
