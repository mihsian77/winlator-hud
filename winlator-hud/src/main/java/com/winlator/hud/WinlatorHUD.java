/*
 * WinlatorHUD v5.0（设计稿 v2：G2 / H2 / E2）
 *
 * 四种形态：掌机仪表 / 微光胶囊 / 边缘轨 / 诊断台
 * 三套内置主题：G2 曜石脉冲 / H2 素笺排印 / E2 冷银航电
 * 交互：单击 HUD 本体循环切换形态；长按锁定/解锁（解锁时可拖动）；
 *       边缘轨拖到内容区左缘吸附折叠，折叠后单击先展开。
 * 口径：锚定游戏内容区（GLRenderer 视口矩形），不贴物理屏边；
 *       静止帧（>1.5s 无新帧）FPS/帧时间显示 --；1% Low 需 >=120 帧、0.1% Low 需 >=900 帧，否则 --；
 *       CPU 负载标注口径（整机 / 在线核≈ / 进程 / 频率比≈）；充电时只显示充电状态，不显示功耗；
 *       缺项整行隐藏并重排，诊断台底部显示数据源口径与不可用项。
 */
package com.winlator.hud;

import android.app.Activity;
import android.app.ActivityManager;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.DashPathEffect;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.os.BatteryManager;
import android.os.Build;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.PowerManager;
import android.os.SystemClock;
import android.util.DisplayMetrics;
import android.util.TypedValue;
import android.view.Display;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.FrameLayout;


import java.io.BufferedReader;
import java.io.File;
import java.io.FileFilter;
import java.io.FileReader;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.lang.reflect.Method;
import java.util.List;
import java.util.Locale;

public final class WinlatorHUD {

    public static final int FORM_HANDHELD = 0;
    public static final int FORM_CAPSULE = 1;
    public static final int FORM_RAIL = 2;
    public static final int FORM_DIAGNOSTIC = 3;

    public static final int THEME_OBSIDIAN = 0; // G2
    public static final int THEME_LEDGER = 1;   // H2
    public static final int THEME_AVIONICS = 2; // E2

    private static final String PREFS = "winlator_hud_v5";
    private static final String KEY_THEME = "theme";
    private static final String KEY_FORM = "form";
    private static final String KEY_LOCKED = "locked";
    private static final String KEY_POS_USER = "pos_user";
    private static final String KEY_POS_X = "pos_x";
    private static final String KEY_POS_Y = "pos_y";

    private static volatile String sEngine = "";
    private static volatile String sResolution = "";
    private static volatile String sWine = "";
    private static volatile int sTargetPid = -1;

    private static Activity sActivity;
    private static SharedPreferences sPrefs;
    private static HUDView sView;
    private static HandlerThread sThread;
    private static Handler sHandler;
    private static volatile boolean sRunning;
    private static volatile View sContentView;
    private static volatile VisibilityGate sGate;
    private static volatile int sTheme = THEME_OBSIDIAN;
    private static volatile int sPendingForm = FORM_HANDHELD;
    private static final FrameClock sFrames = new FrameClock();

    public interface VisibilityGate { boolean shouldHide(); }

    private WinlatorHUD() { }

    // ==================== 公共 API ====================

    public static boolean isRunning() { return sRunning; }

    public static boolean init(Activity activity) {
        if (sRunning) return false;
        sActivity = activity;
        sPrefs = activity.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        sTheme = clampTheme(sPrefs.getInt(KEY_THEME, THEME_OBSIDIAN));
        sPendingForm = clampForm(sPrefs.getInt(KEY_FORM, FORM_HANDHELD));
        sFrames.reset();

        sView = new HUDView(activity);
        sView.restorePrefs();
        FrameLayout decor = (FrameLayout) activity.getWindow().getDecorView();
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT);
        lp.gravity = Gravity.TOP | Gravity.START;
        decor.addView(sView, lp);

        sThread = new HandlerThread("WinlatorHUD");
        sThread.start();
        sHandler = new Handler(sThread.getLooper());
        sRunning = true;

