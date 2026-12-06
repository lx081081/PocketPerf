// SPDX-License-Identifier: GPL-3.0-only
package com.pocketperf.app;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.DashPathEffect;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.view.MotionEvent;
import android.view.View;

import com.pocketperf.protocol.Models;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/**
 * Interactive minimalist-light temperature -> fan PWM (%) curve editor for Android handheld screens.
 * Supports direct touch dragging on curve control points, live temperature marker, and maxPct ceiling overlay.
 */
public final class FanCurveView extends View {

    public interface Listener {
        void onCurveChanged(List<Models.FanPoint> curve, boolean finalCommit);
    }

    private static final float MIN_TEMP = 30f;
    private static final float MAX_TEMP = 95f;

    private final Paint bgPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint borderPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint gridPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint rawCurvePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint effCurvePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint fillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint capLinePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint capTextPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint liveLinePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint handleFillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint handleStrokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint handleActivePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint axisTextPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint badgeTextPaint = new Paint(Paint.ANTI_ALIAS_FLAG);

    private final List<Models.FanPoint> points = new ArrayList<>();
    private final RectF cardRect = new RectF();
    private final RectF plotRect = new RectF();
    private final Path effPath = new Path();
    private final Path fillPath = new Path();
    private final Path rawPath = new Path();

    private int maxPct = 100;
    private float liveTempC = -1f;
    private int dragIdx = -1;
    private Listener listener;

    public FanCurveView(Context ctx) {
        super(ctx);
        float d = getResources().getDisplayMetrics().density;

        bgPaint.setStyle(Paint.Style.FILL);
        bgPaint.setColor(0xFFF8FAFC);

        borderPaint.setStyle(Paint.Style.STROKE);
        borderPaint.setStrokeWidth(1f * d);
        borderPaint.setColor(0xFFE2E8F0);

        gridPaint.setStyle(Paint.Style.STROKE);
        gridPaint.setStrokeWidth(1f * d);
        gridPaint.setColor(0xFFE2E8F0);
        gridPaint.setPathEffect(new DashPathEffect(new float[]{3f * d, 3f * d}, 0));

        rawCurvePaint.setStyle(Paint.Style.STROKE);
        rawCurvePaint.setStrokeWidth(1.6f * d);
        rawCurvePaint.setColor(0x662563EB);
        rawCurvePaint.setPathEffect(new DashPathEffect(new float[]{4f * d, 4f * d}, 0));

        effCurvePaint.setStyle(Paint.Style.STROKE);
        effCurvePaint.setStrokeWidth(2.4f * d);
        effCurvePaint.setStrokeCap(Paint.Cap.ROUND);
        effCurvePaint.setStrokeJoin(Paint.Join.ROUND);
        effCurvePaint.setColor(0xFF2563EB);

        fillPaint.setStyle(Paint.Style.FILL);
        fillPaint.setColor(0x1E2563EB);

        capLinePaint.setStyle(Paint.Style.STROKE);
        capLinePaint.setStrokeWidth(1.6f * d);
        capLinePaint.setColor(0xFFD97706);
        capLinePaint.setPathEffect(new DashPathEffect(new float[]{6f * d, 4f * d}, 0));

        capTextPaint.setColor(0xFFB45309);
        capTextPaint.setTextSize(10f * d);
        capTextPaint.setFakeBoldText(true);

        liveLinePaint.setStyle(Paint.Style.STROKE);
        liveLinePaint.setStrokeWidth(1.5f * d);
        liveLinePaint.setColor(0xFF7C3AED);
        liveLinePaint.setPathEffect(new DashPathEffect(new float[]{5f * d, 3f * d}, 0));

        handleFillPaint.setStyle(Paint.Style.FILL);
        handleFillPaint.setColor(0xFFFFFFFF);

        handleStrokePaint.setStyle(Paint.Style.STROKE);
        handleStrokePaint.setStrokeWidth(2.2f * d);
        handleStrokePaint.setColor(0xFF2563EB);

        handleActivePaint.setStyle(Paint.Style.STROKE);
        handleActivePaint.setStrokeWidth(2.8f * d);
        handleActivePaint.setColor(0xFFD97706);

        axisTextPaint.setColor(0xFF64748B);
        axisTextPaint.setTextSize(9.5f * d);

        badgeTextPaint.setColor(0xFF0F172A);
        badgeTextPaint.setTextSize(9.5f * d);
        badgeTextPaint.setFakeBoldText(true);

        setCurve(Models.FanConfig.defaultBalancedCurve());
    }

