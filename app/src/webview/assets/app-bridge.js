// Injected by the Tsundoku Android app (github, play) at document start, into pages of the configured
// server only. It talks to the app through window.TsundokuApp.postMessage (see MainActivity) and must
// not change how the page behaves.
(function () {
  'use strict';
  if (window !== window.top) return;

  // Tsundoku servers recognise the app by this (web/src/pwa/install.ts, isAndroidApp).
  try {
    sessionStorage.setItem('tsundoku.twa', '1');
  } catch (e) {
    // storage unavailable
  }

  function post(message) {
    try {
      if (window.TsundokuApp) window.TsundokuApp.postMessage(JSON.stringify(message));
    } catch (e) {
      console.warn('Tsundoku app: message not sent', e);
    }
  }

  function expose(name, fn) {
    Object.defineProperty(window, name, { value: fn });
  }

  // --- system bar colour: <meta name="theme-color"> ---------------------------------------------

  var lastColor = null;
  var context = null;

  /** Any CSS colour as #rrggbb, or null when it is unusable (invalid or not opaque). */
  function toHex(value) {
    if (!value) return null;
    if (!context) {
      context = document.createElement('canvas').getContext('2d');
      if (!context) return null;
    }
    // An invalid value leaves fillStyle unchanged, so it would differ between these two. Opaque
    // colours read back as #rrggbb.
    context.fillStyle = '#000000';
    context.fillStyle = value;
    var first = context.fillStyle;
    context.fillStyle = '#ffffff';
    context.fillStyle = value;
    return context.fillStyle === first && /^#[0-9a-f]{6}$/.test(first) ? first : null;
  }

  /** Posts the page's theme colour when it changed, or anyway with force. */
  function report(force) {
    var metas = document.querySelectorAll('meta[name="theme-color"]');
    for (var i = 0; i < metas.length; i++) {
      var media = metas[i].getAttribute('media');
      if (media && !window.matchMedia(media).matches) continue;
      var color = toHex(metas[i].getAttribute('content'));
      if (color && (force || color !== lastColor)) {
        lastColor = color;
        post({ type: 'bar', color: color });
      }
      return;
    }
  }

  // The first report waits a moment, because the page's scripts correct the colour in its HTML. Not
  // only for DOMContentLoaded: servers before app 2.0.0 navigate to intent://bar while the page loads,
  // which ends parsing, and then that event never comes. A colour set by a script is reported at once.
  var FIRST_REPORT_MS = 1000;
  var first = setTimeout(firstReport, FIRST_REPORT_MS);

  function firstReport() {
    clearTimeout(first);
    if (lastColor === null) report(true);
  }

  function watch() {
    new MutationObserver(function (records) {
      var changed = records.some(function (record) { return record.type === 'attributes'; });
      if (changed || lastColor !== null) report(false);
    }).observe(document.head, {
      childList: true,
      subtree: true,
      attributes: true,
      attributeFilter: ['content', 'media', 'name']
    });
  }

  if (document.head) {
    watch();
  } else {
    new MutationObserver(function (records, observer) {
      if (!document.head) return;
      observer.disconnect();
      watch();
    }).observe(document, { childList: true, subtree: true });
  }
  document.addEventListener('DOMContentLoaded', firstReport);
  window.addEventListener('pageshow', function (event) {
    if (event.persisted) report(true);
  });
  // The app asks again after the phone switched between light and dark.
  expose('tsundokuAppReport', function () { report(true); });

  // --- blob downloads ----------------------------------------------------------------------------
  // The app cannot read a blob: URL itself (and the page's CSP forbids fetching it), and pages revoke
  // the URL right after clicking the link. So small blobs that may be downloads are remembered here.

  var MAX_BYTES = 1024 * 1024;
  var MAX_BLOBS = 20;
  var GRACE_MS = 60000;
  var SKIP_TYPES = /^image\/|^text\/(html|css)|font|woff|opentype|xhtml|xml/i;
  var blobs = new Map();

  var createObjectURL = URL.createObjectURL;
  var revokeObjectURL = URL.revokeObjectURL;

  URL.createObjectURL = function (object) {
    var url = createObjectURL.apply(URL, arguments);
    if (object instanceof Blob && object.size <= MAX_BYTES && !SKIP_TYPES.test(object.type)) {
      blobs.set(url, { blob: object, name: '' });
      if (blobs.size > MAX_BLOBS) blobs.delete(blobs.keys().next().value);
    }
    return url;
  };

  URL.revokeObjectURL = function (url) {
    revokeObjectURL.apply(URL, arguments);
    var entry = blobs.get(url);
    if (entry) {
      setTimeout(function () {
        if (blobs.get(url) === entry) blobs.delete(url);
      }, GRACE_MS);
    }
  };

  /** Remembers the file name of a clicked <a download>. */
  function note(anchor) {
    if (!anchor || !anchor.hasAttribute('download')) return;
    var entry = blobs.get(anchor.href);
    if (entry) entry.name = anchor.getAttribute('download');
  }

  var click = HTMLAnchorElement.prototype.click;
  HTMLAnchorElement.prototype.click = function () {
    note(this);
    return click.apply(this, arguments);
  };
  document.addEventListener('click', function (event) {
    var target = event.target;
    note(target && target.closest ? target.closest('a[download]') : null);
  }, true);

  /** Called by the app's download listener: posts the blob's content as base64. */
  expose('tsundokuAppBlob', function (url) {
    var entry = blobs.get(url);
    if (!entry) {
      post({ type: 'blob', url: url });
      return;
    }
    var reader = new FileReader();
    reader.onload = function () {
      var data = String(reader.result);
      post({
        type: 'blob',
        url: url,
        name: entry.name,
        mime: entry.blob.type,
        data: data.slice(data.indexOf(',') + 1)
      });
    };
    reader.onerror = function () {
      post({ type: 'blob', url: url });
    };
    reader.readAsDataURL(entry.blob);
  });
})();
