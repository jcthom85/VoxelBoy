package com.voxelboy;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.view.MotionEvent;
import android.view.View;

final class ControlsView extends View {
    interface Listener {
        void onButtonsChanged(int mask);
    }

    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF dpad = new RectF();
    private final RectF aButton = new RectF();
    private final RectF bButton = new RectF();
    private final RectF startButton = new RectF();
    private final RectF selectButton = new RectF();
    private Listener listener;
    private int mask;

    ControlsView(Context context) {
        super(context);
        setBackgroundColor(Color.rgb(30, 37, 48));
        paint.setTypeface(android.graphics.Typeface.create("sans", android.graphics.Typeface.BOLD));
    }

    void setListener(Listener listener) {
        this.listener = listener;
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        layoutControls(getWidth(), getHeight());
        paint.setTextAlign(Paint.Align.CENTER);

        drawDpad(canvas);
        drawButton(canvas, bButton, "B", (mask & NativeEmulator.BUTTON_B) != 0);
        drawButton(canvas, aButton, "A", (mask & NativeEmulator.BUTTON_A) != 0);
        drawPill(canvas, selectButton, "SELECT", (mask & NativeEmulator.BUTTON_SELECT) != 0);
        drawPill(canvas, startButton, "START", (mask & NativeEmulator.BUTTON_START) != 0);
    }

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        int action = event.getActionMasked();
        if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
            updateMask(0);
            return true;
        }

        int next = 0;
        for (int i = 0; i < event.getPointerCount(); i++) {
            next |= hit(event.getX(i), event.getY(i));
        }
        updateMask(next);
        return true;
    }

    private void updateMask(int next) {
        if (mask == next) {
            return;
        }
        mask = next;
        if (listener != null) {
            listener.onButtonsChanged(mask);
        }
        invalidate();
    }

    private int hit(float x, float y) {
        int out = 0;
        if (dpad.contains(x, y)) {
            float cx = dpad.centerX();
            float cy = dpad.centerY();
            float dx = x - cx;
            float dy = y - cy;
            if (Math.abs(dx) > Math.abs(dy)) {
                out |= dx < 0 ? NativeEmulator.BUTTON_LEFT : NativeEmulator.BUTTON_RIGHT;
            } else {
                out |= dy < 0 ? NativeEmulator.BUTTON_UP : NativeEmulator.BUTTON_DOWN;
            }
        }
        if (aButton.contains(x, y)) out |= NativeEmulator.BUTTON_A;
        if (bButton.contains(x, y)) out |= NativeEmulator.BUTTON_B;
        if (startButton.contains(x, y)) out |= NativeEmulator.BUTTON_START;
        if (selectButton.contains(x, y)) out |= NativeEmulator.BUTTON_SELECT;
        return out;
    }

    private void layoutControls(float w, float h) {
        float pad = Math.min(w, h) * 0.08f;
        float d = Math.min(w * 0.38f, h * 0.58f);
        dpad.set(pad, h * 0.15f, pad + d, h * 0.15f + d);
        float button = Math.min(w * 0.17f, h * 0.30f);
        aButton.set(w - pad - button, h * 0.18f, w - pad, h * 0.18f + button);
        bButton.set(w - pad - button * 2.25f, h * 0.32f, w - pad - button * 1.25f, h * 0.32f + button);
        float pillW = w * 0.23f;
        float pillH = h * 0.13f;
        selectButton.set(w * 0.25f, h * 0.76f, w * 0.25f + pillW, h * 0.76f + pillH);
        startButton.set(w * 0.53f, h * 0.76f, w * 0.53f + pillW, h * 0.76f + pillH);
    }

    private void drawDpad(Canvas canvas) {
        paint.setColor(Color.rgb(13, 18, 24));
        float arm = dpad.width() * 0.33f;
        RectF vertical = new RectF(dpad.centerX() - arm / 2f, dpad.top, dpad.centerX() + arm / 2f, dpad.bottom);
        RectF horizontal = new RectF(dpad.left, dpad.centerY() - arm / 2f, dpad.right, dpad.centerY() + arm / 2f);
        canvas.drawRoundRect(vertical, arm * 0.18f, arm * 0.18f, paint);
        canvas.drawRoundRect(horizontal, arm * 0.18f, arm * 0.18f, paint);
    }

    private void drawButton(Canvas canvas, RectF rect, String label, boolean active) {
        paint.setColor(active ? Color.rgb(210, 60, 88) : Color.rgb(120, 32, 56));
        canvas.drawOval(rect, paint);
        paint.setColor(Color.WHITE);
        paint.setTextSize(rect.height() * 0.38f);
        canvas.drawText(label, rect.centerX(), rect.centerY() + paint.getTextSize() * 0.35f, paint);
    }

    private void drawPill(Canvas canvas, RectF rect, String label, boolean active) {
        paint.setColor(active ? Color.rgb(167, 201, 87) : Color.rgb(84, 98, 75));
        canvas.drawRoundRect(rect, rect.height() / 2f, rect.height() / 2f, paint);
        paint.setColor(Color.WHITE);
        paint.setTextSize(rect.height() * 0.36f);
        canvas.drawText(label, rect.centerX(), rect.centerY() + paint.getTextSize() * 0.35f, paint);
    }
}
