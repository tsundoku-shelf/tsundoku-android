// Evaluates JavaScript in a page through the Chrome DevTools Protocol, with Node 22+ and nothing else:
//   node scripts/devtools-eval.mjs <webSocketDebuggerUrl> <expression>
// Waits for a returned promise and prints the value. Used by scripts/webview-emulator-test.sh.
// Node's WebSocket sends no Origin header, which DevTools would refuse.
const [url, expression] = process.argv.slice(2);
if (!url || !expression) {
    console.error('usage: devtools-eval.mjs <webSocketDebuggerUrl> <expression>');
    process.exit(2);
}

function finish(code, text) {
    (code ? process.stderr : process.stdout).write(text + '\n', () => process.exit(code));
}

setTimeout(() => finish(1, 'timeout'), 30_000);
const socket = new WebSocket(url);
socket.onerror = (event) => finish(1, 'connection failed: ' + (event.message || url));
socket.onclose = () => finish(1, 'connection closed');
socket.onopen = () => socket.send(JSON.stringify({
    id: 1,
    method: 'Runtime.evaluate',
    params: { expression, awaitPromise: true, userGesture: true, returnByValue: true },
}));
socket.onmessage = (event) => {
    const message = JSON.parse(event.data);
    if (message.id !== 1) {
        return;
    }
    socket.onclose = null;
    const { result, exceptionDetails } = message.result ?? {};
    if (message.error || exceptionDetails) {
        finish(1, JSON.stringify(message.error ?? exceptionDetails));
    } else {
        finish(0, typeof result.value === 'string' ? result.value : JSON.stringify(result.value) ?? 'undefined');
    }
};
