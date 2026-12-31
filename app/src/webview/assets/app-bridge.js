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

  // --- reading aloud -----------------------------------------------------------------------------
  // Android System WebView has no Web Speech synthesis API, so the web app would not find the phone's
  // voices. This is that API, spoken by Android's text to speech (Speech.java). A web view that has
  // its own keeps it.

  if (!('speechSynthesis' in window) && window.TsundokuApp) installSpeech();

  function installSpeech() {
    // Ids must differ from those of an earlier page, whose events may still arrive.
    var prefix = Math.random().toString(36).slice(2, 8) + '-';
    var count = 0;
    var queue = [];
    /** The utterance being spoken: { utterance, id, sent, startedAt }. */
    var current = null;
    var voices = [];
    var voicesJson = '[]';
    var asked = false;
    var synth = new EventTarget();

    function Utterance(text) {
      var utterance = Reflect.construct(EventTarget, [], Utterance);
      utterance.text = text === undefined ? '' : String(text);
      utterance.lang = '';
      utterance.voice = null;
      utterance.rate = 1;
      utterance.pitch = 1;
      utterance.volume = 1;
      ['start', 'end', 'error', 'boundary', 'pause', 'resume', 'mark'].forEach(function (type) {
        utterance['on' + type] = null;
      });
      return utterance;
    }
    Utterance.prototype = Object.create(EventTarget.prototype, {
      constructor: { value: Utterance, configurable: true, writable: true }
    });

    /** Calls the on... handler and the listeners; a handler that throws must not stop the queue. */
    function fire(target, type, properties) {
      var event = new Event(type);
      Object.keys(properties).forEach(function (key) {
        Object.defineProperty(event, key, { enumerable: true, value: properties[key] });
      });
      var handler = target['on' + type];
      if (typeof handler === 'function') {
        try {
          handler.call(target, event);
        } catch (e) {
          console.error(e);
        }
      }
      target.dispatchEvent(event);
    }

    function notify(job, type, more) {
      fire(job.utterance, type, Object.assign({
        utterance: job.utterance,
        charIndex: 0,
        charLength: 0,
        elapsedTime: job.startedAt ? (Date.now() - job.startedAt) / 1000 : 0,
        name: ''
      }, more));
    }

    /** Sends the next utterance of the queue, one at a time. */
    function next() {
      if (current || !queue.length) return;
      var utterance = queue.shift();
      var job = { utterance: utterance, id: prefix + (++count), sent: false, startedAt: 0 };
      current = job;
      var text = String(utterance.text);
      if (!text.trim()) {
        // Nothing to say: the app is not asked.
        setTimeout(function () {
          if (current !== job) return;
          job.startedAt = Date.now();
          notify(job, 'start');
          if (current === job) done(job, 'end');
        }, 0);
        return;
      }
      job.sent = true;
      post({
        type: 'speak',
        id: job.id,
        text: text,
        lang: utterance.lang || document.documentElement.lang || navigator.language,
        voice: utterance.voice ? utterance.voice.voiceURI : '',
        rate: utterance.rate,
        pitch: utterance.pitch,
        volume: utterance.volume
      });
    }

    function done(job, type, more) {
      current = null;
      notify(job, type, more);
      next();
    }

    // The list is asked for only when the page is interested, so that text to speech is not started
    // on other pages.
    function askVoices() {
      asked = true;
      post({ type: 'speech-voices' });
    }

    function setVoices(list) {
      var json = JSON.stringify(list);
      if (json === voicesJson) return;
      voicesJson = json;
      voices = list;
      fire(synth, 'voiceschanged', {});
    }

    Object.defineProperties(synth, {
      speaking: { get: function () { return current !== null; } },
      pending: { get: function () { return queue.length > 0; } },
      paused: { get: function () { return false; } }
    });
    synth.onvoiceschanged = null;
    synth.addEventListener = function (type) {
      EventTarget.prototype.addEventListener.apply(synth, arguments);
      // Again each time, so that newly installed voices appear.
      if (type === 'voiceschanged') askVoices();
    };
    synth.getVoices = function () {
      if (!asked) askVoices();
      return voices.slice();
    };
    synth.speak = function (utterance) {
      if (!asked) askVoices();
      queue.push(utterance);
      next();
    };
    synth.cancel = function () {
      var job = current;
      var waiting = queue;
      current = null;
      queue = [];
      if (job && job.sent) post({ type: 'speech-stop' });
      if (!job && !waiting.length) return;
      setTimeout(function () {
        if (job) notify(job, 'error', { error: 'interrupted' });
        waiting.forEach(function (utterance) {
          notify({ utterance: utterance, startedAt: 0 }, 'error', { error: 'canceled' });
        });
      }, 0);
    };
    // Without effect, as in Chrome on Android.
    synth.pause = function () {};
    synth.resume = function () {};

    window.TsundokuApp.addEventListener('message', function (event) {
      var message;
      try {
        message = JSON.parse(event.data);
      } catch (e) {
        return;
      }
      if (message.type === 'speech-voices') {
        setVoices(message.voices);
        return;
      }
      var job = current;
      if (message.type !== 'speech' || !job || !job.sent || message.id !== job.id) return;
      if (message.event === 'start') {
        job.startedAt = Date.now();
        notify(job, 'start');
      } else if (message.event === 'boundary') {
        notify(job, 'boundary', {
          name: 'word',
          charIndex: message.charIndex,
          charLength: message.charLength
        });
      } else if (message.event === 'end') {
        done(job, 'end');
      } else if (message.event === 'error') {
        done(job, 'error', { error: message.error });
      }
    });

    Object.defineProperty(window, 'speechSynthesis',
      { configurable: true, enumerable: true, value: synth });
    Object.defineProperty(window, 'SpeechSynthesisUtterance',
      { configurable: true, writable: true, value: Utterance });
  }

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
