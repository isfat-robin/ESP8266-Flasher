package com.esp8266flasher;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.graphics.drawable.StateListDrawable;
import android.util.TypedValue;
import android.view.View;
import android.widget.TextView;

/** Small helpers for building the programmatic Material-style UI. */
final class UiKit {
    private UiKit() {
    }

    static int dp(Context c, float value) {
        return Math.round(value * c.getResources().getDisplayMetrics().density);
    }

    static float dpf(Context c, float value) {
        return value * c.getResources().getDisplayMetrics().density;
    }

    static int pxToDp(Context c, float px) {
        return Math.round(px / c.getResources().getDisplayMetrics().density);
    }

    static GradientDrawable round(Context c, int fill, float radiusDp, int strokeColor, float strokeDp) {
        GradientDrawable g = new GradientDrawable();
        g.setShape(GradientDrawable.RECTANGLE);
        g.setColor(fill);
        g.setCornerRadius(dpf(c, radiusDp));
        if (strokeColor != 0 && strokeDp > 0) {
            g.setStroke(Math.max(1, dp(c, strokeDp)), strokeColor);
        }
        return g;
    }

    static GradientDrawable gradient(Context c, int[] colors, GradientDrawable.Orientation orientation,
                                     float radiusDp, int strokeColor, float strokeDp) {
        GradientDrawable g = new GradientDrawable(orientation, colors);
        g.setShape(GradientDrawable.RECTANGLE);
        g.setCornerRadius(dpf(c, radiusDp));
        if (strokeColor != 0 && strokeDp > 0) {
            g.setStroke(Math.max(1, dp(c, strokeDp)), strokeColor);
        }
        return g;
    }

    static Drawable ripple(Drawable content, int rippleColor) {
        return new RippleDrawable(ColorStateList.valueOf(rippleColor), content, null);
    }

    static Drawable pressedBackground(Context c, int fill, float radiusDp, int pressedFill, int rippleColor) {
        GradientDrawable normal = round(c, fill, radiusDp, 0, 0);
        StateListDrawable states = new StateListDrawable();
        states.addState(new int[]{android.R.attr.state_pressed}, round(c, pressedFill, radiusDp, 0, 0));
        states.addState(new int[]{}, normal);
        return new RippleDrawable(ColorStateList.valueOf(rippleColor), states, null);
    }

    static Drawable inputBackground(Context c, Palette p) {
        GradientDrawable normal = round(c, p.INPUT_BG, 11, p.BORDER, 1);
        GradientDrawable focused = round(c, p.INPUT_BG, 11, p.ACCENT, 1.5f);
        StateListDrawable states = new StateListDrawable();
        states.addState(new int[]{android.R.attr.state_focused}, focused);
        states.addState(new int[]{}, normal);
        return states;
    }

    static Typeface sans(int style) {
        return Typeface.create("sans-serif", style);
    }

    static Typeface medium() {
        return Typeface.create("sans-serif-medium", Typeface.NORMAL);
    }

    static Typeface bold() {
        return Typeface.create("sans-serif", Typeface.BOLD);
    }

    static Typeface black() {
        return Typeface.create("sans-serif-black", Typeface.NORMAL);
    }

    static Typeface mono() {
        return Typeface.MONOSPACE;
    }

    static TextView textView(Context c, CharSequence text, float sizeSp, int color, Typeface tf) {
        TextView v = new TextView(c);
        v.setText(text);
        v.setTextSize(TypedValue.COMPLEX_UNIT_SP, sizeSp);
        v.setTextColor(color);
        v.setTypeface(tf);
        v.setIncludeFontPadding(false);
        return v;
    }

    static TextView clickableText(Context c, CharSequence text, float sizeSp, int color, Typeface tf,
                                  int fill, float radiusDp, int pressedFill, int rippleColor) {
        TextView v = textView(c, text, sizeSp, color, tf);
        v.setGravity(android.view.Gravity.CENTER);
        v.setClickable(true);
        v.setFocusable(true);
        v.setBackground(pressedBackground(c, fill, radiusDp, pressedFill, rippleColor));
        return v;
    }

    static View spacer(Context c, int heightDp) {
        View v = new View(c);
        v.setLayoutParams(new android.widget.LinearLayout.LayoutParams(1, dp(c, heightDp)));
        return v;
    }

    static int blend(int color1, int color2, float ratio) {
        float inv = 1f - ratio;
        int a = Math.round(android.graphics.Color.alpha(color1) * inv + android.graphics.Color.alpha(color2) * ratio);
        int r = Math.round(android.graphics.Color.red(color1) * inv + android.graphics.Color.red(color2) * ratio);
        int g = Math.round(android.graphics.Color.green(color1) * inv + android.graphics.Color.green(color2) * ratio);
        int b = Math.round(android.graphics.Color.blue(color1) * inv + android.graphics.Color.blue(color2) * ratio);
        return android.graphics.Color.argb(a, r, g, b);
    }
}
