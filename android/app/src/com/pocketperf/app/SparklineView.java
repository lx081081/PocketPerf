// SPDX-License-Identifier: GPL-3.0-only
package com.pocketperf.app;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Shader;
import android.view.View;

/**
 * Clean, lightweight dual-series telemetry sparkline (FPS in royal blue, Power W in rose).
 * Supports crisp white minimalist dashboard styling as well as frosted OSD rendering.
 */
public final class SparklineView extends View {

    private final float[] fpsBuf;
    private final float[] wattBuf;
    private int count = 0;
    private int head = 0;

    private final Paint bgPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint borderPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint gridPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint fpsPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint fpsFillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint wattPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint labelPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path path = new Path();
    private final Path fillPath = new Path();

    private boolean showLegend = true;
    private boolean lightTheme = true;

    public SparklineView(Context context, int capacity) {
        super(context);
        int cap = Math.max(24, capacity);
        this.fpsBuf = new float[cap];
        this.wattBuf = new float[cap];
        applyTheme(true);
    }

    public void applyTheme(boolean light) {
        this.lightTheme = light;
        bgPaint.setStyle(Paint.Style.FILL);
        bgPaint.setColor(light ? 0xFFF8FAFC : 0x00000000);

        borderPaint.setStyle(Paint.Style.STROKE);
        borderPaint.setStrokeWidth(light ? 2f : 0f);
        borderPaint.setColor(0xFFE5E9F0);

        gridPaint.setColor(light ? 0xFFE2E8F0 : 0x3394A3B8);
        gridPaint.setStrokeWidth(1.2f);

        fpsPaint.setColor(0xFF2563EB);
        fpsPaint.setStyle(Paint.Style.STROKE);
        fpsPaint.setStrokeWidth(light ? 3.5f : 2.8f);
        fpsPaint.setStrokeCap(Paint.Cap.ROUND);
        fpsPaint.setStrokeJoin(Paint.Join.ROUND);

        fpsFillPaint.setStyle(Paint.Style.FILL);

        wattPaint.setColor(0xFFE11D48);
        wattPaint.setStyle(Paint.Style.STROKE);
        wattPaint.setStrokeWidth(light ? 2.8f : 2.2f);
        wattPaint.setStrokeCap(Paint.Cap.ROUND);
        wattPaint.setStrokeJoin(Paint.Join.ROUND);

        labelPaint.setTextSize(22f);
        labelPaint.setFakeBoldText(true);
        invalidate();
    }

    public void setShowLegend(boolean show) {
        this.showLegend = show;
        invalidate();
    }

    public void push(float fps, float watts) {
        fpsBuf[head] = Math.max(0f, fps);
        wattBuf[head] = Math.max(0f, watts);
        head = (head + 1) % fpsBuf.length;
        if (count < fpsBuf.length) count++;
        invalidate();
    }

    public void clear() {
        count = 0;
        head = 0;
        invalidate();
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        float w = getWidth();
        float h = getHeight();
        if (w < 20 || h < 20) return;

        if (lightTheme) {
            canvas.drawRoundRect(1f, 1f, w - 1f, h - 1f, 20f, 20f, bgPaint);
            canvas.drawRoundRect(1f, 1f, w - 1f, h - 1f, 20f, 20f, borderPaint);
        }

        float padT = showLegend ? 36f : 6f;
        float padB = 12f;
        float padX = 14f;
        float plotW = w - padX * 2f;
        float plotH = h - padT - padB;

        for (int i = 0; i <= 3; i++) {
            float y = padT + plotH * (i / 3f);
            canvas.drawLine(padX, y, w - padX, y, gridPaint);
        }

        if (showLegend) {
            labelPaint.setColor(0xFF2563EB);
            canvas.drawText("━ 实时帧率", padX + 4f, 24f, labelPaint);
            labelPaint.setColor(0xFFE11D48);
            canvas.drawText("━ 整机功耗 (W)", padX + 152f, 24f, labelPaint);
        }

        if (count < 2) return;

        float maxFps = 65f;
        float maxW = 15f;
        for (int i = 0; i < count; i++) {
            int idx = (head - count + i + fpsBuf.length) % fpsBuf.length;
            if (fpsBuf[idx] > maxFps) maxFps = fpsBuf[idx] * 1.12f;
            if (wattBuf[idx] > maxW) maxW = wattBuf[idx] * 1.15f;
        }
        maxFps = (float) (Math.ceil(maxFps / 30.0) * 30.0);

        drawSeries(canvas, wattBuf, maxW, padX, padT, plotW, plotH, wattPaint, false);
        drawSeries(canvas, fpsBuf, maxFps, padX, padT, plotW, plotH, fpsPaint, true);
    }

    private void drawSeries(Canvas canvas, float[] buf, float maxVal,
                            float padX, float padT, float plotW, float plotH, Paint p, boolean fill) {
        path.reset();
        fillPath.reset();
        int cap = buf.length;
        float bottom = padT + plotH;
        for (int i = 0; i < count; i++) {
            int idx = (head - count + i + cap) % cap;
            float x = padX + (i / (float) Math.max(1, count - 1)) * plotW;
            float norm = Math.min(1f, Math.max(0f, buf[idx] / Math.max(1f, maxVal)));
            float y = bottom - norm * plotH;
            if (i == 0) {
                path.moveTo(x, y);
                if (fill) {
                    fillPath.moveTo(x, bottom);
                    fillPath.lineTo(x, y);
                }
            } else {
                path.lineTo(x, y);
                if (fill) fillPath.lineTo(x, y);
            }
            if (fill && i == count - 1) {
                fillPath.lineTo(x, bottom);
                fillPath.close();
            }
        }
        if (fill) {
            fpsFillPaint.setShader(new LinearGradient(0, padT, 0, bottom,
                    0x262563EB, 0x022563EB, Shader.TileMode.CLAMP));
            canvas.drawPath(fillPath, fpsFillPaint);
        }
        canvas.drawPath(path, p);
    }
}
