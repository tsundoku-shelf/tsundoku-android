package io.github.tsundoku_shelf.tsundoku;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Shader;
import android.os.Build;
import android.util.AttributeSet;
import android.view.View;
import android.view.animation.DecelerateInterpolator;
import android.view.animation.Interpolator;

/**
 * The book shelf of the web login page (phone variant of AuthScene): spines in the theme's eight
 * colours on a board. Books drop in one after another unless the system has animations turned off.
 * All geometry is in dp on a 320dp wide design grid and scaled down on narrower screens.
 */
public class ShelfView extends View {
    private static final float K = 0.74f;
    private static final float DESIGN_W = 320f;
    private static final float ROW_H = 128f;
    private static final float BOARD_H = 14f;
    private static final float PAD = 10f;
    private static final float GAP = 1f;
    private static final int DROP_MS = 560;
    private static final int TIP_MS = 620;
    private static final int TOTAL_MS = 2500;

    /** width, height, colour index, delay (ms), lean degrees (0 = upright). */
    private static final float[][] BOOKS = {
        {26, 150, 0, 150, 0}, {22, 132, 1, 270, 0}, {30, 158, 2, 390, 0}, {24, 140, 3, 510, 0},
        {28, 152, 5, 630, 0}, {24, 138, 6, 750, 0}, {26, 144, 4, 870, 0}, {22, 128, 7, 990, -12},
    };
    /** Pile, top to bottom: width, height, colour index, offset, delay (ms). */
    private static final float[][] PILE = {
        {132, 20, 2, 6, 1780}, {150, 24, 7, -4, 1620}, {124, 18, 3, 10, 1460}, {144, 22, 1, 0, 1300},
    };

    private static final int[] SPINE_COLORS = {
        R.color.tsundoku_spine_1, R.color.tsundoku_spine_2, R.color.tsundoku_spine_3,
        R.color.tsundoku_spine_4, R.color.tsundoku_spine_5, R.color.tsundoku_spine_6,
        R.color.tsundoku_spine_7, R.color.tsundoku_spine_8,
    };

    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF rect = new RectF();
    private final Interpolator drop = new DecelerateInterpolator(2f);
    private final int[] colors = new int[SPINE_COLORS.length];
    private final int accent;
    private final int boardTop;
    private final int boardMid;
    private final int boardBottom;
    private float scale = 1f;
    private float timeMs = TOTAL_MS;
    private ValueAnimator animator;
    /** One extra spine in the accent colour (an update is on its way), dropping in last. */
    private boolean highlightNew;
    private float newTimeMs = TOTAL_MS;
    private ValueAnimator newAnimator;

    public ShelfView(Context context) {
        this(context, null);
    }

    public ShelfView(Context context, AttributeSet attrs) {
        super(context, attrs);
        for (int i = 0; i < colors.length; i++) {
            colors[i] = getResources().getColor(SPINE_COLORS[i], context.getTheme());
        }
        accent = getResources().getColor(R.color.tsundoku_accent, context.getTheme());
        boardTop = getResources().getColor(R.color.tsundoku_board_top, context.getTheme());
        boardMid = getResources().getColor(R.color.tsundoku_board_mid, context.getTheme());
        boardBottom = getResources().getColor(R.color.tsundoku_board_bottom, context.getTheme());
    }

    /** Replaces the leaning book by an upright spine in the accent colour that drops in. */
    public void setHighlightNew(boolean highlight) {
        if (highlight == highlightNew) {
            return;
        }
        highlightNew = highlight;
        if (newAnimator != null) {
            newAnimator.cancel();
            newAnimator = null;
        }
        newTimeMs = TOTAL_MS;
        if (highlight && isAttachedToWindow() && animationsEnabled()) {
            newTimeMs = 0f;
            newAnimator = ValueAnimator.ofFloat(0f, DROP_MS + 200);
            newAnimator.setDuration(DROP_MS + 200);
            newAnimator.setInterpolator(null);
            newAnimator.addUpdateListener(a -> {
                newTimeMs = (Float) a.getAnimatedValue();
                invalidate();
            });
            newAnimator.start();
        }
        invalidate();
    }