        final HUDView v = sView;
        v.post(new Runnable() {
            @Override public void run() { if (sRunning && sView == v) v.onAttached(); }
        });
        sHandler.post(sSampleLoop);
        return true;
    }

    public static void release() {
        if (!sRunning && sView == null && sThread == null) return;
        sRunning = false;
        if (sView != null) sView.savePrefs();
        if (sHandler != null) { sHandler.removeCallbacks(sSampleLoop); sHandler = null; }
        if (sThread != null) { sThread.quitSafely(); sThread = null; }
        HUDView v = sView;
        sView = null;
        if (v != null && v.getParent() != null) {
            try { ((ViewGroup) v.getParent()).removeView(v); } catch (Throwable ignored) { }
        }
        sActivity = null;
        sPrefs = null;
        sContentView = null;
        sGate = null;
        sFrames.reset();
    }

    public static void setGameInfo(String engine, String resolution, String wineVersion) {
        sEngine = engine != null ? engine : "";
        sResolution = resolution != null ? resolution : "";
        sWine = wineVersion != null ? wineVersion : "";
    }

    /** 游戏内容视图（XServerView），用于锚定实际渲染视口而不是物理屏边 */
    public static void setContentView(View v) { sContentView = v; }

    /** 抽屉等覆盖层打开时隐藏 HUD，避免压住抽屉头部 */
    public static void setVisibilityGate(VisibilityGate gate) { sGate = gate; }

    public static void setTargetPid(int pid) { sTargetPid = pid; }

    public static void recordFrame() {
        if (sRunning) sFrames.onFrame();
    }

    public static void setFormPreset(int form) {
        int f = clampForm(form);
        sPendingForm = f;
        HUDView v = sView;
        if (v != null) v.setForm(f, true);
    }

    public static int getForm() {
        HUDView v = sView;
        return v != null ? v.form : sPendingForm;
    }

    public static void setTheme(int theme) {
        int t = clampTheme(theme);
        sTheme = t;
        SharedPreferences sp = sPrefs;
        if (sp != null) sp.edit().putInt(KEY_THEME, t).apply();
        HUDView v = sView;
        if (v != null) v.invalidate();
    }

    public static int getTheme() { return sTheme; }

    /** 兼容旧调用：锁定开关以外的自由拖动由长按锁定控制，movable=false 表示仅锁定 */
    public static void setHudMovable(boolean movable) {
        HUDView v = sView;
        if (v != null) { v.locked = !movable; v.invalidate(); }
    }

    private static int clampForm(int f) { return f < 0 || f > 3 ? FORM_HANDHELD : f; }
    private static int clampTheme(int t) { return t < 0 || t > 2 ? THEME_OBSIDIAN : t; }

    private static final Runnable sSampleLoop = new Runnable() {
        @Override public void run() {
            if (!sRunning) return;
            final HUDView v = sView;
            final Metrics m = v != null ? v.metrics : null;
            if (v == null || m == null) return;
            try { m.sample(); } catch (Throwable ignored) { }
            final FrameStats fs = sFrames.snapshot(m.budgetMs());
            v.post(new Runnable() {
                @Override public void run() {
                    if (sRunning && sView == v) v.onSample(m, fs);
                }
            });
            Handler h = sHandler;
            if (h != null && sRunning) h.postDelayed(this, 500);
        }
    };

    // ==================== 主题令牌 ====================

    private static final int STYLE_GLASS = 0;
    private static final int STYLE_PAPER = 1;
    private static final int STYLE_METAL = 2;

    private static final class Theme {
        int style;
        int bgTop, bgBot, border, hi, accent, data, text, dim, faint, warn, sealBg, sealFg, grid;
        float radiusDp;
    }

    private static Theme themeFor(int id) {
        Theme t = new Theme();
        if (id == THEME_LEDGER) {
            t.style = STYLE_PAPER;
            t.bgTop = 0xFFF1EBDD; t.bgBot = 0xFFF1EBDD;
            t.border = 0xFFCFC5B0; t.hi = 0x00000000;
            t.accent = 0xFFB23A26; t.sealBg = 0xFFB23A26; t.sealFg = 0xFFF8EFE4;
            t.data = 0xFF1B1813; t.text = 0xFF1B1813; t.dim = 0xFF6E6558; t.faint = 0xFFB9AE98;
            t.warn = 0xFFB23A26; t.grid = 0xFFDCD2BE;
            t.radiusDp = 2f;
        } else if (id == THEME_AVIONICS) {
            t.style = STYLE_METAL;
            t.bgTop = 0xF01A1F28; t.bgBot = 0xF60D1118;
            t.border = 0xFF586474; t.hi = 0x1FFFFFFF;
            t.accent = 0xFFE6A45C; t.sealBg = 0xFFE6A45C; t.sealFg = 0xFF0D1118;
            t.data = 0xFF8BD4EF; t.text = 0xFFE9EEF4; t.dim = 0xFF8695A6; t.faint = 0xFF3A4757;
            t.warn = 0xFFE6A45C; t.grid = 0xFF1F2935;
            t.radiusDp = 2f;
        } else {
            t.style = STYLE_GLASS;
            t.bgTop = 0xEA161A21; t.bgBot = 0xF40A0C11;
            t.border = 0xA0666158; t.hi = 0x24FFFFFF;
            t.accent = 0xFFE8A35C; t.sealBg = 0xFFE8A35C; t.sealFg = 0xFF0A0C11;
            t.data = 0xFF86D9F7; t.text = 0xFFF2EFE8; t.dim = 0xFF8E8D87; t.faint = 0xFF5F646C;
            t.warn = 0xFFE8A35C; t.grid = 0xFF1B2027;
            t.radiusDp = 8f;
        }
        return t;
    }

    private static final class Row {
        String label, value; int bar; boolean warn, cjk;
        Row(String label, String value, int bar, boolean warn) {
            this.label = label; this.value = value; this.bar = bar; this.warn = warn;
            this.cjk = hasCjk(value);
        }
    }

    private static boolean hasCjk(String s) {
        if (s == null) return false;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c >= 0x2E80 && c <= 0x9FFF) return true;
        }
        return false;
    }

    private static final class HUDView extends View {
        private final float dens;
        private final int touchSlop;
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint bgp = new Paint();
        private final Paint lockBg = new Paint();
        private final Typeface tfMono, tfMonoBold, tfCjk, tfCjkBold;

        private int form = FORM_HANDHELD;
        private boolean locked = false;
        private boolean movable = true;
        private boolean railCollapsed = false;
        private float posX, posY;
        private boolean posFromUser = false, posInit = false;
        private final Rect contentRect = new Rect();
        private boolean contentRectValid = false;
        private int refreshHz = 60;

        private final Metrics metrics;
        private FrameStats stats = FrameStats.empty();
        private long lockFlashUntil = 0;
        private boolean lockFlashLocked = false;

        // 手势
        private float downRawX, downRawY, dragStartX, dragStartY;
        private long downTime;
        private boolean dragging = false;

        HUDView(Context ctx) {
            super(ctx);
            dens = getResources().getDisplayMetrics().density;
            ViewConfiguration vc = ViewConfiguration.get(ctx);
            touchSlop = Math.max(8, (int) (vc.getScaledTouchSlop() * 0.8f));
            Typeface mono = null;
            try { mono = Typeface.createFromFile("/system/fonts/DroidSansMono.ttf"); } catch (Throwable ignored) { }
            if (mono == null) mono = Typeface.MONOSPACE;
            tfMono = Typeface.create(mono, Typeface.NORMAL);
            tfMonoBold = Typeface.create(mono, Typeface.BOLD);
            Typeface cjk = null;
            try { cjk = Typeface.createFromFile("/system/fonts/NotoSansCJK-Regular.ttc"); } catch (Throwable ignored) { }
            if (cjk == null) cjk = Typeface.SANS_SERIF;
            tfCjk = cjk;
            tfCjkBold = Typeface.create(cjk, Typeface.BOLD);
            p.setSubpixelText(true);
            try { p.setFontFeatureSettings("tnum"); } catch (Throwable ignored) { }
            p.setStrokeCap(Paint.Cap.BUTT);
            setBackgroundColor(Color.TRANSPARENT);
            setClickable(true);
            metrics = new Metrics(ctx);
            refreshHz = metrics.refreshHz;
        }

        private float dp(float v) { return v * dens; }
        private float sp(float v) { return TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, v, getResources().getDisplayMetrics()); }
        private float clampf(float v, float lo, float hi) { return Math.max(lo, Math.min(hi, v)); }

        private void restorePrefs() {
            SharedPreferences sp = sPrefs;
            if (sp == null) return;
            try {
                locked = sp.getBoolean(KEY_LOCKED, false);
                if (sp.getBoolean(KEY_POS_USER, false)) {
                    posX = sp.getFloat(KEY_POS_X, 0f);
                    posY = sp.getFloat(KEY_POS_Y, 0f);
                    posFromUser = true;
                    posInit = true;
                }
            } catch (Throwable ignored) { }
        }

        private void savePrefs() {
            SharedPreferences sp = sPrefs;
            if (sp == null) return;
            sp.edit().putBoolean(KEY_LOCKED, locked)
                    .putInt(KEY_FORM, form)
                    .putBoolean(KEY_POS_USER, posFromUser)
                    .putFloat(KEY_POS_X, posX)
                    .putFloat(KEY_POS_Y, posY)
                    .apply();
        }

        void onAttached() {
            updateRefresh();
            boolean changed = computeContentRect();
            setForm(sPendingForm, true);
            if (changed) posInit = false;
            post(new Runnable() { @Override public void run() { ensurePlaced(); } });
        }

        private void updateRefresh() {
            try {
                Display d = null;
                if (Build.VERSION.SDK_INT >= 30) d = getDisplay();
                if (d == null && sActivity != null) {
                    WindowManager wm = (WindowManager) sActivity.getSystemService(Context.WINDOW_SERVICE);
                    if (wm != null) d = wm.getDefaultDisplay();
                }
                if (d != null) {
                    float r = d.getRefreshRate();
                    if (r >= 30f && r <= 240f) refreshHz = Math.round(r);
                }
            } catch (Throwable ignored) { }
        }

        /** 计算游戏内容区在 decor 坐标系里的矩形；返回是否发生变化 */
        private boolean computeContentRect() {
            View cv = sContentView;
            if (cv == null || cv.getWidth() <= 0 || cv.getHeight() <= 0) return false;
            Rect local = new Rect();
            // 宿主若提供 getRenderer()+getContentRect(Rect)（winlator-pulse 等）则用视口矩形；
            // 用反射调用，保持库本身不依赖任何 Winlator 类，源码集成到其他 fork 也能编译。
            try {
                Method getRenderer = cv.getClass().getMethod("getRenderer");
                Object renderer = getRenderer.invoke(cv);
                if (renderer != null) {
                    Method getRect = renderer.getClass().getMethod("getContentRect", Rect.class);
                    getRect.invoke(renderer, local);
                }
            } catch (Throwable ignored) { }
            if (local.width() <= 0 || local.height() <= 0) local.set(0, 0, cv.getWidth(), cv.getHeight());
            int[] cvLoc = new int[2];
            cv.getLocationOnScreen(cvLoc);
            int px = 0, py = 0;
            android.view.ViewParent parent = getParent();
            if (parent instanceof View) {
                int[] pl = new int[2];
                ((View) parent).getLocationOnScreen(pl);
                px = pl[0]; py = pl[1];
            }
            Rect next = new Rect(cvLoc[0] - px + local.left, cvLoc[1] - py + local.top,
                    cvLoc[0] - px + local.right, cvLoc[1] - py + local.bottom);
            if (next.width() <= 0 || next.height() <= 0) return false;
            boolean changed = !contentRectValid || !contentRect.equals(next);
            contentRect.set(next);
            contentRectValid = true;
            return changed;
        }

        private int contentWidth() {
            if (contentRectValid) return contentRect.width();
            android.view.ViewParent par = getParent();
            if (par instanceof View && ((View) par).getWidth() > 0) return ((View) par).getWidth();
            return 0;
        }

        private void ensurePlaced() {
            if (getWidth() <= 0 || getHeight() <= 0) return;
            computeContentRect();
            if (contentRectValid) {
                if (!posFromUser || !posInit) {
                    anchorDefault();
                } else {
                    clampIntoContent();
                    applyPos();
                }
            }
        }

        private void anchorDefault() {
            if (!contentRectValid) return;
            float w = getWidth(), h = getHeight();
            float x, y;
            switch (form) {
                case FORM_CAPSULE:
                    x = contentRect.left + (contentRect.width() - w) / 2f;
                    y = contentRect.top + dp(10);
                    break;
                case FORM_RAIL:
                    x = railCollapsed ? contentRect.left : contentRect.left + dp(12);
                    y = contentRect.top + contentRect.height() * 0.26f;
                    break;
                case FORM_DIAGNOSTIC:
                    x = contentRect.left + (contentRect.width() - w) / 2f;
                    y = contentRect.top + (contentRect.height() - h) / 2f;
                    break;
                default:
                    x = contentRect.left + dp(12);
                    y = contentRect.top + dp(12);
                    break;
            }
            posX = x; posY = y;
            posInit = true;
            clampIntoContent();
            applyPos();
        }

        private void clampIntoContent() {
            if (!contentRectValid) return;
            float w = getWidth(), h = getHeight();
            float minX = contentRect.left;
            float maxX = Math.max(minX, contentRect.right - w);
            float minY = contentRect.top;
            float maxY = Math.max(minY, contentRect.bottom - h);
            posX = clampf(posX, minX, maxX);
            posY = clampf(posY, minY, maxY);
        }

        private void applyPos() {
            setTranslationX(posX);
            setTranslationY(posY);
        }

        // ==================== 生命周期 / 采样刷新 ====================

        void onSample(Metrics m, FrameStats fs) {
            stats = fs;
            metrics.refreshHz = refreshHz;
            updateRefresh();
            VisibilityGate gate = sGate;
            int vis = (gate != null && gate.shouldHide()) ? INVISIBLE : VISIBLE;
            if (getVisibility() != vis) setVisibility(vis);
            boolean rectChanged = computeContentRect();
            int[] sz = measureSize(form);
            if (Math.abs(sz[0] - getWidth()) > 1 || Math.abs(sz[1] - getHeight()) > 1) {
                requestLayout();
            }
            if (rectChanged && !posFromUser) {
                posInit = false;
                ensurePlaced();
            } else if (posFromUser) {
                clampIntoContent();
                applyPos();
            }
            invalidate();
        }

        void setForm(int f, boolean fromHost) {
            f = clampForm(f);
            if (form == f && !fromHost) { invalidate(); return; }
            form = f;
            railCollapsed = false;
            if (!fromHost) savePrefs();
            resetMeasure();
            requestLayout();
            invalidate();
        }

        private void resetMeasure() { }

        @Override
        protected void onMeasure(int wSpec, int hSpec) {
            int[] sz = measureSize(form);
            setMeasuredDimension(Math.max(1, sz[0]), Math.max(1, sz[1]));
        }

        @Override
        protected void onSizeChanged(int w, int h, int oldw, int oldh) {
            super.onSizeChanged(w, h, oldw, oldh);
            post(new Runnable() { @Override public void run() { ensurePlaced(); } });
        }

        private int[] measureSize(int f) {
            Metrics m = metrics;
            FrameStats fs = stats;
            if (f == FORM_CAPSULE) {
                float w = capsuleWidth(m, fs);
                return new int[] { Math.round(Math.max(w, dp(76))), Math.round(dp(36)) };
            }
            if (f == FORM_RAIL) {
                int n = buildRailRows(m).size();
                if (railCollapsed) return new int[] { Math.round(dp(18)), Math.round(dp(72)) };
                return new int[] { Math.round(dp(104)), Math.round(railHeight(n)) };
            }
            if (f == FORM_DIAGNOSTIC) {
                int cw = contentWidth();
                int w = Math.min(Math.round(dp(440)), cw > 0 ? cw - Math.round(dp(24)) : Math.round(dp(440)));
                if (w < dp(320)) w = Math.round(dp(320));
                return new int[] { w, Math.round(diagHeight()) };
            }
            int n = buildMainRows(m).size();
            return new int[] { Math.round(dp(HANDHELD_W_DP)), Math.round(handheldGeo(n).h) };
        }

        // ==================== 触摸交互 ====================

        @Override
        public boolean onTouchEvent(MotionEvent e) {
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    downRawX = e.getRawX(); downRawY = e.getRawY();
                    dragStartX = posX; dragStartY = posY;
                    downTime = SystemClock.uptimeMillis();
                    dragging = false;
                    return true;
                case MotionEvent.ACTION_MOVE: {
                    float dx = e.getRawX() - downRawX, dy = e.getRawY() - downRawY;
                    if (!dragging && (Math.abs(dx) > touchSlop || Math.abs(dy) > touchSlop)) {
                        if (locked || !movable) return true;
                        dragging = true;
                    }
                    if (dragging) {
                        posFromUser = true; posInit = true;
                        posX = dragStartX + dx; posY = dragStartY + dy;
                        clampIntoContent();
                        applyPos();
                        invalidate();
                    }
                    return true;
                }
                case MotionEvent.ACTION_UP: {
                    long dur = SystemClock.uptimeMillis() - downTime;
                    float dx = Math.abs(e.getRawX() - downRawX), dy = Math.abs(e.getRawY() - downRawY);
                    if (!dragging && dx <= touchSlop && dy <= touchSlop) {
                        if (dur >= ViewConfiguration.getLongPressTimeout()) {
                            toggleLock();
                        } else {
                            handleTap();
                        }
                    } else if (dragging) {
                        if (form == FORM_RAIL) snapRailEdge();
                        savePrefs();
                    }
                    dragging = false;
                    return true;
                }
                case MotionEvent.ACTION_CANCEL:
                    dragging = false;
                    return true;
            }
            return super.onTouchEvent(e);
        }

        private void handleTap() {
            if (form == FORM_RAIL && railCollapsed) {
                railCollapsed = false;
                requestLayout();
                invalidate();
                return;
            }
            int next = (form + 1) % 4;
            setForm(next, false);
        }

        private void toggleLock() {
            locked = !locked;
            lockFlashLocked = locked;
            lockFlashUntil = SystemClock.uptimeMillis() + 900;
            savePrefs();
            invalidate();
        }

        private void snapRailEdge() {
            if (!contentRectValid) return;
            float w = getWidth(), h = getHeight();
            boolean nearLeft = posX - contentRect.left < dp(26);
            boolean nearRight = contentRect.right - (posX + w) < dp(26);
            if (nearLeft) {
                railCollapsed = true;
                posX = contentRect.left;
                posY = clampf(posY, contentRect.top, Math.max(contentRect.top, contentRect.bottom - h));
                applyPos();
                requestLayout();
                invalidate();
            } else if (nearRight) {
                railCollapsed = true;
                posX = contentRect.right - dp(18);
                posY = clampf(posY, contentRect.top, Math.max(contentRect.top, contentRect.bottom - h));
                applyPos();
                requestLayout();
                invalidate();
            } else if (railCollapsed) {
                railCollapsed = false;
                requestLayout();
            }
        }

        // ==================== 数据行与格式 ====================

        private String fpsBig(FrameStats fs) {
            if (fs.stale || fs.fps < 0) return "--";
            return String.format(Locale.US, "%.0f", fs.fps);
        }

        private String fpsDec(FrameStats fs) {
            if (fs.stale || fs.fps < 0) return "--";
            return String.format(Locale.US, "%.1f", fs.fps);
        }

        private String ftStr(FrameStats fs) {
            if (fs.stale || fs.ftMs < 0) return "--";
            return String.format(Locale.US, "%.1f ms", fs.ftMs);
        }

        private String budgetLabel(float budgetMs) {
            return String.format(Locale.US, "%.1f ms", budgetMs);
        }

        private String statVal(boolean stale, float v, FrameStats fs, int minSamples, boolean msUnit) {
            if (stale || v < 0 || fs.ftSamples < minSamples) return "--";
            return msUnit ? String.format(Locale.US, "%.1f", v) : String.format(Locale.US, "%.1f", v);
        }

        private String fmtRam(Metrics m) {
            if (m.ramTotalGb <= 0 || m.ramUsedGb < 0) return null;
            if (m.ramTotalGb >= 10f) return String.format(Locale.US, "%.1f/%.0fG", m.ramUsedGb, m.ramTotalGb);
            return String.format(Locale.US, "%.1f/%.1fG", m.ramUsedGb, m.ramTotalGb);
        }

        private List<Row> buildMainRows(Metrics m) {
            List<Row> rows = new ArrayList<Row>(5);
            String cpuL = m.cpuLoad >= 0 ? m.cpuLoad + "%" : null;
            String cpuT = m.cpuTemp > 0 ? m.cpuTemp + "°C" : null;
            if (cpuL != null || cpuT != null) {
                String val = cpuL != null && cpuT != null ? cpuL + " " + cpuT : (cpuL != null ? cpuL : cpuT);
                rows.add(new Row("CPU", val, cpuL != null ? m.cpuLoad : -1, cpuT != null && m.cpuTemp >= m.cpuRedC));
            }
            String gpuL = m.gpuLoad >= 0 ? m.gpuLoad + "%" : null;
            String gpuT = m.gpuTemp > 0 ? m.gpuTemp + "°C" : null;
            if (gpuL != null || gpuT != null) {
                String val = gpuL != null && gpuT != null ? gpuL + " " + gpuT : (gpuL != null ? gpuL : gpuT);
                rows.add(new Row("GPU", val, gpuL != null ? m.gpuLoad : -1, gpuT != null && m.gpuTemp >= m.gpuRedC));
            }
            String ram = fmtRam(m);
            if (ram != null) rows.add(new Row("RAM", ram, m.ramPct, false));
            if (!m.charging && m.powerW > 0f) {
                rows.add(new Row("PWR", "≈" + String.format(Locale.US, "%.1fW", m.powerW), -1, false));
            }
            if (m.batPct >= 0) {
                String bv = m.batPct + "%" + (m.charging ? " 充电" : "");
                rows.add(new Row("BAT", bv, -1, m.batPct <= 15));
            }
            return rows;
        }

        private List<Row> buildRailRows(Metrics m) {
            List<Row> rows = new ArrayList<Row>(6);
            if (m.cpuLoad >= 0) rows.add(new Row("CPU", m.cpuLoad + "%", m.cpuLoad, false));
            if (m.gpuLoad >= 0) rows.add(new Row("GPU", m.gpuLoad + "%", m.gpuLoad, false));
            if (m.ramPct >= 0) rows.add(new Row("MEM", m.ramPct + "%", m.ramPct, false));
            if (m.cpuTemp > 0) rows.add(new Row("CPUT", m.cpuTemp + "°C", -1, m.cpuTemp >= m.cpuRedC));
            if (m.gpuTemp > 0) rows.add(new Row("GPUT", m.gpuTemp + "°C", -1, m.gpuTemp >= m.gpuRedC));
            if (m.batPct >= 0) rows.add(new Row("BAT", m.batPct + "%" + (m.charging ? " 充电" : ""), -1, m.batPct <= 15));
            return rows;
        }

        private String capsuleTemp(Metrics m) {
            int best = -1; boolean warn = false;
            if (m.cpuTemp > 0) { best = m.cpuTemp; warn = m.cpuTemp >= m.cpuRedC; }
            if (m.gpuTemp > 0 && (best < 0 || m.gpuTemp > best)) { best = m.gpuTemp; warn = m.gpuTemp >= m.gpuRedC; }
            if (best < 0 && m.batTemp > 0) { best = m.batTemp; warn = m.batTemp >= 45; }
            return best > 0 ? best + "°C" : null;
        }

        private boolean capsuleTempWarn(Metrics m) {
            int best = -1; boolean warn = false;
            if (m.cpuTemp > 0) { best = m.cpuTemp; warn = m.cpuTemp >= m.cpuRedC; }
            if (m.gpuTemp > 0 && (best < 0 || m.gpuTemp > best)) { best = m.gpuTemp; warn = m.gpuTemp >= m.gpuRedC; }
            if (best < 0 && m.batTemp > 0) { best = m.batTemp; warn = m.batTemp >= 45; }
            return warn;
        }

        private String capsuleBat(Metrics m) {
            if (m.batPct < 0) return null;
            return m.batPct + "%" + (m.charging ? " 充电" : "");
        }

        private String sealText(Metrics m) {
            if (m.thermal >= 2 || (m.cpuTemp > 0 && m.cpuTemp >= m.cpuRedC) || (m.gpuTemp > 0 && m.gpuTemp >= m.gpuRedC)) return "降";
            return "稳";
        }

        private String shortResolution() {
            String r = sResolution;
            if (r == null || r.isEmpty()) return "";
            return r.replace('x', '×');
        }

        private String buildEnvLine(Metrics m) {
            StringBuilder sb = new StringBuilder();
            String res = shortResolution();
            if (!res.isEmpty()) sb.append(res);
            String eng = sEngine == null ? "" : sEngine.trim();
            if (!eng.isEmpty()) { if (sb.length() > 0) sb.append(" // "); sb.append(eng.length() > 16 ? eng.substring(0, 16) : eng); }
            String wine = sWine == null ? "" : sWine.trim();
            if (!wine.isEmpty()) {
                if (sb.length() > 0) sb.append(" // ");
                sb.append(wine.length() > 22 ? wine.substring(0, 22) : wine);
            }
            if (m.thermal >= 0) {
                if (sb.length() > 0) sb.append(" // ");
                sb.append("热态 ").append(Metrics.thermalName(m.thermal));
            }
            return sb.toString();
        }

        private String buildSourceLine(Metrics m) {
            StringBuilder sb = new StringBuilder("SRC ");
            sb.append("帧 渲染回调");
            sb.append(" · CPU ").append(m.cpuScope.isEmpty() ? "不可读" : (m.cpuScope + (m.cpuSrc.isEmpty() ? "" : "/" + m.cpuSrc)));
            sb.append(" · GPU ").append(m.gpuLoadName != null && m.gpuLoad >= 0 ? m.gpuLoadName : "不可用");
            if (m.cpuTempSrc != null && !m.cpuTempSrc.isEmpty()) sb.append(" · CPUT ").append(m.cpuTempSrc);
            if (m.gpuTempSrc != null && !m.gpuTempSrc.isEmpty()) sb.append(" · GPUT ").append(m.gpuTempSrc);
            sb.append(" · PWR ").append(m.powerW > 0f ? "放电估算" : (m.charging ? "充电中" : "不可用"));
            List<String> miss = new ArrayList<String>(4);
            if (m.gpuLoad < 0) miss.add("GPU 负载");
            if (m.cpuTemp <= 0) miss.add("CPU 温度");
            if (m.gpuTemp <= 0) miss.add("GPU 温度");
            if (m.gpuClock <= 0) miss.add("GPU 频率");
            if (m.vramMb < 0) miss.add("显存");
            if (!miss.isEmpty()) {
                sb.append(" · 不可用 ");
                for (int i = 0; i < miss.size(); i++) { if (i > 0) sb.append("/"); sb.append(miss.get(i)); }
            }
            return sb.toString();
        }

        // ==================== 文字与基础绘制 ====================

        private Typeface tfFor(String s, boolean bold, boolean mono) {
            boolean cjk = hasCjk(s) || (s != null && (s.indexOf('≈') >= 0 || s.indexOf('×') >= 0));
            if (!mono || cjk) return bold ? tfCjkBold : tfCjk;
            return bold ? tfMonoBold : tfMono;
        }

        private void prepText(String s, float szSp, boolean bold, boolean mono, int color, Paint.Align align) {
            p.setTypeface(tfFor(s, bold, mono));
            p.setTextSize(sp(szSp));
            p.setColor(color);
            p.setTextAlign(align);
            p.setStyle(Paint.Style.FILL);
            p.setPathEffect(null);
            p.setStrokeWidth(0);
        }

        private void txt(Canvas c, String s, float x, float y, float szSp, boolean bold, boolean mono, int color, Paint.Align align) {
            if (s == null || s.isEmpty()) return;
            prepText(s, szSp, bold, mono, color, align);
            c.drawText(s, x, y, p);
        }

        private float measureStr(String s, float szSp, boolean bold, boolean mono) {
            if (s == null || s.isEmpty()) return 0f;
            prepText(s, szSp, bold, mono, 0xFFFFFFFF, Paint.Align.LEFT);
            return p.measureText(s);
        }

        private void txtClipped(Canvas c, String s, float x, float baselineY, float szSp, boolean bold, boolean mono, int color, float clipL, float clipR) {
            if (s == null || s.isEmpty() || clipR <= clipL) return;
            c.save();
            c.clipRect(clipL, baselineY - sp(szSp) * 1.2f, clipR, baselineY + sp(szSp) * 0.4f);
            txt(c, s, x, baselineY, szSp, bold, mono, color, Paint.Align.LEFT);
            c.restore();
        }

        private void drawPanel(Canvas c, Theme th, float w, float h) {
            float r = dp(th.radiusDp);
            RectF box = new RectF(0.5f, 0.5f, w - 0.5f, h - 0.5f);
            p.setStyle(Paint.Style.FILL);
            p.setPathEffect(null);
            if (th.style == STYLE_PAPER) {
                p.setColor(th.bgTop);
                c.drawRoundRect(box, r, r, p);
                p.setStyle(Paint.Style.STROKE);
                p.setStrokeWidth(Math.max(1f, dp(0.8f)));
                p.setColor(th.border);
                c.drawRoundRect(box, r, r, p);
                p.setStyle(Paint.Style.FILL);
                return;
            }
            bgp.setShader(new LinearGradient(0, 0, 0, h, th.bgTop, th.bgBot, Shader.TileMode.CLAMP));
            c.drawRoundRect(box, r, r, bgp);
            bgp.setShader(null);
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(Math.max(1f, dp(0.8f)));
            p.setColor(th.border);
            c.drawRoundRect(box, r, r, p);
            if (th.style == STYLE_GLASS) {
                RectF in = new RectF(box.left + dp(1.2f), box.top + dp(1.2f), box.right - dp(1.2f), box.bottom - dp(1.2f));
                p.setStrokeWidth(Math.max(1f, dp(0.6f)));
                p.setColor(th.hi);
                c.drawRoundRect(in, Math.max(0f, r - dp(1.2f)), Math.max(0f, r - dp(1.2f)), p);
                // 内高光只留顶部一条更亮的细线
                p.setPathEffect(null);
                c.drawLine(dp(10), dp(2.2f), Math.min(w - dp(10), dp(80)), dp(2.2f), p);
            } else {
                p.setColor(th.faint);
                p.setAlpha(110);
                c.drawLine(dp(8), h - dp(4), w - dp(8), h - dp(4), p);
                p.setAlpha(255);
            }
            p.setStyle(Paint.Style.FILL);
            p.setPathEffect(null);
        }

        private void drawLeaders(Canvas c, Theme th, float x0, float x1, float y) {
            if (x1 - x0 < dp(6)) return;
            p.setStyle(Paint.Style.FILL);
            p.setColor(th.faint);
            for (float x = x0; x <= x1; x += dp(4)) {
                c.drawCircle(x, y, Math.max(0.6f, dp(0.55f)), p);
            }
        }

        private void drawSeal(Canvas c, Theme th, float x, float y, float size, String s) {
            RectF r = new RectF(x, y, x + size, y + size);
            p.setStyle(Paint.Style.FILL);
            p.setPathEffect(null);
            p.setColor(th.sealBg);
            c.drawRoundRect(r, dp(1f), dp(1f), p);
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(1f);
            p.setColor(th.sealFg);
            p.setAlpha(150);
            RectF in = new RectF(x + dp(1.6f), y + dp(1.6f), x + size - dp(1.6f), y + size - dp(1.6f));
            c.drawRoundRect(in, dp(1f), dp(1f), p);
            p.setAlpha(255);
            p.setStyle(Paint.Style.FILL);
            float sz = size * 0.62f / dens; // 以 sp 近似 dp 字号
            prepText(s, sz, true, false, th.sealFg, Paint.Align.CENTER);
            float baseline = y + size / 2f - (p.ascent() + p.descent()) / 2f;
            c.drawText(s, x + size / 2f, baseline, p);
        }

        private void drawRowList(Canvas c, Theme th, List<Row> rows, float labelX, float valueRightX, float startY, float step, float labelSp, float valueSp, boolean leaders, boolean bars) {
            float y = startY;
            for (Row r : rows) {
                String lbl = th.style == STYLE_PAPER ? r.label.toLowerCase(Locale.US) : r.label;
                txt(c, lbl, labelX, y, labelSp, false, true, th.dim, Paint.Align.LEFT);
                if (leaders) {
                    float lw = measureStr(lbl, labelSp, false, true);
                    float vw = measureStr(r.value, valueSp, false, !r.cjk);
                    drawLeaders(c, th, labelX + lw + dp(4), valueRightX - vw - dp(4), y - dp(3));
                }
                txt(c, r.value, valueRightX, y, valueSp, false, !r.cjk, r.warn ? th.warn : th.text, Paint.Align.RIGHT);
                if (bars && r.bar >= 0) {
                    float barY = y + dp(3);
                    p.setStyle(Paint.Style.FILL);
                    p.setColor(th.faint);
                    c.drawRect(labelX, barY, valueRightX, barY + dp(1), p);
                    p.setColor(r.warn ? th.warn : th.data);
                    c.drawRect(labelX, barY, labelX + (valueRightX - labelX) * (r.bar / 100f), barY + dp(1), p);
                }
                y += step;
            }
        }

        private int rulerMax() {
            return Math.max(60, Math.min(120, refreshHz));
        }

        private void drawVerticalRuler(Canvas c, Theme th, float x, float top, float bottom, FrameStats fs, Metrics m) {
            if (bottom - top < dp(18)) return;
            int maxFps = rulerMax();
            float ax = x + dp(9);
            p.setStyle(Paint.Style.STROKE);
            p.setPathEffect(null);
            p.setStrokeWidth(Math.max(1f, dp(0.8f)));
            p.setColor(th.faint);
            c.drawLine(ax, top, ax, bottom, p);
            p.setStyle(Paint.Style.FILL);
            for (int v = 30; v <= maxFps; v += 10) {
                float y = bottom - (v - 30) * (bottom - top) / (float) (maxFps - 30);
                float len = (v % 30 == 0) ? dp(5) : dp(3);
                p.setColor(th.faint);
                c.drawRect(ax - len, y - dp(0.4f), ax, y + dp(0.4f), p);
            }
            txt(c, String.valueOf(maxFps), x - dp(1), top + dp(2), 9, false, true, th.dim, Paint.Align.LEFT);
            txt(c, "30", x + dp(2), bottom, 9, false, true, th.dim, Paint.Align.LEFT);
            if (!fs.stale && fs.fps >= 30f) {
                float v = clampf(fs.fps, 30f, maxFps);
                float cy = bottom - (v - 30) * (bottom - top) / (float) (maxFps - 30);
                p.setColor(th.data);
                c.drawRect(x + dp(1), cy - dp(0.9f), ax + dp(4), cy + dp(0.9f), p);
                c.drawCircle(ax, cy, dp(1.8f), p);
            }
        }

        /** 帧时间曲线/柱状：预算线固定在距顶部 30% 处，超预算段转告警色 */
        private void drawFrameWave(Canvas c, Theme th, FrameStats fs, float l, float t, float r, float b, boolean showBudget) {
            float h = b - t;
            if (h <= dp(4) || r - l <= dp(4)) return;
            float maxMs = Math.max(10f, fs.budgetMs / 0.70f);
            float yBudget = t + h * 0.30f;
            if (showBudget) {
                p.setStyle(Paint.Style.STROKE);
                p.setStrokeWidth(Math.max(1f, dp(0.8f)));
                p.setColor(th.faint);
                p.setPathEffect(new DashPathEffect(new float[] { dp(3), dp(3) }, 0f));
                c.drawLine(l, yBudget, r, yBudget, p);
                p.setPathEffect(null);
            }
            int n = fs.historyCount;
            if (n <= 0) return;
            float[] hist = fs.history;
            boolean dim = fs.stale;
            if (th.style == STYLE_PAPER) {
                int bars = Math.min(n, 60);
                int start = n - bars;
                float bw = (r - l) / Math.max(1, bars);
                p.setStyle(Paint.Style.FILL);
                p.setPathEffect(null);
                for (int i = 0; i < bars; i++) {
                    float v = hist[start + i];
                    if (v <= 0f) continue;
                    float bh = Math.min(1f, v / maxMs) * h;
                    p.setColor(dim ? th.faint : (v > fs.budgetMs ? th.warn : th.data));
                    float x0 = l + i * bw;
                    float wbar = Math.max(dp(1f), bw - dp(1.1f));
                    c.drawRect(x0, b - bh, x0 + wbar, b, p);
                }
                p.setColor(th.border);
                c.drawRect(l, b, r, b + Math.max(1f, dp(0.8f)), p);
                return;
            }
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(dp(1.4f));
            p.setStrokeCap(Paint.Cap.ROUND);
            p.setStrokeJoin(Paint.Join.ROUND);
            p.setPathEffect(null);
            float stepX = n > 1 ? (r - l) / (n - 1) : 0f;
            boolean hasPrev = false;
            float px = 0, py = 0, pv = 0;
            for (int i = 0; i < n; i++) {
                float v = hist[i];
                if (v <= 0f) { hasPrev = false; continue; }
                float x = l + i * stepX;
                float y = b - Math.min(1f, v / maxMs) * h;
                if (hasPrev) {
                    boolean over = v > fs.budgetMs || pv > fs.budgetMs;
                    p.setColor(dim ? th.faint : (over ? th.warn : th.data));
                    c.drawLine(px, py, x, y, p);
                }
                hasPrev = true; px = x; py = y; pv = v;
            }
            if (hasPrev) {
                p.setStyle(Paint.Style.FILL);
                p.setColor(dim ? th.faint : th.data);
                c.drawCircle(px, py, dp(1.8f), p);
            }
            p.setStyle(Paint.Style.FILL);
        }

        private void drawPlotBackdrop(Canvas c, Theme th, float l, float t, float r, float b) {
            p.setStyle(Paint.Style.FILL);
            p.setPathEffect(null);
            if (th.style == STYLE_PAPER) {
                p.setColor(th.border);
                c.drawRect(l, b - Math.max(1f, dp(0.8f)), r, b, p);
                for (float x = l + dp(8); x < r; x += dp(16)) {
                    c.drawRect(x, b, x + Math.max(1f, dp(0.7f)), b + dp(2), p);
                }
                return;
            }
            RectF box = new RectF(l, t, r, b);
            float rad = th.style == STYLE_METAL ? dp(1f) : dp(4f);
            if (th.style == STYLE_METAL) {
                p.setColor(0x55000000);
                c.drawRoundRect(box, rad, rad, p);
                p.setColor(th.grid);
                for (int i = 1; i < 4; i++) {
                    float gy = t + (b - t) * i / 4f;
                    c.drawRect(l + 1, gy, r - 1, gy + Math.max(1f, dp(0.6f)), p);
                }
                for (int i = 1; i < 8; i++) {
                    float gx = l + (r - l) * i / 8f;
                    c.drawRect(gx, t + 1, gx + Math.max(1f, dp(0.6f)), b - 1, p);
                }
            } else {
                p.setColor(0x66000000);
                c.drawRoundRect(box, rad, rad, p);
            }
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(Math.max(1f, dp(0.8f)));
            p.setColor(th.border);
            c.drawRoundRect(box, rad, rad, p);
            p.setStyle(Paint.Style.FILL);
        }

        private void drawLockFlash(Canvas c, Theme th, float w, float h) {
            long now = SystemClock.uptimeMillis();
            if (now >= lockFlashUntil) return;
            long left = lockFlashUntil - now;
            float alpha = clampf(left / 400f, 0f, 1f);
            String s = lockFlashLocked ? "已锁定" : "已解锁";
            float tw = measureStr(s, 9, true, false) + dp(14);
            float bw = Math.min(tw, w - dp(8));
            float x1 = w - dp(6), x0 = Math.max(dp(4), x1 - bw);
            float y0 = dp(6), bh = dp(18);
            int a = (int) (alpha * 220);
            lockBg.setShader(null);
            lockBg.setColor(Color.argb(a, 12, 14, 18));
            c.drawRoundRect(new RectF(x0, y0, x1, y0 + bh), dp(9), dp(9), lockBg);
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(1f);
            p.setColor(Color.argb((int) (alpha * 110), 255, 255, 255));
            c.drawRoundRect(new RectF(x0, y0, x1, y0 + bh), dp(9), dp(9), p);
            p.setStyle(Paint.Style.FILL);
            prepText(s, 9, true, false, Color.argb((int) (alpha * 235), 242, 239, 232), Paint.Align.CENTER);
            c.drawText(s, (x0 + x1) / 2f, y0 + bh / 2f - (p.ascent() + p.descent()) / 2f, p);
            postInvalidateDelayed(120);
        }

        // ==================== 形态尺寸 ====================

        private static final float HANDHELD_W_DP = 236f;

        private static final class Geo {
            float pad, contentTop, fpsLabelY, bigY, ftY, rowsStartY, rowStep;
            float contentBottom, labelY, waveTop, waveH, footerY, h;
        }

        private Geo handheldGeo(int n) {
            Theme th = themeFor(sTheme);
            Geo g = new Geo();
            g.pad = dp(12);
            g.rowStep = dp(15);
            if (th.style == STYLE_PAPER || th.style == STYLE_METAL) g.contentTop = g.pad + dp(16);
            else g.contentTop = g.pad;
            g.fpsLabelY = g.contentTop + dp(9);
            g.bigY = g.contentTop + (th.style == STYLE_PAPER ? dp(35) : dp(34));
            g.ftY = g.bigY + dp(15);
            g.rowsStartY = g.contentTop + dp(9);
            float leftBottom = g.ftY + dp(2);
            float rowBottom = n > 0 ? g.rowsStartY + (n - 1) * g.rowStep + dp(4) : g.contentTop;
            g.contentBottom = Math.max(leftBottom, rowBottom);
            if (th.style == STYLE_PAPER) {
                g.labelY = g.contentBottom + dp(10);
                g.waveTop = g.labelY + dp(3);
                g.waveH = dp(20);
                g.footerY = -1;
                g.h = g.waveTop + g.waveH + dp(12);
            } else if (th.style == STYLE_METAL) {
                g.waveTop = g.contentBottom + dp(7);
                g.waveH = dp(28);
                g.footerY = g.waveTop + g.waveH + dp(12);
                g.h = g.footerY + dp(9);
            } else {
                g.waveTop = g.contentBottom + dp(7);
                g.waveH = dp(28);
                g.footerY = -1;
                g.h = g.waveTop + g.waveH + dp(10);
            }
            return g;
        }

        private float capsuleWidth(Metrics m, FrameStats fs) {
            Theme th = themeFor(sTheme);
            float x = dp(12);
            if (th.style == STYLE_GLASS) x += dp(12);
            else if (th.style == STYLE_PAPER) x += dp(10);
            else x += dp(8);
            String fps = fpsBig(fs), ft = ftStr(fs);
            x += measureStr(fps, 20, true, true) + dp(4) + measureStr("FPS", 9, false, true) + dp(10);
            x += measureStr(ft, 10, true, true) + dp(10);
            if (th.style == STYLE_GLASS) x += dp(46) + dp(10);
            else if (th.style == STYLE_METAL) x += dp(18) + dp(10);
            else {
                if (m.cpuLoad >= 0) x += measureStr("cpu " + m.cpuLoad + "%", 9.5f, false, true) + dp(8);
                if (m.gpuLoad >= 0) x += measureStr("gpu " + m.gpuLoad + "%", 9.5f, false, true) + dp(8);
            }
            String tmp = capsuleTemp(m);
            if (tmp != null) x += measureStr(tmp, 9.5f, false, true) + dp(8);
            String bat = capsuleBat(m);
            if (bat != null) x += measureStr(bat, 9.5f, false, !hasCjk(bat)) + dp(4);
            x += dp(12);
            return x;
        }

        private float railHeight(int n) {
            float pad = dp(10);
            float ftY = pad + 9 + dp(24) + dp(13);
            float y = ftY + dp(8) + dp(12) + Math.max(0, n) * dp(18) + dp(6);
            if (themeFor(sTheme).style == STYLE_PAPER) y += dp(24);
            return y + pad;
        }

        private float diagHeight() {
            return dp(12) + dp(56) + dp(4) + dp(92) + dp(10) + dp(24) + dp(10);
        }

        // ==================== 四形态绘制 ====================

        @Override
        protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            Theme th = themeFor(sTheme);
            Metrics m = metrics;
            FrameStats fs = stats;
            if (form == FORM_CAPSULE) drawCapsule(canvas, th, m, fs);
            else if (form == FORM_RAIL) drawRail(canvas, th, m, fs);
            else if (form == FORM_DIAGNOSTIC) drawDiagnostic(canvas, th, m, fs);
            else drawHandheld(canvas, th, m, fs);
        }

        private void drawHandheld(Canvas c, Theme th, Metrics m, FrameStats fs) {
            int w = getWidth(), h = getHeight();
            drawPanel(c, th, w, h);
            List<Row> rows = buildMainRows(m);
            Geo g = handheldGeo(rows.size());
            float pad = g.pad;
            if (th.style == STYLE_GLASS) {
                p.setStyle(Paint.Style.FILL);
                p.setColor(th.accent);
                c.drawRect(pad, 0, pad + dp(16), Math.max(dp(2), dp(1.8f)), p);
            } else if (th.style == STYLE_METAL) {
                txt(c, "AVIONICS // F-01", pad, pad + dp(8), 9, false, true, th.dim, Paint.Align.LEFT);
                txt(c, "TIME + PLOT", w - pad, pad + dp(8), 9, false, true, th.dim, Paint.Align.RIGHT);
                p.setStyle(Paint.Style.FILL);
                p.setColor(th.faint);
                c.drawRect(pad, pad + dp(12), w - pad, pad + dp(12.7f), p);
            } else {
                txt(c, "FRAMERATE", pad, pad + dp(8), 9, true, true, th.dim, Paint.Align.LEFT);
                txt(c, "SESSION", w - pad, pad + dp(8), 9, false, true, th.dim, Paint.Align.RIGHT);
                p.setStyle(Paint.Style.FILL);
                p.setColor(th.border);
                c.drawRect(pad, pad + dp(12), w - pad, pad + dp(12.7f), p);
            }
            float rulerW = th.style == STYLE_METAL ? dp(20) : 0f;
            float leftX = pad + rulerW;
            txt(c, "FPS", leftX, g.fpsLabelY, 9, false, true, th.dim, Paint.Align.LEFT);
            String fps = fpsBig(fs);
            txt(c, fps, leftX, g.bigY, 34, true, true, fs.stale ? th.dim : th.text, Paint.Align.LEFT);
            float fpsW = measureStr(fps, 34, true, true);
            if (th.style == STYLE_METAL) {
                txt(c, "FPS", leftX + fpsW + dp(5), g.bigY, 9, false, true, th.dim, Paint.Align.LEFT);
            }
            txt(c, ftStr(fs), leftX, g.ftY, 10.5f, true, true, fs.stale ? th.dim : th.text, Paint.Align.LEFT);
            if (rulerW > 0) drawVerticalRuler(c, th, pad + dp(1), g.contentTop + dp(2), g.contentTop + dp(44), fs, m);
            float rightColLeft = leftX + dp(100);
            drawRowList(c, th, rows, rightColLeft, w - pad, g.rowsStartY, g.rowStep, 9, 10, th.style == STYLE_PAPER, false);
            float waveL = leftX, waveR = w - pad;
            float waveT = g.waveTop, waveB = waveT + g.waveH;
            if (th.style == STYLE_PAPER) {
                txt(c, "FRAME TIME / " + Math.min(60, Math.max(0, fs.historyCount)) + " SAMPLES", leftX, g.labelY, 9, false, true, th.dim, Paint.Align.LEFT);
                drawFrameWave(c, th, fs, waveL, waveT, waveR - dp(22), waveB, true);
                drawSeal(c, th, w - pad - dp(18), h - pad - dp(18), dp(18), sealText(m));
            } else {
                drawFrameWave(c, th, fs, waveL, waveT, waveR, waveB, true);
                if (g.footerY > 0) {
                    String env = buildEnvLine(m);
                    if (!env.isEmpty()) txtClipped(c, env, leftX, g.footerY, 9, false, true, th.dim, pad, w - pad);
                }
            }
            drawLockFlash(c, th, w, h);
        }

        private void drawCapsule(Canvas c, Theme th, Metrics m, FrameStats fs) {
            int w = getWidth(), h = getHeight();
            drawPanel(c, th, w, h);
            float pad = dp(12);
            float cy = h / 2f;
            String fps = fpsBig(fs), ft = ftStr(fs);
            if (th.style == STYLE_GLASS) {
                p.setStyle(Paint.Style.FILL);
                p.setColor(th.accent);
                c.drawRect(pad, cy - dp(7), pad + dp(2), cy + dp(7), p);
                pad += dp(12);
            } else if (th.style == STYLE_PAPER) {
                p.setStyle(Paint.Style.FILL);
                p.setColor(th.accent);
                c.drawRect(pad, cy - dp(8), pad + dp(2.4f), cy + dp(8), p);
                pad += dp(10);
            } else {
                pad += dp(8);
            }
            float base = cy + dp(5.5f);
            float x = pad;
            txt(c, fps, x, base, 20, true, true, fs.stale ? th.dim : th.text, Paint.Align.LEFT);
            x += measureStr(fps, 20, true, true) + dp(4);
            txt(c, "FPS", x, base - dp(1), 9, false, true, th.dim, Paint.Align.LEFT);
            x += measureStr("FPS", 9, false, true) + dp(10);
            txt(c, ft, x, base - dp(0.5f), 10, true, true, fs.stale ? th.dim : th.text, Paint.Align.LEFT);
            x += measureStr(ft, 10, true, true) + dp(10);
            if (th.style == STYLE_GLASS) {
                drawFrameWave(c, th, fs, x, cy - dp(7), x + dp(46), cy + dp(7), true);
                x += dp(46) + dp(10);
            } else if (th.style == STYLE_METAL) {
                drawMiniRuler(c, th, x, cy, dp(18), dp(16), fs);
                x += dp(18) + dp(10);
            } else {
                if (m.cpuLoad >= 0) {
                    String s = "cpu " + m.cpuLoad + "%";
                    txt(c, s, x, base - dp(0.5f), 9.5f, false, true, th.dim, Paint.Align.LEFT);
                    x += measureStr(s, 9.5f, false, true) + dp(8);
                }
                if (m.gpuLoad >= 0) {
                    String s = "gpu " + m.gpuLoad + "%";
                    txt(c, s, x, base - dp(0.5f), 9.5f, false, true, th.dim, Paint.Align.LEFT);
                    x += measureStr(s, 9.5f, false, true) + dp(8);
                }
            }
            String tmp = capsuleTemp(m);
            if (tmp != null) {
                txt(c, tmp, x, base - dp(0.5f), 9.5f, false, true, capsuleTempWarn(m) ? th.warn : th.text, Paint.Align.LEFT);
                x += measureStr(tmp, 9.5f, false, true) + dp(8);
            }
            String bat = capsuleBat(m);
            if (bat != null) {
                txt(c, bat, x, base - dp(0.5f), 9.5f, false, !hasCjk(bat), m.batPct <= 15 ? th.warn : th.text, Paint.Align.LEFT);
            }
            drawLockFlash(c, th, w, h);
        }

        private void drawMiniRuler(Canvas c, Theme th, float x, float cy, float w, float h, FrameStats fs) {
            int maxFps = rulerMax();
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(Math.max(1f, dp(0.8f)));
            p.setColor(th.faint);
            p.setPathEffect(null);
            c.drawLine(x, cy - h / 2f, x, cy + h / 2f, p);
            p.setStyle(Paint.Style.FILL);
            for (int i = 0; i <= 4; i++) {
                float y = cy - h / 2f + h * i / 4f;
                p.setColor(th.faint);
                c.drawRect(x, y - dp(0.4f), x + (i == 2 ? dp(5) : dp(3)), y + dp(0.4f), p);
            }
            if (!fs.stale && fs.fps >= 30f) {
                float v = clampf(fs.fps, 30f, maxFps);
                float y = cy + h / 2f - (v - 30f) / (maxFps - 30f) * h;
                p.setColor(th.data);
                c.drawRect(x, y - dp(0.9f), x + w, y + dp(0.9f), p);
            }
        }

        private void drawRail(Canvas c, Theme th, Metrics m, FrameStats fs) {
            int w = getWidth(), h = getHeight();
            if (railCollapsed) {
                drawPanel(c, th, w, h);
                float cx = w / 2f;
                boolean risk = m.thermal >= 2 || (m.cpuTemp > 0 && m.cpuTemp >= m.cpuRedC) || (m.gpuTemp > 0 && m.gpuTemp >= m.gpuRedC);
                p.setStyle(Paint.Style.FILL);
                p.setColor(risk ? th.warn : th.data);
                c.drawRect(cx - dp(0.8f), dp(10), cx + dp(0.8f), h - dp(10), p);
                p.setColor(risk ? th.warn : th.data);
                c.drawRect(cx - dp(2.5f), dp(10), cx + dp(2.5f), dp(13), p);
                for (int i = 0; i < 3; i++) {
                    p.setColor(th.dim);
                    c.drawCircle(cx, h / 2f + (i - 1) * dp(10), dp(1.2f), p);
                }
                drawLockFlash(c, th, w, h);
                return;
            }
            drawPanel(c, th, w, h);
            boolean paper = th.style == STYLE_PAPER;
            float pad = dp(10);
            float rulerW = th.style == STYLE_METAL ? dp(16) : 0f;
            float x0 = pad + rulerW;
            float x1 = w - pad;
            if (th.style == STYLE_GLASS) {
                p.setStyle(Paint.Style.FILL);
                p.setColor(th.accent);
                c.drawRect(pad, 0, pad + dp(14), Math.max(dp(2), dp(1.8f)), p);
            } else if (paper) {
                p.setStyle(Paint.Style.FILL);
                p.setColor(th.accent);
                c.drawRect(pad, pad + dp(4), pad + dp(2), pad + dp(18), p);
                x0 = pad + dp(8);
            }
            float labelY = pad + dp(9);
            float bigY = labelY + dp(24);
            float ftY = bigY + dp(13);
            float textX = x0 + (paper ? dp(6) : 0);
            txt(c, "FPS", textX, labelY, 9, false, true, th.dim, Paint.Align.LEFT);
            String fps = fpsBig(fs);
            txt(c, fps, textX, bigY, 22, true, true, fs.stale ? th.dim : th.text, Paint.Align.LEFT);
            txt(c, ftStr(fs), textX, ftY, 9.5f, true, true, fs.stale ? th.dim : th.text, Paint.Align.LEFT);
            float divY = ftY + dp(8);
            p.setStyle(Paint.Style.FILL);
            p.setColor(th.border);
            c.drawRect(x0, divY, x1, divY + Math.max(1f, dp(0.7f)), p);
            List<Row> rows = buildRailRows(m);
            float y = divY + dp(12);
            for (Row r : rows) {
                String lbl = paper ? r.label.toLowerCase(Locale.US) : r.label;
                txt(c, lbl, x0, y, 9, false, true, th.dim, Paint.Align.LEFT);
                if (paper) {
                    float lw = measureStr(lbl, 9, false, true);
                    float vw = measureStr(r.value, 9.5f, false, !r.cjk);
                    drawLeaders(c, th, x0 + lw + dp(4), x1 - vw - dp(4), y - dp(3));
                }
                txt(c, r.value, x1, y, 9.5f, false, !r.cjk, r.warn ? th.warn : th.text, Paint.Align.RIGHT);
                if (r.bar >= 0) {
                    float barY = y + dp(3);
                    p.setStyle(Paint.Style.FILL);
                    p.setColor(th.faint);
                    c.drawRect(x0, barY, x1, barY + dp(1), p);
                    p.setColor(r.warn ? th.warn : th.data);
                    c.drawRect(x0, barY, x0 + (x1 - x0) * (r.bar / 100f), barY + dp(1), p);
                }
                y += dp(18);
            }
            if (paper) drawSeal(c, th, w - pad - dp(17), h - pad - dp(17), dp(17), sealText(m));
            if (rulerW > 0) drawVerticalRuler(c, th, pad, pad + dp(34), h - pad - dp(8), fs, m);
            drawLockFlash(c, th, w, h);
        }

        private void drawDiagnostic(Canvas c, Theme th, Metrics m, FrameStats fs) {
            int w = getWidth(), h = getHeight();
            drawPanel(c, th, w, h);
            boolean paper = th.style == STYLE_PAPER;
            float pad = dp(12);
            if (paper) {
                p.setStyle(Paint.Style.STROKE);
                p.setStrokeWidth(Math.max(1f, dp(0.7f)));
                p.setColor(th.border);
                p.setAlpha(150);
                c.drawRect(pad * 0.7f, pad * 0.7f, w - pad * 0.7f, h - pad * 0.7f, p);
                p.setAlpha(255);
                p.setStyle(Paint.Style.FILL);
            }
            String leftLabel = paper ? "FRAME TIME REPORT" : (th.style == STYLE_METAL ? "AVIONICS // Diagnostic" : "FRAME");
            txt(c, leftLabel, pad, pad + dp(9), 9, paper, true, paper ? th.text : th.dim, Paint.Align.LEFT);
            String rightLabel = paper ? shortResolution() : "TIME + PLOT";
            txt(c, rightLabel, w - pad - (paper ? dp(22) : 0), pad + dp(9), 9, false, true, th.dim, Paint.Align.RIGHT);
            String fps = fpsDec(fs);
            txt(c, fps, pad, pad + dp(39), 28, true, true, fs.stale ? th.dim : th.text, Paint.Align.LEFT);
            float fpsW = measureStr(fps, 28, true, true);
            txt(c, "FPS", pad + fpsW + dp(5), pad + dp(39), 9, false, true, th.dim, Paint.Align.LEFT);
            txt(c, "BUDGET " + budgetLabel(fs.budgetMs), pad, pad + dp(52), 9, false, true, th.dim, Paint.Align.LEFT);
            float statX = pad + dp(122);
            float statR = w - pad;
            float colW = Math.max(dp(40), (statR - statX) / 4f);
            String[] labels = { "1% LOW", "0.1% LOW", "AVG", "MAX FT" };
            String[] vals = new String[4];
            vals[0] = statVal(fs.stale, fs.low1, fs, 120, false);
            vals[1] = statVal(fs.stale, fs.low01, fs, 900, false);
            vals[2] = statVal(fs.stale, fs.avgFps, fs, 10, false);
            vals[3] = statVal(fs.stale, fs.maxFt, fs, 10, true);
            for (int i = 0; i < 4; i++) {
                float cx = statX + i * colW;
                txt(c, labels[i], cx, pad + dp(9), 9, false, true, th.dim, Paint.Align.LEFT);
                txt(c, vals[i], cx, pad + dp(32), 13, true, true, fs.stale || "--".equals(vals[i]) ? th.dim : th.text, Paint.Align.LEFT);
            }
            float plotL = pad;
            float plotT = pad + dp(56) + dp(4);
            float plotH = dp(92);
            float plotB = plotT + plotH;
            float plotR = w - pad - dp(128) - dp(10);
            if (plotR < plotL + dp(80)) plotR = w - pad;
            drawPlotBackdrop(c, th, plotL, plotT, plotR, plotB);
            drawFrameWave(c, th, fs, plotL + dp(1), plotT + dp(4), plotR - dp(6), plotB - dp(1), true);
            float rxLabel = w - pad - dp(126);
            float rxValue = w - pad - (paper ? dp(22) : 0);
            List<Row> rows = buildMainRows(m);
            float ry = plotT + dp(10);
            float step = dp(17);
            for (Row r : rows) {
                String lbl = paper ? r.label.toLowerCase(Locale.US) : r.label;
                txt(c, lbl, rxLabel, ry, 9, false, true, th.dim, Paint.Align.LEFT);
                if (paper) {
                    float lw = measureStr(lbl, 9, false, true);
                    float vw = measureStr(r.value, 10, false, !r.cjk);
                    drawLeaders(c, th, rxLabel + lw + dp(4), rxValue - vw - dp(4), ry - dp(3));
                }
                txt(c, r.value, rxValue, ry, 10, false, !r.cjk, r.warn ? th.warn : th.text, Paint.Align.RIGHT);
                ry += step;
            }
            float footerTop = plotB + dp(10);
            float footerRight = w - pad - (paper ? dp(24) : 0);
            String env = buildEnvLine(m);
            if (!env.isEmpty()) txtClipped(c, env, pad, footerTop + dp(9), 9, false, true, th.dim, pad, footerRight);
            String src = buildSourceLine(m);
            txtClipped(c, src, pad, footerTop + dp(21), 9, false, true, th.dim, pad, footerRight);
            if (paper) drawSeal(c, th, w - pad - dp(18), h - pad - dp(18), dp(18), sealText(m));
            drawLockFlash(c, th, w, h);
        }
    }

    // ==================== 帧统计 ====================

    private static final class FrameStats {
        float fps = -1f, ftMs = -1f, avgFps = -1f, low1 = -1f, low01 = -1f, maxFt = -1f;
        float budgetMs = 16.7f;
        boolean stale = true;
        int ftSamples = 0, historyCount = 0;
        float[] history = new float[0];
        static FrameStats empty() { return new FrameStats(); }
    }

    private static final class FrameClock {
        private static final int TS_N = 512;
        private static final int FT_N = 3600;
        private static final int HIST_N = 120;
        private final long[] ts = new long[TS_N];
        private int tsIdx = 0, tsCount = 0;
        private final float[] ft = new float[FT_N];
        private int ftIdx = 0, ftCount = 0;
        private long lastFrameNs = 0;
        private final float[] hist = new float[HIST_N];
        private int histIdx = 0, histCount = 0;
        private float emaFt = -1f;

        synchronized void reset() {
            tsIdx = tsCount = ftIdx = ftCount = histIdx = histCount = 0;
            lastFrameNs = 0; emaFt = -1f;
        }

        synchronized void onFrame() {
            long now = System.nanoTime();
            if (lastFrameNs > 0) {
                float dt = (now - lastFrameNs) / 1_000_000f;
                if (dt > 0f && dt < 2000f) {
                    ft[ftIdx] = dt;
                    ftIdx = (ftIdx + 1) % FT_N;
                    if (ftCount < FT_N) ftCount++;
                    emaFt = emaFt < 0f ? dt : (emaFt * 0.85f + dt * 0.15f);
                }
            }
            lastFrameNs = now;
            ts[tsIdx] = now;
            tsIdx = (tsIdx + 1) % TS_N;
            if (tsCount < TS_N) tsCount++;
        }

        synchronized FrameStats snapshot(float budgetMs) {
            FrameStats s = new FrameStats();
            s.budgetMs = budgetMs;
            long now = System.nanoTime();
            s.stale = lastFrameNs == 0 || (now - lastFrameNs) > 1_500_000_000L;
            int win = 0;
            long oldest = 0;
            int start = (tsIdx - tsCount + TS_N) % TS_N;
            for (int i = 0; i < tsCount; i++) {
                long tt = ts[(start + i) % TS_N];
                if (now - tt <= 1_000_000_000L) {
                    if (win == 0) oldest = tt;
                    win++;
                }
            }
            if (!s.stale && win > 0) {
                if (win >= 2) s.fps = (win - 1) * 1_000_000_000f / Math.max(1L, now - oldest);
                else s.fps = 1f;
                if (s.fps < 0f) s.fps = 0f;
                if (s.fps > 240f) s.fps = 240f;
            } else {
                s.fps = 0f;
            }
            int recent = Math.min(ftCount, 20);
            float sumRecent = 0f; int rc = 0;
            for (int i = 0; i < recent; i++) {
                float v = ft[(ftIdx - 1 - i + FT_N) % FT_N];
                if (v > 0f) { sumRecent += v; rc++; }
            }
            s.ftMs = rc > 0 ? sumRecent / rc : -1f;
            s.ftSamples = ftCount;
            if (ftCount > 0) {
                float[] copy = new float[ftCount];
                int fs0 = (ftIdx - ftCount + FT_N) % FT_N;
                for (int i = 0; i < ftCount; i++) copy[i] = ft[(fs0 + i) % FT_N];
                float total = 0f, mx = 0f; int slow = 0;
                for (float v : copy) {
                    total += v;
                    if (v > mx) mx = v;
                    if (v > budgetMs) slow++;
                }
                s.maxFt = mx;
                if (copy.length >= 10) s.avgFps = copy.length * 1000f / Math.max(1f, total);
                if (copy.length >= 120) {
                    Arrays.sort(copy);
                    int idx = Math.min(copy.length - 1, (int) Math.ceil(copy.length * 0.99) - 1);
                    s.low1 = 1000f / Math.max(0.01f, copy[Math.max(0, idx)]);
                }
                if (copy.length >= 900) {
                    int idx = Math.min(copy.length - 1, (int) Math.ceil(copy.length * 0.999) - 1);
                    s.low01 = 1000f / Math.max(0.01f, copy[Math.max(0, idx)]);
                }
            }
            float sampleVal = s.stale ? -1f : (emaFt > 0f ? emaFt : s.ftMs);
            hist[histIdx] = sampleVal;
            histIdx = (histIdx + 1) % HIST_N;
            if (histCount < HIST_N) histCount++;
            s.historyCount = histCount;
            s.history = new float[histCount];
            int hs = (histIdx - histCount + HIST_N) % HIST_N;
            for (int i = 0; i < histCount; i++) s.history[i] = hist[(hs + i) % HIST_N];
            return s;
        }
    }

    // ==================== 数据采集（能力自适应） ====================

    private static final class Metrics {
        private static final String[] THERMAL_NAMES = { "正常", "轻度", "中度", "严重", "危急", "紧急", "关机" };
        private static final String[] GPU_LOAD_CANDIDATES = {
            "/sys/class/kgsl/kgsl-3d0/gpubusy",
            "/sys/class/kgsl/kgsl-3d0/gpu_busy_percentage",
            "/sys/class/kgsl/kgsl-3d0/busy_percentage",
            "/sys/class/kgsl/kgsl-3d0/devfreq/gpu_load",
            "/sys/class/kgsl/kgsl-3d0/load",
            "/sys/class/kgsl/kgsl-3d0/gpu_busy",
            "/sys/class/misc/mali0/device/gpu_busy",
            "/sys/module/mali_kbase/parameters/mali_gpu_utilization",
            "/sys/module/mali/parameters/mali_gpu_utilization",
            "/sys/class/devfreq/mtk-dvfs-gpu/gpu_loading",
            "/sys/class/misc/mali0/device/utilisation",
            "/sys/class/misc/mali0/device/utilization",
            "/sys/class/misc/mali0/device/gpu_utilization",
            "/sys/devices/platform/mali/utilization",
            "/sys/kernel/gpu/gpu_busy",
            "/sys/kernel/gpu/gpu_busy_percent",
            "/sys/kernel/gpu/gpu_busy_percentage",
            "/sys/devices/platform/gpusysfs/gpu_busy",
            "/sys/class/misc/pvrsrvkm/device/utilisation",
            "/sys/class/pvr/utilisation",
            "/sys/class/pvr/gpu_utilisation",
            "/sys/class/drm/card0/device/gpu_busy_percent",
            "/sys/class/devfreq/gpu/load",
            "/sys/class/devfreq/gpu/gpu_load",
            "/sys/class/devfreq/gpufreq/load",
            "/sys/class/devfreq/mali/load",
            "/sys/kernel/ged/hal/gpu_utilization",
            "/sys/module/ged/parameters/gpu_loading",
            "/proc/mtk_mali/utilization"
        };
        private static final String[] GPU_CLOCK_CANDIDATES = {
            "/sys/class/kgsl/kgsl-3d0/gpuclk",
            "/sys/class/kgsl/kgsl-3d0/devfreq/cur_freq",
            "/sys/class/kgsl/kgsl-3d0/gpu_clock",
            "/sys/class/kgsl/kgsl-3d0/clock_mhz",
            "/sys/kernel/gpu/gpu_clock",
            "/sys/kernel/gpu/gpuclk",
            "/sys/kernel/gpu/clock",
            "/sys/devices/platform/kgsl-3d0.0/kgsl/kgsl-3d0/gpuclk",
            "/sys/devices/platform/gpusysfs/gpu_clock",
            "/sys/class/misc/mali0/device/clock",
            "/sys/class/misc/mali0/device/gpu_clock"
        };
        private static final String[] VRAM_CANDIDATES = {
            "/sys/class/kgsl/kgsl-3d0/gpumem",
            "/sys/class/kgsl/kgsl-3d0/gpumem_mapped",
            "/sys/class/kgsl/kgsl-3d0/gpu_memory",
            "/sys/class/kgsl/kgsl-3d0/mem_mapped",
            "/sys/class/kgsl/kgsl-3d0/mem_used"
        };
        private static final String[] NON_DIE = {
            "ocp", "vdroop", "soft_", "bcl", "socd", "batt", "battery", "usb", "skin", "quiet",
            "neutral", "disp", "modem", "charger", "pa-", "ntc", "pm8", "pmic"
        };

        final Context ctx;
        final int coreCount;
        volatile int refreshHz = 60;

        // CPU 负载
        volatile int cpuLoad = -1;
        volatile String cpuScope = "";
        volatile String cpuSrc = "";
        private long prevStatTotal = -1, prevStatIdle = -1;
        private final int[] coreHist = new int[5];
        private int coreHistPos = 0, coreHistN = 0;
        private long prevProcTicks = -1, prevProcMs = 0;
        // CPU / GPU 温度
        volatile int cpuTemp = -1, gpuTemp = -1, gpuRedC = 80, cpuRedC = 80;
        volatile String cpuTempSrc = "", gpuTempSrc = "";
        private final List<String[]> zones;
        // GPU
        volatile String gpuLoadName = "";
        private String gpuLoadPath;
        private boolean gpuLoadMaliInfo = false;
        private String gpuDeltaPath;
        private long gpuPrevBusy = -1, gpuPrevTotal = -1;
        private long maliBusyMs = -1, maliTotalMs = -1, maliWallMs = 0;
        private boolean maliInfoReady = false;
        volatile int gpuLoad = -1;
        private String gpuClockPath;
        volatile int gpuClock = -1;
        private String vramPath;
        volatile int vramMb = -1;
        // RAM
        volatile float ramUsedGb = -1f, ramTotalGb = -1f;
        volatile int ramPct = -1;
        // 电池 / 功耗 / 热状态
        volatile int batPct = -1, batTemp = -1;
        volatile boolean charging = false;
        volatile float powerW = -1f;
        volatile int thermal = -1;

        Metrics(Context context) {
            this.ctx = context;
            coreCount = detectCoreCount();
            zones = loadZones();
            probeGpuLoad();
            probeGpuClock();
            probeVram();
        }

        static String thermalName(int status) {
            if (status < 0 || status >= THERMAL_NAMES.length) return "";
            return THERMAL_NAMES[status];
        }

        private float budgetMs() {
            float r = refreshHz >= 30 && refreshHz <= 240 ? refreshHz : 60f;
            // 60fps 基线预算：高刷屏不把 60fps 游戏误判成超预算；60Hz 以下也不低于 60Hz 标准
            return Math.max(1000f / r, 1000f / 60f);
        }

        void sample() {
            readCpu();
            readCpuTemp();
            readGpu();
            readRam();
            readBattery();
            readThermal();
        }

        private static int detectCoreCount() {
            int n = 0;
            File dir = new File("/sys/devices/system/cpu");
            File[] fs = dir.listFiles(new FileFilter() {
                @Override public boolean accept(File f) { return f.getName().matches("cpu\\d+"); }
            });
            if (fs != null) n = fs.length;
            if (n <= 0) n = Math.max(1, Runtime.getRuntime().availableProcessors());
            return Math.max(1, Math.min(32, n));
        }

        private static long clampLong(long v, long lo, long hi) { return Math.max(lo, Math.min(hi, v)); }

        // ---------- 温度 ----------

        private List<String[]> loadZones() {
            List<String[]> out = new ArrayList<String[]>();
            HashSet<String> seen = new HashSet<String>();
            String[] roots = { "/sys/class/thermal", "/sys/devices/virtual/thermal" };
            for (String root : roots) {
                File dir = new File(root);
                File[] zs = dir.listFiles(new FileFilter() {
                    @Override public boolean accept(File f) { return f.getName().startsWith("thermal_zone"); }
                });
                if (zs == null) continue;
                for (File z : zs) {
                    String type = readFirstLine(z.getAbsolutePath() + "/type");
                    if (type == null) continue;
                    String path = z.getAbsolutePath() + "/temp";
                    if (!seen.add(path)) continue;
                    out.add(new String[] { type.trim().toLowerCase(Locale.US), path });
                }
            }
            return out;
        }

        private static boolean nonDie(String type) {
            for (String t : NON_DIE) if (type.contains(t)) return true;
            return false;
        }

        private static Integer cpuRank(String type) {
            if (nonDie(type)) return null;
            if (type.contains("cpu-silicon")) return 0;
            if (type.contains("cpuss")) return 1;
            if (type.contains("cputop")) return 4;
            if (type.contains("s5p-tmu")) return 3;
            if (type.contains("cpu-1-")) return 2;
            if (type.contains("cpu-0-")) return 3;
            if (type.contains("cpu") && !type.contains("gpu")) return 2;
            if (type.contains("tsens")) return 5;
            if (type.contains("cluster")) return 6;
            if (type.contains("big") || type.contains("mid") || type.contains("little")) return 7;
            if (type.equals("soc") || type.startsWith("soc_") || type.startsWith("soc-")) return 8;
            return null;
        }

        private static Integer gpuRank(String type) {
            if (nonDie(type)) return null;
            if (type.contains("gpu-silicon")) return 0;
            if (type.contains("gpuss")) return 1;
            if (type.contains("mtktsgpu")) return 1;
            if (type.contains("gpu")) return 2;
            if (type.contains("g3d")) return 3;
            if (type.contains("kgsl")) return 4;
            if (type.contains("mali")) return 5;
            if (type.contains("xclipse") || type.contains("sgpu")) return 6;
            return null;
        }

        private List<String[]> rankedZones(boolean gpu) {
            List<String[]> hits = new ArrayList<String[]>();
            for (String[] z : zones) {
                Integer r = gpu ? gpuRank(z[0]) : cpuRank(z[0]);
                if (r != null) hits.add(new String[] { String.valueOf(r), z[0], z[1] });
            }
            Collections.sort(hits, new Comparator<String[]>() {
                @Override public int compare(String[] a, String[] b) {
                    int c = Integer.parseInt(a[0]) - Integer.parseInt(b[0]);
                    return c != 0 ? c : a[2].compareTo(b[2]);
                }
            });
            return hits;
        }

        private static int scaleTemp(int raw) {
            if (raw <= 0) return -1;
            int c;
            if (raw <= 150) c = raw;
            else if (raw <= 1500) c = (raw + 5) / 10;
            else c = (raw + 500) / 1000;
            return (c >= 1 && c <= 150) ? c : -1;
        }

        private static int readTempPath(String path) {
            long raw = readLongFile(path);
            if (raw <= 0 || raw > Integer.MAX_VALUE) return -1;
            return scaleTemp((int) raw);
        }

        private void applyTrip(String zoneTempPath, boolean gpu) {
            try {
                File dir = new File(zoneTempPath).getParentFile();
                if (dir == null) return;
                int max = -1;
                for (int i = 0; i < 12; i++) {
                    int t = scaleTemp((int) readLongFile(new File(dir, "trip_point_" + i + "_temp").getAbsolutePath()));
                    if (t > max) max = t;
                }
                if (max < 70 || max > 115) return;
                if (gpu) gpuRedC = max; else cpuRedC = max;
            } catch (Throwable ignored) { }
        }

        private int familyMaxTemp(String family, boolean gpu, String[] outSrc) {
            int max = -1; String bestType = null, bestPath = null;
            for (String[] z : zones) {
                if (!z[0].startsWith(family)) continue;
                int c = readTempPath(z[1]);
                if (c > max) { max = c; bestType = z[0]; bestPath = z[1]; }
            }
            if (bestPath != null) {
                applyTrip(bestPath, gpu);
                outSrc[0] = shortSrc("thermal:" + bestType);
            }
            return max;
        }

        private int hwmonTemp(boolean gpu, String[] outSrc) {
            try {
                File[] ds = new File("/sys/class/hwmon").listFiles();
                if (ds == null) return -1;
                int max = -1; String bestName = null;
                for (File d : ds) {
                    String name = readFirstLine(d.getAbsolutePath() + "/name");
                    if (name == null) continue;
                    name = name.trim().toLowerCase(Locale.US);
                    boolean isGpu = name.contains("gpu") || name.contains("kgsl") || name.contains("adreno") || name.contains("mali");
                    boolean isCpu = name.contains("cpu") || name.contains("soc") || name.contains("tsens");
                    if (gpu ? !isGpu : !isCpu) continue;
                    File[] fs = d.listFiles();
                    if (fs == null) continue;
                    for (File f : fs) {
                        String n = f.getName();
                        if (!n.startsWith("temp") || !n.endsWith("_input")) continue;
                        int c = scaleTemp((int) readLongFile(f.getAbsolutePath()));
                        if (c > max) { max = c; bestName = name; }
                    }
                }
                if (max > 0 && bestName != null) outSrc[0] = shortSrc("hwmon:" + bestName);
                return max;
            } catch (Throwable t) {
                return -1;
            }
        }

        private static String shortSrc(String s) {
            if (s == null) return "";
            String v = s;
            if (v.startsWith("thermal:")) v = v.substring(8);
            if (v.length() > 12) v = v.substring(0, 12);
            return v;
        }

        private void readCpuTemp() {
            String[] src = new String[1];
            int fam = familyMaxTemp("cpuss", false, src);
            if (fam > 0) { cpuTemp = fam; cpuTempSrc = src[0]; return; }
            for (String[] h : rankedZones(false)) {
                int c = readTempPath(h[2]);
                if (c > 0) {
                    cpuTemp = c;
                    cpuTempSrc = shortSrc("thermal:" + h[1]);
                    applyTrip(h[2], false);
                    return;
                }
            }
            int hw = hwmonTemp(false, src);
            if (hw > 0) { cpuTemp = hw; cpuTempSrc = shortSrc(src[0]); }
            else { cpuTemp = -1; cpuTempSrc = ""; }
        }

        private void readGpuTemp() {
            String[] src = new String[1];
            int fam = familyMaxTemp("gpuss", true, src);
            if (fam > 0) { gpuTemp = fam; gpuTempSrc = src[0]; return; }
            String[] fixed = {
                "/sys/class/kgsl/kgsl-3d0/temp",
                "/sys/class/kgsl/kgsl-3d0/devfreq/temp",
                "/sys/class/misc/mali0/device/temp"
            };
            for (String p : fixed) {
                int c = readTempPath(p);
                if (c > 0) {
                    gpuTemp = c;
                    gpuTempSrc = p.contains("kgsl") ? "kgsl:temp" : "mali0:temp";
                    return;
                }
            }
            for (String[] h : rankedZones(true)) {
                int c = readTempPath(h[2]);
                if (c > 0) {
                    gpuTemp = c;
                    gpuTempSrc = shortSrc("thermal:" + h[1]);
                    applyTrip(h[2], true);
                    return;
                }
            }
            int hw = hwmonTemp(true, src);
            if (hw > 0) { gpuTemp = hw; gpuTempSrc = shortSrc(src[0]); }
            else { gpuTemp = -1; gpuTempSrc = ""; }
        }

        // ---------- CPU 负载（口径自适应） ----------

        private void readCpu() {
            int statRes = tryProcStat();
            if (statRes > 0) {
                cpuScope = "整机";
                cpuSrc = "/proc/stat";
                if (statRes == 1) cpuLoad = -1;
                return;
            }
            int cc = readCoreCtl();
            if (cc > 0) {
                cpuScope = "在线核≈";
                cpuSrc = "core_ctl";
                if (cc == 1) cpuLoad = -1;
                return;
            }
            int pr = readProcessCpu();
            if (pr > 0) {
                cpuScope = "进程";
                cpuSrc = "/proc/pid/stat";
                if (pr == 1) cpuLoad = -1;
                return;
            }
            if (readFreqRatio()) {
                cpuScope = "频率比≈";
                cpuSrc = "cpufreq";
                return;
            }
            cpuScope = "";
            cpuSrc = "";
            cpuLoad = -1;
        }

        /** 0 不可读；1 仅建立基线；2 已更新 */
        private int tryProcStat() {
            BufferedReader r = null;
            try {
                r = new BufferedReader(new FileReader("/proc/stat"));
                String line = r.readLine();
                if (line == null || !line.startsWith("cpu ")) return 0;
                String[] f = line.trim().split("\\s+");
                if (f.length < 5) return 0;
                long total = 0, idle = 0;
                for (int i = 1; i < f.length; i++) {
                    long v = Long.parseLong(f[i]);
                    total += v;
                    if (i == 4 || i == 5) idle += v;
                }
                int res = 1;
                if (prevStatTotal >= 0 && total > prevStatTotal) {
                    long dt = total - prevStatTotal, di = idle - prevStatIdle;
                    cpuLoad = (int) clampLong((dt - di) * 100 / dt, 0, 100);
                    res = 2;
                }
                prevStatTotal = total;
                prevStatIdle = idle;
                return res;
            } catch (Throwable t) {
                return 0;
            } finally {
                if (r != null) try { r.close(); } catch (Throwable ignored) { }
            }
        }

        /** 高通 core_ctl：在线且未 Paused 的核 Busy% 三拍中位再取 5 拍环形中位 */
        private int readCoreCtl() {
            String path = "/sys/devices/system/cpu/cpu0/core_ctl/global_state";
            int[][] hist = new int[3][coreCount];
            for (int i = 0; i < 3; i++) Arrays.fill(hist[i], -1);
            int ok = 0;
            for (int s = 0; s < 3; s++) {
                String text = readAllText(path);
                if (text != null && parseCoreCtl(text, hist[s])) ok++;
            }
            if (ok == 0) return 0;
            int sum = 0, counted = 0;
            for (int i = 0; i < coreCount; i++) {
                int best = median3(hist[0][i], hist[1][i], hist[2][i]);
                if (best < 0) continue;
                sum += best;
                counted++;
            }
            int need = Math.max(2, coreCount / 3);
            if (counted < need) return 0;
            int one = Math.max(0, Math.min(100, sum / counted));
            coreHist[coreHistPos] = one;
            coreHistPos = (coreHistPos + 1) % coreHist.length;
            if (coreHistN < coreHist.length) coreHistN++;
            int[] cp = Arrays.copyOf(coreHist, coreHistN);
            Arrays.sort(cp);
            cpuLoad = cp[coreHistN / 2];
            return 2;
        }

        private static int median3(int a, int b, int c) {
            int n = 0;
            int[] v = new int[3];
            if (a != -1) v[n++] = a;
            if (b != -1) v[n++] = b;
            if (c != -1) v[n++] = c;
            if (n == 0) return -1;
            if (n == 1) return -1;
            if (n == 2) return Math.min(v[0], v[1]);
            int x = v[0], y = v[1], z = v[2];
            return Math.max(Math.min(x, y), Math.min(Math.max(x, y), z));
        }

        private boolean parseCoreCtl(String text, int[] out) {
            String[] blocks = text.split("(?=CPU\\d+)");
            java.util.regex.Pattern pIdx = java.util.regex.Pattern.compile("^CPU(\\d+)");
            java.util.regex.Pattern pBusy = java.util.regex.Pattern.compile("Busy%:\\s*(\\d+)");
            java.util.regex.Pattern pOff = java.util.regex.Pattern.compile("Online:\\s*0");
            java.util.regex.Pattern pPause = java.util.regex.Pattern.compile("Paused:\\s*1");
            boolean any = false;
            for (String b : blocks) {
                if (!b.startsWith("CPU")) continue;
                java.util.regex.Matcher mi = pIdx.matcher(b);
                if (!mi.find()) continue;
                int idx;
                try { idx = Integer.parseInt(mi.group(1)); } catch (Exception e) { continue; }
                if (idx < 0 || idx >= out.length) continue;
                if (pOff.matcher(b).find() || pPause.matcher(b).find()) { out[idx] = -2; any = true; continue; }
                java.util.regex.Matcher mb = pBusy.matcher(b);
                if (!mb.find()) continue;
                int busy;
                try { busy = Integer.parseInt(mb.group(1)); } catch (Exception e) { continue; }
                out[idx] = Math.max(0, Math.min(100, busy));
                any = true;
            }
            return any;
        }

        /** 0 不可读；1 仅建立基线；2 已更新 */
        private int readProcessCpu() {
            try {
                int pid = sTargetPid > 0 ? sTargetPid : android.os.Process.myPid();
                String line = readFirstLine("/proc/" + pid + "/stat");
                if (line == null) return 0;
                int rp = line.lastIndexOf(')');
                if (rp < 0) return 0;
                String[] f = line.substring(rp + 2).trim().split("\\s+");
                if (f.length < 13) return 0;
                long ticks = Long.parseLong(f[11]) + Long.parseLong(f[12]);
                long nowMs = SystemClock.elapsedRealtime();
                if (prevProcTicks >= 0 && ticks >= prevProcTicks && nowMs > prevProcMs) {
                    double pct = (ticks - prevProcTicks) * 1000.0 / (nowMs - prevProcMs) / Math.max(1, coreCount);
                    cpuLoad = (int) Math.max(0, Math.min(100, Math.round(pct)));
                    prevProcTicks = ticks;
                    prevProcMs = nowMs;
                    return 2;
                }
                prevProcTicks = ticks;
                prevProcMs = nowMs;
                return 1;
            } catch (Throwable t) {
                return 0;
            }
        }

        private boolean readFreqRatio() {
            long sum = 0; int counted = 0;
            for (int i = 0; i < coreCount; i++) {
                String base = "/sys/devices/system/cpu/cpu" + i + "/cpufreq/";
                long cur = readLongFile(base + "scaling_cur_freq");
                long max = readLongFile(base + "cpuinfo_max_freq");
                if (cur > 0 && max > 0) {
                    sum += Math.max(0, Math.min(100, cur * 100 / max));
                    counted++;
                }
            }
            if (counted == 0) return false;
            cpuLoad = (int) (sum / counted);
            return true;
        }

        // ---------- GPU ----------

        private static int percentInt(String line) {
            if (line == null) return -1;
            java.util.regex.Matcher m = java.util.regex.Pattern.compile("(?<![0-9.])(\\d{1,3})(?![0-9.])").matcher(line.trim());
            if (!m.find()) return -1;
            int v = Integer.parseInt(m.group(1));
            return (v >= 0 && v <= 100) ? v : -1;
        }

        private void probeGpuLoad() {
            LinkedHashSet<String> set = new LinkedHashSet<String>();
            for (String p : GPU_LOAD_CANDIDATES) if (new File(p).canRead()) set.add(p);
            try {
                File[] devs = new File("/sys/class/devfreq").listFiles();
                if (devs != null) {
                    String[] tokens = { "gpubw", "busmon", "bwmon", "llcc", "ddr", "bus" };
                    String[] files = { "load", "gpu_busy", "utilisation", "utilization", "gpu_busy_percentage" };
                    for (File d : devs) {
                        String n = d.getName().toLowerCase(Locale.US);
                        boolean skip = false;
                        for (String t : tokens) if (n.contains(t)) { skip = true; break; }
                        if (skip) continue;
                        boolean gpuNode = n.contains("gpu") || n.contains("kgsl") || n.contains("3d") || n.contains("mali") || n.contains("g3d");
                        for (String f : files) {
                            String p = d.getAbsolutePath() + "/" + f;
                            if (new File(p).canRead() && (gpuNode || f.equals("gpu_busy_percentage"))) set.add(p);
                        }
                    }
                }
            } catch (Throwable ignored) { }
            for (String path : set) {
                String line = readFirstLine(path);
                if (line == null) continue;
                int v = parseGpuLoadLine(path, line, false);
                if (v >= 0) {
                    gpuLoadPath = path;
                    gpuLoadName = shortGpuName(path);
                    return;
                }
            }
            File maliInfo = new File("/sys/class/misc/mali0/device/gpuinfo");
            if (maliInfo.canRead()) {
                gpuLoadPath = maliInfo.getAbsolutePath();
                gpuLoadMaliInfo = true;
                gpuLoadName = "mali:gpuinfo";
            }
        }

        private static String shortGpuName(String path) {
            String p = path.toLowerCase(Locale.US);
            if (p.contains("kgsl")) return "kgsl";
            if (p.contains("mali0")) return "mali0";
            if (p.contains("ged")) return "GED";
            if (p.contains("sgpu") || p.contains("samsung")) return "sgpu";
            if (p.contains("pvr")) return "pvr";
            if (p.contains("devfreq")) return "devfreq";
            if (p.contains("/sys/kernel/gpu/")) return "kernel:gpu";
            if (p.contains("drm")) return "drm";
            return "sysfs";
        }

        private int parseGpuLoadLine(String path, String line, boolean useDelta) {
            if (line == null) return -1;
            String s = line.trim();
            if (s.isEmpty()) return -1;
            try {
                if (s.contains(" ") || s.contains("\t")) {
                    String[] parts = s.split("\\s+");
                    if (parts.length >= 2) {
                        long busy = -1, total = -1;
                        boolean numeric = true;
                        try { busy = Long.parseLong(parts[0]); total = Long.parseLong(parts[1]); } catch (Exception e) { numeric = false; }
                        if (numeric && busy >= 0 && total > 0) {
                            if (useDelta && path.equals(gpuDeltaPath)) {
                                long db = busy - gpuPrevBusy, dt = total - gpuPrevTotal;
                                gpuPrevBusy = busy; gpuPrevTotal = total;
                                if (dt > 0 && db >= 0 && db <= dt) return (int) (100 * db / dt);
                                return (int) Math.max(0, Math.min(100, busy * 100 / total));
                            }
                            if (useDelta) {
                                gpuDeltaPath = path;
                                gpuPrevBusy = busy;
                                gpuPrevTotal = total;
                            }
                            return (int) Math.max(0, Math.min(100, busy * 100 / total));
                        }
                    }
                    return percentInt(parts[0]);
                }
                return percentInt(s);
            } catch (Throwable ignored) {
                return -1;
            }
        }

        private static long parseLoose(String s) {
            if (s == null) return 0;
            String d = s.replaceAll("[^0-9]", "");
            if (d.isEmpty()) return 0;
            try { return Long.parseLong(d); } catch (Exception e) { return 0; }
        }

        private int readMaliInfoDelta() {
            try {
                String first = readFirstLine(gpuLoadPath);
                if (first == null) return -1;
                long busy = 0, total = 0;
                String[] parts = first.split("[,\\s]+");
                for (int i = 0; i < parts.length - 1; i++) {
                    if (parts[i].equalsIgnoreCase("busy") || parts[i].equalsIgnoreCase("gpu_busy")) busy = parseLoose(parts[i + 1]);
                    if (parts[i].equalsIgnoreCase("total") || parts[i].equalsIgnoreCase("gpu_total")) total = parseLoose(parts[i + 1]);
                }
                if (total > 0) {
                    if (maliInfoReady && total > maliTotalMs && busy >= maliBusyMs) {
                        int load = (int) (100 * (busy - maliBusyMs) / (total - maliTotalMs));
                        maliBusyMs = busy; maliTotalMs = total;
                        return Math.max(0, Math.min(100, load));
                    }
                    maliBusyMs = busy; maliTotalMs = total; maliInfoReady = true;
                    return -1;
                }
                String second = readNthLine(gpuLoadPath, 1);
                if (second == null) return -1;
                String[] p2 = second.trim().split("\\s+");
                if (p2.length == 0) return -1;
                long cum = parseLoose(p2[p2.length - 1]);
                long now = SystemClock.elapsedRealtime();
                long dMs = cum - maliBusyMs, dWall = now - maliWallMs;
                maliBusyMs = cum; maliWallMs = now;
                if (!maliInfoReady || dWall <= 0 || dMs < 0) { maliInfoReady = true; return -1; }
                return (int) Math.min(100, dMs * 100L / dWall);
            } catch (Throwable t) {
                return -1;
            }
        }

        private void probeGpuClock() {
            List<String> list = new ArrayList<String>();
            for (String p : GPU_CLOCK_CANDIDATES) if (new File(p).canRead()) list.add(p);
            try {
                File[] devs = new File("/sys/class/devfreq").listFiles();
                if (devs != null) {
                    for (File d : devs) {
                        String n = d.getName().toLowerCase(Locale.US);
                        if (n.contains("gpu") || n.contains("kgsl") || n.contains("3d") || n.contains("mali")) {
                            String p = d.getAbsolutePath() + "/cur_freq";
                            if (new File(p).canRead()) list.add(p);
                        }
                    }
                }
            } catch (Throwable ignored) { }
            for (String p : list) {
                long raw = readLongFile(p);
                if (raw > 0) { gpuClockPath = p; return; }
            }
        }

        private void probeVram() {
            for (String p : VRAM_CANDIDATES) {
                if (new File(p).canRead()) { vramPath = p; return; }
            }
        }

        private void readGpu() {
            if (gpuLoadPath == null) gpuLoad = -1;
            else if (gpuLoadMaliInfo) gpuLoad = readMaliInfoDelta();
            else {
                String line = readFirstLine(gpuLoadPath);
                gpuLoad = line == null ? -1 : parseGpuLoadLine(gpuLoadPath, line, true);
                if (gpuLoad >= 0) gpuLoadName = shortGpuName(gpuLoadPath);
            }
            readGpuTemp();
            gpuClock = -1;
            if (gpuClockPath != null) {
                long raw = readLongFile(gpuClockPath);
                if (raw > 0) {
                    int mhz;
                    if (raw > 10_000_000L) mhz = (int) (raw / 1_000_000L);
                    else if (raw > 10_000L) mhz = (int) (raw / 1_000L);
                    else mhz = (int) raw;
                    if (mhz >= 50 && mhz <= 3000) gpuClock = mhz;
                }
            }
            vramMb = -1;
            if (vramPath != null) {
                long v = readLongFile(vramPath);
                if (v > 0) {
                    long mb = v / 1048576L;
                    if (mb > 0 && mb < 65536L) vramMb = (int) mb;
                }
            }
        }

        // ---------- 内存 / 电池 / 热状态 ----------

        private void readRam() {
            try {
                ActivityManager am = (ActivityManager) ctx.getSystemService(Context.ACTIVITY_SERVICE);
                if (am == null) return;
                ActivityManager.MemoryInfo mi = new ActivityManager.MemoryInfo();
                am.getMemoryInfo(mi);
                if (mi.totalMem > 0) {
                    long used = mi.totalMem - mi.availMem;
                    ramUsedGb = used / 1_073_741_824f;
                    ramTotalGb = mi.totalMem / 1_073_741_824f;
                    ramPct = (int) Math.round(100.0 * used / mi.totalMem);
                }
            } catch (Throwable ignored) { }
        }

        private void readBattery() {
            try {
                Intent b = ctx.registerReceiver(null, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
                if (b == null) return;
                int level = b.getIntExtra(BatteryManager.EXTRA_LEVEL, -1);
                int scale = b.getIntExtra(BatteryManager.EXTRA_SCALE, -1);
                batPct = (scale > 0 && level >= 0) ? (int) (100 * level / scale) : -1;
                int temp = b.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, -1);
                batTemp = temp > 0 ? temp / 10 : -1;
                int voltage = b.getIntExtra(BatteryManager.EXTRA_VOLTAGE, -1);
                int status = b.getIntExtra(BatteryManager.EXTRA_STATUS, -1);
                charging = status == BatteryManager.BATTERY_STATUS_CHARGING || status == BatteryManager.BATTERY_STATUS_FULL;
                powerW = charging ? -1f : readDischargePowerW(voltage);
            } catch (Throwable ignored) { }
        }

        /** 只在放电时估算整机功耗：功率节点/电流×电压；0 电流或超范围返回 -1，不显示 0W 占位 */
        private float readDischargePowerW(int voltageMv) {
            if (voltageMv <= 0) return -1f;
            String[] powerPaths = {
                "/sys/class/power_supply/battery/power_now",
                "/sys/class/power_supply/bms/power_now",
                "/sys/class/power_supply/main/power_now"
            };
            for (String p : powerPaths) {
                long raw = readLongFile(p);
                if (raw > 0) {
                    float w = raw / 1_000_000f;
                    if (w >= 0.05f && w <= 30f) return w;
                }
            }
            long cur = 0;
            try {
                BatteryManager bm = (BatteryManager) ctx.getSystemService(Context.BATTERY_SERVICE);
                if (bm != null) cur = bm.getLongProperty(BatteryManager.BATTERY_PROPERTY_CURRENT_NOW);
            } catch (Throwable ignored) { }
            if (cur == 0 || cur == Long.MIN_VALUE) cur = readLongFile("/sys/class/power_supply/battery/current_now");
            if (cur == 0 || cur == Long.MIN_VALUE) cur = readLongFile("/sys/class/power_supply/bms/current_now");
            if (cur == 0 || cur == Long.MIN_VALUE) return -1f;
            float w = Math.abs(cur) / 1_000_000f * (voltageMv / 1000f);
            if (w < 0.05f || w > 30f) return -1f;
            return w;
        }

        private void readThermal() {
            if (Build.VERSION.SDK_INT < 29) { thermal = -1; return; }
            try {
                PowerManager pm = (PowerManager) ctx.getSystemService(Context.POWER_SERVICE);
                if (pm == null) { thermal = -1; return; }
                int st = pm.getCurrentThermalStatus();
                thermal = (st >= 0 && st <= 6) ? st : -1;
            } catch (Throwable t) {
                thermal = -1;
            }
        }

        // ---------- sysfs 读取 ----------

        private static String readFirstLine(String path) {
            BufferedReader br = null;
            try {
                br = new BufferedReader(new FileReader(path));
                return br.readLine();
            } catch (Throwable t) {
                return null;
            } finally {
                if (br != null) try { br.close(); } catch (Throwable ignored) { }
            }
        }

        private static String readNthLine(String path, int index) {
            BufferedReader br = null;
            try {
                br = new BufferedReader(new FileReader(path));
                String line = null;
                for (int i = 0; i <= index; i++) {
                    line = br.readLine();
                    if (line == null) return null;
                }
                return line;
            } catch (Throwable t) {
                return null;
            } finally {
                if (br != null) try { br.close(); } catch (Throwable ignored) { }
            }
        }

        private static String readAllText(String path) {
            BufferedReader br = null;
            try {
                br = new BufferedReader(new FileReader(path));
                StringBuilder sb = new StringBuilder(256);
                String line;
                int total = 0;
                while ((line = br.readLine()) != null && total < 32768) {
                    sb.append(line).append('\n');
                    total += line.length();
                }
                return sb.toString();
            } catch (Throwable t) {
                return null;
            } finally {
                if (br != null) try { br.close(); } catch (Throwable ignored) { }
            }
        }

        private static long readLongFile(String path) {
            String s = readFirstLine(path);
            if (s == null) return -1;
            try {
                s = s.trim();
                if (s.isEmpty()) return -1;
                return Long.parseLong(s);
            } catch (Exception e) {
                return -1;
            }
        }
    }

}