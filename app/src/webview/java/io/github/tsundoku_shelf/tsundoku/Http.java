package io.github.tsundoku_shelf.tsundoku;

import android.content.Context;

import java.io.Closeable;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.Map;

/**
 * A blocking GET request. This variant (github, play) uses HttpURLConnection; the legacy flavor has
 * a class with the same API that goes through the browser engine. Call from a background thread.
 */
final class Http implements Closeable {
    private final HttpURLConnection connection;
    private final int code;

    private Http(HttpURLConnection connection, int code) {
        this.connection = connection;
        this.code = code;
    }

    /** Sends the request (following redirects) and returns once the response headers are there. */
    static Http get(Context context, String url, Map<String, String> headers, int timeoutMs)
            throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setConnectTimeout(timeoutMs);
        c.setReadTimeout(timeoutMs);
        c.setInstanceFollowRedirects(true);
        c.setUseCaches(false);
        for (Map.Entry<String, String> header : headers.entrySet()) {
            c.setRequestProperty(header.getKey(), header.getValue());
        }
        boolean ok = false;
        try {
            Http http = new Http(c, c.getResponseCode());
            ok = true;
            return http;
        } finally {
            if (!ok) {
                c.disconnect();
            }
        }
    }

    int code() {
        return code;
    }

    /** Length of the body in bytes, or -1 when unknown. */
    long contentLength() {
        return connection.getContentLengthLong();
    }

    /** The response body of a successful request. */
    InputStream body() throws IOException {
        return connection.getInputStream();
    }

    @Override
    public void close() {
        connection.disconnect();
    }
}
