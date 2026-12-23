package io.github.tsundoku_shelf.tsundoku;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.ClipData;
import android.content.Context;
import android.content.Intent;
import android.database.Cursor;
import android.net.Uri;
import android.provider.OpenableColumns;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ArrayAdapter;
import android.widget.EditText;
import android.widget.ListView;

import androidx.annotation.NonNull;

import org.mozilla.geckoview.AllowOrDeny;
import org.mozilla.geckoview.GeckoResult;
import org.mozilla.geckoview.GeckoSession;
import org.mozilla.geckoview.GeckoSession.PromptDelegate;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.List;

/**
 * The page's dialogs (alert, confirm, prompt, select, beforeunload, file picker) as plain Android
 * dialogs. Prompt types not handled here keep GeckoView's default, which dismisses them.
 */
final class Prompts implements PromptDelegate {
    static final int REQUEST_FILE = 1;

    private final Activity activity;
    private AlertDialog dialog;
    private GeckoResult<PromptResponse> fileResult;
    private FilePrompt filePrompt;

    Prompts(Activity activity) {
        this.activity = activity;
        clearUploads(activity);
    }

    /** Answers whatever is still open; the page or the activity goes away. */
    void dismiss() {
        if (dialog != null) {
            dialog.dismiss();
        }
        finishFile(null);
    }

    @Override
    public GeckoResult<PromptResponse> onAlertPrompt(@NonNull GeckoSession session,
            @NonNull AlertPrompt prompt) {
        Answer answer = new Answer(prompt);
        return answer.show(builder(prompt.title, prompt.message)
                .setPositiveButton(android.R.string.ok, null));
    }

    @Override
    public GeckoResult<PromptResponse> onButtonPrompt(@NonNull GeckoSession session,
            @NonNull ButtonPrompt prompt) {
        Answer answer = new Answer(prompt);
        return answer.show(builder(prompt.title, prompt.message)
                .setPositiveButton(android.R.string.ok, (d, w) ->
                        answer.response = prompt.confirm(ButtonPrompt.Type.POSITIVE))
                .setNegativeButton(android.R.string.cancel, (d, w) ->
                        answer.response = prompt.confirm(ButtonPrompt.Type.NEGATIVE)));
    }

    @Override
    public GeckoResult<PromptResponse> onTextPrompt(@NonNull GeckoSession session,
            @NonNull TextPrompt prompt) {
        Answer answer = new Answer(prompt);
        EditText input = new EditText(activity);
        input.setSingleLine(true);
        input.setText(prompt.defaultValue);
        return answer.show(builder(prompt.title, prompt.message)
                .setView(input)
                .setPositiveButton(android.R.string.ok, (d, w) ->
                        answer.response = prompt.confirm(input.getText().toString()))
                .setNegativeButton(android.R.string.cancel, null));
    }

    @Override
    public GeckoResult<PromptResponse> onBeforeUnloadPrompt(@NonNull GeckoSession session,
            @NonNull BeforeUnloadPrompt prompt) {
        Answer answer = new Answer(prompt);
        return answer.show(builder(activity.getString(R.string.legacy_leave_title),
                activity.getString(R.string.legacy_leave_message))
                .setPositiveButton(R.string.legacy_leave, (d, w) ->
                        answer.response = prompt.confirm(AllowOrDeny.ALLOW))
                .setNegativeButton(R.string.legacy_stay, (d, w) ->
                        answer.response = prompt.confirm(AllowOrDeny.DENY)));
    }

    /** One row of a select element or menu; group labels and disabled entries cannot be picked. */
    private static final class Row {
        final ChoicePrompt.Choice choice;
        final String label;
        final boolean enabled;

        Row(ChoicePrompt.Choice choice, String label, boolean enabled) {
            this.choice = choice;
            this.label = label;
            this.enabled = enabled;
        }

        @NonNull
        @Override
        public String toString() {
            return label;
        }
    }

    private static void addRows(List<Row> rows, ChoicePrompt.Choice[] choices, String indent,
            boolean enabled) {
        for (ChoicePrompt.Choice c : choices) {
            if (c.separator) {
                continue;
            }
            if (c.items != null) {
                rows.add(new Row(c, indent + c.label, false));
                addRows(rows, c.items, indent + "    ", enabled && !c.disabled);
            } else {
                rows.add(new Row(c, indent + c.label, enabled && !c.disabled));
            }
        }
    }

