package app.duewell.ledger;

import android.content.Context;
import android.graphics.*;
import android.view.View;

/** Compact radial arc gauge showing repayment or overdue share inside glass bento tiles. */
final class RingBadgeView extends View {
    private float fraction;
    private int trackColor, arcColor;
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF oval = new RectF();

    RingBadgeView(Context ctx) {
        super(ctx);
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
    }

    void configure(float fraction, int trackColor, int arcColor) {
        this.fraction = Math.max(0f, Math.min(1f, fraction));
        this.trackColor = trackColor;
        this.arcColor = arcColor;
        invalidate();
    }

    @Override protected void onMeasure(int wSpec, int hSpec) {
        int s = Math.round(38 * getResources().getDisplayMetrics().density);
        setMeasuredDimension(resolveSize(s, wSpec), resolveSize(s, hSpec));
    }

    @Override protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        float d = getResources().getDisplayMetrics().density;
        float stroke = 4.2f * d;
        float pad = stroke / 2f + d;
        oval.set(pad, pad, getWidth() - pad, getHeight() - pad);

        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(stroke);
        paint.setStrokeCap(Paint.Cap.ROUND);
        paint.setColor(trackColor);
        canvas.drawArc(oval, 0f, 360f, false, paint);

        if (fraction > 0f) {
            paint.setColor(arcColor);
            float sweep = Math.max(12f, fraction * 360f);
            canvas.drawArc(oval, -90f, sweep, false, paint);
        }
    }
}
