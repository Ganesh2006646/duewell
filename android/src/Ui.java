package app.duewell.ledger;

import android.app.*;
import android.content.*;
import android.content.res.ColorStateList;
import android.graphics.*;
import android.graphics.drawable.*;
import android.os.Build;
import android.os.Bundle;
import android.provider.Settings;
import android.view.*;
import android.view.animation.DecelerateInterpolator;
import android.view.animation.OvershootInterpolator;
import android.widget.*;
import java.math.BigDecimal;
import java.text.NumberFormat;
import java.util.Locale;

/**
 * Spatial Glassmorphism UI System (v0.5.0):
 * - Floating layered frosted panels over AuroraBackdropView (Mica/Acrylic + Volumetric Glow)
 * - Scroll-driven parallax depth
 * - Bento squircle cards (22dp/28dp), capsule/pill buttons & floating dock
 * - Specular top sheen, 1px rim lighting, ambient occlusion shadows, subsurface active glow, tactile bevel
 * - Spring physics micro-compression & subtle haptic feedback on tap (reduced-motion aware!)
 */
abstract class Ui extends Activity {
    static final int NAVY = 0xff142940, MINT = 0xffb8efdb, IVORY = 0xfff5f3ed, CORAL = 0xffff9b87, EMBER = 0xffff7e58;
    int bg, panel, surfaceAlt, ink, secondary, muted, accent, warning, edge, rimTop, rimBottom, navBg;
    int insetTop, insetBottom;
    boolean dark = true;
    FrameLayout shell;
    AuroraBackdropView aurora;
    OrbitalMotionView orbitals;
    LinearLayout root, body, nav;
    ScrollView scroll;
    String tab = "Dashboard";
    SharedPreferences prefs;

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        prefs = getSharedPreferences("duewell", MODE_PRIVATE);
        dark = prefs.getBoolean("dark", true);
        getWindow().setBackgroundDrawable(new ColorDrawable(dark ? 0xff080b10 : IVORY));
        if (Build.VERSION.SDK_INT >= 30) {
            getWindow().setDecorFitsSystemWindows(false);
        }
    }

    int dp(float n) { return Math.round(n * getResources().getDisplayMetrics().density); }

    boolean reducedMotion() {
        try {
            return Settings.Global.getFloat(getContentResolver(), Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f;
        } catch (RuntimeException e) {
            return false;
        }
    }

    void palette() {
        if (dark) {
            bg = 0xff080b10;
            panel = 0xb8161d26;       // Frosted translucent panel over aurora
            surfaceAlt = 0x99232e3b;
            ink = 0xfff2f6f9;
            secondary = 0xffb5c3cf;
            muted = 0xff8596a6;
            accent = MINT;
            warning = EMBER;
            edge = 0x26ffffff;
            rimTop = 0x4affffff;      // Crisp specular rim highlight
            rimBottom = 0x10ffffff;
            navBg = 0xd6141b24;
        } else {
            bg = IVORY;
            panel = 0xdcffffff;       // Light frosted acrylic
            surfaceAlt = 0xb8edeae2;
            ink = 0xff132231;
            secondary = 0xff435362;
            muted = 0xff677684;
            accent = 0xff126450;
            warning = 0xffbd3f2e;
            edge = 0x1c142940;
            rimTop = 0xe6ffffff;
            rimBottom = 0x22142940;
            navBg = 0xe8ffffff;
        }
        getWindow().setStatusBarColor(Color.TRANSPARENT);
        getWindow().setNavigationBarColor(Color.TRANSPARENT);
    }

    @SuppressWarnings("deprecation")
    private void applySystemBarAppearance() {
        if (getWindow().peekDecorView() == null) return;
        if (Build.VERSION.SDK_INT >= 30) {
            WindowInsetsController ctrl = getWindow().getInsetsController();
            if (ctrl != null) {
                int mask = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
                         | WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS;
                ctrl.setSystemBarsAppearance(dark ? 0 : mask, mask);
            }
        } else {
            getWindow().getDecorView().setSystemUiVisibility(
                dark ? View.SYSTEM_UI_FLAG_LAYOUT_STABLE | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                     : View.SYSTEM_UI_FLAG_LAYOUT_STABLE | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                       | View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR | View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
            );
        }
    }

    GradientDrawable shape(int color, int radius) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(color);
        d.setCornerRadius(dp(radius));
        return d;
    }

    GradientDrawable outline(int color, int strokeColor, int radius) {
        GradientDrawable d = shape(color, radius);
        d.setStroke(dp(1), strokeColor);
        return d;
    }

    /** Custom drawable providing glossy specular sheen + 1px gradient rim lighting + tactile bevel. */
    final class SpatialGlassDrawable extends Drawable {
        final float radius;
        final int fillTop, fillBot, strokeTop, strokeBot, innerGlow;
        final boolean hasBevel;
        final Paint fillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        final Paint rimPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        final Paint sheenPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        final Paint glowPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        final RectF rect = new RectF();
        final Path clipPath = new Path();
        private int lastW = -1, lastH = -1, lastLeft = Integer.MIN_VALUE, lastTop = Integer.MIN_VALUE;

        SpatialGlassDrawable(float radiusDp, int fillTop, int fillBot, int strokeTop, int strokeBot, int innerGlow, boolean hasBevel) {
            this.radius = dp(radiusDp);
            this.fillTop = fillTop;
            this.fillBot = fillBot;
            this.strokeTop = strokeTop;
            this.strokeBot = strokeBot;
            this.innerGlow = innerGlow;
            this.hasBevel = hasBevel;
            rimPaint.setStyle(Paint.Style.STROKE);
            rimPaint.setStrokeWidth(Math.max(1.2f, dp(1)));
        }

        private void rebuildGeometry(Rect b) {
            float strokeHalf = rimPaint.getStrokeWidth() / 2f;
            rect.set(b.left + strokeHalf, b.top + strokeHalf, b.right - strokeHalf, b.bottom - strokeHalf);
            fillPaint.setShader(new LinearGradient(0, b.top, 0, b.bottom, fillTop, fillBot, Shader.TileMode.CLAMP));
            if (innerGlow != 0) {
                glowPaint.setShader(new RadialGradient(rect.centerX(), rect.top + rect.height() * 0.25f,
                    Math.max(1f, rect.width() * 0.65f), innerGlow, innerGlow & 0x00ffffff, Shader.TileMode.CLAMP));
            }
            clipPath.reset();
            clipPath.addRoundRect(rect, radius, radius, Path.Direction.CW);
            rimPaint.setShader(new LinearGradient(0, b.top, 0, b.bottom, strokeTop, strokeBot, Shader.TileMode.CLAMP));
            lastW = b.width(); lastH = b.height(); lastLeft = b.left; lastTop = b.top;
        }

        @Override public void draw(Canvas canvas) {
            Rect b = getBounds();
            if (b.isEmpty()) return;
            if (b.width() != lastW || b.height() != lastH || b.left != lastLeft || b.top != lastTop) {
                rebuildGeometry(b);
            }
            canvas.drawRoundRect(rect, radius, radius, fillPaint);

            if (innerGlow != 0) {
                canvas.drawRoundRect(rect, radius, radius, glowPaint);
            }

            canvas.save();
            canvas.clipPath(clipPath);
            float sheenH = Math.min(rect.height() * 0.52f, dp(hasBevel ? 26 : 54));
            sheenPaint.setShader(new LinearGradient(0, rect.top, 0, rect.top + sheenH,
                dark ? 0x22ffffff : 0x55ffffff, 0x00ffffff, Shader.TileMode.CLAMP));
            canvas.drawRect(rect.left, rect.top, rect.right, rect.top + sheenH, sheenPaint);
            if (hasBevel) {
                sheenPaint.setShader(new LinearGradient(0, rect.bottom - dp(10), 0, rect.bottom,
                    0x00000000, dark ? 0x33000000 : 0x1a000000, Shader.TileMode.CLAMP));
                canvas.drawRect(rect.left, rect.bottom - dp(10), rect.right, rect.bottom, sheenPaint);
            }
            canvas.restore();

            canvas.drawRoundRect(rect, radius, radius, rimPaint);
        }

        @Override public void getOutline(Outline outline) {
            Rect b = getBounds();
            if (!b.isEmpty()) outline.setRoundRect(b, radius);
        }

        @Override public void setAlpha(int alpha) {}
        @Override public void setColorFilter(ColorFilter colorFilter) {}
        @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
    }

    Drawable glassCardBg(float radiusDp) {
        int top = dark ? 0xc81e2835 : 0xe8ffffff;
        int bot = dark ? 0xb4111720 : 0xd4f4f1ea;
        return new SpatialGlassDrawable(radiusDp, top, bot, rimTop, rimBottom, 0, false);
    }

    Drawable heroGlassBg(float radiusDp) {
        int top = dark ? 0xd41c2c3b : 0xee162b40;
        int bot = dark ? 0xc40e1620 : 0xec0f2030;
        int gTop = dark ? 0x62b8efdb : 0x55b8efdb;
        return new SpatialGlassDrawable(radiusDp, top, bot, gTop, 0x18ffffff, 0x2282ebd0, false);
    }

    Drawable accentGlowBg(float radiusDp, boolean ember) {
        int c1 = ember ? 0xffff9672 : 0xffcef8e8;
        int c2 = ember ? 0xffff7347 : 0xff8ce0c2;
        int rim = ember ? 0x99ffd7c9 : 0xaaffffff;
        int sss = ember ? 0x44fff0e8 : 0x44ffffff;
        return new SpatialGlassDrawable(radiusDp, c1, c2, rim, 0x22000000, sss, true);
    }

    Drawable bevelButtonBg(float radiusDp) {
        int top = dark ? 0xc8283443 : 0xe6f8f5ef;
        int bot = dark ? 0xb81a232d : 0xdce9e4da;
        return new SpatialGlassDrawable(radiusDp, top, bot, rimTop, rimBottom, 0, true);
    }

    RippleDrawable rippleOf(Drawable content, int rippleColor) {
        return new RippleDrawable(ColorStateList.valueOf(rippleColor), content, null);
    }

    /** Spring physics squishy micro-compression + subtle haptic tick on tap. */
    void attachSpringPress(View v, boolean haptic) {
        v.setOnTouchListener((view, ev) -> {
            if (reducedMotion()) return false;
            int action = ev.getActionMasked();
            if (action == MotionEvent.ACTION_DOWN) {
                if (haptic) view.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
                view.animate().scaleX(0.962f).scaleY(0.962f).setDuration(90)
                    .setInterpolator(new DecelerateInterpolator()).start();
            } else if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                view.animate().scaleX(1f).scaleY(1f).setDuration(260)
                    .setInterpolator(new OvershootInterpolator(1.8f)).start();
            }
            return false;
        });
    }

    void attachTilt3D(View v) {
        if (reducedMotion()) return;
        float dist = getResources().getDisplayMetrics().density * 7200f;
        v.setCameraDistance(dist);
        v.setOnTouchListener((view, ev) -> {
            if (reducedMotion()) return false;
            int action = ev.getActionMasked();
            if (action == MotionEvent.ACTION_DOWN || action == MotionEvent.ACTION_MOVE) {
                float cx = view.getWidth() / 2f, cy = view.getHeight() / 2f;
                if (cx > 0 && cy > 0) {
                    float rx = -((ev.getY() - cy) / cy) * 5.2f;
                    float ry = ((ev.getX() - cx) / cx) * 6.5f;
                    view.animate().rotationX(rx).rotationY(ry).scaleX(0.985f).scaleY(0.985f)
                        .setDuration(action == MotionEvent.ACTION_DOWN ? 100 : 40).start();
                }
            } else if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                view.animate().rotationX(0f).rotationY(0f).scaleX(1f).scaleY(1f)
                    .setDuration(380).setInterpolator(new OvershootInterpolator(1.6f)).start();
            }
            return false;
        });
    }

    void startFloat3D(View v, float ampDp, float rotDeg, long periodMs) {
        if (reducedMotion()) return;
        float dist = getResources().getDisplayMetrics().density * 6800f;
        v.setCameraDistance(dist);
        android.animation.ObjectAnimator ty = android.animation.ObjectAnimator.ofFloat(v, "translationY", -dp(ampDp), dp(ampDp));
        android.animation.ObjectAnimator rx = android.animation.ObjectAnimator.ofFloat(v, "rotationX", -rotDeg, rotDeg);
        android.animation.ObjectAnimator ry = android.animation.ObjectAnimator.ofFloat(v, "rotationY", -rotDeg * 1.3f, rotDeg * 1.3f);
        android.animation.AnimatorSet set = new android.animation.AnimatorSet();
        set.playTogether(ty, rx, ry);
        for (android.animation.ObjectAnimator a : new android.animation.ObjectAnimator[]{ty, rx, ry}) {
            a.setDuration(periodMs);
            a.setRepeatMode(android.animation.ValueAnimator.REVERSE);
            a.setRepeatCount(android.animation.ValueAnimator.INFINITE);
            a.setInterpolator(new android.view.animation.AccelerateDecelerateInterpolator());
        }
        rx.setStartDelay(280);
        ry.setStartDelay(520);
        set.start();
        v.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
            @Override public void onViewAttachedToWindow(View view) {}
            @Override public void onViewDetachedFromWindow(View view) { set.cancel(); }
        });
    }

    FrameLayout imageCard(int resId, int heightDp, float radiusDp) {
        FrameLayout frame = new FrameLayout(this);
        frame.setBackground(heroGlassBg(radiusDp));
        elevate(frame, 10f);
        frame.setClipToOutline(true);
        ImageView iv = new ImageView(this);
        iv.setImageResource(resId);
        iv.setScaleType(ImageView.ScaleType.CENTER_CROP);
        iv.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        frame.addView(iv, new FrameLayout.LayoutParams(-1, dp(heightDp)));
        View rim = new View(this);
        rim.setBackground(new SpatialGlassDrawable(radiusDp, 0x00000000, 0x33080b10, 0x70b8efdb, 0x22ffffff, 0, false));
        frame.addView(rim, new FrameLayout.LayoutParams(-1, dp(heightDp)));
        return frame;
    }

    void elevate(View v, float dpHeight) {
        v.setElevation(dp(dpHeight));
        v.setOutlineProvider(ViewOutlineProvider.BACKGROUND);
        if (Build.VERSION.SDK_INT >= 28) {
            v.setOutlineSpotShadowColor(dark ? 0xcc000000 : 0x44142940);
            v.setOutlineAmbientShadowColor(dark ? 0x88000000 : 0x28142940);
        }
    }

    void pad(View v, int sides, int vertical) { v.setPadding(dp(sides), dp(vertical), dp(sides), dp(vertical)); }
    void pad(View v, int l, int t, int r, int b) { v.setPadding(dp(l), dp(t), dp(r), dp(b)); }

    LinearLayout col() { LinearLayout v = new LinearLayout(this); v.setOrientation(LinearLayout.VERTICAL); return v; }
    LinearLayout row() {
        LinearLayout v = new LinearLayout(this); v.setOrientation(LinearLayout.HORIZONTAL); v.setGravity(Gravity.CENTER_VERTICAL); return v;
    }
    void gap(LinearLayout v, int height) { v.addView(new Space(this), new LinearLayout.LayoutParams(1, dp(height))); }
    void hgap(LinearLayout v, int width) { v.addView(new Space(this), new LinearLayout.LayoutParams(dp(width), 1)); }
    void spread(LinearLayout v, View child) { v.addView(child, new LinearLayout.LayoutParams(0, -2, 1)); }

    ImageView icon(int resId, int sizeDp, int tintColor) {
        ImageView iv = new ImageView(this);
        iv.setImageResource(resId);
        iv.setColorFilter(tintColor, PorterDuff.Mode.SRC_IN);
        iv.setScaleType(ImageView.ScaleType.FIT_CENTER);
        iv.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        iv.setLayoutParams(new LinearLayout.LayoutParams(dp(sizeDp), dp(sizeDp)));
        return iv;
    }

    FrameLayout iconBox(int resId, int boxDp, int iconDp, int iconColor, int bgColor) {
        FrameLayout f = new FrameLayout(this);
        f.setBackground(new SpatialGlassDrawable(Math.min(boxDp / 2f, 13), bgColor, dark ? 0xaa111720 : bgColor, rimTop, rimBottom, 0, true));
        f.addView(icon(resId, iconDp, iconColor), new FrameLayout.LayoutParams(dp(iconDp), dp(iconDp), Gravity.CENTER));
        f.setLayoutParams(new LinearLayout.LayoutParams(dp(boxDp), dp(boxDp)));
        f.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        return f;
    }

    TextView label(String s, int size, int color, boolean medium) {
        TextView v = new TextView(this);
        v.setText(s);
        v.setTextSize(size);
        v.setTextColor(color);
        v.setTypeface(Typeface.create(medium ? "sans-serif-medium" : "sans-serif", Typeface.NORMAL));
        v.setIncludeFontPadding(false);
        v.setLineSpacing(dp(2), 1.06f);
        return v;
    }

    TextView monoLabel(String s, int size, int color, boolean medium) {
        TextView v = label(s, size, color, medium);
        v.setFontFeatureSettings("tnum");
        return v;
    }

    TextView tag(String text, int textColor, int bgColor) {
        TextView b = label(text, 11, textColor, true);
        b.setSingleLine(true);
        pad(b, 9, 4);
        b.setBackground(outline(bgColor, edge, 12));
        return b;
    }

    void title(LinearLayout into, String text, int size) { into.addView(label(text, size, ink, true)); }
    void copy(LinearLayout into, String text) { into.addView(label(text, 13, secondary, false)); }
    void meta(LinearLayout into, String text) { into.addView(label(text, 12, muted, false)); }

    View sectionHeading(LinearLayout into, String text) {
        TextView t = label(text, 15, ink, true);
        into.addView(t);
        gap(into, 8);
        return t;
    }

    View divider(LinearLayout into) {
        View d = new View(this);
        d.setBackgroundColor(edge);
        into.addView(d, new LinearLayout.LayoutParams(-1, Math.max(1, dp(1))));
        return d;
    }

    TextView button(String text, boolean primary, Runnable action) {
        return buttonWithIcon(text, 0, primary, action);
    }

    TextView buttonWithIcon(String text, int iconRes, boolean primary, Runnable action) {
        int textColor = primary ? (dark ? 0xff0d1518 : 0xffffffff) : ink;
        TextView b = label(text, 14, textColor, true);
        b.setGravity(Gravity.CENTER);
        b.setMinHeight(dp(48));
        pad(b, 16, 10);
        if (iconRes != 0) {
            Drawable dr = getDrawable(iconRes);
            if (dr != null) {
                dr = dr.mutate();
                dr.setTint(textColor);
                int s = dp(17);
                dr.setBounds(0, 0, s, s);
                if (iconRes == R.drawable.ic_chevron_right) b.setCompoundDrawables(null, null, dr, null);
                else b.setCompoundDrawables(dr, null, null, null);
                b.setCompoundDrawablePadding(dp(8));
            }
        }
        Drawable bgDraw = primary
            ? rippleOf(new SpatialGlassDrawable(24, dark ? 0xfff0f5f7 : 0xff1d354f, dark ? 0xffd5dfe6 : 0xff112233, 0xbbffffff, 0x22000000, 0x26ffffff, true), 0x28000000)
            : rippleOf(bevelButtonBg(24), dark ? 0x24b8efdb : 0x16142940);
        b.setBackground(bgDraw);
        elevate(b, primary ? 4f : 1.5f);
        attachSpringPress(b, primary);
        b.setOnClickListener(v -> action.run());
        b.setFocusable(true);
        b.setAccessibilityDelegate(new View.AccessibilityDelegate() {
            @Override public void onInitializeAccessibilityNodeInfo(View host, android.view.accessibility.AccessibilityNodeInfo info) {
                super.onInitializeAccessibilityNodeInfo(host, info);
                info.setClassName(Button.class.getName());
            }
        });
        return b;
    }

    TextView accentButton(String text, int iconRes, Runnable action) {
        return capsuleButton(text, iconRes, false, action);
    }

    TextView capsuleButton(String text, int iconRes, boolean ember, Runnable action) {
        int textColor = ember ? 0xff1c0b05 : 0xff091a14;
        TextView b = label(text, 14, textColor, true);
        b.setGravity(Gravity.CENTER);
        b.setMinHeight(dp(50));
        pad(b, 18, 11);
        if (iconRes != 0) {
            Drawable dr = getDrawable(iconRes);
            if (dr != null) {
                dr = dr.mutate();
                dr.setTint(textColor);
                int s = dp(18);
                dr.setBounds(0, 0, s, s);
                if (iconRes == R.drawable.ic_chevron_right) b.setCompoundDrawables(null, null, dr, null);
                else b.setCompoundDrawables(dr, null, null, null);
                b.setCompoundDrawablePadding(dp(8));
            }
        }
        b.setBackground(rippleOf(accentGlowBg(25, ember), 0x28000000));
        elevate(b, 6f);
        attachSpringPress(b, true);
        b.setOnClickListener(v -> action.run());
        b.setFocusable(true);
        b.setAccessibilityDelegate(new View.AccessibilityDelegate() {
            @Override public void onInitializeAccessibilityNodeInfo(View host, android.view.accessibility.AccessibilityNodeInfo info) {
                super.onInitializeAccessibilityNodeInfo(host, info);
                info.setClassName(Button.class.getName());
            }
        });
        return b;
    }

    void action(LinearLayout into, String name, boolean primary, Runnable call) {
        gap(into, 8);
        into.addView(button(name, primary, call));
    }

    void actionIcon(LinearLayout into, String name, int iconRes, boolean primary, Runnable call) {
        gap(into, 8);
        into.addView(buttonWithIcon(name, iconRes, primary, call));
    }

    void actionAccent(LinearLayout into, String name, int iconRes, Runnable call) {
        gap(into, 8);
        into.addView(accentButton(name, iconRes, call));
    }

    LinearLayout card(LinearLayout parent) {
        LinearLayout c = col();
        pad(c, 16, 16);
        c.setBackground(glassCardBg(22));
        elevate(c, 5f);
        parent.addView(c);
        gap(parent, 12);
        return c;
    }

    void makeClickable(LinearLayout c, Runnable onClick) {
        c.setBackground(rippleOf(glassCardBg(22), dark ? 0x24b8efdb : 0x14142940));
        elevate(c, 5f);
        attachSpringPress(c, false);
        c.setOnClickListener(v -> onClick.run());
        c.setFocusable(true);
    }

    EditText field(LinearLayout into, String name, String value, int type) {
        gap(into, 12);
        TextView lbl = label(name, 12, secondary, true);
        into.addView(lbl);
        EditText e = new EditText(this);
        e.setId(View.generateViewId());
        lbl.setLabelFor(e.getId());
        e.setSingleLine(true);
        e.setInputType(type);
        e.setTextColor(ink);
        e.setHintTextColor(muted);
        e.setTextSize(15);
        e.setText(value);
        e.setBackground(new SpatialGlassDrawable(14, dark ? 0xa010161e : 0xccffffff, dark ? 0xa00d1218 : 0xccf4f1ea, edge, rimBottom, 0, false));
        pad(e, 14, 12);
        e.setMinHeight(dp(48));
        gap(into, 4);
        into.addView(e);
        return e;
    }

    String value(EditText e) { return e.getText().toString().trim(); }

    CheckBox check(LinearLayout into, String name, boolean checked) {
        CheckBox v = new CheckBox(this);
        v.setText(name);
        v.setTextSize(14);
        v.setTextColor(ink);
        v.setButtonTintList(new ColorStateList(
            new int[][]{new int[]{android.R.attr.state_checked}, new int[]{}},
            new int[]{accent, muted}
        ));
        v.setMinHeight(dp(48));
        v.setChecked(checked);
        into.addView(v);
        return v;
    }

    /** Floating frosted spatial modal sheet with rim lighting & spring entrance. */
    final class GlassSheet {
        final Dialog dlg;
        final LinearLayout content;
        final LinearLayout footer;
        private boolean hasButtons;

        GlassSheet(String heading, LinearLayout bodyView) {
            dlg = new Dialog(Ui.this);
            dlg.requestWindowFeature(Window.FEATURE_NO_TITLE);
            dlg.setCanceledOnTouchOutside(true);

            LinearLayout box = col();
            box.setBackground(new SpatialGlassDrawable(26,
                dark ? 0xf518212b : 0xfaffffff, dark ? 0xf50e151d : 0xf6f4f1ea,
                dark ? 0x6cb8efdb : 0xffffffff, dark ? 0x24ffffff : 0x28142940,
                dark ? 0x1688ecd0 : 0, false));
            elevate(box, 14f);
            pad(box, 20, 18, 20, 18);

            LinearLayout head = row();
            spread(head, label(heading, 19, ink, true));
            hgap(head, 8);
            FrameLayout closeBtn = iconBox(R.drawable.ic_close, 44, 17, secondary, surfaceAlt);
            closeBtn.setMinimumWidth(dp(48));
            closeBtn.setMinimumHeight(dp(48));
            closeBtn.setBackground(rippleOf(bevelButtonBg(22), dark ? 0x26ffffff : 0x14000000));
            closeBtn.setContentDescription("Close");
            closeBtn.setFocusable(true);
            closeBtn.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_YES);
            attachSpringPress(closeBtn, false);
            closeBtn.setOnClickListener(v -> dlg.dismiss());
            head.addView(closeBtn);
            box.addView(head);
            gap(box, 12);
            divider(box);
            gap(box, 12);

            int maxScrollH = Math.round(getResources().getDisplayMetrics().heightPixels * 0.68f);
            ScrollView sv = new ScrollView(Ui.this) {
                @Override protected void onMeasure(int wSpec, int hSpec) {
                    int mode = MeasureSpec.getMode(hSpec);
                    int size = MeasureSpec.getSize(hSpec);
                    int capped = (mode == MeasureSpec.UNSPECIFIED || size > maxScrollH) ? maxScrollH : size;
                    super.onMeasure(wSpec, MeasureSpec.makeMeasureSpec(capped, MeasureSpec.AT_MOST));
                }
            };
            sv.setFillViewport(false);
            sv.addView(bodyView);
            box.addView(sv, new LinearLayout.LayoutParams(-1, -2));

            footer = row();
            footer.setVisibility(View.GONE);
            box.addView(footer);
            content = bodyView;

            FrameLayout wrapper = new FrameLayout(Ui.this);
            pad(wrapper, 14, 16);
            wrapper.addView(box, new FrameLayout.LayoutParams(-1, -2, Gravity.CENTER));
            wrapper.setOnClickListener(v -> dlg.dismiss());
            box.setOnClickListener(v -> {});

            if (!reducedMotion()) {
                box.setScaleX(0.94f); box.setScaleY(0.94f); box.setAlpha(0f); box.setTranslationY(dp(14));
                box.animate().scaleX(1f).scaleY(1f).alpha(1f).translationY(0f)
                    .setDuration(260).setInterpolator(new OvershootInterpolator(1.1f)).start();
            }

            dlg.setContentView(wrapper);
            Window w = dlg.getWindow();
            if (w != null) {
                w.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
                w.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                w.setDimAmount(dark ? 0.72f : 0.44f);
                w.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
                w.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
            }
        }

        GlassSheet negative(String text) {
            ensureFooter();
            TextView btn = button(text, false, dlg::dismiss);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, -2, 1f);
            lp.setMargins(0, 0, dp(4), 0);
            footer.addView(btn, lp);
            return this;
        }

        GlassSheet positive(String text, Runnable onClick, boolean dismissOnClick) {
            ensureFooter();
            TextView btn = button(text, true, () -> {
                onClick.run();
                if (dismissOnClick && dlg.isShowing()) dlg.dismiss();
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, -2, 1f);
            lp.setMargins(hasButtons ? dp(4) : 0, 0, 0, 0);
            footer.addView(btn, lp);
            return this;
        }

        private void ensureFooter() {
            if (!hasButtons) {
                hasButtons = true;
                View sep = new View(Ui.this);
                sep.setBackgroundColor(edge);
                LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(-1, Math.max(1, dp(1)));
                slp.setMargins(0, dp(12), 0, dp(12));
                LinearLayout parent = (LinearLayout) footer.getParent();
                parent.addView(sep, parent.indexOfChild(footer), slp);
                footer.setVisibility(View.VISIBLE);
                footer.setPadding(0, 0, 0, 0);
            }
        }

        boolean isShowing() { return dlg.isShowing(); }
        void dismiss() { if (dlg.isShowing()) dlg.dismiss(); }
        GlassSheet show() { dlg.show(); return this; }
    }

    GlassSheet sheetDialog(String title, LinearLayout content) {
        return new GlassSheet(title, content);
    }

    GlassSheet messageDialog(String title, String message, String okText) {
        LinearLayout box = col();
        TextView msg = label(message, 14, secondary, false);
        msg.setLineSpacing(dp(4), 1f);
        box.addView(msg);
        return sheetDialog(title, box).positive(okText, () -> {}, true);
    }

    void note(String text) { Toast.makeText(this, text, Toast.LENGTH_LONG).show(); }

    static String money(long paise) {
        NumberFormat f = NumberFormat.getNumberInstance(Locale.forLanguageTag("en-IN"));
        f.setMinimumFractionDigits(paise % 100 == 0 ? 0 : 2);
        f.setMaximumFractionDigits(2);
        return "₹" + f.format(BigDecimal.valueOf(paise, 2));
    }

    void scaffold() {
        palette();
        shell = new FrameLayout(this);

        // Layer 0: Volumetric Aurora + Mica Parallax backdrop
        aurora = new AuroraBackdropView(this);
        aurora.setTheme(dark);
        shell.addView(aurora, new FrameLayout.LayoutParams(-1, -1));

        // Layer 0.5: Living 3D orbital facets & glowing depth spheres
        orbitals = new OrbitalMotionView(this);
        orbitals.configure(dark, !reducedMotion());
        shell.addView(orbitals, new FrameLayout.LayoutParams(-1, -1));

        // Layer 1: Scrollable Spatial UI content + floating pill dock
        root = col();
        scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.setClipToPadding(false);
        scroll.setOnScrollChangeListener((v, sx, sy, oldX, oldY) -> aurora.setScrollShift(sy));
        body = col();
        pad(body, 18, 14, 18, 20);
        scroll.addView(body);
        root.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1f));

        // Floating Frosted Spatial Capsule Dock (3 destinations max!)
        LinearLayout navWrap = col();
        pad(navWrap, 16, 6, 16, 10);
        nav = row();
        pad(nav, 6, 6);
        nav.setBackground(new SpatialGlassDrawable(30, navBg, dark ? 0xde0e141b : 0xedf6f4ee, rimTop, rimBottom, 0, false));
        elevate(nav, 10f);
        navWrap.addView(nav);
        root.addView(navWrap);

        shell.addView(root, new FrameLayout.LayoutParams(-1, -1));
        shell.setOnApplyWindowInsetsListener((v, insets) -> {
            if (Build.VERSION.SDK_INT >= 30) {
                Insets bars = insets.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
                Insets ime = insets.getInsets(WindowInsets.Type.ime());
                insetTop = bars.top;
                insetBottom = Math.max(bars.bottom, ime.bottom);
            } else {
                insetTop = insets.getSystemWindowInsetTop();
                insetBottom = insets.getSystemWindowInsetBottom();
            }
            v.setPadding(0, insetTop, 0, insetBottom);
            return insets;
        });
        setContentView(shell);
        applySystemBarAppearance();
        shell.requestApplyInsets();
    }

    View navItem(String name, int iconRes, boolean selected, Runnable onTap) {
        LinearLayout item = col();
        item.setGravity(Gravity.CENTER);
        item.setMinimumHeight(dp(50));
        pad(item, 8, 6);
        int fg = selected ? (dark ? MINT : MINT) : muted;
        int txtFg = selected ? (dark ? 0xfff2f6f9 : 0xffffffff) : muted;
        if (selected) {
            item.setBackground(rippleOf(
                new SpatialGlassDrawable(24, dark ? 0xc0293a4a : 0xff162c42, dark ? 0xb01a2632 : 0xff0f2030,
                    dark ? 0x55b8efdb : 0x44ffffff, 0x16ffffff, dark ? 0x26b8efdb : 0, true),
                0x26b8efdb));
        } else {
            item.setBackground(rippleOf(shape(Color.TRANSPARENT, 24), dark ? 0x20ffffff : 0x10000000));
        }
        attachSpringPress(item, selected);
        item.addView(icon(iconRes, 18, fg));
        gap(item, 3);
        TextView lbl = label(name, 11, txtFg, selected);
        lbl.setGravity(Gravity.CENTER);
        item.addView(lbl);
        item.setSelected(selected);
        item.setFocusable(true);
        item.setContentDescription(name + (selected ? ", selected" : ""));
        item.setOnClickListener(v -> onTap.run());
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, -2, 1f);
        lp.setMargins(dp(3), 0, dp(3), 0);
        nav.addView(item, lp);
        return item;
    }

    /** Morphing entrance transition for tab switches (respects reduced motion). */
    void animateBody() {
        if (reducedMotion()) {
            body.setAlpha(1f); body.setTranslationY(0f); body.setScaleX(1f); body.setScaleY(1f);
            return;
        }
        body.setAlpha(0.60f);
        body.setTranslationY(dp(10));
        body.setScaleX(0.985f);
        body.setScaleY(0.985f);
        body.animate().alpha(1f).translationY(0f).scaleX(1f).scaleY(1f)
            .setDuration(260).setInterpolator(new OvershootInterpolator(0.9f)).start();
    }
}
