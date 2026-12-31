// Tests of the speech synthesis in the page script (app/src/webview/assets/app-bridge.js) without a
// device: node --test scripts/app-bridge-speech-test.mjs
import assert from 'node:assert/strict'
import { readFileSync } from 'node:fs'
import { test } from 'node:test'
import vm from 'node:vm'

const script = readFileSync(new URL('../app/src/webview/assets/app-bridge.js', import.meta.url), 'utf8')

/** Like the browser's: Node's own only accepts instances of its class as `this`. */
class PageEventTarget {
  #listeners = []
  addEventListener(type, fn) {
    this.#listeners.push({ type, fn })
  }
  removeEventListener(type, fn) {
    this.#listeners = this.#listeners.filter((l) => l.type !== type || l.fn !== fn)
  }
  dispatchEvent(event) {
    for (const l of this.#listeners) if (l.type === event.type) l.fn.call(this, event)
    return true
  }
}

/** Runs the script in a page with stubs; `app: false` without the app, `extra` adds globals. */
function load({ app = true, extra = {} } = {}) {
  let timers = []
  const posted = []
  const listeners = []
  const page = {
    Event,
    EventTarget: PageEventTarget,
    console: { warn() {}, error() {} },
    navigator: { language: 'de-DE' },
    sessionStorage: { setItem() {} },
    document: {
      head: {},
      documentElement: { lang: 'en' },
      querySelectorAll: () => [],
      addEventListener() {},
    },
    MutationObserver: class {
      observe() {}
      disconnect() {}
    },
    URL: { createObjectURL() {}, revokeObjectURL() {} },
    HTMLAnchorElement: class {
      click() {}
    },
    addEventListener() {},
    setTimeout: (fn) => timers.push(fn),
    clearTimeout() {},
    ...extra,
  }
  if (app) {
    page.TsundokuApp = {
      postMessage: (data) => posted.push(JSON.parse(data)),
      addEventListener: (type, fn) => type === 'message' && listeners.push(fn),
    }
  }
  page.window = page
  page.top = page
  vm.runInNewContext(script, page)
  // The first report of the bar colour.
  timers = []
  return {
    page,
    posted,
    synth: page.speechSynthesis,
    /** A message of the app to the page. */
    reply: (message) => listeners.forEach((fn) => fn({ data: JSON.stringify(message) })),
    /** Runs the timers. */
    tick() {
      while (timers.length) timers.shift()()
    },
    spoken: () => posted.filter((m) => m.type === 'speak'),
  }
}

/** An utterance that records its events. */
function utterance(app, text, log, name = text) {
  const u = new app.page.SpeechSynthesisUtterance(text)
  for (const type of ['start', 'end', 'boundary', 'error']) {
    u.addEventListener(type, (e) => log.push(e.error ? `${name} ${type} ${e.error}` : `${name} ${type}`))
  }
  return u
}

const event = (message, type, more = {}) => ({ type: 'speech', id: message.id, event: type, charIndex: 0, charLength: 0, ...more })

const voice = { voiceURI: 'en-us-x-local', name: 'English (United States)', lang: 'en-US', localService: true, default: true }

test('not installed over a native synthesis or without the app', () => {
  const native = {}
  assert.equal(load({ extra: { speechSynthesis: native } }).page.speechSynthesis, native)
  const without = load({ app: false }).page
  assert.equal(without.speechSynthesis, undefined)
  assert.equal(without.SpeechSynthesisUtterance, undefined)
})

test('voices are asked for lazily, voiceschanged only on a change', () => {
  const app = load()
  assert.equal(app.posted.length, 0)
  assert.equal(app.synth.getVoices().length, 0)
  app.synth.getVoices()
  assert.deepEqual(app.posted, [{ type: 'speech-voices' }])

  let changes = 0
  let handled = 0
  app.synth.onvoiceschanged = () => handled++
  app.synth.addEventListener('voiceschanged', () => changes++)
  assert.equal(app.posted.length, 2)
  app.reply({ type: 'speech-voices', voices: [] })
  assert.equal(changes, 0)
  app.reply({ type: 'speech-voices', voices: [voice] })
  app.reply({ type: 'speech-voices', voices: [voice] })
  assert.equal(changes, 1)
  assert.equal(handled, 1)
  assert.deepEqual({ ...app.synth.getVoices()[0] }, voice)
})

test('an utterance is sent and its events come in order, other ids are ignored', () => {
  const app = load()
  app.reply({ type: 'speech-voices', voices: [voice] })
  const log = []
  const u = utterance(app, 'Hello world', log, 'u')
  u.voice = app.synth.getVoices()[0]
  u.rate = 1.5
  let boundary
  u.onboundary = (e) => (boundary = e)
  let started = 0
  u.onstart = () => started++
  app.synth.speak(u)
  assert.equal(app.synth.speaking, true)
  const [message] = app.spoken()
  assert.equal(typeof message.id, 'string')
  assert.deepEqual({ ...message, id: '' }, { type: 'speak', id: '', text: 'Hello world', lang: 'en', voice: voice.voiceURI, rate: 1.5, pitch: 1, volume: 1 })

  app.reply(event({ id: 'other' }, 'end'))
  app.reply(event(message, 'start'))
  app.reply(event(message, 'boundary', { charIndex: 6, charLength: 5 }))
  app.reply(event(message, 'end'))
  app.reply(event(message, 'end'))
  assert.deepEqual(log, ['u start', 'u boundary', 'u end'])
  assert.equal(started, 1)
  assert.equal(boundary.name, 'word')
  assert.equal(boundary.charIndex, 6)
  assert.equal(boundary.charLength, 5)
  assert.equal(typeof boundary.elapsedTime, 'number')
  assert.equal(boundary.utterance, u)
  assert.equal(app.synth.speaking, false)
})

test('the queue sends one utterance at a time, also after an error', () => {
  const app = load()
  const log = []
  app.synth.speak(utterance(app, 'one', log))
  app.synth.speak(utterance(app, 'two', log))
  assert.equal(app.spoken().length, 1)
  assert.equal(app.synth.pending, true)
  app.reply(event(app.spoken()[0], 'error', { error: 'network' }))
  assert.equal(app.spoken().length, 2)
  assert.equal(app.synth.pending, false)
  app.reply(event(app.spoken()[1], 'end'))
  assert.deepEqual(log, ['one error network', 'two end'])
  assert.notEqual(app.spoken()[0].id, app.spoken()[1].id)
})

test('cancel, then speak at once', () => {
  const app = load()
  const log = []
  app.synth.speak(utterance(app, 'one', log))
  app.synth.speak(utterance(app, 'two', log))
  const [first] = app.spoken()
  app.synth.cancel()
  app.synth.speak(utterance(app, 'three', log))
  assert.deepEqual(app.posted.slice(-2).map((m) => m.type), ['speech-stop', 'speak'])
  assert.deepEqual(log, [])
  app.tick()
  assert.deepEqual(log, ['one error interrupted', 'two error canceled'])
  app.reply(event(first, 'end'))
  app.reply(event(app.spoken()[1], 'start'))
  assert.deepEqual(log.slice(2), ['three start'])

  app.reply(event(app.spoken()[1], 'end'))
  const count = app.posted.length
  app.synth.cancel()
  assert.equal(app.posted.length, count)
})

test('empty text starts and ends without the app', () => {
  const app = load()
  const log = []
  app.synth.speak(utterance(app, '  ', log, 'empty'))
  app.synth.speak(utterance(app, 'next', log))
  assert.deepEqual(log, [])
  app.tick()
  assert.deepEqual(log, ['empty start', 'empty end'])
  assert.deepEqual(app.spoken().map((m) => m.text), ['next'])
})

test('a handler that throws does not stop the queue', () => {
  const app = load()
  const log = []
  const u = utterance(app, 'one', log)
  u.onstart = u.onend = () => {
    throw new Error('broken handler')
  }
  app.synth.speak(u)
  app.synth.speak(utterance(app, 'two', log))
  app.reply(event(app.spoken()[0], 'start'))
  app.reply(event(app.spoken()[0], 'end'))
  assert.deepEqual(log, ['one start', 'one end'])
  assert.equal(app.spoken().length, 2)
})