    @Override
    public GeckoResult<PromptResponse> onChoicePrompt(@NonNull GeckoSession session,
            @NonNull ChoicePrompt prompt) {
        Answer answer = new Answer(prompt);
        final boolean multiple = prompt.type == ChoicePrompt.Type.MULTIPLE;
        final boolean single = prompt.type == ChoicePrompt.Type.SINGLE;
        List<Row> rows = new ArrayList<>();
        addRows(rows, prompt.choices, "", true);
        int layout = multiple ? android.R.layout.select_dialog_multichoice
                : single ? android.R.layout.select_dialog_singlechoice
                : android.R.layout.select_dialog_item;
        ArrayAdapter<Row> adapter = new ArrayAdapter<Row>(activity, layout, rows) {
            @Override
            public boolean areAllItemsEnabled() {
                return false;
            }

            @Override
            public boolean isEnabled(int position) {
                return rows.get(position).enabled;
            }

            @NonNull
            @Override
            public View getView(int position, View convertView, @NonNull ViewGroup parent) {
                View view = super.getView(position, convertView, parent);
                view.setAlpha(rows.get(position).enabled ? 1f : 0.5f);
                return view;
            }
        };
        ListView list = new ListView(activity);
        list.setChoiceMode(multiple ? ListView.CHOICE_MODE_MULTIPLE
                : single ? ListView.CHOICE_MODE_SINGLE : ListView.CHOICE_MODE_NONE);
        list.setAdapter(adapter);
        for (int i = 0; i < rows.size(); i++) {
            if ((multiple || single) && rows.get(i).choice.selected && rows.get(i).enabled) {
                list.setItemChecked(i, true);
                list.setSelection(single ? i : 0);
            }
        }
        AlertDialog.Builder builder = builder(prompt.title, prompt.message).setView(list);
        if (multiple) {
            builder.setPositiveButton(android.R.string.ok, (d, w) -> {
                List<String> ids = new ArrayList<>();
                for (int i = 0; i < rows.size(); i++) {
                    if (list.isItemChecked(i)) {
                        ids.add(rows.get(i).choice.id);
                    }
                }
                answer.response = prompt.confirm(ids.toArray(new String[0]));
            }).setNegativeButton(android.R.string.cancel, null);
        } else {
            list.setOnItemClickListener((parent, view, position, id) -> {
                answer.response = prompt.confirm(rows.get(position).choice.id);
                if (dialog != null) {
                    dialog.dismiss();
                }
            });
        }
        return answer.show(builder);
    }

    private AlertDialog.Builder builder(String title, String message) {
        AlertDialog.Builder builder = new AlertDialog.Builder(activity);
        if (title != null && !title.isEmpty()) {
            builder.setTitle(title);
        }
        if (message != null && !message.isEmpty()) {
            builder.setMessage(message);
        }
        return builder;
    }

    /** Completes the prompt exactly once, when its dialog closes. */
    private final class Answer {
        private final BasePrompt prompt;
        PromptResponse response;

        Answer(BasePrompt prompt) {
            this.prompt = prompt;
        }

        GeckoResult<PromptResponse> show(AlertDialog.Builder builder) {
            if (activity.isFinishing() || activity.isDestroyed()) {
                return GeckoResult.fromValue(prompt.dismiss());
            }
            GeckoResult<PromptResponse> result = new GeckoResult<>();
            builder.setOnDismissListener(d -> {
                if (dialog == d) {
                    dialog = null;
                }
                result.complete(response != null ? response : prompt.dismiss());
            });
            dialog = builder.show();
            return result;
        }
    }

    // --- file picker ---------------------------------------------------------------------------

