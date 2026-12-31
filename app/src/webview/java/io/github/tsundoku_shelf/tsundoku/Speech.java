package io.github.tsundoku_shelf.tsundoku;

import android.annotation.SuppressLint;
import android.content.Context;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.speech.tts.TextToSpeech;
import android.speech.tts.UtteranceProgressListener;
import android.speech.tts.Voice;
import android.util.Log;

import androidx.webkit.JavaScriptReplyProxy;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.MissingResourceException;
import java.util.Set;

/**
 * Reading aloud with the phone's text to speech, for the speech synthesis of the page script
 * ({@code assets/app-bridge.js}). Used on the main thread only; the engine's callbacks and the slow
 * voice list are posted back to it.
 */
final class Speech {
    private static final String TAG = "TsundokuWebView";

    /** One utterance of the page. */
    private static final class Request {
        String id;
        String text;
        String lang;
        String voice;
        float rate;
        float pitch;
        float volume;
        JavaScriptReplyProxy reply;
    }

    private final Context context;
    private final Handler main = new Handler(Looper.getMainLooper());
    /** The engine, or null before the first request and after a failure. */
    private TextToSpeech tts;
    private boolean ready;
    private boolean shutDown;
    /** Counts the engines, to ignore the init result of a released one. */
    private int instance;
    /** Arrived before the engine was ready: only the newest one. */
    private Request waiting;
    /** The one given to the engine: only its events are passed on. */
    private Request current;
    /** Pages waiting for the voice list. */
    private final Set<JavaScriptReplyProxy> voiceRequests = new LinkedHashSet<>();
    private boolean fetching;
    /** Voices by name, from the last list. */
    private final Map<String, Voice> byName = new HashMap<>();

    Speech(Context context) {
        this.context = context;
    }

    // --- requests of the page ------------------------------------------------------------------

    void voices(JavaScriptReplyProxy reply) {
        voiceRequests.add(reply);
        open();
        if (ready) {
            fetchVoices();
        }
    }

    void speak(JSONObject json, JavaScriptReplyProxy reply) {
        Request request = new Request();
        request.id = json.optString("id");
        if (request.id.isEmpty()) {
            return;
        }
        request.text = json.optString("text");
        request.lang = json.optString("lang");
        request.voice = json.optString("voice");
        // The ranges of the Web Speech API.
        request.rate = number(json, "rate", 1, 0.1f, 10);
        request.pitch = number(json, "pitch", 1, 0, 2);
        request.volume = number(json, "volume", 1, 0, 1);
        request.reply = reply;
        if (BuildConfig.DEBUG) {
            Log.i(TAG, "speech speak id=" + request.id + " length=" + request.text.length()
                    + " lang=" + request.lang + " voice=" + request.voice);
        }
        current = null;
        if (ready) {
            say(request);
        } else {
            waiting = request;
            open();
        }
    }

    /** Stops speaking; nothing more is reported about what was asked for before. */
    void stop() {
        waiting = null;
        current = null;
        if (ready) {
            tts.stop();
        }
    }

    void shutdown() {
        shutDown = true;
        waiting = null;
        current = null;
        voiceRequests.clear();
        release();
    }

    // --- engine --------------------------------------------------------------------------------

    private void open() {
        if (tts != null || shutDown) {
            return;
        }
        int opened = ++instance;
        // The listener may be called from within the constructor, before tts is set: post.
        tts = new TextToSpeech(context.getApplicationContext(),
                status -> main.post(() -> onInit(opened, status)));
    }

    private void release() {
        ready = false;
        instance++;
        if (tts != null) {
            tts.shutdown();
            tts = null;
        }
    }

    private void onInit(int opened, int status) {
        if (opened != instance || tts == null) {
            return;
        }
        if (status != TextToSpeech.SUCCESS) {
            Log.w(TAG, "speech unavailable, status=" + status);
            release(); // The next request tries again.
            Request request = waiting;
            waiting = null;
            if (request != null) {
                sendError(request, "synthesis-unavailable");
            }
            answerVoices(new JSONArray());
            return;
        }
        ready = true;
        tts.setOnUtteranceProgressListener(new Progress());
        Request request = waiting;
        waiting = null;
        // Before the voice list, which keeps the engine busy.
        if (request != null) {
            say(request);
        }
        if (ready && !voiceRequests.isEmpty()) {
            fetchVoices();
        }
    }

