package io.github.tsundoku_shelf.tsundoku;

import android.content.Context;

import org.mozilla.geckoview.GeckoWebExecutor;
import org.mozilla.geckoview.WebRequest;
import org.mozilla.geckoview.WebResponse;

import java.io.ByteArrayInputStream;
import java.io.Closeable;
import java.io.IOException;
import java.io.InputStream;
import java.util.Map;

/**
 * A blocking GET request. This variant (legacy) goes through the browser engine, which brings its
 * own root certificates: Android 5 does not trust Let's Encrypt's ISRG Root X1, so
 * HttpURLConnection fails against many servers there. Same API as the class in src/webview. Call from a
 * background thread.
 */
final class Http implements Closeable {
    /** The first request also has to wait for the engine to start, which takes a while on old devices. */
    private static final int ENGINE_START_MS = 20_000;

    private static volatile boolean engineAnswered;

    private final WebResponse response;

    private Http(WebResponse response) {
        this.response = response;
    }

    /** Sends the request (following redirects) and returns once the response headers are there. */
    static Http get(Context context, String url, Map<String, String> headers, int timeoutMs)
            throws IOException {
        GeckoWebExecutor executor = new GeckoWebExecutor(Gecko.runtimeBlocking(context));
        WebRequest.Builder request = new WebRequest.Builder(url);
        request.method("GET");
        request.cacheMode(WebRequest.CACHE_MODE_NO_STORE);
        for (Map.Entry<String, String> header : headers.entrySet()) {
            request.header(header.getKey(), header.getValue());
        }
        WebResponse response;
        try {
            response = executor.fetch(request.build(), GeckoWebExecutor.FETCH_FLAGS_ANONYMOUS)
                    .poll(engineAnswered ? timeoutMs : timeoutMs + ENGINE_START_MS);
        } catch (Throwable e) { // GeckoResult.poll() is declared to throw Throwable.
            throw new IOException("request failed", e);
        }
        if (response == null) {
            throw new IOException("no response");
        }
        engineAnswered = true;
        response.setReadTimeoutMillis(timeoutMs);
        return new Http(response);
    }

    int code() {
        return response.statusCode;
    }

    /** Length of the body in bytes, or -1 when unknown. */
    long contentLength() {
        long length = -1;
        for (Map.Entry<String, String> header : response.headers.entrySet()) {
            if ("Content-Encoding".equalsIgnoreCase(header.getKey())) {
                return -1; // The header counts the compressed bytes.
            }
            if ("Content-Length".equalsIgnoreCase(header.getKey())) {
                try {
                    length = Long.parseLong(header.getValue().trim());
                } catch (NumberFormatException ignored) {
                    length = -1;
                }
            }
        }
        return length;
    }

    /** The response body of a successful request. */
    InputStream body() {
        return response.body != null ? response.body : new ByteArrayInputStream(new byte[0]);
    }

    @Override
    public void close() {
        if (response.body != null) {
            try {
                response.body.close();
            } catch (IOException ignored) {
                // Nothing to do: the response is not used any further.
            }
        }
    }
}
