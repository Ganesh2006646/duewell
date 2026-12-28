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
import android.widget.*;
import java.math.BigDecimal;
import java.text.NumberFormat;
import java.util.Locale;

/**
 * Unslopped Duewell design system (Graphite dark & Warm Paper light neutral ramps,
 * single mint accent, 4dp spacing rhythm, nested radii, hairline borders, quiet chrome,
 * Open UI dialog semantics, WindowInsets edge-to-edge, reduced-motion support).
 * Follows unslop by Damir Sokolovsky (@heydamir), CC BY 4.0.
 */
abstract class Ui extends Activity {
    static final int NAVY = 0xff142940, MINT = 0xffb8efdb, IVORY = 0xfff7f4ee, CORAL = 0xffd96b52, EMBER = 0xffd96b52;
    int bg, panel, surfaceAlt, ink, secondary, muted, accent, warning, edge, edgeBright, navBg;
    int insetTop, insetBottom;
    boolean dark = true;
    FrameLayout shell;
    LinearLayout root, body, nav;
    ScrollView scroll;
    String tab = "Dashboard";
    SharedPreferences prefs;

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        prefs = getSharedPreferences("duewell", MODE_PRIVATE);
        dark = prefs.getBoolean("dark", true);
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
            // Graphite neutral ramp (unslop tokens.md) — zero hue-tinted surfaces, zero glows
            bg = 0xff111214;
            panel = 0xff18191c;
            surfaceAlt = 0xff222428;
            ink = 0xffededed;
            secondary = 0xffa6a8ad;
            muted = 0xff858890;
            accent = MINT;
            warning = 0xffe06c58;
            edge = 0x17ffffff;        // ~9% hairline
            edgeBright = 0x26ffffff;  // ~15% modal rim
            navBg = 0xff16171a;
        } else {
            // Warm Paper neutral ramp (matches Duewell's warm ivory identity)
            bg = IVORY;
            panel = 0xfffdfbf7;
            surfaceAlt = 0xffefe9df;
            ink = 0xff17212b;
            secondary = 0xff4c5560;
            muted = 0xff6b727a;
            accent = 0xff145946;
            warning = 0xffb33a2c;
            edge = 0x1817212b;
            edgeBright = 0x2917212b;
            navBg = 0xfffdfbf7;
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

    GradientDrawable cardBg(int radius) {
        return outline(panel, edge, radius);
    }

    RippleDrawable rippleOf(Drawable content, int rippleColor) {
        return new RippleDrawable(ColorStateList.valueOf(rippleColor), content, null);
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
        f.setBackground(outline(bgColor, edge, 8));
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
        v.setLineSpacing(dp(2), 1.05f);
        return v;
    }

    TextView monoLabel(String s, int size, int color, boolean medium) {
        TextView v = label(s, size, color, medium);
        v.setFontFeatureSettings("tnum");
        return v;
    }

    /** Quiet sentence-case status tag — no uppercase wide-tracking glowing pills. */
    TextView tag(String text, int textColor, int bgColor) {
        TextView b = label(text, 11, textColor, true);
        b.setSingleLine(true);
        pad(b, 8, 4);
        b.setBackground(outline(bgColor, edge, 6));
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
        int fill = primary ? (dark ? 0xffededed : NAVY) : surfaceAlt;
        int textColor = primary ? (dark ? 0xff111214 : 0xffffffff) : ink;
        TextView b = label(text, 14, textColor, true);
        b.setGravity(Gravity.CENTER);
        b.setMinHeight(dp(44));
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
            ? rippleOf(shape(fill, 10), dark ? 0x22000000 : 0x33ffffff)
            : rippleOf(outline(fill, edge, 10), dark ? 0x1effffff : 0x12000000);
        b.setBackground(bgDraw);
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

    /** Accent-filled button reserved for the ONE standout action in a view (e.g., Send WhatsApp / Add loan). */
    TextView accentButton(String text, int iconRes, Runnable action) {
        int fill = dark ? MINT : 0xff145946;
        int textColor = dark ? 0xff0d1814 : 0xffffffff;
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
                b.setCompoundDrawables(dr, null, null, null);
                b.setCompoundDrawablePadding(dp(8));
            }
        }
        b.setBackground(rippleOf(shape(fill, 10), 0x28000000));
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
        c.setBackground(cardBg(16));
        parent.addView(c);
        gap(parent, 12);
        return c;
    }

    void makeClickable(LinearLayout c, Runnable onClick) {
        c.setBackground(rippleOf(cardBg(16), dark ? 0x1affffff : 0x10000000));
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
        e.setBackground(outline(surfaceAlt, edge, 10));
        pad(e, 12, 12);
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

    /** Clean modal sheet on neutral ramp with nested radius (20 outer, 10 controls). */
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
            box.setBackground(outline(panel, edgeBright, 20));
            pad(box, 20, 16, 20, 16);

            LinearLayout head = row();
            spread(head, label(heading, 18, ink, true));
            hgap(head, 8);
            FrameLayout closeBtn = iconBox(R.drawable.ic_close, 44, 16, secondary, surfaceAlt);
            closeBtn.setMinimumWidth(dp(48));
            closeBtn.setMinimumHeight(dp(48));
            closeBtn.setBackground(rippleOf(outline(surfaceAlt, edge, 10), dark ? 0x22ffffff : 0x12000000));
            closeBtn.setContentDescription("Close");
            closeBtn.setFocusable(true);
            closeBtn.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_YES);
            closeBtn.setOnClickListener(v -> dlg.dismiss());
            closeBtn.setAccessibilityDelegate(new View.AccessibilityDelegate() {
                @Override public void onInitializeAccessibilityNodeInfo(View host, android.view.accessibility.AccessibilityNodeInfo info) {
                    super.onInitializeAccessibilityNodeInfo(host, info);
                    info.setClassName(Button.class.getName());
                }
            });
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
            pad(wrapper, 16, 16);
            wrapper.addView(box, new FrameLayout.LayoutParams(-1, -2, Gravity.CENTER));
            wrapper.setOnClickListener(v -> dlg.dismiss());
            box.setOnClickListener(v -> {});

            dlg.setContentView(wrapper);
            Window w = dlg.getWindow();
            if (w != null) {
                w.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
                w.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                w.setDimAmount(dark ? 0.68f : 0.42f);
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
                footer.setVisibility(View.VISIBLE);
                footer.setPadding(0, dp(16), 0, 0);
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
        shell.setBackgroundColor(bg);

        root = col();
        scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.setClipToPadding(false);
        body = col();
        pad(body, 20, 16, 20, 24);
        scroll.addView(body);
        root.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1f));

        // Clean hairline-separated bottom bar (4dp grid, quiet chrome, zero bloat)
        LinearLayout navShell = col();
        divider(navShell);
        navShell.setBackgroundColor(navBg);
        nav = row();
        pad(nav, 12, 8);
        navShell.addView(nav);
        root.addView(navShell);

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
        item.setMinimumHeight(dp(48));
        pad(item, 8, 6);
        int fg = selected ? accent : muted;
        int txtFg = selected ? ink : muted;
        if (selected) {
            item.setBackground(rippleOf(outline(surfaceAlt, edge, 10), dark ? 0x1effffff : 0x10000000));
        } else {
            item.setBackground(rippleOf(shape(Color.TRANSPARENT, 10), dark ? 0x18ffffff : 0x0d000000));
        }
        item.addView(icon(iconRes, 18, fg));
        gap(item, 4);
        TextView lbl = label(name, 11, txtFg, selected);
        lbl.setGravity(Gravity.CENTER);
        item.addView(lbl);
        item.setSelected(selected);
        item.setFocusable(true);
        item.setContentDescription(name + (selected ? ", selected" : ""));
        item.setOnClickListener(v -> onTap.run());
        item.setAccessibilityDelegate(new View.AccessibilityDelegate() {
            @Override public void onInitializeAccessibilityNodeInfo(View host, android.view.accessibility.AccessibilityNodeInfo info) {
                super.onInitializeAccessibilityNodeInfo(host, info);
                info.setClassName(Button.class.getName());
                info.setSelected(selected);
            }
        });
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, -2, 1f);
        lp.setMargins(dp(4), 0, dp(4), 0);
        nav.addView(item, lp);
        return item;
    }

    void animateBody() {
        if (reducedMotion()) {
            body.setAlpha(1f);
            body.setTranslationY(0f);
            return;
        }
        body.setAlpha(0.76f);
        body.setTranslationY(dp(6));
        body.animate().alpha(1f).translationY(0f).setDuration(180).setInterpolator(new DecelerateInterpolator()).start();
    }
}