    @Override
    public GeckoResult<PromptResponse> onFilePrompt(@NonNull GeckoSession session,
            @NonNull FilePrompt prompt) {
        if (prompt.type == FilePrompt.Type.FOLDER) {
            return GeckoResult.fromValue(prompt.dismiss());
        }
        finishFile(null);
        List<String> types = new ArrayList<>();
        if (prompt.mimeTypes != null) {
            for (String type : prompt.mimeTypes) {
                if (type != null && type.contains("/")) {
                    types.add(type);
                }
            }
        }
        Intent pick = new Intent(Intent.ACTION_GET_CONTENT)
                .addCategory(Intent.CATEGORY_OPENABLE)
                .setType(types.size() == 1 ? types.get(0) : "*/*")
                .putExtra(Intent.EXTRA_ALLOW_MULTIPLE, prompt.type == FilePrompt.Type.MULTIPLE);
        if (types.size() > 1) {
            pick.putExtra(Intent.EXTRA_MIME_TYPES, types.toArray(new String[0]));
        }
        clearUploads(activity);
        fileResult = new GeckoResult<>();
        filePrompt = prompt;
        GeckoResult<PromptResponse> result = fileResult;
        try {
            activity.startActivityForResult(Intent.createChooser(pick, null), REQUEST_FILE);
        } catch (ActivityNotFoundException e) {
            finishFile(null);
        }
        return result;
    }

    /**
     * The picked documents are copied into the cache first (off the main thread): the engine reads
     * files by path, and a content: URI may belong to a provider without one.
     */
    void onFileResult(int resultCode, Intent data) {
        if (filePrompt == null) {
            return;
        }
        final List<Uri> picked = new ArrayList<>();
        if (resultCode == Activity.RESULT_OK && data != null) {
            ClipData clip = data.getClipData();
            if (clip != null) {
                for (int i = 0; i < clip.getItemCount(); i++) {
                    picked.add(clip.getItemAt(i).getUri());
                }
            } else if (data.getData() != null) {
                picked.add(data.getData());
            }
        }
        if (picked.isEmpty()) {
            finishFile(null);
            return;
        }
        final FilePrompt prompt = filePrompt;
        final Context app = activity.getApplicationContext();
        new Thread(() -> {
            final List<Uri> copies = new ArrayList<>();
            try {
                for (int i = 0; i < picked.size(); i++) {
                    copies.add(copy(app, picked.get(i), i));
                }
            } catch (IOException | RuntimeException e) {
                copies.clear();
            }
            activity.runOnUiThread(() -> {
                if (filePrompt == prompt) {
                    finishFile(copies.isEmpty() ? null : copies.toArray(new Uri[0]));
                }
            });
        }, "tsundoku-upload-copy").start();
    }

    private void finishFile(Uri[] files) {
        if (filePrompt == null) {
            return;
        }
        FilePrompt prompt = filePrompt;
        GeckoResult<PromptResponse> result = fileResult;
        filePrompt = null;
        fileResult = null;
        if (files == null) {
            result.complete(prompt.dismiss());
        } else if (prompt.type == FilePrompt.Type.MULTIPLE) {
            result.complete(prompt.confirm(activity, files));
        } else {
            result.complete(prompt.confirm(activity, files[0]));
        }
    }

    private static Uri copy(Context context, Uri source, int index) throws IOException {
        String name = null;
        try (Cursor cursor = context.getContentResolver().query(source,
                new String[] {OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (cursor != null && cursor.moveToFirst()) {
                name = cursor.getString(0);
            }
        }
        // One folder per file keeps equal names apart.
        File dir = new File(uploads(context), String.valueOf(index));
        if (!dir.isDirectory() && !dir.mkdirs()) {
            throw new IOException("no upload folder");
        }
        File target = new File(dir, Downloads.sanitise(name));
        try (InputStream in = context.getContentResolver().openInputStream(source);
             OutputStream out = new FileOutputStream(target)) {
            if (in == null) {
                throw new IOException("no content");
            }
            byte[] buf = new byte[32 * 1024];
            int n;
            while ((n = in.read(buf)) != -1) {
                out.write(buf, 0, n);
            }
        }
        return Uri.fromFile(target);
    }

    private static File uploads(Context context) {
        return new File(context.getCacheDir(), "uploads");
    }

    private static void clearUploads(Context context) {
        delete(uploads(context));
    }

    private static void delete(File file) {
        File[] children = file.listFiles();
        if (children != null) {
            for (File child : children) {
                delete(child);
            }
        }
        //noinspection ResultOfMethodCallIgnored
        file.delete();
    }
}
