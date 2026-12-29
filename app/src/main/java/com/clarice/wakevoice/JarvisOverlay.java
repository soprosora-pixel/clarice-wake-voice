package com.clarice.wakevoice;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.RectF;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;

/**
 * Non-blocking TYPE_ACCESSIBILITY_OVERLAY visual indicator (Jarvis status pill + element cursor frame).
 * Uses FLAG_NOT_TOUCHABLE | FLAG_NOT_FOCUSABLE so manual touches always pass straight through.
 */
final class JarvisOverlay {
    private final Context context;
    private final WindowManager wm;
    private final Handler main = new Handler(Looper.getMainLooper());
    private OverlayView view;
    private boolean attached;

    private static final class OverlayView extends View {
        private final Paint pillBg = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint pillBorder = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint pillText = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint boxStroke = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint boxFill = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint cursorDot = new Paint(Paint.ANTI_ALIAS_FLAG);
        private String status = "";
        private Rect targetRect = null;

        OverlayView(Context c) {
            super(c);\n            setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
            pillBg.setColor(Color.argb(218, 16, 24, 38));
            pillBg.setStyle(Paint.Style.FILL);
            pillBorder.setColor(Color.argb(230, 56, 189, 248));
            pillBorder.setStyle(Paint.Style.STROKE);
            pillBorder.setStrokeWidth(3f);
            pillText.setColor(Color.WHITE);
            pillText.setTextSize(c.getResources().getDisplayMetrics().scaledDensity * 13.5f);
            pillText.setFakeBoldText(true);

            boxStroke.setColor(Color.argb(240, 34, 211, 238));
            boxStroke.setStyle(Paint.Style.STROKE);
            boxStroke.setStrokeWidth(6f);
            boxFill.setColor(Color.argb(36, 34, 211, 238));
            boxFill.setStyle(Paint.Style.FILL);
            cursorDot.setColor(Color.argb(245, 56, 189, 248));
            cursorDot.setStyle(Paint.Style.FILL);
        }

        void update(String msg, Rect rect) {
            status = msg == null ? "" : msg.trim();
            targetRect = rect == null ? null : new Rect(rect);
            invalidate();
        }

        @Override
        protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            float d = getResources().getDisplayMetrics().density;
            if (targetRect != null && !targetRect.isEmpty()) {
                RectF r = new RectF(targetRect);
                canvas.drawRoundRect(r, 10f * d, 10f * d, boxFill);
                canvas.drawRoundRect(r, 10f * d, 10f * d, boxStroke);
                canvas.drawCircle(r.centerX(), r.centerY(), 7f * d, cursorDot);
            }
            if (!status.isEmpty()) {
                boolean ready="FALE".equals(status);
                pillBg.setColor(ready?Color.rgb(2,80,56):Color.argb(228,16,24,38));
                pillBorder.setColor(ready?Color.rgb(54,255,174):Color.rgb(77,184,255));
                String label = ready?"●  FALE":"Clarice • " + status;
                float textW = pillText.measureText(label);
                float padH = 14f * d;
                float padV = 9f * d;
                float w = Math.min(getWidth() - 24f * d, textW + padH * 2f);
                float left = (getWidth() - w) / 2f;
                float top = 76f * d;
                float bottom = top + pillText.getTextSize() + padV * 2f;
                RectF pill = new RectF(left, top, left + w, bottom);
                canvas.drawRoundRect(pill, 20f * d, 20f * d, pillBg);
                canvas.drawRoundRect(pill, 20f * d, 20f * d, pillBorder);
                canvas.drawText(label, left + padH, bottom - padV - 2f * d, pillText);
            }
        }
    }

    JarvisOverlay(Context context) {
        this.context = context;
        this.wm = (WindowManager) context.getSystemService(Context.WINDOW_SERVICE);
    }

    private void ensureAttached() {
        if (attached || wm == null || Build.VERSION.SDK_INT < Build.VERSION_CODES.LOLLIPOP_MR1) return;
        try {
            OverlayView v = new OverlayView(context);
            int flags = WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                    | WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                    | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                    | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS;
            WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                    WindowManager.LayoutParams.MATCH_PARENT,
                    WindowManager.LayoutParams.MATCH_PARENT,
                    WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                    flags,
                    PixelFormat.TRANSLUCENT
            );
            lp.gravity = Gravity.TOP | Gravity.START;
            wm.addView(v, lp);
            view = v;
            attached = true;
        } catch (Exception ignored) {
            // Never fail execution if overlay cannot attach on a restricted window
        }
    }

    void show(final String status, final Rect bounds) {
        main.post(() -> {
            ensureAttached();
            if (view != null) {
                view.setVisibility(View.VISIBLE);
                view.update(status, bounds);
            }
        });
    }

    void hide() {
        main.post(() -> {
            if (view != null) {
                view.update("", null);
                view.setVisibility(View.GONE);
            }
        });
    }

    void destroy() {
        main.post(() -> {
            if (attached && view != null && wm != null) {
                try { wm.removeViewImmediate(view); } catch (Exception ignored) {}
            }
            attached = false;
            view = null;
        });
    }
}