    public void setListener(Listener l) {
        this.listener = l;
    }

    public void setCurve(List<Models.FanPoint> pts) {
        if (pts == null || pts.isEmpty()) return;
        points.clear();
        for (Models.FanPoint p : pts) {
            points.add(new Models.FanPoint(
                    Models.clamp(p.tempC, (int) MIN_TEMP, (int) MAX_TEMP),
                    Models.clamp(p.pct, 0, 100)));
        }
        Collections.sort(points, (a, b) -> Integer.compare(a.tempC, b.tempC));
        invalidate();
    }

    public List<Models.FanPoint> getCurveCopy() {
        List<Models.FanPoint> out = new ArrayList<>(points.size());
        for (Models.FanPoint p : points) {
            out.add(new Models.FanPoint(p.tempC, p.pct));
        }
        return out;
    }

    public void setMaxPct(int cap) {
        int c = Models.clamp(cap, 20, 100);
        if (this.maxPct != c) {
            this.maxPct = c;
            invalidate();
        }
    }

    public void setLiveTemp(float tempC) {
        if (Math.abs(this.liveTempC - tempC) >= 0.4f) {
            this.liveTempC = tempC;
            invalidate();
        }
    }

    private void updatePlotRect(int w, int h) {
        float d = getResources().getDisplayMetrics().density;
        cardRect.set(0.5f * d, 0.5f * d, w - 0.5f * d, h - 0.5f * d);
        plotRect.set(36f * d, 18f * d, w - 16f * d, h - 22f * d);
    }

    private float tempToX(float tempC) {
        float t = Math.max(0f, Math.min(1f, (tempC - MIN_TEMP) / (MAX_TEMP - MIN_TEMP)));
        return plotRect.left + t * plotRect.width();
    }

    private float pctToY(float pct) {
        float p = Math.max(0f, Math.min(1f, pct / 100f));
        return plotRect.bottom - p * plotRect.height();
    }

    @Override
    public boolean onTouchEvent(MotionEvent e) {
        if (points.isEmpty()) return false;
        updatePlotRect(getWidth(), getHeight());
        float d = getResources().getDisplayMetrics().density;
        float x = e.getX();
        float y = e.getY();

        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN: {
                float bestDist = 28f * d;
                int best = -1;
                for (int i = 0; i < points.size(); i++) {
                    Models.FanPoint pt = points.get(i);
                    float dx = tempToX(pt.tempC) - x;
                    float dy = pctToY(pt.pct) - y;
                    float dist = (float) Math.hypot(dx, dy);
                    if (dist < bestDist) {
                        bestDist = dist;
                        best = i;
                    }
                }
                if (best >= 0) {
                    dragIdx = best;
                    if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(true);
                    invalidate();
                    return true;
                }
                return false;
            }
            case MotionEvent.ACTION_MOVE: {
                if (dragIdx < 0 || dragIdx >= points.size()) return false;
                float tNorm = Math.max(0f, Math.min(1f, (x - plotRect.left) / Math.max(1f, plotRect.width())));
                float pNorm = Math.max(0f, Math.min(1f, (plotRect.bottom - y) / Math.max(1f, plotRect.height())));
                int temp = Math.round(MIN_TEMP + tNorm * (MAX_TEMP - MIN_TEMP));
                int pct = Math.round(pNorm * 100f);
                int minT = dragIdx > 0 ? points.get(dragIdx - 1).tempC + 2 : (int) MIN_TEMP;
                int maxT = dragIdx < points.size() - 1 ? points.get(dragIdx + 1).tempC - 2 : (int) MAX_TEMP;
                points.get(dragIdx).tempC = Models.clamp(temp, minT, maxT);
                points.get(dragIdx).pct = Models.clamp(pct, 0, 100);
                invalidate();
                if (listener != null) listener.onCurveChanged(getCurveCopy(), false);
                return true;
            }
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL: {
                if (dragIdx >= 0) {
                    dragIdx = -1;
                    if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(false);
                    invalidate();
                    if (listener != null) listener.onCurveChanged(getCurveCopy(), true);
                    return true;
                }
                return false;
            }
            default:
                return false;
        }
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        int w = getWidth();
        int h = getHeight();
        if (w < 80 || h < 60) return;

        float d = getResources().getDisplayMetrics().density;
        updatePlotRect(w, h);
        float radius = 10f * d;

        canvas.drawRoundRect(cardRect, radius, radius, bgPaint);
        canvas.drawRoundRect(cardRect, radius, radius, borderPaint);

