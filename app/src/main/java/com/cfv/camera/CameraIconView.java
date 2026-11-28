package com.cfv.camera;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.util.AttributeSet;
import android.view.View;

/** Small, crisp white toolbar glyphs drawn locally (no image assets or blur layers). */
public final class CameraIconView extends View {
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private boolean active;
    private String resolutionTop = "FHD";
    private String resolutionBottom = "30";

    public CameraIconView(Context context, AttributeSet attrs) { super(context, attrs); }
    public CameraIconView(Context context) { super(context); }

    public void setActive(boolean value) {
        if (active != value) { active = value; invalidate(); }
    }

    public void setResolutionText(String resolution, int fps) {
        if ("4K".equals(resolution)) resolutionTop = "4K";
        else if ("1440p".equals(resolution)) resolutionTop = "QHD";
        else if ("1080p".equals(resolution)) resolutionTop = "FHD";
        else if ("720p".equals(resolution)) resolutionTop = "HD";
        else resolutionTop = "SD";
        resolutionBottom = String.valueOf(fps);
        invalidate();
    }

    private void stroke(float width) {
        paint.setColor(Color.WHITE);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(width);
        paint.setStrokeCap(Paint.Cap.ROUND);
        paint.setStrokeJoin(Paint.Join.ROUND);
    }

    private void fill() {
        paint.setColor(active ? Color.rgb(30, 211, 199) : Color.WHITE);
        paint.setStyle(Paint.Style.FILL);
    }

    @Override protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        float side = Math.min(getWidth(), getHeight()) * 0.58f;
        float s = side / 48f;
        canvas.save();
        canvas.translate((getWidth() - side) / 2f, (getHeight() - side) / 2f);
        canvas.scale(s, s);
        String icon = String.valueOf(getTag());
        switch (icon) {
            case "flash": drawFlash(canvas); break;
            case "stabilize": drawStabilize(canvas); break;
            case "ratio": drawRatio(canvas); break;
            case "mic": drawMic(canvas); break;
            case "resolution": drawResolution(canvas); break;
            case "settings": drawGear(canvas); break;
            case "switch": drawSwitch(canvas); break;
            default: drawGear(canvas);
        }
        canvas.restore();
    }

    private void drawFlash(Canvas c) {
        stroke(3.2f);
        Path p = new Path();
        p.moveTo(27, 3); p.lineTo(13, 25); p.lineTo(23, 25);
        p.lineTo(19, 44); p.lineTo(36, 18); p.lineTo(26, 18); p.close();
        c.drawPath(p, paint);
        if (!active) {
            Path slash = new Path();
            slash.moveTo(5, 5); slash.lineTo(43, 43);
            c.drawPath(slash, paint);
        }
    }

    private void drawStabilize(Canvas c) {
        stroke(3f);
        Path p = new Path();
        p.moveTo(5, 15); p.lineTo(12, 9); p.lineTo(18, 15); p.lineTo(25, 9);
        p.lineTo(32, 15); p.lineTo(40, 9);
        c.drawPath(p, paint);
        p.reset();
        p.moveTo(5, 25); p.lineTo(12, 19); p.lineTo(18, 25); p.lineTo(25, 19);
        p.lineTo(32, 25); p.lineTo(40, 19);
        c.drawPath(p, paint);
        p.reset();
        p.moveTo(5, 35); p.lineTo(12, 29); p.lineTo(18, 35); p.lineTo(25, 29);
        p.lineTo(32, 35); p.lineTo(40, 29);
        c.drawPath(p, paint);
        if (!active) {
            p.reset(); p.moveTo(7, 5); p.lineTo(41, 43); c.drawPath(p, paint);
        }
    }

    private void drawRatio(Canvas c) {
        stroke(3f);
        c.drawRoundRect(new RectF(3, 5, 45, 43), 7, 7, paint);
        paint.setStyle(Paint.Style.FILL);
        paint.setTextAlign(Paint.Align.CENTER);
        paint.setTextSize(14);
        c.drawText("9:16", 24, 29, paint);
    }

    private void drawMic(Canvas c) {
        stroke(3f);
        c.drawRoundRect(new RectF(17, 3, 31, 28), 7, 7, paint);
        c.drawArc(new RectF(9, 13, 39, 39), 0, 180, false, paint);
        c.drawLine(24, 39, 24, 45, paint);
        c.drawLine(16, 45, 32, 45, paint);
    }

    private void drawResolution(Canvas c) {
        fill();
        paint.setTextAlign(Paint.Align.CENTER);
        paint.setTextSize(17);
        paint.setFakeBoldText(true);
        c.drawText(resolutionTop, 24, 20, paint);
        paint.setTextSize(14);
        c.drawText(resolutionBottom, 24, 39, paint);
        paint.setFakeBoldText(false);
    }

    private void drawGear(Canvas c) {
        stroke(3f);
        c.drawCircle(24, 24, 12, paint);
        c.drawCircle(24, 24, 5, paint);
        for (int i = 0; i < 8; i++) {
            c.save();
            c.rotate(i * 45f, 24, 24);
            c.drawLine(24, 2, 24, 8, paint);
            c.drawLine(24, 40, 24, 46, paint);
            c.restore();
        }
    }

    private void drawSwitch(Canvas c) {
        stroke(3.2f);
        c.drawArc(new RectF(5, 7, 43, 45), 205, 145, false, paint);
        c.drawArc(new RectF(5, 7, 43, 45), 25, 145, false, paint);
        Path p = new Path();
        p.moveTo(5, 8); p.lineTo(5, 19); p.lineTo(16, 19);
        c.drawPath(p, paint);
        p.reset(); p.moveTo(43, 44); p.lineTo(43, 33); p.lineTo(32, 33);
        c.drawPath(p, paint);
    }
}
