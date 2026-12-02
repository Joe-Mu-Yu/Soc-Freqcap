package com.mess1on.socfreqcap;

import android.app.Activity;
import android.app.Dialog;
import android.content.Context;
import android.graphics.Color;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.LayerDrawable;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;

/**
 * 原生侧的「液态玻璃」组件。
 *
 * WebUI 的风格是同一色系里靠阴影塑形：卡片和背景同色、18px 圆角、
 * 左上受光（白高光）、右下投影（冷灰）。原生 elevation 只会给一圈暗影，
 * 所以这里用「上浅下深的极窄渐变 + 1px 白色描边 + elevation」去凑那份质感；
 * 不放真模糊——RenderEffect 要 API 31，minSdk 21 的机器上会退化成死板色块。
 *
 * 所有尺寸按 dp，字号按 sp，跟 WebUI 的视觉密度对齐（正文 13~15sp、标题 17~19sp）。
 */
public final class Glass {

    public static final int BG = 0xFFE9EDF3;
    public static final int CARD_TOP = 0xFFF5F8FC;
    public static final int CARD_BOT = 0xFFE2E8F1;
    public static final int FG = 0xFF39414F;
    public static final int MUT = 0xFF5D6879;
    public static final int ACC = 0xFF3F5F96;
    public static final int OK = 0xFF1F7355;
    public static final int WARN = 0xFF8A5C14;
    public static final int ERR = 0xFF9C3B36;
    public static final int HAIR = 0x33C4CBD7;

    private Glass() {
    }

