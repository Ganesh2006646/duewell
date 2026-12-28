package app.duewell.ledger;

import android.content.Context;
import android.graphics.*;
import android.view.View;

/**
 * Custom tick-scale portfolio gauge inspired by precision obsidian-glass control cards.
 * Displays collected / upcoming / overdue proportions along crisp vertical ticks
 * with a glowing position marker pill.
 */
final class TickGaugeView extends View {
    private float collectedRatio, overdueRatio;
    private int trackColor, mintColor, emberColor, markerColor;
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);

    TickGaugeView(Context ctx) {
        super(ctx);
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
    }

    void configure(float collectedRatio, float overdueRatio, int trackColor, int mintColor, int emberColor, int markerColor) {
        this.collectedRatio = Math.max(0f, Math.min(1f, collectedRatio));
        this.overdueRatio = Math.max(0f, Math.min(1f, overdueRatio));
        this.trackColor = trackColor;
        this.mintColor = mintColor;
        this.emberColor = emberColor;
        this.markerColor = markerColor;
        invalidate();
    }

    @Override protected void onMeasure(int wSpec, int hSpec) {
        float d = getResources().getDisplayMetrics().density;
        int w = MeasureSpec.getSize(wSpec);
        int h = Math.round(28 * d);
        setMeasuredDimension(w, resolveSize(h, hSpec));
    }

    @Override protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        float d = getResources().getDisplayMetrics().density;
        int w = getWidth();
        int h = getHeight();
        if (w <= 0 || h <= 0) return;

        int ticks = 34;
        float tickW = Math.max(2f, 2.2f * d);
        float step = (w - tickW) / (float) (ticks - 1);
        int collectedEnd = Math.round(collectedRatio * ticks);
        int overdueStart = Math.max(collectedEnd, ticks - Math.round(overdueRatio * ticks));

        paint.setStyle(Paint.Style.FILL);
        for (int i = 0; i < ticks; i++) {
            float x = i * step;
            boolean major = (i % 8 == 0) || (i == ticks - 1);
            float top = major ? h * 0.18f : h * 0.34f;
            float bottom = major ? h * 0.82f : h * 0.72f;
            int color;
            if (i < collectedEnd) color = mintColor;
            else if (overdueRatio > 0f && i >= overdueStart) color = emberColor;
            else color = trackColor;
            paint.setColor(color);
            canvas.drawRoundRect(x, top, x + tickW, bottom, tickW / 2f, tickW / 2f, paint);
        }

        // Crisp vertical capsule marker at the collected threshold
        float markerX = Math.max(tickW * 1.5f, Math.min(w - tickW * 1.5f, collectedRatio * w));
        float mw = 3.6f * d;
        paint.setColor(markerColor);
        canvas.drawRoundRect(markerX - mw / 2f, h * 0.06f, markerX + mw / 2f, h * 0.94f, mw / 2f, mw / 2f, paint);
    }
}
