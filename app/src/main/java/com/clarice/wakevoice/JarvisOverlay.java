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
    private volatile long displayed=-1L;
    private static long pointKey(int x,int y){return ((long)x<<32)|(y&0xffffffffL);}
    boolean at(int x,int y){return displayed==pointKey(x,y);}

    private static final class OverlayView extends View {
        private final Paint pillBg = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint pillBorder = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint pillText = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint boxStroke = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint boxFill = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint cursorDot = new Paint(Paint.ANTI_ALIAS_FLAG);
        private String status = "";
        int px=-1,py=-1;
        final Paint cross=new Paint(Paint.ANTI_ALIAS_FLAG);
        java.util.List<Rect> choices=java.util.Collections.emptyList();
        private Rect targetRect = null;

        OverlayView(Context c) {
            super(c);
            setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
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
            int[] offset=new int[2];
            getLocationOnScreen(offset);
            for(int i=0;i<choices.size();i++){
                Rect row=choices.get(i);
                int cx=Math.max((int)(16*d), row.left-offset[0]-(int)(18*d));
                int cy=row.centerY()-offset[1];
                String number=Integer.toString(i+1);
                canvas.drawCircle(cx,cy,13*d,pillBg);
                canvas.drawCircle(cx,cy,13*d,boxStroke);
                canvas.drawText(number,cx-pillText.measureText(number)/2,cy-(pillText.ascent()+pillText.descent())/2,pillText);
            }
            float x=px-offset[0],y=py-offset[1];
            if(px>=0 && py>=0){
                cross.setStyle(Paint.Style.STROKE);
                for(int layer=0;layer<2;layer++){
                    cross.setColor(layer==0?Color.rgb(8,24,44):Color.rgb(64,242,247));
                    cross.setStrokeWidth((layer==0?4f:2f)*d);
                    canvas.drawCircle(x,y,12*d,cross);
                    canvas.drawLine(x-20*d,y,x-5*d,y,cross);
                    canvas.drawLine(x+5*d,y,x+20*d,y,cross);
                    canvas.drawLine(x,y-20*d,x,y-5*d,cross);
                    canvas.drawLine(x,y+5*d,x,y+20*d,cross);
                }
                cross.setStyle(Paint.Style.FILL);cross.setColor(Color.WHITE);
                canvas.drawCircle(x,y,2*d,cross);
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
                float top = px>=0 && y<115*d ? getHeight()*.52f : 38*d;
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

    void choices(java.util.List<Rect> labels){
        main.post(()->{
            if(!labels.isEmpty())ensureAttached();
            if(view==null)return;
            view.choices=labels;
            view.invalidate();
            if(!labels.isEmpty())main.postDelayed(()->{
                if(view!=null&&view.choices==labels){
                    view.choices=java.util.Collections.emptyList();
                    view.invalidate();
                }
            },30000);
        });
    }

    void position(int x,int y){
        main.post(()->{
            if(x>=0)ensureAttached();
            if(view==null)return;
            view.px=x;view.py=y;
            displayed=x<0?-1L:pointKey(x,y);
            if(x>=0)view.setVisibility(View.VISIBLE);
            view.invalidate();
        });
    }
    void hide() {
        main.post(() -> {
            if (view != null) {
                view.choices=java.util.Collections.emptyList();
                displayed=-1L;
                view.px=view.py=-1;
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
            displayed=-1L;
            attached = false;
            view = null;
        });
    }
}