    public static int dp(Context c, float v) {
        return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v,
                c.getResources().getDisplayMetrics());
    }

    /** 卡片底：竖向极窄渐变 + 白色高光边，圆角按 dp。 */
    public static Drawable panel(Context c, float radiusDp) {
        GradientDrawable base = new GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM, new int[]{CARD_TOP, CARD_BOT});
        base.setCornerRadius(dp(c, radiusDp));
        base.setStroke(Math.max(1, dp(c, 0.7f)), 0x99FFFFFF);

        // 外面再套一层几乎透明的白，制造"玻璃边缘反光"
        GradientDrawable edge = new GradientDrawable();
        edge.setCornerRadius(dp(c, radiusDp));
        edge.setColor(Color.TRANSPARENT);
        edge.setStroke(Math.max(1, dp(c, 0.7f)), 0x40FFFFFF);

        LayerDrawable layer = new LayerDrawable(new Drawable[]{base, edge});
        layer.setLayerInset(1, dp(c, 0.7f), dp(c, 0.7f), dp(c, 0.7f), dp(c, 0.7f));
        return layer;
    }

    /** 圆形玻璃按钮的底（图标按钮、菜单左侧的字形圆片）。 */
    public static Drawable circle(Context c) {
        GradientDrawable g = new GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM, new int[]{0xFFF7FAFE, 0xFFE0E7F0});
        g.setShape(GradientDrawable.OVAL);
        g.setStroke(Math.max(1, dp(c, 0.7f)), 0x99FFFFFF);
        return g;
    }

    /** 胶囊按钮：primary 是主色实心，否则是玻璃底。 */
    public static Drawable pill(Context c, boolean primary) {
        GradientDrawable g;
        if (primary) {
            // 主色对齐 WebUI 的品牌蓝（#2563eb / 按下 #1d4ed8），
            // 之前用的 #3f5f96 偏灰，放在玻璃卡片上像"系统蓝"。
            g = new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                    new int[]{0xFF2F6BF0, 0xFF2563EB});
            g.setStroke(Math.max(1, dp(c, 0.7f)), 0x33FFFFFF);
        } else {
            g = new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                    new int[]{0xFFF4F7FB, 0xFFE3E9F2});
            g.setStroke(Math.max(1, dp(c, 0.7f)), 0x77FFFFFF);
        }
        g.setCornerRadius(dp(c, 14));
        return g;
    }

    /** 面板卡片：圆角 + 高光边 + 阴影，带内边距。 */
    public static LinearLayout card(Activity a) {
        LinearLayout box = new LinearLayout(a);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setBackground(panel(a, 18));
        box.setElevation(dp(a, 6));
        return box;
    }

    /** 顶部条上的圆形图标按钮。 */
    public static TextView iconButton(Activity a, String glyph, View.OnClickListener l) {
        TextView b = new TextView(a);
        b.setText(glyph);
        b.setTextSize(17);
        b.setTextColor(ACC);
        b.setGravity(Gravity.CENTER);
        b.setBackground(circle(a));
        b.setElevation(dp(a, 3));
        int s = dp(a, 36);
        b.setLayoutParams(new LinearLayout.LayoutParams(s, s));
        b.setClickable(true);
        b.setOnClickListener(l);
        return b;
    }

    /** 一行菜单项：左边字形圆片，右边标签。 */
    public static View sheetRow(Activity a, String glyph, String label,
                               boolean danger, View.OnClickListener l) {
        LinearLayout row = new LinearLayout(a);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(a, 14), dp(a, 10), dp(a, 14), dp(a, 10));
        row.setBackgroundColor(Color.TRANSPARENT);
        row.setClickable(true);
        row.setOnClickListener(l);

        TextView g = new TextView(a);
        g.setText(glyph);
        g.setTextSize(15);
        g.setTextColor(danger ? ERR : ACC);
        g.setGravity(Gravity.CENTER);
        g.setBackground(circle(a));
        int s = dp(a, 32);
        g.setLayoutParams(new LinearLayout.LayoutParams(s, s));
        LinearLayout.LayoutParams gp = new LinearLayout.LayoutParams(s, s);
        gp.rightMargin = dp(a, 12);
        row.addView(g, gp);

        TextView t = new TextView(a);
        t.setText(label);
        t.setTextSize(15);
        t.setTextColor(danger ? ERR : FG);
        row.addView(t, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        return row;
    }

    /** 细分隔线（只在菜单项之间用）。 */
    public static View hairline(Activity a) {
        View v = new View(a);
        v.setBackgroundColor(HAIR);
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, dp(a, 0.7f)));
        p.leftMargin = dp(a, 58);
        v.setLayoutParams(p);
        return v;
    }

    public static final class Item {
        public final String glyph;
        public final String label;
        public final boolean danger;
        public final Runnable run;

        public Item(String glyph, String label, boolean danger, Runnable run) {
            this.glyph = glyph;
            this.label = label;
            this.danger = danger;
            this.run = run;
        }
    }

    /** 底部玻璃面板菜单。 */
    public static void sheet(final Activity a, String title, List<Item> items) {
        final Dialog d = new Dialog(a);
        d.requestWindowFeature(Window.FEATURE_NO_TITLE);

        LinearLayout card = card(a);
        card.setPadding(0, dp(a, 8), 0, dp(a, 8));

        // 拖拽把手：纯装饰，但一眼就能看出这是"面板"而不是对话框
        View handle = new View(a);
        GradientDrawable hg = new GradientDrawable();
        hg.setColor(0xFFC4CBD7);
        hg.setCornerRadius(dp(a, 2));
        handle.setBackground(hg);
        LinearLayout.LayoutParams hp = new LinearLayout.LayoutParams(dp(a, 36), dp(a, 4));
        hp.gravity = Gravity.CENTER_HORIZONTAL;
        hp.topMargin = dp(a, 4);
        hp.bottomMargin = dp(a, 8);
        card.addView(handle, hp);

        if (title != null && title.length() > 0) {
            TextView t = new TextView(a);
            t.setText(title);
            t.setTextSize(12);
            t.setTextColor(MUT);
            t.setPadding(dp(a, 18), dp(a, 4), dp(a, 18), dp(a, 6));
            card.addView(t);
        }

        for (int i = 0; i < items.size(); i++) {
            final Item it = items.get(i);
            card.addView(sheetRow(a, it.glyph, it.label, it.danger, new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    d.dismiss();
                    if (it.run != null) it.run.run();
                }
            }));
            if (i < items.size() - 1) card.addView(hairline(a));
        }

        d.setContentView(card);
        Window w = d.getWindow();
        if (w != null) {
            w.setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(Color.TRANSPARENT));
            w.setGravity(Gravity.BOTTOM);
            w.setDimAmount(0.18f);
            w.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
            w.setWindowAnimations(R.style.SheetAnim);
            WindowManager.LayoutParams lp = w.getAttributes();
            lp.width = WindowManager.LayoutParams.MATCH_PARENT;
            lp.height = WindowManager.LayoutParams.WRAP_CONTENT;
            w.setAttributes(lp);
        }
        d.show();
        if (w != null) {
            // 左右各留 10dp，底部留一点，别贴着导航条
            w.setLayout(WindowManager.LayoutParams.MATCH_PARENT,
                    WindowManager.LayoutParams.WRAP_CONTENT);
            View decor = w.getDecorView();
            decor.setPadding(dp(a, 10), 0, dp(a, 10), dp(a, 10));
        }
    }

    public static final class Btn {
        public final String text;
        public final boolean primary;
        public final boolean danger;
        public final Runnable run;

        public Btn(String text, boolean primary, boolean danger, Runnable run) {
            this.text = text;
            this.primary = primary;
            this.danger = danger;
            this.run = run;
        }
    }

    /** 玻璃卡片对话框。按钮竖着排，主操作在上——手机上比横排更好点。 */
    public static void dialog(final Activity a, String title, String msg,
                              final List<Btn> buttons) {
        final Dialog d = new Dialog(a);
        d.requestWindowFeature(Window.FEATURE_NO_TITLE);

        LinearLayout card = card(a);
        card.setPadding(dp(a, 20), dp(a, 18), dp(a, 20), dp(a, 16));

        TextView t = new TextView(a);
        t.setText(title);
        t.setTextSize(17);
        t.setTextColor(FG);
        t.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        card.addView(t);

        if (msg != null && msg.length() > 0) {
            TextView m = new TextView(a);
            m.setText(msg);
            m.setTextSize(13);
            m.setTextColor(MUT);
            m.setLineSpacing(dp(a, 3), 1f);
            LinearLayout.LayoutParams mp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            mp.topMargin = dp(a, 10);
            card.addView(m, mp);
        }

        for (int i = 0; i < buttons.size(); i++) {
            final Btn b = buttons.get(i);
            TextView btn = new TextView(a);
            btn.setText(b.text);
            btn.setTextSize(14);
            btn.setGravity(Gravity.CENTER);
            btn.setPadding(0, dp(a, 12), 0, dp(a, 12));
            btn.setBackground(pill(a, b.primary));
            btn.setTextColor(b.primary ? 0xFFF3F6FA : (b.danger ? ERR : ACC));
            if (!b.primary && !b.danger) btn.setTextColor(MUT);
            btn.setClickable(true);
            LinearLayout.LayoutParams bp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            bp.topMargin = dp(a, 10);
            btn.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    d.dismiss();
                    if (b.run != null) b.run.run();
                }
            });
            card.addView(btn, bp);
        }

        d.setContentView(card);
        Window w = d.getWindow();
        if (w != null) {
            w.setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(Color.TRANSPARENT));
            w.setDimAmount(0.24f);
            w.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
            w.setWindowAnimations(R.style.CardAnim);
            WindowManager.LayoutParams lp = w.getAttributes();
            lp.width = (int) (a.getResources().getDisplayMetrics().widthPixels * 0.88f);
            lp.height = WindowManager.LayoutParams.WRAP_CONTENT;
            w.setAttributes(lp);
        }
        d.show();
        if (w != null) {
            w.setLayout((int) (a.getResources().getDisplayMetrics().widthPixels * 0.88f),
                    WindowManager.LayoutParams.WRAP_CONTENT);
        }
    }

    /** 只是展示一段长文本（日志）。 */
    public static void textPanel(Activity a, String title, String text) {
        Dialog d = new Dialog(a);
        d.requestWindowFeature(Window.FEATURE_NO_TITLE);

        LinearLayout card = card(a);
        card.setPadding(dp(a, 18), dp(a, 16), dp(a, 18), dp(a, 12));

        TextView t = new TextView(a);
        t.setText(title);
        t.setTextSize(17);
        t.setTextColor(FG);
        t.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        card.addView(t);

        TextView body = new TextView(a);
        body.setText(text);
        body.setTextSize(10);
        body.setTextColor(FG);
        body.setTypeface(android.graphics.Typeface.MONOSPACE);
        body.setLineSpacing(dp(a, 2), 1f);
        ScrollView sv = new ScrollView(a);
        sv.addView(body);
        LinearLayout.LayoutParams sp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f);
        sp.topMargin = dp(a, 10);
        card.addView(sv, sp);

        final Dialog fd = d;
        TextView close = new TextView(a);
        close.setText("关闭");
        close.setTextSize(14);
        close.setGravity(Gravity.CENTER);
        close.setPadding(0, dp(a, 11), 0, dp(a, 11));
        close.setBackground(pill(a, false));
        close.setTextColor(MUT);
        close.setClickable(true);
        close.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                fd.dismiss();
            }
        });
        LinearLayout.LayoutParams cp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        cp.topMargin = dp(a, 12);
        card.addView(close, cp);

        d.setContentView(card);
        Window w = d.getWindow();
        if (w != null) {
            w.setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(Color.TRANSPARENT));
            w.setDimAmount(0.24f);
            w.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
            w.setWindowAnimations(R.style.CardAnim);
        }
        d.show();
        if (w != null) {
            int h = (int) (a.getResources().getDisplayMetrics().heightPixels * 0.72f);
            w.setLayout((int) (a.getResources().getDisplayMetrics().widthPixels * 0.9f), h);
        }
    }

    public static List<Item> items(Item... arr) {
        List<Item> l = new ArrayList<Item>();
        for (Item i : arr) l.add(i);
        return l;
    }

    public static List<Btn> btns(Btn... arr) {
        List<Btn> l = new ArrayList<Btn>();
        for (Btn b : arr) l.add(b);
        return l;
    }
}