    private void say(Request request) {
        if (request.text.length() > TextToSpeech.getMaxSpeechInputLength()) {
            refuse(request, "text-too-long");
            return;
        }
        try {
            if (!request.voice.isEmpty()) {
                Voice voice = voice(request.voice);
                if (voice == null || tts.setVoice(voice) != TextToSpeech.SUCCESS) {
                    refuse(request, "voice-unavailable");
                    return;
                }
            } else if (tts.setLanguage(Locale.forLanguageTag(request.lang))
                    < TextToSpeech.LANG_AVAILABLE) {
                refuse(request, "language-unavailable");
                return;
            }
            tts.setSpeechRate(request.rate);
            tts.setPitch(request.pitch);
            Bundle params = new Bundle();
            params.putFloat(TextToSpeech.Engine.KEY_PARAM_VOLUME, request.volume);
            current = request;
            if (tts.speak(request.text, TextToSpeech.QUEUE_FLUSH, params, request.id)
                    == TextToSpeech.SUCCESS) {
                return;
            }
            Log.w(TAG, "speech failed");
        } catch (RuntimeException e) {
            Log.w(TAG, "speech failed", e);
        }
        current = null;
        sendError(request, "synthesis-failed");
        release(); // For example the engine died: the next request starts a new one.
    }

    /** The request cannot be spoken; what was spoken before is over, too. */
    private void refuse(Request request, String error) {
        tts.stop();
        sendError(request, error);
    }

    private static float number(JSONObject json, String name, float fallback, float min,
            float max) {
        double value = json.optDouble(name, fallback);
        return Double.isNaN(value) ? fallback : (float) Math.max(min, Math.min(max, value));
    }

    // --- events --------------------------------------------------------------------------------

    /** Called on binder threads; posting keeps the order. */
    private final class Progress extends UtteranceProgressListener {
        @Override
        public void onStart(String id) {
            main.post(() -> event(id, "start", null, 0, 0));
        }

        @Override
        public void onRangeStart(String id, int start, int end, int frame) { // Android 8 and newer.
            main.post(() -> event(id, "boundary", null, start, end - start));
        }

        @Override
        public void onDone(String id) {
            main.post(() -> event(id, "end", null, 0, 0));
        }

        @Override
        @SuppressWarnings("deprecation")
        public void onError(String id) {
            main.post(() -> event(id, "error", "synthesis-failed", 0, 0));
        }

        @Override
        public void onError(String id, int code) {
            String error;
            if (code == TextToSpeech.ERROR_NETWORK || code == TextToSpeech.ERROR_NETWORK_TIMEOUT) {
                error = "network";
            } else if (code == TextToSpeech.ERROR_NOT_INSTALLED_YET) {
                error = "voice-unavailable";
            } else {
                error = "synthesis-failed";
            }
            main.post(() -> event(id, "error", error, 0, 0));
        }

        @Override
        public void onStop(String id, boolean interrupted) {
            main.post(() -> event(id, "error", "interrupted", 0, 0));
        }
    }

    private void event(String id, String event, String error, int charIndex, int charLength) {
        Request request = current;
        if (request == null || !request.id.equals(id)) {
            return;
        }
        if (event.equals("end") || event.equals("error")) {
            current = null;
        }
        send(request, event, error, charIndex, charLength);
    }

    private void sendError(Request request, String error) {
        send(request, "error", error, 0, 0);
    }

    private void send(Request request, String event, String error, int charIndex, int charLength) {
        if (BuildConfig.DEBUG && !event.equals("boundary")) {
            Log.i(TAG, "speech " + event + " id=" + request.id
                    + (error != null ? " error=" + error : ""));
        }
        try {
            JSONObject json = new JSONObject()
                    .put("type", "speech")
                    .put("id", request.id)
                    .put("event", event)
                    .put("charIndex", charIndex)
                    .put("charLength", charLength);
            if (error != null) {
                json.put("error", error);
            }
            post(request.reply, json);
        } catch (JSONException e) {
            throw new IllegalStateException(e); // Not with these values.
        }
    }

    @SuppressLint("RequiresFeature") // A reply proxy only exists where the message listener does.
    private static void post(JavaScriptReplyProxy reply, JSONObject json) {
        try {
            reply.postMessage(json.toString());
        } catch (RuntimeException e) { // The page or its web view is gone.
            Log.w(TAG, "speech reply not sent", e);
        }
    }

    // --- voices --------------------------------------------------------------------------------

    /** Engines can have hundreds of voices: listed on a background thread. */
    private void fetchVoices() {
        if (fetching) {
            return;
        }
        fetching = true;
        TextToSpeech engine = tts;
        new Thread(() -> {
            List<Voice> found = installedVoices(engine);
            String defaultName = defaultVoiceName(engine);
            JSONArray list = describe(found, defaultName);
            main.post(() -> {
                fetching = false;
                if (shutDown) {
                    return;
                }
                if (engine != tts) { // Released meanwhile: ask the new one.
                    if (ready) {
                        fetchVoices();
                    } else if (!voiceRequests.isEmpty()) {
                        open();
                    }
                    return;
                }
                cache(found);
                answerVoices(list);
            });
        }, "speech-voices").start();
    }