        // Horizontal grid & Y-axis %
        for (int p = 0; p <= 100; p += 25) {
            float y = pctToY(p);
            canvas.drawLine(plotRect.left, y, plotRect.right, y, gridPaint);
            String lbl = p + "%";
            float tw = axisTextPaint.measureText(lbl);
            canvas.drawText(lbl, Math.max(3f * d, plotRect.left - tw - 5f * d), y + 3.5f * d, axisTextPaint);
        }

        // Vertical grid & X-axis °C
        for (int t = 35; t <= 95; t += 15) {
            float x = tempToX(t);
            canvas.drawLine(x, plotRect.top, x, plotRect.bottom, gridPaint);
            String lbl = t + "°";
            float tw = axisTextPaint.measureText(lbl);
            canvas.drawText(lbl, x - tw / 2f, plotRect.bottom + 14f * d, axisTextPaint);
        }

        if (points.size() >= 2) {
            // Raw curve (dashed faint when capped)
            rawPath.reset();
            rawPath.moveTo(plotRect.left, pctToY(points.get(0).pct));
            for (Models.FanPoint pt : points) {
                rawPath.lineTo(tempToX(pt.tempC), pctToY(pt.pct));
            }
            rawPath.lineTo(plotRect.right, pctToY(points.get(points.size() - 1).pct));
            if (maxPct < 100) {
                canvas.drawPath(rawPath, rawCurvePaint);
            }

            // Effective clamped curve sampled finely across plot so cap knees render cleanly
            effPath.reset();
            fillPath.reset();
            int steps = 65;
            for (int i = 0; i <= steps; i++) {
                float t = MIN_TEMP + (MAX_TEMP - MIN_TEMP) * i / steps;
                int pEff = Math.min(Models.evaluateFanCurve(points, t), maxPct);
                float x = tempToX(t);
                float y = pctToY(pEff);
                if (i == 0) {
                    effPath.moveTo(x, y);
                    fillPath.moveTo(x, plotRect.bottom);
                    fillPath.lineTo(x, y);
                } else {
                    effPath.lineTo(x, y);
                    fillPath.lineTo(x, y);
                }
            }
            fillPath.lineTo(plotRect.right, plotRect.bottom);
            fillPath.close();

            canvas.drawPath(fillPath, fillPaint);
            canvas.drawPath(effPath, effCurvePaint);
        }

        // Ceiling line if maxPct < 100
        if (maxPct < 100) {
            float cy = pctToY(maxPct);
            canvas.drawLine(plotRect.left, cy, plotRect.right, cy, capLinePaint);
            String capLbl = "上限 " + maxPct + "%";
            float tw = capTextPaint.measureText(capLbl);
            float ty = Math.max(plotRect.top + 10f * d, cy - 4f * d);
            canvas.drawText(capLbl, plotRect.right - tw - 4f * d, ty, capTextPaint);
        }

        // Live temp marker
        if (liveTempC >= MIN_TEMP && liveTempC <= MAX_TEMP) {
            float lx = tempToX(liveTempC);
            canvas.drawLine(lx, plotRect.top, lx, plotRect.bottom, liveLinePaint);
            int curPct = Math.min(Models.evaluateFanCurve(points, liveTempC), maxPct);
            float ly = pctToY(curPct);
            Paint dot = new Paint(Paint.ANTI_ALIAS_FLAG);
            dot.setColor(0xFF7C3AED);
            canvas.drawCircle(lx, ly, 4f * d, dot);
        }

        // Draggable handles + compact labels
        for (int i = 0; i < points.size(); i++) {
            Models.FanPoint pt = points.get(i);
            float cx = tempToX(pt.tempC);
            float cy = pctToY(pt.pct);
            boolean active = (i == dragIdx);
            float r = (active ? 7f : 5.5f) * d;
            canvas.drawCircle(cx, cy, r, handleFillPaint);
            canvas.drawCircle(cx, cy, r, active ? handleActivePaint : handleStrokePaint);

            String lbl = String.format(Locale.US, "%d°/%d%%", pt.tempC, pt.pct);
            float tw = badgeTextPaint.measureText(lbl);
            float tx = Math.max(plotRect.left, Math.min(plotRect.right - tw, cx - tw / 2f));
            float ty = cy - 9f * d;
            if (ty < plotRect.top + 9f * d) ty = cy + 16f * d;
            canvas.drawText(lbl, tx, ty, badgeTextPaint);
        }
    }
}
