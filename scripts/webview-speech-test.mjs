// Part of webview-emulator-test.sh: the kind of connection and reading aloud in the app, through the web view's DevTools
// (forwarded to port 9222). No dependencies; needs Node 22, or 20 with --experimental-websocket.
//   node scripts/webview-speech-test.mjs <server origin>
const origin = process.argv[2]
const DEVTOOLS = 'http://127.0.0.1:9222'

async function findPage() {
  let last = ''
  for (let i = 0; i < 30; i++) {
    try {
      const targets = await (await fetch(`${DEVTOOLS}/json`, { signal: AbortSignal.timeout(5000) })).json()
      const page = targets.find((t) => t.type === 'page' && t.url.startsWith(origin))
      if (page) return page
      last = JSON.stringify(targets.map((t) => [t.type, t.url]))
    } catch (e) {
      last = String(e)
    }
    await new Promise((done) => setTimeout(done, 1000))
  }
  throw new Error(`no page of ${origin} in the web view's DevTools: ${last}`)
}

function connect(url) {
  const socket = new WebSocket(url)
  const pending = new Map()
  let id = 0
  socket.addEventListener('message', (e) => {
    const message = JSON.parse(e.data)
    const answer = pending.get(message.id)
    if (typeof answer === 'function') answer(message)
    pending.delete(message.id)
  })
  /** Runs an async function in the page and returns its result. */
  const run = (fn) =>
    new Promise((resolve, reject) => {
      const timer = setTimeout(() => reject(new Error('the page did not answer')), 150_000)
      pending.set(++id, ({ result, error }) => {
        clearTimeout(timer)
        if (error || result.exceptionDetails) {
          reject(new Error(JSON.stringify(error ?? result.exceptionDetails.exception ?? result.exceptionDetails)))
        } else resolve(result.result.value)
      })
      socket.send(JSON.stringify({ id, method: 'Runtime.evaluate', params: { expression: `(${fn})()`, awaitPromise: true, returnByValue: true } }))
    })
  return new Promise((resolve, reject) => {
    socket.addEventListener('open', () => resolve({ run, close: () => socket.close() }))
    socket.addEventListener('error', () => reject(new Error('no connection to the DevTools')))
  })
}

// --- run in the page ---------------------------------------------------------------------------

const about = async () => ({
  userAgent: navigator.userAgent,
  connection: navigator.connection?.type,
  polyfill: !!window.speechSynthesis && !String(window.speechSynthesis.speak).includes('[native code]'),
})

/** Waits up to 60 s for voices, asking again now and then while the engine starts. */
const listVoices = async () => {
  const ignore = () => {}
  for (let i = 0; i < 120 && !speechSynthesis.getVoices().length; i++) {
    if (i % 10 === 0) speechSynthesis.addEventListener('voiceschanged', ignore)
    await new Promise((done) => setTimeout(done, 500))
  }
  speechSynthesis.removeEventListener('voiceschanged', ignore)
  return speechSynthesis.getVoices()
}

const speaking = async () => {
  const sentence = 'The quick brown fox jumps over the lazy dog.'
  const english = speechSynthesis.getVoices().filter((v) => v.lang.startsWith('en'))
  const voice = english.find((v) => v.localService && v.default) || english.find((v) => v.localService) || english[0]
  const start = Date.now()
  /** Speaks and records the events; `seen(type)` resolves with the first one of that type. */
  const speak = (text) => {
    const u = new SpeechSynthesisUtterance(text)
    u.voice = voice
    u.lang = voice.lang
    const events = []
    const waiting = []
    for (const type of ['start', 'boundary', 'end', 'error']) {
      u.addEventListener(type, (e) => {
        events.push({ type, ms: Date.now() - start, charIndex: e.charIndex, error: e.error })
        waiting.forEach((check) => check())
      })
    }
    const seen = (...types) =>
      new Promise((resolve, reject) => {
        const timer = setTimeout(() => reject(new Error(`no ${types.join('/')} for "${text.slice(0, 40)}": ${JSON.stringify(events)}`)), 30000)
        const check = () => {
          const found = events.find((e) => types.includes(e.type))
          if (!found) return
          clearTimeout(timer)
          resolve(found)
        }
        waiting.push(check)
        check()
      })
    speechSynthesis.speak(u)
    return { events, seen }
  }

  const first = speak(sentence)
  await first.seen('end', 'error')

  const long = speak('This sentence is long and will be cancelled while it is being spoken. '.repeat(30))
  await long.seen('start', 'error')
  speechSynthesis.cancel()
  const after = speak('And this one follows at once.')
  await long.seen('end', 'error')
  await after.seen('start', 'error')
  await after.seen('end', 'error')
  return { voice: voice.voiceURI, sentence, first: first.events, long: long.events, after: after.events }
}

// --- checks ------------------------------------------------------------------------------------

function check(ok, message) {
  if (!ok) throw new Error(message)
}

const page = await findPage()
const devtools = await connect(page.webSocketDebuggerUrl)
try {
  const { userAgent, connection, polyfill } = await devtools.run(about)
  console.log(`user agent: ${userAgent}`)
  // Needs ACCESS_NETWORK_STATE; the page saves new volumes by itself only on Wi-Fi.
  console.log(`connection: ${connection}`)
  check(connection && connection !== 'unknown', 'the page cannot tell the type of the connection')
  console.log(`speechSynthesis of the app: ${polyfill}`)
  check(polyfill, 'the page does not have the speech synthesis of the app')

  const voices = await devtools.run(listVoices)
  const english = voices.filter((v) => v.lang.startsWith('en'))
  console.log(`voices: ${voices.length}, English: ${english.length}`)
  for (const v of english) console.log(`  ${v.voiceURI} | ${v.name} | ${v.lang} | local=${v.localService} default=${v.default}`)
  check(voices.length, 'no voices after 60 s: has the system image a text to speech engine? (see "speech" in logcat)')
  check(english.length, 'the text to speech engine has no English voice')

  const result = await devtools.run(speaking)
  console.log(`spoken with ${result.voice}`)
  for (const name of ['first', 'long', 'after']) {
    console.log(`${name}: ${result[name].map((e) => e.type + (e.type === 'boundary' ? `@${e.charIndex}` : '') + (e.error ? `(${e.error})` : '')).join(' ')}`)
  }
  const types = result.first.map((e) => e.type)
  check(types[0] === 'start' && types.at(-1) === 'end', 'not start ... end for a sentence')
  // API 36: the engine reports the words.
  const words = result.first.filter((e) => e.type === 'boundary')
  check(words.length, 'no word boundary')
  check(
    words.every((e) => Number.isInteger(e.charIndex) && e.charIndex >= 0 && e.charIndex < result.sentence.length) &&
      words.some((e) => e.charIndex > 0 && result.sentence[e.charIndex - 1] === ' '),
    'implausible charIndex of the word boundaries',
  )
  const last = result.long.at(-1)
  check(last.type === 'error' && last.error === 'interrupted', 'cancel() did not interrupt')
  check(result.after[0]?.type === 'start', 'speak() right after cancel() did not start')
  console.log('reading aloud: OK')
} finally {
  devtools.close()
}
