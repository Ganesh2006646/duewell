package app.duewell.ledger;

import android.content.Context;
import android.graphics.*;
import android.view.View;

/**
 * Lightweight 3D ambient orbital motion layer drawn natively with android.graphics.Camera.
 * Renders floating frosted 3D glass facets, orbital rings, and depth-scaled luminous spheres
 * drifting smoothly over the Aurora backdrop. Automatically pauses when detached/hidden
 * and stays static when reduced-motion is active.
 */
final class OrbitalMotionView extends View {
    private boolean dark = true;
    private boolean animate = true;
    private boolean running;
    private long startMs;
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Camera cam = new Camera();
    private final Matrix mat = new Matrix();
    private final RectF cardRect = new RectF();

    private final Runnable frameTick = new Runnable() {
        @Override public void run() {
            if (!running || !animate || !isAttachedToWindow()) return;
            invalidate();
            postDelayed(this, 32); // ~30 fps ambient layer keeps battery cool & UI silky smooth
        }
    };

    OrbitalMotionView(Context ctx) {
        super(ctx);
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
    }

    void configure(boolean dark, boolean animate) {
        this.dark = dark;
        this.animate = animate;
        if (!animate) stop();
        else if (isAttachedToWindow() && getVisibility() == VISIBLE) start();
        invalidate();
    }

    private void start() {
        if (running || !animate) return;
        running = true;
        if (startMs == 0) startMs = android.os.SystemClock.uptimeMillis();
        removeCallbacks(frameTick);
        post(frameTick);
    }

    private void stop() {
        running = false;
        removeCallbacks(frameTick);
    }

    @Override protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        if (getVisibility() == VISIBLE && animate) start();
    }

    @Override protected void onDetachedFromWindow() {
        stop();
        super.onDetachedFromWindow();
    }

    @Override protected void onVisibilityChanged(View changedView, int visibility) {
        super.onVisibilityChanged(changedView, visibility);
        if (visibility == VISIBLE && animate && isAttachedToWindow()) start();
        else stop();
    }

    @Override protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        int w = getWidth(), h = getHeight();
        if (w <= 0 || h <= 0) return;

        float t = animate ? (android.os.SystemClock.uptimeMillis() - startMs) * 0.001f : 0.6f;

        // 1. Subtle 3D tilted orbital arc rings near top-right hero space
        canvas.save();
        cam.save();
        cam.rotateX(62f + (float) Math.sin(t * 0.35f) * 6f);
        cam.rotateY(-18f + (float) Math.cos(t * 0.28f) * 8f);
        cam.rotateZ(t * 5f);
        cam.getMatrix(mat);
        cam.restore();
        float ringCx = w * 0.80f, ringCy = h * 0.20f;
        mat.preTranslate(-ringCx, -ringCy);
        mat.postTranslate(ringCx, ringCy);
        canvas.concat(mat);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(Math.max(1.2f, getResources().getDisplayMetrics().density * 1.1f));
        paint.setColor(dark ? 0x26b8efdb : 0x24126450);
        canvas.drawCircle(ringCx, ringCy, w * 0.30f, paint);
        paint.setColor(dark ? 0x1aff7e58 : 0x18bd3f2e);
        canvas.drawCircle(ringCx, ringCy, w * 0.21f, paint);
        canvas.restore();

        // 2. Floating 3D frosted glass diamond facet (top-right depth accent)
        drawGlassFacet(canvas,
            w * (0.84f + (float) Math.sin(t * 0.48f) * 0.03f),
            h * (0.17f + (float) Math.cos(t * 0.42f) * 0.025f),
            w * 0.11f, t * 14f, 28f + (float) Math.sin(t * 0.5f) * 14f,
            dark ? 0x18b8efdb : 0x1e126450, dark ? 0x38b8efdb : 0x30126450);

        // 3. Second floating 3D glass prism facet (lower-left counter-orbit)
        drawGlassFacet(canvas,
            w * (0.12f + (float) Math.cos(t * 0.38f) * 0.035f),
            h * (0.58f + (float) Math.sin(t * 0.44f) * 0.03f),
            w * 0.09f, -t * 11f, -22f + (float) Math.cos(t * 0.4f) * 12f,
            dark ? 0x14ff7e58 : 0x14bd3f2e, dark ? 0x30ff9b87 : 0x28bd3f2e);

        // 4. Depth-scaled floating 3D spheres (mint, teal, warm coral)
        drawOrb(canvas,
            w * (0.76f + (float) Math.sin(t * 0.55f) * 0.08f),
            h * (0.28f + (float) Math.cos(t * 0.40f) * 0.05f),
            12f + (float) Math.sin(t * 0.7f) * 3f,
            dark ? 0x4db8efdb : 0x441c9c7d);
        drawOrb(canvas,
            w * (0.20f + (float) Math.cos(t * 0.46f) * 0.07f),
            h * (0.16f + (float) Math.sin(t * 0.52f) * 0.04f),
            9f + (float) Math.cos(t * 0.65f) * 2.5f,
            dark ? 0x3e6ec4dc : 0x342a7fa0);
        drawOrb(canvas,
            w * (0.85f + (float) Math.sin(t * 0.34f + 1.2f) * 0.05f),
            h * (0.70f + (float) Math.cos(t * 0.49f) * 0.045f),
            14f + (float) Math.sin(t * 0.6f + 0.8f) * 3f,
            dark ? 0x3cff8a66 : 0x2ed96b52);

        paint.setShader(null);
    }

    private void drawGlassFacet(Canvas canvas, float cx, float cy, float half, float rotY, float rotX, int fill, int stroke) {
        canvas.save();
        cam.save();
        cam.rotateX(rotX);
        cam.rotateY(rotY);
        cam.rotateZ(18f);
        cam.getMatrix(mat);
        cam.restore();
        mat.preTranslate(-cx, -cy);
        mat.postTranslate(cx, cy);
        canvas.concat(mat);
        cardRect.set(cx - half, cy - half * 0.72f, cx + half, cy + half * 0.72f);
        float r = half * 0.34f;
        paint.setShader(null);
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(fill);
        canvas.drawRoundRect(cardRect, r, r, paint);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(Math.max(1.2f, getResources().getDisplayMetrics().density));
        paint.setColor(stroke);
        canvas.drawRoundRect(cardRect, r, r, paint);
        canvas.restore();
    }

    private void drawOrb(Canvas canvas, float cx, float cy, float dpRadius, int color) {
        float r = dpRadius * getResources().getDisplayMetrics().density;
        paint.setStyle(Paint.Style.FILL);
        paint.setShader(new RadialGradient(cx - r * 0.3f, cy - r * 0.3f, Math.max(1f, r * 1.4f),
            new int[]{color, color & 0x00ffffff}, new float[]{0f, 1f}, Shader.TileMode.CLAMP));
        canvas.drawCircle(cx, cy, r * 1.4f, paint);
        paint.setShader(null);
        paint.setColor((color & 0x00ffffff) | 0x55000000);
        canvas.drawCircle(cx, cy, r * 0.24f, paint);
    }
}
