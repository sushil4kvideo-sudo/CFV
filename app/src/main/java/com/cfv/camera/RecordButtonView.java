package com.cfv.camera;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.util.AttributeSet;
import android.view.View;

/** Camera-style white ring and red record core. */
public final class RecordButtonView extends View {
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private boolean recording;

    public RecordButtonView(Context context, AttributeSet attrs) { super(context, attrs); }
    public RecordButtonView(Context context) { super(context); }

    public void setRecording(boolean value) {
        if (recording != value) { recording = value; invalidate(); }
    }

    @Override protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        float cx = getWidth() / 2f, cy = getHeight() / 2f;
        float radius = Math.min(getWidth(), getHeight()) * 0.47f;
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(0x44FFFFFF);
        canvas.drawCircle(cx, cy, radius, paint);
        paint.setColor(Color.WHITE);
        canvas.drawCircle(cx, cy, radius - 3f, paint);
        paint.setColor(0xFFE53935);
        if (recording) {
            float half = radius * 0.43f;
            canvas.drawRoundRect(new RectF(cx - half, cy - half, cx + half, cy + half),
                    half * 0.18f, half * 0.18f, paint);
        } else {
            canvas.drawCircle(cx, cy, radius * 0.60f, paint);
        }
    }
}
