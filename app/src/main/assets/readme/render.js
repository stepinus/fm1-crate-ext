/*
 * README post-processor for the Crate README viewer.
 * Runs after marked (GFM -> HTML) and DOMPurify, inside the app's offline WebView.
 * No network or CDN calls: everything it needs is bundled.
 */
(function () {
  "use strict";

  var md = window.__README_MD__ || "";
  var repo = window.__README_REPO__ || "";
  var rawBase = repo ? "https://raw.githubusercontent.com/" + repo + "/HEAD/" : "";
  var blobBase = repo ? "https://github.com/" + repo + "/blob/HEAD/" : "";
  var pageBase = repo ? "https://github.com/" + repo : "https://github.com";

  var out = document.getElementById("readme");
  if (!out) return;

  function trim(u) { return (u || "").trim(); }
  function isRemote(u) { return /^(https?:)?\/\//i.test(u); }
  function withScheme(u) { return u.indexOf("//") === 0 ? "https:" + u : u; }
  function repoPath(u) { return u.replace(/^\.\//, "").replace(/^\//, ""); }

  function githubBlobToRaw(u) {
    var m = /^https?:\/\/github\.com\/([^\/?#]+)\/([^\/?#]+)\/blob\/([^\/?#]+)\/([^?#]+)(\?.*)?$/i.exec(u);
    if (!m) return null;
    var path = m[4];
    var query = (m[5] || "").replace(/^\?raw=(true|1)(&|$)/i, "?").replace(/^\?$/, "");
    if (query.charAt(0) === "?") query = query.substring(1);
    return "https://raw.githubusercontent.com/" + m[1] + "/" + m[2] + "/" + m[3] + "/" + path + (query ? "?" + query : "");
  }

  function isVideoUrl(u) {
    if (!u) return false;
    if (/^https?:\/\/github\.com\/[^\/]+\/[^\/]+\/(?:user-)?attachments\/assets\//i.test(u)) return true;
    if (/^https?:\/\/github\.com\/user-attachments\/assets\//i.test(u)) return true;
    return /\.(mp4|webm|mov|m4v)(?:[?#]|$)/i.test(u);
  }

  function resolveImageUrl(u) {
    u = trim(u);
    if (!u) return "";
    if (u.indexOf("data:image/") === 0) return u;
    if (u.indexOf("javascript:") === 0) return "";
    var raw = githubBlobToRaw(u);
    if (raw) return raw;
    if (isRemote(u)) return withScheme(u);
    if (/^mailto:|^tel:/i.test(u)) return u;
    if (!repo) return u;
    return rawBase + repoPath(u);
  }

  function resolveLinkUrl(u) {
    u = trim(u);
    if (!u) return "";
    if (u.indexOf("javascript:") === 0) return "";
    if (isRemote(u)) return withScheme(u);
    if (/^(mailto|tel):/i.test(u)) return u;
    if (!repo) return u;
    if (u.charAt(0) === "#") return u;
    return blobBase + repoPath(u);
  }

  /* Accepts only YouTube and Vimeo embed URLs (or plain watch URLs, which are converted to embeds). */
  function embedUrl(u) {
    u = trim(u);
    if (!u) return null;
    if (u.indexOf("//") === 0) u = "https:" + u;
    var m;
    if ((m = /^https?:\/\/(?:www\.)?youtube\.com\/embed\/([A-Za-z0-9_-]{6,})/i.exec(u))) return "https://www.youtube.com/embed/" + m[1];
    if ((m = /^https?:\/\/(?:www\.)?youtube-nocookie\.com\/embed\/([A-Za-z0-9_-]{6,})/i.exec(u))) return "https://www.youtube-nocookie.com/embed/" + m[1];
    if ((m = /^https?:\/\/youtu\.be\/([A-Za-z0-9_-]{6,})/i.exec(u))) return "https://www.youtube.com/embed/" + m[1];
    if ((m = /^https?:\/\/(?:www\.|m\.)?youtube\.com\/watch\?[^#]*?\bv=([A-Za-z0-9_-]{6,})/i.exec(u))) return "https://www.youtube.com/embed/" + m[1];
    if ((m = /^https?:\/\/(?:www\.)?youtube\.com\/shorts\/([A-Za-z0-9_-]{6,})/i.exec(u))) return "https://www.youtube.com/embed/" + m[1];
    if ((m = /^https?:\/\/player\.vimeo\.com\/video\/(\d+)/i.exec(u))) return "https://player.vimeo.com/video/" + m[1];
    if ((m = /^https?:\/\/(?:www\.)?vimeo\.com\/(\d+)(?:[\/?#]|$)/i.exec(u))) return "https://player.vimeo.com/video/" + m[1];
    return null;
  }

  function makeVideo(src) {
    var v = document.createElement("video");
    v.setAttribute("controls", "");
    v.setAttribute("playsinline", "");
    v.setAttribute("preload", "metadata");
    v.setAttribute("src", src);
    return v;
  }

  function makeIframe(url) {
    var f = document.createElement("iframe");
    f.setAttribute("src", url);
    f.setAttribute("loading", "lazy");
    f.setAttribute("allowfullscreen", "");
    f.setAttribute("frameborder", "0");
    f.setAttribute("referrerpolicy", "strict-origin-when-cross-origin");
    f.setAttribute("allow", "accelerometer; autoplay; encrypted-media; gyroscope; picture-in-picture; fullscreen");
    return f;
  }

  var SANITIZE = {
    ADD_TAGS: ["video", "source", "iframe"],
    ADD_ATTR: [
      "controls", "playsinline", "preload", "poster", "muted", "loop", "width", "height",
      "allowfullscreen", "frameborder", "allow", "loading", "decoding", "referrerpolicy",
      "target", "rel", "align", "colspan", "rowspan", "start", "type", "checked", "disabled"
    ],
    ALLOW_DATA_ATTR: false,
    ALLOW_UNKNOWN_PROTOCOLS: false
  };

  function postProcess(root) {
    var i, el, url, src;

    // Drop anything executable or page-hijacking that survived.
    var junk = root.querySelectorAll("script, noscript, style, link, meta, base, object, embed, form, input[type=text]");
    for (i = 0; i < junk.length; i++) junk[i].parentNode.removeChild(junk[i]);

    // Images: resolve relative paths and GitHub blob links, lazy-load.
    var imgs = root.querySelectorAll("img");
    for (i = 0; i < imgs.length; i++) {
      el = imgs[i];
      url = resolveImageUrl(el.getAttribute("src"));
      if (url) el.setAttribute("src", url); else el.removeAttribute("src");
      el.removeAttribute("srcset");
      el.setAttribute("loading", "lazy");
      el.setAttribute("decoding", "async");
      if (!el.getAttribute("alt")) el.setAttribute("alt", "");
    }

    // HTML <video> / <source>: resolve sources, make sure it can be played inline.
    var videos = root.querySelectorAll("video");
    for (i = 0; i < videos.length; i++) {
      el = videos[i];
      if (!el.hasAttribute("controls")) el.setAttribute("controls", "");
      if (!el.hasAttribute("playsinline")) el.setAttribute("playsinline", "");
      if (!el.hasAttribute("preload")) el.setAttribute("preload", "metadata");
      src = resolveImageUrl(el.getAttribute("src"));
      if (src) el.setAttribute("src", src); else el.removeAttribute("src");
      var sources = el.querySelectorAll("source");
      for (var j = 0; j < sources.length; j++) {
        src = resolveImageUrl(sources[j].getAttribute("src"));
        if (src) sources[j].setAttribute("src", src); else sources[j].parentNode.removeChild(sources[j]);
      }
    }

    // Links: resolve relative paths; video URLs become inline players.
    var links = root.querySelectorAll("a[href]");
    for (i = 0; i < links.length; i++) {
      el = links[i];
      url = resolveLinkUrl(el.getAttribute("href"));
      if (!url) { el.removeAttribute("href"); continue; }
      if (isVideoUrl(url)) {
        // Relative video links resolve against raw.githubusercontent.com, not the blob page.
        if (url.indexOf(blobBase) === 0) url = rawBase + url.substring(blobBase.length);
        var fromBlob = githubBlobToRaw(url);
        if (fromBlob) url = fromBlob;
        var player = makeVideo(url);
        el.parentNode.replaceChild(player, el);
        continue;
      }
      el.setAttribute("href", url);
      if (isRemote(url)) {
        el.setAttribute("target", "_blank");
        el.setAttribute("rel", "noopener noreferrer");
      }
    }

    // A paragraph that is just a YouTube/Vimeo link becomes an embed.
    var paras = root.querySelectorAll("p");
    for (i = 0; i < paras.length; i++) {
      el = paras[i];
      var only = null;
      for (var k = 0; k < el.childNodes.length; k++) {
        var n = el.childNodes[k];
        if (n.nodeType === 3 && !trim(n.nodeValue)) continue;
        if (n.nodeType === 1 && n.tagName === "A" && !only) { only = n; continue; }
        only = null;
        break;
      }
      if (only && only.getAttribute("href")) {
        var watch = embedUrl(only.getAttribute("href"));
        if (watch && only.textContent.indexOf("\n") < 0) {
          while (el.firstChild) el.removeChild(el.firstChild);
          el.appendChild(makeIframe(watch));
        }
      }
    }

    // Iframes: only YouTube and Vimeo embeds survive.
    var frames = root.querySelectorAll("iframe");
    for (i = 0; i < frames.length; i++) {
      el = frames[i];
      url = embedUrl(el.getAttribute("src"));
      if (!url) { el.parentNode.removeChild(el); continue; }
      el.setAttribute("src", url);
      el.setAttribute("loading", "lazy");
      el.setAttribute("allowfullscreen", "");
      el.setAttribute("frameborder", "0");
      el.setAttribute("referrerpolicy", "strict-origin-when-cross-origin");
      el.setAttribute("allow", "accelerometer; autoplay; encrypted-media; gyroscope; picture-in-picture; fullscreen");
      el.removeAttribute("width");
      el.removeAttribute("height");
    }
  }

  try {
    if (typeof marked === "undefined" || typeof DOMPurify === "undefined") {
      throw new Error("Markdown renderer assets are missing");
    }
    marked.use({ gfm: true, breaks: false });
    var html = marked.parse(md, { gfm: true, breaks: false, async: false });
    html = DOMPurify.sanitize(html, SANITIZE);
    var root = document.createElement("div");
    root.innerHTML = html;
    postProcess(root);
    out.innerHTML = DOMPurify.sanitize(root.innerHTML, SANITIZE);
  } catch (e) {
    out.textContent = md;
  }
  window.__README_DONE__ = true;
})();