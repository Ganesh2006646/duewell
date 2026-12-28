package app.duewell.ledger;

import android.content.Context;
import android.graphics.*;
import android.view.View;

/**
 * Volumetric Aurora Glow + Mica/Acrylic ambient backdrop with scroll-driven parallax depth.
 * Zero violet — uses deep obsidian navy, diffused mint/teal, and restrained warm coral glow.
 */
final class AuroraBackdropView extends View {
    private boolean dark = true;
    private float scrollShift;
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);

    AuroraBackdropView(Context ctx) {
        super(ctx);
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
    }

    void setTheme(boolean dark) {
        if (this.dark != dark) {
            this.dark = dark;
            invalidate();
        }
    }

    void setScrollShift(int scrollY) {
        float next = scrollY;
        if (Math.abs(next - scrollShift) >= 1f) {
            scrollShift = next;
            invalidate();
        }
    }

    @Override protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        int w = getWidth();
        int h = getHeight();
        if (w <= 0 || h <= 0) return;

        // Base Mica / Obsidian atmosphere
        int[] base = dark
            ? new int[]{0xff0a0e14, 0xff080b10, 0xff06080c}
            : new int[]{0xfff4f7f5, 0xfff7f4ee, 0xffece8df};
        paint.setShader(new LinearGradient(0, 0, 0, h, base, null, Shader.TileMode.CLAMP));
        canvas.drawRect(0, 0, w, h, paint);

        // Layer 1 (far parallax 0.12x): Mint aurora plume top-right
        drawGlow(canvas, w * 0.86f, h * 0.14f - scrollShift * 0.12f, w * 0.72f,
            dark ? 0x3070e6be : 0x2a6fd8b4);

        // Layer 2 (mid parallax 0.22x): Deep ocean teal top-left
        drawGlow(canvas, w * 0.12f, h * 0.30f - scrollShift * 0.22f, w * 0.68f,
            dark ? 0x2c1b6482 : 0x1e5ea8c4);

        // Layer 3 (near parallax 0.30x): Warm coral-amber accent lower-right
        drawGlow(canvas, w * 0.82f, h * 0.78f - scrollShift * 0.30f, w * 0.64f,
            dark ? 0x24ff865c : 0x1aff8c66);

        // Soft top ambient mica sheen
        paint.setShader(new LinearGradient(0, 0, 0, h * 0.22f,
            new int[]{dark ? 0x14d8f7ec : 0x30ffffff, Color.TRANSPARENT}, null, Shader.TileMode.CLAMP));
        canvas.drawRect(0, 0, w, h * 0.22f, paint);
        paint.setShader(null);
    }

    private void drawGlow(Canvas canvas, float cx, float cy, float radius, int color) {
        paint.setShader(new RadialGradient(cx, cy, Math.max(1f, radius),
            new int[]{color, color & 0x00ffffff}, new float[]{0f, 1f}, Shader.TileMode.CLAMP));
        canvas.drawCircle(cx, cy, radius, paint);
    }
}