    private void answerVoices(JSONArray list) {
        if (voiceRequests.isEmpty()) {
            return;
        }
        if (BuildConfig.DEBUG) {
            Log.i(TAG, "speech voices " + list.length());
        }
        try {
            JSONObject json = new JSONObject().put("type", "speech-voices").put("voices", list);
            for (JavaScriptReplyProxy reply : voiceRequests) {
                post(reply, json);
            }
        } catch (JSONException e) {
            throw new IllegalStateException(e); // Not with these values.
        }
        voiceRequests.clear();
    }

    private void cache(List<Voice> voices) {
        byName.clear();
        for (Voice voice : voices) {
            byName.put(voice.getName(), voice);
        }
    }

    /** The engine is only asked for a name that the last list did not have. */
    private Voice voice(String name) {
        Voice voice = byName.get(name);
        if (voice == null) {
            cache(installedVoices(tts));
            voice = byName.get(name);
        }
        return voice;
    }

    private static List<Voice> installedVoices(TextToSpeech engine) {
        List<Voice> installed = new ArrayList<>();
        try {
            Set<Voice> all = engine.getVoices(); // Null with some engines.
            if (all != null) {
                for (Voice voice : all) {
                    if (voice != null && voice.getName() != null && voice.getLocale() != null
                            && (voice.getFeatures() == null || !voice.getFeatures()
                            .contains(TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED))) {
                        installed.add(voice);
                    }
                }
            }
        } catch (RuntimeException e) {
            Log.w(TAG, "speech: no voice list", e);
        }
        return installed;
    }

    private static String defaultVoiceName(TextToSpeech engine) {
        try {
            Voice voice = engine.getDefaultVoice();
            return voice != null ? voice.getName() : null;
        } catch (RuntimeException e) {
            return null;
        }
    }

    /** A voice as the page gets it, and what orders the list. */
    private static final class Entry {
        String label;
        String lang;
        String name;
        boolean local;
    }

    /**
     * The engines' names are cryptic ("de-de-x-nfh-local"), so a voice is named after its language,
     * numbered where several share one: local ones first, then by the engine's name.
     */
    private static JSONArray describe(List<Voice> voices, String defaultName) {
        Map<String, String> languages = twoLetterLanguages();
        Map<String, String> countries = twoLetterCountries();
        List<Entry> entries = new ArrayList<>();
        Map<String, Integer> totals = new HashMap<>();
        for (Voice voice : voices) {
            Locale locale = voice.getLocale();
            // Some engines report three-letter codes ("deu", "DEU").
            String language = locale.getLanguage();
            String country = locale.getCountry();
            Locale tagged = new Locale(
                    languages.containsKey(language) ? languages.get(language) : language,
                    countries.containsKey(country) ? countries.get(country) : country);
            Entry entry = new Entry();
            entry.lang = tagged.toLanguageTag();
            entry.label = tagged.getDisplayName(Locale.getDefault());
            entry.name = voice.getName();
            entry.local = !voice.isNetworkConnectionRequired();
            entries.add(entry);
            totals.merge(entry.label, 1, Integer::sum);
        }
        Collections.sort(entries, (a, b) -> {
            int order = a.label.compareTo(b.label);
            if (order == 0) {
                order = Boolean.compare(b.local, a.local);
            }
            return order != 0 ? order : a.name.compareTo(b.name);
        });
        Map<String, Integer> numbers = new HashMap<>();
        JSONArray list = new JSONArray();
        try {
            for (Entry entry : entries) {
                String label = entry.label;
                if (totals.get(label) > 1) {
                    label += " " + numbers.merge(label, 1, Integer::sum);
                }
                list.put(new JSONObject()
                        .put("voiceURI", entry.name)
                        .put("name", label)
                        .put("lang", entry.lang)
                        .put("localService", entry.local)
                        .put("default", entry.name.equals(defaultName)));
            }
        } catch (JSONException e) {
            throw new IllegalStateException(e); // Not with these values.
        }
        return list;
    }

    private static Map<String, String> twoLetterLanguages() {
        Map<String, String> codes = new HashMap<>();
        for (String code : Locale.getISOLanguages()) {
            try {
                codes.put(new Locale(code).getISO3Language(), code);
            } catch (MissingResourceException ignored) {
                // No three-letter code.
            }
        }
        return codes;
    }

    private static Map<String, String> twoLetterCountries() {
        Map<String, String> codes = new HashMap<>();
        for (String code : Locale.getISOCountries()) {
            try {
                codes.put(new Locale("", code).getISO3Country(), code);
            } catch (MissingResourceException ignored) {
                // No three-letter code.
            }
        }
        return codes;
    }
}
