package io.github.tsundoku_shelf.tsundoku;

import android.content.Context;
import android.content.res.ColorStateList;
import android.os.Build;

/** Resource lookups that also work below API 23 (legacy flavor). */
final class Compat {
    private Compat() {}

    @SuppressWarnings("deprecation")
    static int color(Context context, int id) {
        return Build.VERSION.SDK_INT >= Build.VERSION_CODES.M
                ? context.getColor(id) : context.getResources().getColor(id);
    }

    @SuppressWarnings("deprecation")
    static ColorStateList colorStateList(Context context, int id) {
        return Build.VERSION.SDK_INT >= Build.VERSION_CODES.M
                ? context.getColorStateList(id) : context.getResources().getColorStateList(id);
    }
}