    @Override
    protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        float density = getResources().getDisplayMetrics().density;
        int w = MeasureSpec.getSize(widthMeasureSpec);
        if (MeasureSpec.getMode(widthMeasureSpec) == MeasureSpec.UNSPECIFIED) {
            w = Math.round(DESIGN_W * density);
        }
        w = Math.min(w, Math.round(DESIGN_W * density));
        scale = Math.min(1f, w / (DESIGN_W * density));
        int h = Math.round((ROW_H + BOARD_H) * density * scale);
        setMeasuredDimension(w, h);
    }

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        if (animationsEnabled()) {
            timeMs = 0f;
            animator = ValueAnimator.ofFloat(0f, TOTAL_MS);
            animator.setDuration(TOTAL_MS);
            animator.setInterpolator(null);
            animator.addUpdateListener(a -> {
                timeMs = (Float) a.getAnimatedValue();
                invalidate();
            });
            animator.start();
        } else {
            timeMs = TOTAL_MS;
        }
    }

    @Override
    protected void onDetachedFromWindow() {
        if (animator != null) {
            animator.cancel();
            animator = null;
        }
        if (newAnimator != null) {
            newAnimator.cancel();
            newAnimator = null;
        }
        newTimeMs = TOTAL_MS;
        timeMs = TOTAL_MS;
        super.onDetachedFromWindow();
    }

    private static boolean animationsEnabled() {
        return Build.VERSION.SDK_INT < Build.VERSION_CODES.O || ValueAnimator.areAnimatorsEnabled();
    }

    /** 0 before the delay, 1 once landed. */
    private float landed(float delay) {
        float t = (timeMs - delay) / DROP_MS;
        return drop.getInterpolation(Math.max(0f, Math.min(1f, t)));
    }

    @Override
    protected void onDraw(Canvas canvas) {
        float density = getResources().getDisplayMetrics().density;
        float f = density * scale;
        float widthDp = getWidth() / f;
        canvas.save();
        canvas.scale(f, f);

        // Books on the left; a spacer between the last upright book and the leaning one.
        float x = PAD;
        for (float[] b : BOOKS) {
            float w = Math.round(b[0] * K);
            float h = Math.round(b[1] * K);
            float lean = b[4];
            boolean fresh = highlightNew && lean != 0f;
            if (fresh) {
                // The new book stands in place of the leaning one, a little taller than its neighbours.
                lean = 0f;
                h = Math.round(160f * K);
            }
            if (lean != 0f) {
                x += Math.round(128f * K * (float) Math.sin(Math.toRadians(12)));
            }
            float p = fresh ? drop.getInterpolation(
                    Math.max(0f, Math.min(1f, (newTimeMs - 150f) / DROP_MS))) : landed(b[3]);
            if (p > 0f) {
                canvas.save();
                float bottom = ROW_H;
                if (lean == 0f) {
                    canvas.translate(0f, -(1f - p) * 70f);
                } else {
                    float tip = (timeMs - b[3] - 650f) / TIP_MS;
                    tip = Math.max(0f, Math.min(1f, tip));
                    canvas.translate(0f, -(1f - p) * 70f);
                    canvas.rotate(lean * tip * tip, x, bottom);
                }
                paint.setAlpha(255);
                drawSpine(canvas, x, bottom - h, w, h, fresh ? accent : colors[(int) b[2]], p, false);
                canvas.restore();
            }
            x += w + GAP;
        }

        // Pile on the right, stacked from the bottom up.
        float maxW = 0f;
        for (float[] b : PILE) {
            maxW = Math.max(maxW, Math.round(b[0] * K));
        }
        float centre = widthDp - PAD - maxW / 2f;
        float y = ROW_H;
        for (int j = PILE.length - 1; j >= 0; j--) {
            float[] b = PILE[j];
            float w = Math.round(b[0] * K);
            float h = Math.round(b[1] * K);
            float left = centre - w / 2f + Math.round(b[3] * K) / 2f;
            float p = landed(b[4]);
            y -= h;
            if (p > 0f) {
                canvas.save();
                canvas.translate(0f, -(1f - p) * 60f);
                drawSpine(canvas, left, y, w, h, colors[(int) b[2]], p, true);
                canvas.restore();
            }
        }

        // The board.
        paint.setShader(new LinearGradient(0f, ROW_H - 1f, 0f, ROW_H - 1f + BOARD_H,
                new int[] {boardTop, boardMid, boardBottom}, new float[] {0f, 0.55f, 1f},
                Shader.TileMode.CLAMP));
        rect.set(0f, ROW_H - 1f, widthDp, ROW_H - 1f + BOARD_H);
        canvas.drawRoundRect(rect, 2f, 2f, paint);
        paint.setShader(null);
        canvas.restore();
    }

    private void drawSpine(Canvas canvas, float x, float y, float w, float h, int color, float alpha,
                           boolean flat) {
        int a = Math.round(255 * Math.min(1f, alpha * 2f));
        paint.setColor(color);
        paint.setAlpha(a);
        rect.set(x, y, x + w, y + h);
        canvas.drawRoundRect(rect, 2f, 2f, paint);
        // Shaded edge (the web's inset shadow).
        paint.setColor(0x2E000000);
        paint.setAlpha(Math.round(0x2E * a / 255f));
        if (flat) {
            rect.set(x + 1f, y + h - 3f, x + w - 1f, y + h);
        } else {
            rect.set(x + w - 3f, y + 1f, x + w, y + h - 1f);
        }
        canvas.drawRect(rect, paint);
        // Bands.
        paint.setColor(0xFFFFFFFF);
        if (flat) {
            paint.setAlpha(Math.round(0x47 * a / 255f));
            canvas.drawRect(x + 8f, y + 3f, x + 10f, y + h - 3f, paint);
            canvas.drawRect(x + w - 11f, y + 3f, x + w - 9f, y + h - 3f, paint);
        } else {
            paint.setAlpha(Math.round(0x52 * a / 255f));
            canvas.drawRect(x + 3f, y + 11f, x + w - 4f, y + 13f, paint);
            paint.setAlpha(Math.round(0x2E * a / 255f));
            canvas.drawRect(x + 3f, y + 16f, x + w - 4f, y + 18f, paint);
            paint.setAlpha(Math.round(0x42 * a / 255f));
            canvas.drawRect(x + 3f, y + h - 14f, x + w - 4f, y + h - 12f, paint);
        }
        paint.setAlpha(255);
    }
}
