/*
 * WinlatorHUD v4.0 — Winlator 专用性能监控叠加层
 *
 * 基于 Android View 渲染管线，零 Vulkan layer 依赖，零闪烁。
 * 横向顶部横条 + 竖向侧边紧凑面板，各 4 级密度（精简/标准/详细/MEGA）。
 *
 * v4.0 变更:
 *   - 帧率单源：显示值统一取 FrameTracker.displayFps()，setPresentedFps() 降为兼容转发
 *   - CPU 负载进程口径：/proc/<pid>/stat utime+stime 对墙钟差值，setTargetPid() 指定目标
 *   - 磁盘 I/O 按目标进程读取，进程拿不到时显示 -（不再直接摆 N/A）
 *   - 生命周期幂等：init() 重复调用显式返回状态，release() 幂等且释放后可重新初始化
 *   - 四形态专属渲染器：掌机仪表 / 侧栏抽屉 / 模块画布（逐卡拖动）/ 边缘遥测带（点按展开）
 *
 * v3.8 变更:
 *   - 数据源自检面板：13个数据源绿/黄/红状态指示灯，可视化显示哪些读到/被拦
 *   - 公共 API: toggleSelfCheck() / setSelfCheckEnabled() / buildSelfCheckReport()
 *
 * v3.7 变更（记录扩展 + Demo App + 一键补丁脚本）:
 *   - CSV/JSON 记录加入热节流状态和磁盘 I/O（21列）
 *   - 新增 Demo App 模块（独立可运行，模拟帧率，无需 Winlator）
 *   - patch/patch_winlator_hud.py 一键集成补丁生成器
 *
 * v3.6 变更（参考 Xnick417x/WinNative FrameRating + SC0O8Y/GameNative-Performance，独立实现）：
 *   - 功耗读取升级：BatteryManager 官方 API + 2 个 sysfs 三级回退（修复多数设备显示"-"问题）
 *   - 热节流状态：PowerManager.getCurrentThermalStatus() 六级显示（none→shutdown）
 *   - 帧时间直方图：PC MangoHud 招牌功能，详细/MEGA 模式显示帧时间分布
 *   - 磁盘 I/O：/proc/self/io 读取进程读写速率（尽力而为）
 *
 * v3.5 变更：GPU/CPU/RAM 负载值自动变色 / 仪表盘进度条 / 3套预设主题
 * v3.4 变更：多 Fork 接入指南
 * v3.3 变更：CSV/JSON 性能记录导出
 * v3.2 变更：MEGA 密度级 / 锁定徽章动画 / 可配置外观 / Mali GPU / 温度优先级排序
 * v3.1 变更：配置持久化 / setPresentedFps() 帧生成 / 诊断导出
 *
 * 手势：单击循环密度，双击切换横/竖，拖拽移动，长按1.5s锁定。
 */
package com.winlator.hud;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.graphics.Canvas;
import android.hardware.display.DisplayManager;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Shader;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.Point;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.os.BatteryManager;
import android.os.Build;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.SystemClock;
import android.provider.Settings;
import android.util.DisplayMetrics;
import android.util.TypedValue;
import android.view.Display;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.view.WindowManager;
import android.widget.FrameLayout;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileFilter;
import java.io.FileReader;
import java.io.FileWriter;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Date;
import java.util.List;
import java.util.Locale;

public final class WinlatorHUD {

    private static final String PREFS_NAME = "winlator_hud_prefs";
    private static final String KEY_DENSITY = "density";
    private static final String KEY_ORIENTATION = "orientation";
    private static final String KEY_OFFSET_X = "offset_x";
    private static final String KEY_POS_X = "pos_x";
    private static final String KEY_POS_Y = "pos_y";
    private static final String KEY_POS_USER = "pos_user";
    private static final String KEY_BG_ALPHA = "bg_alpha";
    private static final String KEY_OUTLINE = "outline_intensity";
    private static final String KEY_SHOW_MASK = "show_mask";

    // ==================== 显示元素位掩码 ====================
    public static final int SHOW_FPS          = 1 << 0;
    public static final int SHOW_FRAMETIME    = 1 << 1;
    public static final int SHOW_AVG_FPS      = 1 << 2;
    public static final int SHOW_1PC_LOW      = 1 << 3;
    public static final int SHOW_01PC_LOW     = 1 << 4;
    public static final int SHOW_GRAPH        = 1 << 5;
    public static final int SHOW_GPU_LOAD     = 1 << 6;
    public static final int SHOW_GPU_TEMP     = 1 << 7;
    public static final int SHOW_GPU_CLOCK    = 1 << 8;
    public static final int SHOW_VRAM         = 1 << 9;
    public static final int SHOW_CPU_LOAD     = 1 << 10;
    public static final int SHOW_CPU_TEMP     = 1 << 11;
    public static final int SHOW_CPU_CLOCK    = 1 << 12;
    public static final int SHOW_CPU_CORES    = 1 << 13;
    public static final int SHOW_RAM          = 1 << 14;
    public static final int SHOW_SWAP         = 1 << 15;
    public static final int SHOW_BATTERY      = 1 << 16;
    public static final int SHOW_BAT_POWER    = 1 << 17;
    public static final int SHOW_NETWORK      = 1 << 18;
    public static final int SHOW_ENGINE       = 1 << 19;
    public static final int SHOW_RESOLUTION   = 1 << 20;
    public static final int SHOW_WINE_VERSION = 1 << 21;
    public static final int SHOW_DURATION     = 1 << 22;
    public static final int SHOW_BAT_TIME     = 1 << 24;
    public static final int SHOW_REFRESH_RATE = 1 << 25;
    public static final int SHOW_EXE_NAME     = 1 << 26;
    public static final int SHOW_DX_VERSION   = 1 << 27;

    // ==================== 预设密度 ====================
    public static final int SHOW_COMPACT = SHOW_FPS | SHOW_GPU_LOAD | SHOW_CPU_LOAD | SHOW_RAM | SHOW_BATTERY;

    public static final int SHOW_DEFAULT = SHOW_FPS | SHOW_FRAMETIME | SHOW_AVG_FPS
            | SHOW_1PC_LOW | SHOW_01PC_LOW | SHOW_GRAPH
            | SHOW_GPU_LOAD | SHOW_GPU_TEMP | SHOW_GPU_CLOCK | SHOW_VRAM
            | SHOW_CPU_LOAD | SHOW_CPU_TEMP | SHOW_CPU_CLOCK | SHOW_CPU_CORES
            | SHOW_RAM | SHOW_BATTERY | SHOW_BAT_TIME
            | SHOW_ENGINE;

    public static final int SHOW_DETAILED = SHOW_FPS | SHOW_FRAMETIME | SHOW_AVG_FPS
            | SHOW_1PC_LOW | SHOW_01PC_LOW | SHOW_GRAPH
            | SHOW_GPU_LOAD | SHOW_GPU_TEMP | SHOW_GPU_CLOCK | SHOW_VRAM
            | SHOW_CPU_LOAD | SHOW_CPU_TEMP | SHOW_CPU_CLOCK | SHOW_CPU_CORES
            | SHOW_RAM | SHOW_SWAP | SHOW_BATTERY | SHOW_BAT_TIME
            | SHOW_NETWORK | SHOW_ENGINE | SHOW_RESOLUTION | SHOW_WINE_VERSION
            | SHOW_DURATION | SHOW_REFRESH_RATE | SHOW_EXE_NAME;

    public static final int SHOW_MEGA = SHOW_DETAILED | SHOW_DX_VERSION;

    // ==================== 密度模式 ====================
    public static final int DENSITY_COMPACT  = 0;
    public static final int DENSITY_NORMAL   = 1;
    public static final int DENSITY_DETAILED = 2;
    public static final int DENSITY_MEGA     = 3;
    private static final String[] DENSITY_NAMES = {"精简", "标准", "详细", "MEGA"};

    // ==================== 方向模式 ====================
    public static final int ORIENT_HORIZONTAL = 0;
    public static final int ORIENT_VERTICAL   = 1;
    private static final String[] ORIENT_NAMES = {"横条", "竖列"};

    // ==================== 颜色 ====================
    private static final int C_BG       = 0xCC000000;
    private static final int C_BORDER   = 0x33FFFFFF;
    private static final int C_LABEL    = 0xFF888888;
    private static final int C_TEXT     = 0xFFFFFFFF;
    private static final int C_DIM      = 0xFFAAAAAA;
    private static final int C_GPU      = 0xFF4CAF50;
    private static final int C_CPU      = 0xFF2196F3;
    private static final int C_RAM      = 0xFF9C27B0;
    private static final int C_BAT      = 0xFFFF9800;
    private static final int C_FPS_GOOD = 0xFF4CAF50;
    private static final int C_FPS_MED  = 0xFFFFC107;
    private static final int C_FPS_LOW  = 0xFFF44336;
    private static final int C_TEMP_HOT = 0xFFF44336;
    private static final int C_GRAPH    = 0xFF4CAF50;
    private static final int C_GRAPH_BG = 0x224CAF50;
    private static final int C_LOCK     = 0xFFFFFFFF;

    // ==================== v3.5 主题 ====================
    public static final int THEME_DEFAULT = 0; // 蓝绿配色（原默认）
    public static final int THEME_GREEN   = 1; // 暗夜绿（参考 Xnick417x PerformanceHud）
    public static final int THEME_AMBER   = 2; // 暖橙（低蓝光，适合夜间）

    private static int sTheme = THEME_DEFAULT;

    // 主题色表：[主题][指标类型]
    // 指标类型：0=GPU, 1=CPU, 2=RAM, 3=BAT, 4=LABEL, 5=TEXT, 6=DIM
    private static final int[][] THEME_COLORS = {
        // THEME_DEFAULT（原配色）
        { 0xFF4CAF50, 0xFF2196F3, 0xFF9C27B0, 0xFFFF9800, 0xFF888888, 0xFFFFFFFF, 0xFFAAAAAA },
        // THEME_GREEN（暗夜绿）
        { 0xFF35D0BA, 0xFF1A9FFF, 0xFF7C4DFF, 0xFFFFB020, 0xFF7A8FA8, 0xFFF0F4FF, 0xFF7A8FA8 },
        // THEME_AMBER（暖橙）
        { 0xFFFFA726, 0xFFEF6C00, 0xFF8D6E63, 0xFFFFCC80, 0xFFBDBDBD, 0xFFFFF8E1, 0xFFBDBDBD },
    };


    // ==================== v3.9 语言层 ====================
    public static final int LANG_ZH = 0;
    public static final int LANG_EN = 1;
    private static int sLanguage = LANG_ZH; // 默认中文

    /** v3.9: 设置显示语言（LANG_ZH / LANG_EN） */
    public static void setLanguage(int lang) {
        sLanguage = (lang == LANG_EN) ? LANG_EN : LANG_ZH;
    }

    /** v3.9: 标签翻译（GPU/CPU 等通用缩写不翻译） */
    private static String L(String en) {
        if (sLanguage == LANG_EN) return en;
        switch (en) {
            case "FPS": return "帧率";
            case "RAM": return "内存";
            case "BAT": return "电池";
            case "AVG": return "平均";
            case "NET": return "网络";
            case "DISK": return "磁盘";
            case "DISP": return "显示";
            case "VRAM": return "显存";
            case "SWP": return "交换";
            case "THROTTLE": return "降频";
            case "1%": return "1%低";
            case "0.1%": return "0.1%低";
            case "PROC": return "进程";
            default: return en;
        }
    }

    /** v3.5+ 获取当前主题的指标颜色 */
    private static int themeColor(int type) {
        return THEME_COLORS[sTheme][type];
    }

    /** v3.5+ 负载值自动变色：绿<60% → 黄<85% → 红≥85% */
    private static int loadColor(int load) {
        if (load < 0) return themeColor(0); // 不可用用主题色
        if (load >= 85) return 0xFFF44336; // 红
        if (load >= 60) return 0xFFFFC107; // 黄
        return 0xFF4CAF50; // 绿
    }

    /** v3.5+ 温度自动变色：绿<60°C → 黄<80°C → 红≥80°C */
    private static int tempColor(int temp) {
        if (temp < 0) return themeColor(0);
        if (temp >= 80) return 0xFFF44336;
        if (temp >= 60) return 0xFFFFC107;
        return 0xFF4CAF50;
    }

    // ==================== 锁定徽章动画时序 ====================
    private static final long FADE_IN_MS = 160;
    private static final long HOLD_TOGGLE_MS = 1500;
    private static final long FADE_OUT_MS = 420;

    // ==================== 单例状态 ====================
    private static HUDView sView;
    private static FrameTracker sTracker;
    private static SystemMetrics sMetrics;
    private static HandlerThread sThread;
    private static Handler sHandler;
    private static boolean sRunning;
    private static SharedPreferences sPrefs;
    private static WindowManager sWm;
    private static WindowManager.LayoutParams sLp;
    private static boolean sOverlayMode;

    private static String sEngine = "";
    private static String sResolution = "";
    private static String sWineVersion = "";
    private static String sDxVersion = "";

    private static volatile float sPresentedFps = 0f;

    // v4.0: 监控目标进程 pid（CPU 负载口径 / 磁盘 IO 口径），未指定时为 -1
    private static volatile int sTargetPid = -1;
    private static volatile boolean sPidHostSet = false; // v4.0: 宿主显式指定后自动发现不覆盖

    // v3.3: 性能记录
    private static RecordingSession sRecording;
    private static long sRecordIntervalMs = 1000;
    private static long sLastRecordTime = 0;

    private static final Runnable sTick = new Runnable() {
        @Override public void run() {
            if (sRunning && sMetrics != null) {
                sMetrics.update();
                EnvProbe.tick();
                // v4.1: 帧率折线改为 500ms 采样一次（120 点 = 60s 趋势），不再每帧往里塞
                if (sView != null) sView.pushGraph(sTracker != null ? sTracker.displayFps() : 0);
                if (sView != null) sView.checkOverlayBounds();
                if (sView != null) sView.postInvalidate();
                // v3.3: 性能记录采样（IO 线程，零渲染开销）
                if (sRecording != null && sRecording.isActive()) {
                    long now = SystemClock.uptimeMillis();
                    if (now - sLastRecordTime >= sRecordIntervalMs) {
                        sRecording.addPoint(sTracker, sMetrics);
                        sLastRecordTime = now;
                    }
                }
            }
            if (sHandler != null) sHandler.postDelayed(this, 500);
        }
    };

    // ==================== 公共 API ====================

    /** v4.0: 返回 false 表示 HUD 已在运行、本次调用未重复初始化 */
    public static boolean init(Activity activity) {
        return init(activity, SHOW_DEFAULT, DENSITY_COMPACT, ORIENT_HORIZONTAL);
    }

    /** 是否已授予「显示在其他应用上层」权限（仅 initOverlay 需要） */
    public static boolean canDrawOverlays(Context context) {
        return Build.VERSION.SDK_INT < 23 || Settings.canDrawOverlays(context);
    }

    /** 系统悬浮窗：挂到 WindowManager 的 TYPE_APPLICATION_OVERLAY 窗口，可盖在别的应用上方。
     *  需要「显示在其他应用上层」权限；没有权限时返回 false，不悄悄退回 Activity 内嵌。 */
    public static boolean initOverlay(Activity activity) {
        return initOverlay(activity, SHOW_DEFAULT, DENSITY_COMPACT, ORIENT_HORIZONTAL);
    }

    public static boolean initOverlay(Activity activity, int showMask, int density, int orientation) {
        if (!canDrawOverlays(activity)) return false;
        return initInternal(activity, showMask, density, orientation, true);
    }

    /** 当前是否跑在系统悬浮窗（initOverlay）模式 */
    public static boolean isOverlayMode() { return sRunning && sOverlayMode; }

    /** v4.0: 重复调用显式返回状态；release() 后可重新初始化 */
    public static boolean init(Activity activity, int showMask, int density, int orientation) {
        return initInternal(activity, showMask, density, orientation, false);
    }

    private static boolean initInternal(Activity activity, int showMask, int density, int orientation, boolean overlay) {
        if (sRunning) return false;
        sPrefs = activity.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);

        int savedDensity = sPrefs.getInt(KEY_DENSITY, -1);
        if (savedDensity >= DENSITY_COMPACT && savedDensity <= DENSITY_MEGA) {
            density = savedDensity;
        }
        int savedOrient = sPrefs.getInt(KEY_ORIENTATION, -1);
        if (savedOrient == ORIENT_HORIZONTAL || savedOrient == ORIENT_VERTICAL) {
            orientation = savedOrient;
        }
        int savedMask = sPrefs.getInt(KEY_SHOW_MASK, -1);
        if (savedMask > 0) showMask = savedMask;

        sTracker = new FrameTracker();
        sMetrics = new SystemMetrics(activity);
        sTracker.setMetrics(sMetrics);
        // v4.0: 初始化前收到的外部速率提示转入帧追踪器（单源）
        sTracker.setExternalFps(sPresentedFps);

        sView = new HUDView(activity);
        sView.setShowMask(showMask);
        sView.setDensity(density);
        sView.setOrientation(orientation);
        sView.setBgAlpha(sPrefs.getInt(KEY_BG_ALPHA, 0xCC));
        sView.setOutlineIntensity(sPrefs.getFloat(KEY_OUTLINE, 0.4f));
        sTheme = sPrefs.getInt("theme", THEME_DEFAULT);
        sOverlayMode = overlay;

        if (sPrefs.getBoolean(KEY_POS_USER, false)) {
            sView.restorePosition(sPrefs.getInt(KEY_POS_X, 0), sPrefs.getInt(KEY_POS_Y, 0));
        } else {
            int legacyX = sPrefs.getInt(KEY_OFFSET_X, 0);
            if (legacyX != 0) sView.restorePosition(legacyX, Integer.MIN_VALUE);
        }

        if (overlay) {
            sView.setOverlay(true);
            sWm = (WindowManager) activity.getSystemService(Context.WINDOW_SERVICE);
            sLp = new WindowManager.LayoutParams(
                    WindowManager.LayoutParams.WRAP_CONTENT,
                    WindowManager.LayoutParams.WRAP_CONTENT,
                    Build.VERSION.SDK_INT >= 26 ? WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
                            : WindowManager.LayoutParams.TYPE_PHONE,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                            | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                            | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                    PixelFormat.TRANSLUCENT);
            sLp.gravity = Gravity.TOP | Gravity.START;
            if (Build.VERSION.SDK_INT >= 28) {
                sLp.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
            }
            sWm.addView(sView, sLp);
        } else {
            sWm = null;
            sLp = null;
            // 内嵌进 Activity 的 decor：只是 FrameLayout 子 View，宽高/对齐生效，WindowManager 那套 flag 对子 View 无效
            FrameLayout decor = (FrameLayout) activity.getWindow().getDecorView();
            FrameLayout.LayoutParams flp = new FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT);
            flp.gravity = Gravity.TOP | Gravity.START;
            decor.addView(sView, flp);
        }

        sThread = new HandlerThread("WinlatorHUD");
        sThread.start();
        sHandler = new Handler(sThread.getLooper());
        sHandler.post(sTick);
        sRunning = true;
        sView.post(new Runnable() {
            @Override public void run() {
                if (sView != null) sView.onWindowAttached();
            }
        });
        return true;
    }

    /** v4.0: HUD 是否运行中（供宿主判断生命周期状态） */
    public static boolean isRunning() {
        return sRunning && sThread != null && sThread.isAlive();
    }

    public static void recordFrame() {
        if (sTracker != null) sTracker.recordFrame();
    }

    /**
     * @deprecated v4.0 起帧率显示由 recordFrame() 单一帧源供数（FrameTracker.displayFps()）。
     * 本方法保留兼容：仅作为帧生成场景的外部速率提示，影响显示优先值与 FG× 标注，
     * 不再形成独立的显示计数。
     */
    @Deprecated
    public static void setPresentedFps(float fps) {
        sPresentedFps = fps > 0 ? fps : 0f;
        if (sTracker != null) sTracker.setExternalFps(fps);
    }

    /**
     * v4.0: 指定监控目标进程 pid（游戏子进程）。
     * 影响 CPU 负载与磁盘 IO 的采样口径：CPU 未指定时用自身进程；磁盘 IO 未指定时自动找游戏进程，
     * 不再读宿主进程数据冒充游戏数据。
     */
    /** v4.0 F0: 形态预设 */
    public static final int FORM_HANDHELD = 0;  // 掌机仪表
    public static final int FORM_DRAWER = 1;    // 侧栏抽屉
    public static final int FORM_CANVAS = 2;    // 模块画布
    public static final int FORM_RIBBON = 3;    // 边缘遥测带

    /** v4.0 F3: 皮肤 */
    public static final int SKIN_CLASSIC = 0;
    public static final int SKIN_NEON = 1;
    public static final int SKIN_MONO = 2;

    /** v4.0: 遥测带展开副带开关（FORM_RIBBON） */
    public static void setRibbonExpanded(boolean expanded) {
        if (sView != null) sView.setRibbonExpanded(expanded);
    }

    /** v4.0 F2: 拖动移动开关（默认关，防游戏误触；双击切换横竖、单击切密度不受影响） */
    public static void setHudMovable(boolean movable) {
        if (sView != null) sView.setHudMovable(movable);
    }

    /** v4.0 F3: 整体缩放 0.6-1.4 */
    public static void setHudScale(float scale) {
        if (sView != null) sView.setHudScale(scale);
    }

    /** v4.0 F3: 背景透明度 0-1 */
    public static void setHudOpacity(float opacity) {
        if (sView != null) sView.setHudOpacity(opacity);
    }

    /** v4.0 F3: 皮肤（SKIN_CLASSIC / SKIN_NEON / SKIN_MONO） */
    public static void setSkin(int skin) {
        if (sView != null) sView.setSkin(skin);
    }

    /** v4.0 F3: 描边三档（0=无 1=淡 2=强） */
    public static void setOutlineLevel(int level) {
        if (sView != null) sView.setOutlineLevel(level);
    }

    /** v4.0 F1: 低透明度文字光晕开关（默认开；背景低于 30%/10% 两档自动加强） */
    public static void setGlowEnabled(boolean enabled) {
        if (sView != null) sView.setGlowEnabled(enabled);
    }

    /** v4.0 F0: 单值开关：showFlag 传 SHOW_* 标志位；全部关闭时 HUD 自动隐藏 */
    public static void setMetricVisible(int showFlag, boolean visible) {
        if (sView != null) sView.setMetricVisible(showFlag, visible);
    }

    /** v4.0 F0: 应用形态预设（含形态优先裁剪值集） */
    public static void setFormPreset(int form) {
        if (sView != null) sView.setFormPreset(form);
    }

    public static void setTargetPid(int pid) {
        sTargetPid = pid > 0 ? pid : -1;
        if (pid > 0) sPidHostSet = true;
        // 切换目标后重置采样基线，避免跨 pid 差分产生脏数据
        if (sMetrics != null) sMetrics.resetSamplingBaseline();
    }

    public static void setGameInfo(String engine, String resolution, String wineVersion) {
        sEngine = engine != null ? engine : "";
        sResolution = resolution != null ? resolution : "";
        sWineVersion = wineVersion != null ? wineVersion : "";
    }

    /** v4.0: 机型标识自动识别（Build），无需宿主传参；SoC 取不到就只给机型 */
    private static String deviceLabel() {
        String soc = "";
        if (Build.VERSION.SDK_INT >= 31) soc = Build.SOC_MODEL;
        if (soc == null || soc.isEmpty()) soc = Build.HARDWARE;
        return Build.MODEL + (soc == null || soc.isEmpty() ? "" : " · " + soc);
    }

    /** v4.0: GPU 型号自动识别（离屏 GL_RENDERER 一次，失败退回 SoC/硬件标识） */
    public static String getGpuModel() {
        return SystemMetrics.MetricSources.gpuModel();
    }

    /** v4.0: 机型短标识（窄块/卡片用，只给机型名防溢出） */
    private static String deviceShort() { return Build.MODEL; }

    /** v3.2+ 设置 DX 版本（MEGA 模式显示） */
    public static void setDxVersion(String dxVersion) {
        sDxVersion = dxVersion != null ? dxVersion : "";
    }

    /** v3.2+ 设置背景透明度（0-255，默认 0xCC） */
    public static void setBgAlpha(int alpha) {
        if (sView != null) sView.setBgAlpha(alpha);
    }

    /** v3.2+ 设置描边强度（0-1，默认 0.4） */
    public static void setOutlineIntensity(float intensity) {
        if (sView != null) sView.setOutlineIntensity(intensity);
    }

    /**
     * v3.5+ 设置主题配色。
     * @param theme THEME_DEFAULT / THEME_GREEN / THEME_AMBER
     */
    public static void setTheme(int theme) {
        if (theme >= 0 && theme < THEME_COLORS.length) {
            sTheme = theme;
            if (sPrefs != null) sPrefs.edit().putInt("theme", theme).apply();
            if (sView != null) sView.postInvalidate();
        }
    }

    /** v3.5+ 获取当前主题 */
    public static int getTheme() { return sTheme; }

    // ==================== v3.3 性能记录 ====================

    /**
     * 开始性能记录。清空之前的记录数据，从当前时刻开始采样。
     * 默认采样间隔 1 秒，可通过 setRecordInterval() 调整。
     * 记录在 IO 线程执行，不影响渲染性能。
     */
    public static void startRecording() {
        sRecording = new RecordingSession();
        sLastRecordTime = 0;
    }

    /**
     * 停止性能记录。记录数据保留，可继续导出。
     * 再次调用 startRecording() 会清空并重新开始。
     */
    public static void stopRecording() {
        if (sRecording != null) sRecording.stop();
    }

    /** 是否正在记录 */
    public static boolean isRecording() {
        return sRecording != null && sRecording.isActive();
    }

    /** 已记录的数据点数量 */
    public static int getRecordingPointCount() {
        return sRecording != null ? sRecording.getPointCount() : 0;
    }

    /** 记录持续时间（毫秒） */
    public static long getRecordingDurationMs() {
        return sRecording != null ? sRecording.getDurationMs() : 0;
    }

    /**
     * 设置记录采样间隔（毫秒），默认 1000ms。
     * 最小 200ms（受 HUD 500ms 刷新周期限制，实际最小约 500ms）。
     */
    public static void setRecordInterval(long intervalMs) {
        sRecordIntervalMs = Math.max(200, intervalMs);
    }

    /**
     * 导出记录为 CSV 文件，保存到应用专属 Files 目录。
     * 文件名格式：winlator-hud-record-YYYYMMDD_HHmmss.csv
     * @return 导出的文件，失败返回 null
     */
    public static File exportRecordingCSV(Context context) {
        if (sRecording == null || sRecording.getPointCount() == 0) return null;
        String ts = new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(new Date());
        File dir = context.getExternalFilesDir(null);
        if (dir == null) dir = context.getFilesDir();
        File out = new File(dir, "winlator-hud-record-" + ts + ".csv");
        return sRecording.exportCSV(out) ? out : null;
    }

    /**
     * 导出记录为 JSON 文件，保存到应用专属 Files 目录。
     * 文件名格式：winlator-hud-record-YYYYMMDD_HHmmss.json
     * @return 导出的文件，失败返回 null
     */
    public static File exportRecordingJSON(Context context) {
        if (sRecording == null || sRecording.getPointCount() == 0) return null;
        String ts = new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(new Date());
        File dir = context.getExternalFilesDir(null);
        if (dir == null) dir = context.getFilesDir();
        File out = new File(dir, "winlator-hud-record-" + ts + ".json");
        return sRecording.exportJSON(out) ? out : null;
    }

    /**
     * 导出记录到指定文件（CSV 或 JSON，由文件扩展名决定）。
     * @param file 目标文件，扩展名必须是 .csv 或 .json
     * @return 是否成功
     */
    public static boolean exportRecording(File file) {
        if (sRecording == null || sRecording.getPointCount() == 0) return false;
        String name = file.getName().toLowerCase();
        if (name.endsWith(".json")) return sRecording.exportJSON(file);
        return sRecording.exportCSV(file);
    }

    public static String buildDiagnosticsReport(Context context) {
        SystemMetrics m = new SystemMetrics(context);
        m.update();
        return m.buildDiagnosticsReport(context);
    }

    public static File exportDiagnostics(Context context) {
        String report = buildDiagnosticsReport(context);
        String ts = new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(new Date());
        File dir = context.getExternalFilesDir(null);
        if (dir == null) dir = context.getFilesDir();
        File out = new File(dir, "winlator-hud-diag-" + ts + ".txt");
        try {
            FileWriter w = new FileWriter(out);
            w.write(report);
            w.close();
        } catch (Exception e) {
            return null;
        }
        return out;
    }

    // ==================== v3.8 数据源自检 ====================

    /** 切换自检面板显示/隐藏 */
    public static void toggleSelfCheck() {
        if (sView != null) {
            sView.selfCheckMode = !sView.selfCheckMode;
            sView.invalidate();
        }
    }

    /** 设置自检面板是否显示 */
    public static void setSelfCheckEnabled(boolean enabled) {
        if (sView != null) {
            sView.selfCheckMode = enabled;
            sView.invalidate();
        }
    }

    /** 生成文本版自检报告（可用于日志或导出） */
    public static String buildSelfCheckReport(Context context) {
        SystemMetrics m = new SystemMetrics(context);
        m.update();
        StringBuilder sb = new StringBuilder();
        sb.append("=== WinlatorHUD 数据源自检报告 ===\n");
        sb.append("时间: ").append(new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(new Date())).append("\n");
        sb.append("设备: ").append(Build.MANUFACTURER).append(" ").append(Build.MODEL).append("\n");
        sb.append("Android: ").append(Build.VERSION.RELEASE).append(" (API ").append(Build.VERSION.SDK_INT).append(")\n\n");
        String[] names = SystemMetrics.SELF_CHECK_NAMES;
        int[] status = m.selfCheckStatus;
        String[] values = m.selfCheckValue;
        int ok = 0, warn = 0, fail = 0;
        for (int i = 0; i < names.length; i++) {
            String s;
            if (status[i] == 0) { s = "OK"; ok++; }
            else if (status[i] == 1) { s = "PARTIAL"; warn++; }
            else { s = "UNAVAILABLE"; fail++; }
            sb.append(String.format("  [%-11s] %-8s = %s\n", s, names[i], values[i] != null ? values[i] : "-"));
        }
        sb.append("\n汇总: ").append(ok).append(" 正常 / ").append(warn).append(" 部分 / ").append(fail).append(" 不可用\n");
        sb.append("注: 标记 UNAVAILABLE 的数据源通常被 SELinux 或系统权限拦截，\n");
        sb.append("    不影响 HUD 正常运行，仅对应数值显示为 \"-\"。\n");
        return sb.toString();
    }

    /** v4.0: 幂等——未初始化或已释放时重复调用无副作用；释放后可重新 init() */
    public static void release() {
        if (!sRunning && sView == null && sThread == null) return;
        if (sPrefs != null && sView != null) {
            sView.savePrefs();
        }
        sRunning = false;
        sPresentedFps = 0f;
        if (sRecording != null) { sRecording.stop(); sRecording = null; }
        if (sHandler != null) { sHandler.removeCallbacks(sTick); sHandler = null; }
        if (sThread != null) { sThread.quitSafely(); sThread = null; }
        if (sView != null) {
            if (sOverlayMode) {
                if (sWm != null) try { sWm.removeView(sView); } catch (Exception ignored) { }
            } else if (sView.getParent() != null) {
                ((ViewGroup) sView.getParent()).removeView(sView);
            }
        }
        sView = null;
        sTracker = null;
        sMetrics = null;
        sPrefs = null;
        sWm = null;
        sLp = null;
        sOverlayMode = false;
    }

    // ==================== HUD View ====================

    private static final class HUDView extends View {
        private int showMask = SHOW_DEFAULT;
        private int density = DENSITY_COMPACT;
        private int orientation = ORIENT_HORIZONTAL;
        private boolean locked = false;
        private boolean selfCheckMode = false; // v3.8: 数据源自检面板
        private int bgAlpha = 0xCC;
        private float outlineIntensity = 0.4f;
        private boolean glowEnabled = true; // v4.0 F1: 低透明度文字光晕
        private float hudScale = 1f;        // v4.0 F3: 整体缩放 0.6-1.4
        private int skin = SKIN_CLASSIC;    // v4.0 F3: 皮肤
        private boolean movable = false;    // v4.0 F2: 拖动移动开关（默认关，防游戏误触）

        private float dp;
        private int textSize;
        private int smallTextSize;
        private int fpsTextSize;
        private int rowH;
        private int smallRowH;
        private int pad;
        private int graphH;
        private int topInset;

        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        // v4.1: 字体直取系统 DroidSansMono（monospace 别名可能被字体包/主题换掉），值粗体 / 标签常规
        private Typeface tfMono;
        private Typeface tfMonoBold;
        private final Paint bgPaint = new Paint();
        private final Paint strokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint lockPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF bgRect = new RectF();
        private final StringBuilder sb = new StringBuilder(64);
        // v4.1: 120 点 × 500ms 采样 = 60s 帧率趋势；两个 Path 复用，避免每次绘制分配
        private final float[] graphData = new float[120];
        private int graphIdx = 0;
        private int graphCount = 0;
        private final Path graphPath = new Path();
        private final Path graphFillPath = new Path();

        // 锁定徽章动画状态
        private long lockFadeStart = 0;
        private boolean lockFadeShowLocked = false;
        private final Runnable lockFadeTick = new Runnable() {
            @Override public void run() {
                long elapsed = SystemClock.uptimeMillis() - lockFadeStart;
                if (elapsed < FADE_IN_MS + HOLD_TOGGLE_MS + FADE_OUT_MS) {
                    invalidate();
                    postDelayed(this, 16);
                }
            }
        };

        // 手势与位置
        private float downX, downY;
        private long downTime;
        private boolean dragging;
        private long lastClickTime;
        private static final long CLICK_TIMEOUT = 250;
        private static final long LONG_PRESS = 1500;
        private static final float TOUCH_SLOP = 16;

        // v4.0 fix: 位置改用 View 位移（内嵌 decor 时）或窗口坐标（系统悬浮窗），不再用画布 translate，
        // 否则拖出 View 自身宽高的部分会被父容器裁掉；横竖两个方向都可拖。
        private boolean overlayMode = false;
        private float posX, posY;
        private boolean posInitialized = false;
        private boolean posFromUser = false;

        HUDView(Context ctx) {
            super(ctx);
            DisplayMetrics dm = ctx.getResources().getDisplayMetrics();
            dp = dm.density;
            Typeface baseTf = null;
            try { baseTf = Typeface.createFromFile("/system/fonts/DroidSansMono.ttf"); } catch (Throwable ignored) { }
            if (baseTf == null) { try { baseTf = Typeface.create("monospace", Typeface.NORMAL); } catch (Throwable ignored) { } }
            if (baseTf == null) baseTf = Typeface.MONOSPACE;
            tfMono = Typeface.create(baseTf, Typeface.NORMAL);
            tfMonoBold = Typeface.create(baseTf, Typeface.BOLD);
            paint.setTypeface(tfMono);
            paint.setSubpixelText(true);
            textSize = sp(11);
            smallTextSize = sp(9);
            fpsTextSize = sp(16);
            rowH = (int)(16 * dp);
            smallRowH = (int)(12 * dp);
            pad = (int)(4 * dp);
            graphH = (int)(24 * dp);
            bgPaint.setColor(C_BG);
            bgPaint.setStyle(Paint.Style.FILL);
            strokePaint.setStyle(Paint.Style.STROKE);
            strokePaint.setStrokeWidth(1);
            lockPaint.setStyle(Paint.Style.FILL);
            int sbId = ctx.getResources().getIdentifier("status_bar_height", "dimen", "android");
            topInset = sbId > 0 ? ctx.getResources().getDimensionPixelSize(sbId) : (int)(24 * dp);
            setBackgroundColor(Color.TRANSPARENT);
        }

        private int sp(int v) { return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, v, getResources().getDisplayMetrics()); }

        void setShowMask(int mask) { this.showMask = mask; resetWidthHold(); requestLayout(); invalidate(); }
        void setDensity(int d) { this.density = Math.max(DENSITY_COMPACT, Math.min(DENSITY_MEGA, d)); resetWidthHold(); requestLayout(); invalidate(); savePrefs(); }
        void setOrientation(int o) { this.orientation = o; resetWidthHold(); requestLayout(); invalidate(); savePrefs(); }
        void setOverlay(boolean b) { this.overlayMode = b; }
        void restorePosition(int x, int y) {
            if (x != Integer.MIN_VALUE) { posX = x; posInitialized = true; posFromUser = true; }
            if (y != Integer.MIN_VALUE) { posY = y; posInitialized = true; posFromUser = true; }
        }
        void setBgAlpha(int a) { this.bgAlpha = Math.max(0, Math.min(255, a)); invalidate(); savePrefs(); }
        void setOutlineIntensity(float f) { this.outlineIntensity = Math.max(0f, Math.min(1f, f)); invalidate(); savePrefs(); }
        void setGlowEnabled(boolean b) { this.glowEnabled = b; invalidate(); }
        /** v4.0 F2: 拖动移动开关（默认关）；双击切换横竖不受影响 */
        void setHudMovable(boolean b) {
            if (this.movable == b) return;
            this.movable = b;
            if (overlayMode && sLp != null && sWm != null && getParent() != null) {
                if (b) sLp.flags &= ~WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE;
                else sLp.flags |= WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE;
                try { sWm.updateViewLayout(this, sLp); } catch (Exception ignored) { }
            }
        }
        /** v4.0 F3: 整体缩放（0.6-1.4） */
        void setHudScale(float s) { this.hudScale = Math.max(0.6f, Math.min(1.4f, s)); requestLayout(); invalidate(); }
        /** v4.0 F3: 皮肤（SKIN_CLASSIC / SKIN_NEON / SKIN_MONO） */
        void setSkin(int s) { this.skin = (s == SKIN_NEON || s == SKIN_MONO) ? s : SKIN_CLASSIC; invalidate(); }
        /** v4.0 F3: 背景透明度（0-1） */
        void setHudOpacity(float a) { setBgAlpha(Math.round(Math.max(0f, Math.min(1f, a)) * 255)); }
        /** v4.0 F3: 描边三档（0=无 1=淡 2=强） */
        void setOutlineLevel(int lvl) { setOutlineIntensity(lvl <= 0 ? 0f : (lvl == 1 ? 0.5f : 1f)); }

        private int skinLabelColor() {
            if (skin == SKIN_NEON) return 0xFF4ADE80;
            if (skin == SKIN_MONO) return 0xFF9AA4B2;
            return C_LABEL;
        }

        private int skinValueColor(int base) {
            if (skin == SKIN_NEON) return 0xFFF5B04A;
            if (skin == SKIN_MONO) return 0xFFD8DEE9;
            return base;
        }
        /** v4.0 F0: 单值开关（SHOW_* 标志位）；关闭后同组流式重排，整组空则撤胶囊 */
        void setMetricVisible(int showFlag, boolean visible) {
            showMask = visible ? (showMask | showFlag) : (showMask & ~showFlag);
            setVisibility(showMask == 0 ? GONE : VISIBLE);
            resetWidthHold();
            requestLayout(); invalidate();
        }

        /** v4.0: 形态预设——每形态专属渲染器 + 形态优先裁剪值集；传 -1 回经典横/竖条 */
        void setFormPreset(int f) {
            int mask;
            if (f < 0) {
                this.form = -1;
                showMask = SHOW_DEFAULT;
                requestLayout(); invalidate(); savePrefs();
                return;
            }
            switch (f) {
                case FORM_DRAWER: // 侧栏抽屉：调参排障台（可选 NETWORK 默认不占版面）
                    mask = SHOW_FRAMETIME | SHOW_FPS | SHOW_AVG_FPS | SHOW_1PC_LOW | SHOW_01PC_LOW | SHOW_GRAPH
                         | SHOW_GPU_LOAD | SHOW_GPU_TEMP | SHOW_GPU_CLOCK | SHOW_VRAM
                         | SHOW_CPU_LOAD | SHOW_CPU_TEMP | SHOW_CPU_CLOCK | SHOW_CPU_CORES
                         | SHOW_RAM | SHOW_BATTERY | SHOW_BAT_TIME
                         | SHOW_ENGINE | SHOW_DX_VERSION | SHOW_WINE_VERSION
                         | SHOW_RESOLUTION | SHOW_REFRESH_RATE;
                    break;
                case FORM_CANVAS: // 模块画布：分析录屏看板
                    mask = SHOW_FRAMETIME | SHOW_FPS | SHOW_AVG_FPS | SHOW_1PC_LOW | SHOW_01PC_LOW | SHOW_GRAPH
                         | SHOW_GPU_LOAD | SHOW_GPU_TEMP | SHOW_GPU_CLOCK | SHOW_VRAM
                         | SHOW_CPU_LOAD | SHOW_CPU_TEMP | SHOW_CPU_CLOCK | SHOW_CPU_CORES
                         | SHOW_RAM | SHOW_BATTERY | SHOW_BAT_TIME
                         | SHOW_ENGINE | SHOW_DX_VERSION | SHOW_WINE_VERSION
                         | SHOW_RESOLUTION | SHOW_REFRESH_RATE;
                    break;
                case FORM_RIBBON: // 遥测带：状态信号条（折叠只留核心值，展开补次一级；刷新率不进这条，避免死开关）
                    mask = SHOW_FRAMETIME | SHOW_FPS | SHOW_GRAPH | SHOW_CPU_LOAD | SHOW_GPU_TEMP
                         | SHOW_1PC_LOW | SHOW_01PC_LOW | SHOW_AVG_FPS | SHOW_CPU_TEMP
                         | SHOW_BATTERY | SHOW_BAT_TIME | SHOW_RAM | SHOW_VRAM | SHOW_GPU_LOAD | SHOW_GPU_CLOCK
                         | SHOW_ENGINE | SHOW_DX_VERSION | SHOW_WINE_VERSION
                         | SHOW_RESOLUTION;
                    break;
                case FORM_HANDHELD: // 掌机仪表：只保留一眼要看的 6 个值
                default:
                    f = (f >= FORM_HANDHELD && f <= FORM_RIBBON) ? f : FORM_HANDHELD;
                    mask = SHOW_FPS | SHOW_FRAMETIME | SHOW_GRAPH | SHOW_CPU_LOAD
                         | SHOW_GPU_TEMP | SHOW_GPU_LOAD | SHOW_1PC_LOW;
                    break;
            }
            showMask = mask;
            setForm(f);
            savePrefs();
        }
        int getDensity() { return density; }
        int getShowMask() { return showMask; }
        int getOrientation() { return orientation; }
        int getBgAlpha() { return bgAlpha; }
        float getOutlineIntensity() { return outlineIntensity; }

        void savePrefs() {
            if (sPrefs == null) return;
            SharedPreferences.Editor ed = sPrefs.edit();
            ed.putInt(KEY_DENSITY, density);
            ed.putInt(KEY_ORIENTATION, orientation);
            ed.putInt(KEY_BG_ALPHA, bgAlpha);
            ed.putFloat(KEY_OUTLINE, outlineIntensity);
            ed.putInt(KEY_SHOW_MASK, showMask);
            if (posInitialized) {
                ed.putInt(KEY_POS_X, Math.round(posX));
                ed.putInt(KEY_POS_Y, Math.round(posY));
            }
            ed.putBoolean(KEY_POS_USER, posFromUser);
            ed.apply();
        }

        private boolean has(int flag) { return (showMask & flag) != 0; }

        /** Wine/Proton 版本串拆成标签和值，避免出现「Wine  Wine 10.2」这种标签和值重复 */
        private String wineLabel() {
            String low = sWineVersion == null ? "" : sWineVersion.trim().toLowerCase(Locale.US);
            return low.startsWith("proton") ? "Proton" : "Wine";
        }

        private String wineValue() {
            String v = sWineVersion == null ? "" : sWineVersion.trim();
            if (v.isEmpty()) return "-";
            String low = v.toLowerCase(Locale.US);
            if (low.startsWith("wine")) v = v.substring(4);
            else if (low.startsWith("proton")) v = v.substring(6);
            v = v.trim();
            if (v.startsWith("-") || v.startsWith("/")) v = v.substring(1).trim();
            return v.isEmpty() ? "-" : v;
        }

        private int fpsColor(double fps) {
            if (fps >= 60) return C_FPS_GOOD;
            if (fps >= 30) return C_FPS_MED;
            return C_FPS_LOW;
        }

        private double displayFps(FrameTracker t) {
            return t.displayFps();
        }

        private String fpsText(FrameTracker t, boolean detailed) {
            double disp = displayFps(t);
            float ext = t.getExternalFps();
            String result;
            if (detailed && ext > 0 && Math.abs(ext - t.fps) > 1.5) {
                result = fmt(disp) + " (" + fmt(t.fps) + ")";
            } else {
                result = fmt(disp);
            }
            if (ext > t.fps * 1.1 && t.fps > 0) {
                result += " FG×" + fmt0(ext / t.fps);
            }
            return result;
        }

        // ==================== v4.0 fix: 定位 / 避让 / 触摸穿透 ====================

        /** v4.1: Activity 的 Display 带着 Activity 自己的方向，读不到系统全局旋转；悬浮窗要问 DisplayManager 的默认屏 */
        private Display realDisplay() {
            try {
                Context app = getContext().getApplicationContext();
                DisplayManager dm = (DisplayManager) app.getSystemService(Context.DISPLAY_SERVICE);
                return dm != null ? dm.getDisplay(Display.DEFAULT_DISPLAY) : null;
            } catch (Throwable ignored) { return null; }
        }

        private int screenW() {
            if (overlayMode) {
                Display d = realDisplay();
                if (d != null) { Point pt = new Point(); d.getRealSize(pt); if (pt.x > 0) return pt.x; }
            }
            return getResources().getDisplayMetrics().widthPixels;
        }
        private int screenH() {
            if (overlayMode) {
                Display d = realDisplay();
                if (d != null) { Point pt = new Point(); d.getRealSize(pt); if (pt.y > 0) return pt.y; }
            }
            return getResources().getDisplayMetrics().heightPixels;
        }

        private int parentW() {
            if (overlayMode) return screenW();
            View p = (View) getParent();
            return p != null && p.getWidth() > 0 ? p.getWidth() : screenW();
        }

        private int parentH() {
            if (overlayMode) return screenH();
            View p = (View) getParent();
            return p != null && p.getHeight() > 0 ? p.getHeight() : screenH();
        }

        /** 当前屏幕方向下 HUD 可用的高度（px）：decor 用父容器高；系统悬浮窗扣掉状态栏那一段父原点偏移 */
        private int availableH() {
            int full = parentH();
            if (overlayMode) {
                int top = windowTopInset();
                return full - top;
            }
            return full;
        }


        /** 默认顶部避让：状态栏/挖孔有多高就下移多少；沉浸全屏时为 0 */
        private int windowTopInset() {
            if (overlayMode) {
                if (Build.VERSION.SDK_INT >= 30 && sWm != null) {
                    try {
                        android.graphics.Insets in = sWm.getCurrentWindowMetrics().getWindowInsets()
                                .getInsets(WindowInsets.Type.statusBars() | WindowInsets.Type.displayCutout());
                        return in.top;
                    } catch (Throwable ignored) { }
                }
                return topInset;
            }
            try {
                WindowInsets wi = getRootWindowInsets();
                if (wi != null) {
                    if (Build.VERSION.SDK_INT >= 30) {
                        android.graphics.Insets in = wi.getInsets(WindowInsets.Type.statusBars() | WindowInsets.Type.displayCutout());
                        return in.top;
                    }
                    if (Build.VERSION.SDK_INT >= 23) return wi.getSystemWindowInsetTop();
                }
            } catch (Throwable ignored) { }
            return topInset;
        }

        /** 挂到窗口后的首次定位：等 root insets 就绪后再定默认位置 */
        void onWindowAttached() {
            ensurePositioned();
        }

        private int lastRotation = -1;

        /** v4.1: 悬浮窗不随 Activity 重建，横竖屏切换后把位置夹回新屏幕方向内 */
        void checkOverlayBounds() {
            if (!overlayMode) return;
            Display d = realDisplay();
            if (d == null) return;
            int rot = d.getRotation();
            if (rot == lastRotation) return;
            lastRotation = rot;
            post(new Runnable() {
                @Override public void run() {
                    if (overlayMode && getWidth() > 0 && getHeight() > 0) ensurePositioned();
                }
            });
        }

        /** 系统悬浮窗的坐标原点是父容器（已经扣掉状态栏）左上角；这里算出它换算到屏幕坐标的偏移 */
        private int[] overlayOrigin() {
            int[] out = new int[2];
            if (!overlayMode) return out;
            int[] loc = new int[2];
            getLocationOnScreen(loc);
            out[0] = loc[0] - (sLp != null ? sLp.x : 0);
            out[1] = loc[1] - (sLp != null ? sLp.y : 0);
            return out;
        }

        private void ensurePositioned() {
            int w = getWidth(), h = getHeight();
            if (w <= 0 || h <= 0) return;
            if (!posFromUser) {
                // 没有用户拖过的位置：内嵌模式贴左边、紧跟状态栏下沿；系统悬浮窗默认贴右上角
                int top = windowTopInset();
                topInset = top;
                if (overlayMode) {
                    int[] org = overlayOrigin();
                    posX = Math.max(0, screenW() - w - 8 * dp);
                    // 悬浮窗父原点已经在状态栏下面，这里只补差值，不能整段再加一遍 inset
                    posY = Math.max(0, top - org[1]) + 4 * dp;
                } else {
                    posX = 0;
                    posY = top;
                }
                posInitialized = true;
            }
            clampPos();
            applyPos();
        }

        private void clampPos() {
            int w = getWidth(), h = getHeight();
            if (w <= 0 || h <= 0) return;
            float keepW = w / 3f, keepH = h / 3f;
            if (overlayMode) {
                int[] org = overlayOrigin();
                float minX = -(w - keepW), maxX = Math.max(minX, screenW() - org[0] - keepW);
                float minY = Math.max(0, windowTopInset() - org[1]), maxY = Math.max(minY, screenH() - org[1] - keepH);
                posX = Math.max(minX, Math.min(maxX, posX));
                posY = Math.max(minY, Math.min(maxY, posY));
                return;
            }
            posX = Math.max(-(w - keepW), Math.min(parentW() - keepW, posX));
            posY = Math.max(-(h - keepH), Math.min(parentH() - keepH, posY));
        }

        private void applyPos() {
            if (overlayMode) {
                if (sLp != null && sWm != null) {
                    int nx = Math.round(posX), ny = Math.round(posY);
                    if (sLp.x != nx || sLp.y != ny) {
                        sLp.x = nx;
                        sLp.y = ny;
                        try { sWm.updateViewLayout(this, sLp); } catch (Exception ignored) { }
                    }
                }
            } else {
                setTranslationX(posX);
                setTranslationY(posY);
            }
        }

        @Override
        protected void onSizeChanged(int w, int h, int oldw, int oldh) {
            super.onSizeChanged(w, h, oldw, oldh);
            post(new Runnable() {
                @Override public void run() {
                    if (isAttachedToWindow()) ensurePositioned();
                }
            });
        }

        private boolean relayoutPosted = false;

        // v4.1: 尺寸粘滞——内容变宽/变高立刻跟，变小要连续 6s 都小才收；防止读数位数变化（9%→10%）让面板来回抽
        private int heldContentW = 0;
        private long widthHoldAt = 0, ribbonHoldAt = 0, gaugeHoldAt = 0;
        private void resetWidthHold() { heldContentW = 0; widthHoldAt = 0; ribbonHoldAt = 0; gaugeHoldAt = 0; }
        private int stableContentWidth() {
            int raw = measureContentWidth();
            long now = SystemClock.uptimeMillis();
            if (raw >= heldContentW) { heldContentW = raw; widthHoldAt = now; }
            else if (now - widthHoldAt > 6000) { heldContentW = raw; widthHoldAt = now; }
            return heldContentW;
        }

        /** 内容宽度/高度变了以后，下一帧重新测量一次（post 出去，避免在 onDraw 里直接 requestLayout） */
        private void postRelayout() {
            if (relayoutPosted) return;
            relayoutPosted = true;
            post(new Runnable() {
                @Override public void run() {
                    relayoutPosted = false;
                    requestLayout();
                }
            });
        }

        @Override
        protected void onMeasure(int wSpec, int hSpec) {
            if (form >= 0) {
                int[] sz = formSize();
                float fw = sz[0], fh = sz[1];
                if (form == FORM_RIBBON && ribbonNeedW > 0) fw = Math.min(ribbonNeedW, parentW() / hudScale);
                if (form == FORM_HANDHELD && gaugeNeedH > 0) fh = gaugeNeedH;
                if (form == FORM_DRAWER) {
                    if (drawerNeedH > 0) fh = drawerNeedH;
                    int av = (int)(availableH() / hudScale);
                    if (av > 0 && fh > av) fh = av;
                }
                setMeasuredDimension((int)(fw * hudScale), (int)(fh * hudScale));
                return;
            }
            int w = stableContentWidth() + pad * 2;
            int h = computeHeight();
            setMeasuredDimension((int)(w * hudScale), (int)(h * hudScale));
        }

        private int computeHeight() {
            if (orientation == ORIENT_HORIZONTAL) {
                int rows = 1;
                if (density == DENSITY_DETAILED || density == DENSITY_MEGA) rows = 2;
                if (has(SHOW_GRAPH) && density != DENSITY_COMPACT) rows++;
                return rows * rowH + pad * 2;
            } else {
                int rows = 0;
                if (has(SHOW_FPS)) rows++;
                if (has(SHOW_GRAPH) && density != DENSITY_COMPACT) rows += 2;
                if (has(SHOW_AVG_FPS) || has(SHOW_1PC_LOW) || has(SHOW_01PC_LOW)) rows++;
                if (has(SHOW_GPU_LOAD) || has(SHOW_GPU_TEMP) || has(SHOW_GPU_CLOCK)) rows++;
                if (has(SHOW_VRAM)) rows++;
                if (has(SHOW_CPU_LOAD) || has(SHOW_CPU_TEMP) || has(SHOW_CPU_CLOCK)) rows++;
                if (has(SHOW_CPU_CORES)) rows += Math.min(8, sMetrics != null ? sMetrics.coreCount : 8);
                if (has(SHOW_RAM)) rows++;
                if (has(SHOW_SWAP)) rows++;
                if (has(SHOW_BATTERY) || has(SHOW_BAT_POWER) || has(SHOW_BAT_TIME)) rows++;
                if (has(SHOW_NETWORK)) rows++;
                if (has(SHOW_ENGINE) || has(SHOW_EXE_NAME)) rows++;
                if (has(SHOW_RESOLUTION) || has(SHOW_REFRESH_RATE)) rows++;
                if (has(SHOW_WINE_VERSION) || has(SHOW_DX_VERSION) || has(SHOW_DURATION)) rows++;
                return rows * rowH + pad * 2;
            }
        }

        // ==================== v4.0 F0 布局引擎 ====================
        // 值是布局原子：每个原子 = 分组 + 显示内容 + 实测宽度。
        // 关闭一个值 → 原子移除 → 同组流式重排 → 整组空则胶囊消失；全部关闭 → HUD 隐藏。

        private static final int G_FRAME = 0, G_GPU = 1, G_CPU = 2, G_MEM = 3, G_POWER = 4, G_ENV = 5;

        private static final class Atom {
            final int row, group, color, size, showAny;
            final String label, value;
            Atom(int row, int group, String label, String value, int color, int size, int showAny) {
                this.row = row; this.group = group; this.label = label; this.value = value;
                this.color = color; this.size = size; this.showAny = showAny;
            }
        }

        private static void appVal(StringBuilder v, String s) {
            if (s == null || s.isEmpty() || "-".equals(s)) return;
            if (v.length() > 0) v.append(' ');
            v.append(s);
        }

        private String gpuVal(SystemMetrics m) {
            StringBuilder v = new StringBuilder(24);
            if (has(SHOW_GPU_LOAD) && m.gpuLoad >= 0) appVal(v, m.gpuLoad + "%");
            if (has(SHOW_GPU_TEMP) && m.gpuTemp >= 0) appVal(v, fmt1(m.gpuTemp) + "°C");
            if (has(SHOW_GPU_CLOCK) && m.gpuClock >= 0) appVal(v, m.gpuClock + "MHz");
            if (has(SHOW_VRAM) && m.vramGib >= 0) appVal(v, fmt1(m.vramGib) + "G");
            return v.toString();
        }

        /** v4.1: CPU 负载主口径——整机可读时用整机（标签 CPU），SELinux 拦了 /proc/stat 就退回进程口径并标「进程」 */
        private int cpuMainLoad(SystemMetrics m) { return m.sysCpuLoad >= 0 ? m.sysCpuLoad : m.cpuLoad; }
        private String cpuMainLabel(SystemMetrics m) {
            // 标签跟着数据来源走：核频是「全核频率比」的整机近似，不是真负载，不能直接挂个 CPU 就当负载读
            if (m.sysCpuLoad >= 0) return L("CPU");
            if (m.cpuScope == 1) return L("CPU·核频");
            return L("PROC");
        }

        private String cpuVal(SystemMetrics m) {
            StringBuilder v = new StringBuilder(24);
            if (has(SHOW_CPU_LOAD)) {
                int load = cpuMainLoad(m);
                if (load >= 0) appVal(v, load + "%");
            }
            if (has(SHOW_CPU_TEMP) && m.cpuTemp >= 0) appVal(v, fmt1(m.cpuTemp) + "°C");
            // 频率跟抽屉/画布同一口径（当前 / 上限），不再单独给一个裸的单核 GHz
            if (has(SHOW_CPU_CLOCK)) { String cf = clusterFreq(m); if (!cf.isEmpty()) appVal(v, cf); }
            return v.toString();
        }

        private String batVal(SystemMetrics m) {
            StringBuilder v = new StringBuilder(24);
            if (has(SHOW_BATTERY)) {
                StringBuilder t = new StringBuilder(16);
                t.append(m.batPercent).append('%');
                if (m.batTemp >= 0) t.append(' ').append(fmtTemp(m.batTemp));
                appVal(v, t.toString());
            }
            // 功耗跟其它形态一样报瓦数：横条上以前只有电量和温度，看不出这台机器在吃多少电
            if (has(SHOW_BAT_POWER)) { String bp = batPowerText(m); if (!bp.isEmpty()) appVal(v, bp); }
            if (has(SHOW_BAT_TIME) && m.batTimeMin >= 0) appVal(v, fmtTime((int) m.batTimeMin));
            return v.toString();
        }

        /** 值为空/"-" 的原子直接不参与排版（探不到的值不摆 N/A） */
        private static boolean atomShown(Atom at, int mask) {
            return at != null && (mask & at.showAny) != 0 && at.value != null && at.value.length() > 0 && !"-".equals(at.value);
        }

        /** 横向模式原子表（row 0/1；紧凑/标准单行，详细/MEGA 两行） */
        private java.util.ArrayList<Atom> buildHAtoms(SystemMetrics m, FrameTracker t) {
            java.util.ArrayList<Atom> a = new java.util.ArrayList<Atom>(16);
            if (density == DENSITY_COMPACT) {
                a.add(new Atom(0, G_FRAME, L("FPS"), fpsText(t, false), fpsColor(displayFps(t)), fpsTextSize, SHOW_FPS));
                if (m.gpuLoad >= 0) a.add(new Atom(0, G_GPU, L("GPU"), m.gpuLoad + "%", C_GPU, textSize, SHOW_GPU_LOAD));
                if (m.sysCpuLoad >= 0) a.add(new Atom(0, G_CPU, L("CPU"), m.sysCpuLoad + "%", C_CPU, textSize, SHOW_CPU_LOAD));
                else if (m.cpuLoad >= 0) a.add(new Atom(0, G_CPU, L("PROC"), m.cpuLoad + "%", C_CPU, textSize, SHOW_CPU_LOAD));
                a.add(new Atom(0, G_MEM, L("RAM"), m.ramPercent + "%", C_RAM, textSize, SHOW_RAM));
                if (!batPowerText(m).isEmpty()) a.add(new Atom(0, G_POWER, L(m.charging ? "充电" : "耗电"), batPowerText(m), C_BAT, textSize, SHOW_BAT_POWER));
                if (m.cpuTemp >= 0) a.add(new Atom(0, G_CPU, L("处理器"), fmtTemp(m.cpuTemp), C_CPU, textSize, SHOW_CPU_TEMP));
                if (m.batTemp >= 0) a.add(new Atom(0, G_POWER, L("电池"), fmtTemp(m.batTemp), C_BAT, textSize, SHOW_BATTERY));
            } else if (density == DENSITY_NORMAL) {
                a.add(new Atom(0, G_FRAME, L("FPS"), fpsText(t, true) + " " + fmt1(t.frameTime) + "ms", fpsColor(displayFps(t)), fpsTextSize, SHOW_FPS));
                a.add(new Atom(0, G_GPU, L("GPU"), gpuVal(m), C_GPU, textSize, SHOW_GPU_LOAD | SHOW_GPU_TEMP | SHOW_GPU_CLOCK | SHOW_VRAM));
                a.add(new Atom(0, G_CPU, cpuMainLabel(m), cpuVal(m), C_CPU, textSize, SHOW_CPU_LOAD | SHOW_CPU_TEMP | SHOW_CPU_CLOCK));
                a.add(new Atom(0, G_MEM, L("RAM"), fmt1(m.ramGib) + "G" + (has(SHOW_SWAP) && m.swapGib >= 0 ? " S:" + fmt1(m.swapGib) + "G" : ""), C_RAM, textSize, SHOW_RAM));
                a.add(new Atom(0, G_POWER, L("BAT"), batVal(m), C_BAT, textSize, SHOW_BATTERY | SHOW_BAT_POWER | SHOW_BAT_TIME));
                if (t.low1 > 0) a.add(new Atom(0, G_FRAME, L("1%"), fmt0(t.low1), C_DIM, textSize, SHOW_1PC_LOW));
            } else {
                // DETAILED / MEGA: row0 帧质量组，row1 环境组
                a.add(new Atom(0, G_FRAME, L("FPS"), fpsText(t, true) + " " + fmt1(t.frameTime) + "ms", fpsColor(displayFps(t)), fpsTextSize, SHOW_FPS));
                a.add(new Atom(0, G_FRAME, L("AVG"), fmt(t.avgFps), C_DIM, textSize, SHOW_AVG_FPS));
                if (t.low1 > 0) a.add(new Atom(0, G_FRAME, L("1%"), fmt0(t.low1), C_DIM, textSize, SHOW_1PC_LOW));
                if (t.low01 > 0) a.add(new Atom(0, G_FRAME, L("0.1%"), fmt0(t.low01), C_DIM, textSize, SHOW_01PC_LOW));
                a.add(new Atom(1, G_GPU, L("GPU"), gpuVal(m), C_GPU, textSize, SHOW_GPU_LOAD | SHOW_GPU_TEMP | SHOW_GPU_CLOCK | SHOW_VRAM));
                a.add(new Atom(1, G_CPU, cpuMainLabel(m), cpuVal(m), C_CPU, textSize, SHOW_CPU_LOAD | SHOW_CPU_TEMP | SHOW_CPU_CLOCK));
                a.add(new Atom(1, G_MEM, L("RAM"), fmt1(m.ramGib) + "G" + (has(SHOW_SWAP) && m.swapGib >= 0 ? " S:" + fmt1(m.swapGib) + "G" : ""), C_RAM, textSize, SHOW_RAM));
                a.add(new Atom(1, G_POWER, L("BAT"), batVal(m), C_BAT, textSize, SHOW_BATTERY | SHOW_BAT_POWER | SHOW_BAT_TIME));
                if (has(SHOW_NETWORK) && m.netValid) a.add(new Atom(1, G_ENV, L("NET"), fmt1(m.netDownKB) + "↓ " + fmt1(m.netUpKB) + "↑", C_DIM, textSize, SHOW_NETWORK));
                if (has(SHOW_ENGINE) && !sEngine.isEmpty()) a.add(new Atom(1, G_ENV, "", sEngine, C_DIM, textSize, SHOW_ENGINE));
                if (has(SHOW_EXE_NAME) && !m.exeName.isEmpty()) a.add(new Atom(1, G_ENV, "", m.exeName, C_DIM, textSize, SHOW_EXE_NAME));
                if (density == DENSITY_MEGA && has(SHOW_DX_VERSION) && !sDxVersion.isEmpty()) a.add(new Atom(1, G_ENV, L("DX"), sDxVersion, C_DIM, textSize, SHOW_DX_VERSION));
                if (has(SHOW_DURATION)) a.add(new Atom(1, G_ENV, "", fmtDuration(t.elapsedSec), C_DIM, textSize, SHOW_DURATION));
            }
            return a;
        }

        /** v3.9: 测量内容宽度（背景贴合内容）；v4.0 F0: 与绘制共用原子表，跳过关闭值 */
        private int measureContentWidth() {
            if (sMetrics == null || sTracker == null) return 400;
            if (orientation == ORIENT_VERTICAL) {
                SystemMetrics m = sMetrics;
                FrameTracker t = sTracker;
                paint.setTypeface(tfMono);
                float maxValW = 0;
                paint.setTextSize(textSize);
                String[] vals = {
                    String.valueOf(Math.round(displayFps(t)))+" "+fmt1(t.frameTime)+"ms",
                    (m.gpuLoad>=0?m.gpuLoad+"%":"-")+" "+(m.gpuTemp>=0?m.gpuTemp+"°C":"-")+" "+(m.gpuClock>=0?m.gpuClock+"MHz":"-"),
                    (m.cpuLoad>=0?m.cpuLoad+"%":"-")+" "+(m.cpuTemp>=0?m.cpuTemp+"°C":"-")+" "+(m.cpuClock>=0?(m.cpuClock/1000f)+"GHz":"-"),
                    fmt1(m.ramGib)+"G "+m.ramPercent+"%",
                    m.batPercent+"% "+(m.batPower>=0?fmt1(m.batPower)+"W":"-"),
                };
                for (String v : vals) {
                    float w = paint.measureText(v);
                    if (w > maxValW) maxValW = w;
                }
                return (int)(42 * dp + maxValW);
            }
            java.util.ArrayList<Atom> atoms = buildHAtoms(sMetrics, sTracker);
            paint.setTypeface(tfMono);
            int rows = (density == DENSITY_COMPACT || density == DENSITY_NORMAL) ? 1 : 2;
            float maxW = 0;
            for (int r = 0; r < rows; r++) {
                float x = 0;
                int lastGroup = -1;
                for (int i = 0; i < atoms.size(); i++) {
                    Atom at = atoms.get(i);
                    if (at.row != r || !atomShown(at, showMask)) continue;
                    if (lastGroup != -1 && at.group != lastGroup) x += 10 * dp; // 组间距（给组间分隔线留位）
                    x = itemW(x, at.label, at.value, at.size);
                    lastGroup = at.group;
                }
                if (x > maxW) maxW = x;
            }
            return (int)maxW + (int)(10 * dp); // 右侧给数据源状态点留位，避免压住末项
        }
        /** v3.9: 计算单个 item 宽度（与 drawHudItem 一致） */
        private float itemW(float x, String label, String value, int size) {
            paint.setTextSize(size);
            float lx = x;
            if (label != null && !label.isEmpty()) {
                lx += paint.measureText(label) + 3 * dp;
            }
            lx += paint.measureText(value) + 10 * dp;
            return lx;
        }

        protected void onDraw(Canvas canvas) {
            if (sMetrics == null || sTracker == null) return;
            if (!selfCheckMode && showMask == 0) return; // v4.0 F0: 全部值关闭 = 隐藏
            if (!selfCheckMode && form >= 0) {
                drawForm(canvas, sMetrics, sTracker, getWidth(), getHeight());
                drawLockBadge(canvas, getWidth(), getHeight());
                if (form == FORM_RIBBON && ribbonNeedW > 0) {
                    float targetW = Math.min(ribbonNeedW, parentW() / hudScale);
                    if (Math.abs(targetW * hudScale - getWidth()) > 1.5f) postRelayout();
                }
                if (form == FORM_HANDHELD && gaugeNeedH > 0 && Math.abs(gaugeNeedH * hudScale - getHeight()) > 1.5f) postRelayout();
                if (form == FORM_DRAWER && drawerNeedH > 0) {
                    float targetH = drawerNeedH;
                    int avDp = (int)(availableH() / hudScale);
                    if (avDp > 0 && targetH > avDp) targetH = avDp;
                    if (Math.abs(targetH * hudScale - getHeight()) > 1.5f) postRelayout();
                }
                return;
            }
            SystemMetrics m = sMetrics;
            FrameTracker t = sTracker;

            int w = getWidth();
            int h = getHeight();
            if (orientation == ORIENT_HORIZONTAL) {
                // 指标变化会让文案变长/变短（如 9% -> 100%、温度小数位），宽度跟着内容走，不能只在 onMeasure 量一次
                int wantW = (int)((stableContentWidth() + pad * 2) * hudScale);
                if (Math.abs(wantW - w) > 1) { postRelayout(); }
            }

            // 背景：与四形态一致的渐变玻璃底 + 细描边（原来是一整块纯黑圆角，亮背景上就是黑框）
            bgRect.set(0, 0, w, h);
            drawPanelBg(canvas, w, h);
            bgRect.set(0, 0, w, h);

            canvas.save();
            canvas.scale(hudScale, hudScale);
            canvas.translate(pad, pad);

            // v3.8: 自检模式优先绘制
            if (selfCheckMode) {
                drawSelfCheck(canvas, m, w - pad * 2);
            } else if (orientation == ORIENT_HORIZONTAL) {
                drawHorizontal(canvas, m, t, w - pad * 2);
            } else {
                drawVertical(canvas, m, t);
            }
            // v3.9: 数据源状态微标（右上角，单击进自检）
            if (!selfCheckMode && sMetrics != null) {
                int st = sMetrics.overallStatus();
                int dotColor = (st == 0) ? 0xFF4CAF50 : (st == 1) ? 0xFFFFC107 : 0xFFF44336;
                float dotX = (w / hudScale - pad * 2) - 6 * dp;
                float dotY = 6 * dp;
                bgPaint.setColor(dotColor);
                canvas.drawCircle(dotX, dotY, 4 * dp, bgPaint);
                bgPaint.setColor((bgAlpha << 24) | 0x000000);
            }
            canvas.restore();

            // 锁定徽章
            drawLockBadge(canvas, w, h);
        }

        private void drawLockBadge(Canvas canvas, int w, int h) {
            if (lockFadeStart == 0) return;
            long elapsed = SystemClock.uptimeMillis() - lockFadeStart;
            float alpha;
            if (elapsed < FADE_IN_MS) {
                alpha = elapsed / (float) FADE_IN_MS;
            } else if (elapsed < FADE_IN_MS + HOLD_TOGGLE_MS) {
                alpha = 1f;
            } else if (elapsed < FADE_IN_MS + HOLD_TOGGLE_MS + FADE_OUT_MS) {
                alpha = 1f - (elapsed - FADE_IN_MS - HOLD_TOGGLE_MS) / (float) FADE_OUT_MS;
            } else {
                lockFadeStart = 0;
                return;
            }
            int a = (int)(alpha * 200);
            float cx = w - 14 * dp;
            float cy = h / 2f;
            float r = 8 * dp;
            // 锁体
            lockPaint.setColor(Color.argb(a, 255, 255, 255));
            canvas.drawCircle(cx, cy, r, lockPaint);
            // 锁孔
            lockPaint.setColor(Color.argb(a, 0, 0, 0));
            canvas.drawCircle(cx, cy - 1 * dp, r * 0.25f, lockPaint);
            canvas.drawRect(cx - r * 0.15f, cy - 1 * dp, cx + r * 0.15f, cy + r * 0.35f, lockPaint);
            // 锁定/解锁文字
            paint.setTypeface(tfMono);
            paint.setColor(Color.argb(a, 255, 255, 255));
            paint.setTextSize(smallTextSize);
            String txt = lockFadeShowLocked ? "LOCK" : "UNLOCK";
            float tw = paint.measureText(txt);
            canvas.drawText(txt, cx - tw / 2, cy + r + smallTextSize + 2, paint);
        }

        private void triggerLockBadge(boolean locked) {
            lockFadeShowLocked = locked;
            lockFadeStart = SystemClock.uptimeMillis();
            removeCallbacks(lockFadeTick);
            post(lockFadeTick);
        }

        // ==================== v3.8 数据源自检面板 ====================
        private void drawSelfCheck(Canvas canvas, SystemMetrics m, int availW) {
            paint.setTypeface(tfMono);
            float y = 0;
            float rowH = textSize + 4 * dp;
            int dotR = (int)(textSize * 0.28f);

            // 标题
            paint.setColor(0xFF64B5F6);
            paint.setTextSize(textSize);
            canvas.drawText("数据源自检 (SELF-CHECK)", 0, y + textSize, paint);
            y += rowH + 2 * dp;

            // 分隔线
            bgPaint.setColor(0x33FFFFFF);
            canvas.drawRect(0, y, availW, y + 1, bgPaint);
            y += 4 * dp;

            // 各数据源状态
            String[] names = SystemMetrics.SELF_CHECK_NAMES;
            int[] status = m.selfCheckStatus;
            String[] values = m.selfCheckValue;
            paint.setTextSize(smallTextSize);

            for (int i = 0; i < names.length; i++) {
                // 状态指示灯
                int color;
                if (status[i] == 0) color = 0xFF4CAF50;       // 绿=正常
                else if (status[i] == 1) color = 0xFFFFC107;   // 黄=部分
                else color = 0xFFF44336;                         // 红=不可用
                bgPaint.setColor(color);
                canvas.drawCircle(dotR, y + smallTextSize / 2f, dotR, bgPaint);

                // 名称
                paint.setColor(0xFFE0E0E0);
                canvas.drawText(names[i], dotR * 2 + 6 * dp, y + smallTextSize, paint);

                // 值（右对齐）
                paint.setColor(status[i] == 2 ? 0xFF888888 : 0xFFFFFFFF);
                String val = values[i] != null ? values[i] : "-";
                float tw = paint.measureText(val);
                canvas.drawText(val, availW - tw, y + smallTextSize, paint);

                y += rowH;
            }

            // 底部提示
            y += 4 * dp;
            paint.setColor(0xFF888888);
            paint.setTextSize(smallTextSize * 0.85f);
            canvas.drawText("WinlatorHUD.toggleSelfCheck() 退出", 0, y + smallTextSize, paint);
        }

        // ==================== 横向横条绘制 ====================
        private void drawHorizontal(Canvas canvas, SystemMetrics m, FrameTracker t, int availW) {
            paint.setTypeface(tfMono);
            java.util.ArrayList<Atom> atoms = buildHAtoms(m, t);
            int rows = (density == DENSITY_COMPACT || density == DENSITY_NORMAL) ? 1 : 2;
            float y = 0;
            for (int r = 0; r < rows; r++) {
                // 收集本行可见原子与宽度（与 measureContentWidth 同源）
                java.util.ArrayList<Atom> row = new java.util.ArrayList<Atom>(12);
                java.util.ArrayList<float[]> spans = new java.util.ArrayList<float[]>(12); // {startX, endX}
                float x = 0;
                int lastGroup = -1;
                for (int i = 0; i < atoms.size(); i++) {
                    Atom at = atoms.get(i);
                    if (at.row != r || !atomShown(at, showMask)) continue;
                    if (lastGroup != -1 && at.group != lastGroup) x += 10 * dp;
                    float start = x;
                    x = itemW(x, at.label, at.value, at.size);
                    row.add(at);
                    spans.add(new float[] { start, x });
                    lastGroup = at.group;
                }
                // 组间细分隔线（原来一块块灰胶囊底在亮背景上很生硬）
                paint.setColor(0x2EFFFFFF);
                paint.setStrokeWidth(1);
                for (int i = 1; i < row.size(); i++) {
                    if (row.get(i).group != row.get(i - 1).group) {
                        float sx = spans.get(i)[0] - 5 * dp;
                        canvas.drawLine(sx, y + 3.5f * dp, sx, y + rowH - 3.5f * dp, paint);
                    }
                }
                // 文本（组内加分隔线，组间留白）
                for (int i = 0; i < row.size(); i++) {
                    Atom at = row.get(i);
                    boolean sep = (i + 1 < row.size()) && row.get(i + 1).group == at.group;
                    float nx = drawHudItem(canvas, spans.get(i)[0], y, at.label, at.value, at.color, at.size, sep);
                    if (r == 0 && has(SHOW_GRAPH) && density != DENSITY_COMPACT && i == row.size() - 1) {
                        float gx = nx + pad;
                        float gw = availW - gx - pad;
                        if (gw > 40) drawGraph(canvas, gx, y + rowH - graphH - 2, gw, graphH, t);
                    }
                }
                y += rowH;
            }
        }
        private float drawHudItem(Canvas canvas, float x, float y, String label, String value, int color) {
            return drawHudItem(canvas, x, y, label, value, color, textSize);
        }

        private float drawHudItem(Canvas canvas, float x, float y, String label, String value, int color, int size) {
            return drawHudItem(canvas, x, y, label, value, color, size, true);
        }

        private float drawHudItem(Canvas canvas, float x, float y, String label, String value, int color, int size, boolean sep) {
            paint.setTextSize(size);
            // v4.0 F1: HUD 背景低于 30% 时加文字光晕，低于 10% 再加强一档
            if (glowEnabled && bgAlpha < 0x4D) {
                paint.setShadowLayer(bgAlpha < 0x1A ? 3 * dp : 2 * dp, 0, 0, 0x99000000);
            }
            float lx = x;
            if (!label.isEmpty()) {
                paint.setTypeface(tfMono);
                paint.setColor(skinLabelColor());
                canvas.drawText(label, lx, y + rowH - 4, paint);
                lx += paint.measureText(label) + 3 * dp;
            }
            paint.setTypeface(tfMonoBold);
            paint.setColor(skinValueColor(color));
            // v3.9: 长串截断（v4.0: 按未缩放内容宽度计算）
            float maxValW = (getWidth() / hudScale - pad * 2) - lx - 10 * dp;
            String drawVal = value;
            if (paint.measureText(value) > maxValW && maxValW > 20 * dp) {
                drawVal = value;
                while (paint.measureText(drawVal + "…") > maxValW && drawVal.length() > 1) {
                    drawVal = drawVal.substring(0, drawVal.length() - 1);
                }
                drawVal += "…";
            }
            canvas.drawText(drawVal, lx, y + rowH - 4, paint);
            float w = paint.measureText(drawVal);
            float ret = lx + w + 10 * dp;
            // v3.9: 横向分隔线
            if (sep && orientation == ORIENT_HORIZONTAL && !label.isEmpty()) {
                paint.setColor(0x33FFFFFF);
                canvas.drawLine(ret - 5 * dp, y + 3 * dp, ret - 5 * dp, y + rowH - 3 * dp, paint);
            }
            paint.clearShadowLayer();
            return ret;
        }


        // ==================== v4.0 四形态渲染器 ====================
        // FORM_HANDHELD 圆弧仪表 / FORM_DRAWER 侧栏抽屉 / FORM_CANVAS 模块画布 / FORM_RIBBON 边缘遥测带。
        // 共用值原子语义（showMask 逐值开关仍生效），形态只改排布与观感；数值口径与经典模式一致。

        private int form = -1;                 // -1 = 经典横/竖条
        private boolean ribbonExpanded = false;
        private final RectF[] cardRects = new RectF[8];
        private final float[] cardDX = new float[8];
        private final float[] cardDY = new float[8];
        private int dragCard = -1;

private final int[] cardSlot = new int[8];   // 触摸代码仍引用；新详情面板无卡片，不再填充

        // ==================== v4.2 设计令牌 ====================
        // 三档字阶 / 8dp 节奏 / 一个主色 + 阈值色；数值默认白，只有越阈值才变色
        private int tLabel, tSmall, tBody, tMid, tBig, tHero;
        private boolean tokensReady = false;

        private void ensureTokens() {
            if (tokensReady) return;
            tokensReady = true;
            tLabel = sp(9);
            tSmall = sp(10);
            tBody = sp(13);
            tMid = sp(15);
            tBig = sp(24);
            tHero = sp(40);
        }

        private static final int K_GOOD = 0xFF3DD68C;
        private static final int K_WARN = 0xFFFFC857;
        private static final int K_BAD  = 0xFFFF5A5F;

        private static int withAlpha(int color, float a) {
            int aa = (int) (((color >>> 24) & 0xFF) * Math.max(0f, Math.min(1f, a)));
            return (aa << 24) | (color & 0xFFFFFF);
        }

        private int accent() {
            if (skin == SKIN_NEON) return 0xFF4ADE80;
            if (skin == SKIN_MONO) return 0xFF9FB3C8;
            if (sTheme == THEME_GREEN) return 0xFF35D0BA;
            if (sTheme == THEME_AMBER) return 0xFFFFB74D;
            return 0xFF56CCF2;
        }
        private int ink() { return skin == SKIN_MONO ? 0xFFE6EDF3 : 0xFFFFFFFF; }
        private int inkDim() { return skin == SKIN_MONO ? 0xFF8B95A5 : 0xB3FFFFFF; }
        private int inkFaint() { return skin == SKIN_MONO ? 0xFF5C6773 : 0x66FFFFFF; }

        private int colByFps(float fps) { return fps >= 55f ? K_GOOD : (fps >= 30f ? K_WARN : K_BAD); }
        private int colByLoad(float load) { return load >= 90f ? K_BAD : (load >= 75f ? K_WARN : ink()); }
        // v4.7: 门限跟 thermal trip_point 走（读不到时退回 80/60），黄 = 红 - 15
        private int colByTemp(float temp) {
            int red = SystemMetrics.MetricSources.cpuRedC;
            return temp >= red ? K_BAD : (temp >= red - 15 ? K_WARN : ink());
        }

        private int colByTempGpu(float temp) {
            int red = SystemMetrics.MetricSources.gpuRedC;
            return temp >= red ? K_BAD : (temp >= red - 15 ? K_WARN : ink());
        }
        private int barByLoad(float pct) { return pct >= 90f ? K_BAD : (pct >= 75f ? K_WARN : accent()); }

        // ==================== v4.2 逐帧插值 ====================
        private static final int SM_N = 56;
        private static final int SM_FPS = 0, SM_FT = 1, SM_GPU_T = 2, SM_GPU_L = 3, SM_CPU_L = 4,
                SM_RAM_G = 6, SM_RAM_P = 7, SM_SWAP = 8, SM_BAT_W = 9, SM_AVG = 10, SM_L1 = 11, SM_L01 = 12,
                SM_CPU_T = 5, SM_VRAM = 13, SM_HIST = 20; // 20..29：帧时间直方图 10 个 bin
        private static final class Sm { float cur; boolean init; long stamp = -1; }
        private long smoothStamp = 0;
        private final Sm[] sm = new Sm[SM_N];
        private float animDtMs = 16f;
        private float sv(int i, float target) {
            Sm s = sm[i];
            if (s == null) { s = new Sm(); sm[i] = s; }
            if (!s.init) { s.cur = target; s.init = true; s.stamp = smoothStamp; return target; }
            if (s.stamp == smoothStamp) return s.cur;
            s.stamp = smoothStamp;
            float k = 1f - (float) Math.exp(-animDtMs / 140f);
            s.cur += (target - s.cur) * k;
            if (Math.abs(target - s.cur) < 0.004f * Math.max(1f, Math.abs(target))) s.cur = target;
            return s.cur;
        }
        private void resetSmooth() {
            for (int i = 0; i < sm.length; i++) if (sm[i] != null) sm[i].init = false;
        }
        /** 同帧内多次取同一槽位返回同一插值结果（每帧只推进一次） */
        private float av(int i, float target) { return sv(i, target); }

        private float animShift = 0f, animAlpha = 1f;
        private long formAnimStart = 0;
        private long lastFrameMs = 0;
        private float ribbonAnim = 0f;
        private boolean frameLoopOn = false;

        private final Runnable frameTick = new Runnable() {
            @Override public void run() {
                if (!frameLoopOn) return;
                if (!isAttachedToWindow()) { frameLoopOn = false; return; }
                if (form >= 0 && isShown()) {
                    stepAnimations();
                    invalidate();
                }
                postOnAnimation(this);
            }
        };

        private void updateFrameLoop() {
            boolean want = form >= 0;
            if (want && !frameLoopOn) { frameLoopOn = true; removeCallbacks(frameTick); postOnAnimation(frameTick); }
            else if (!want) { frameLoopOn = false; removeCallbacks(frameTick); }
        }

        private void stepAnimations() {
            long now = SystemClock.uptimeMillis();
            if (lastFrameMs == 0) lastFrameMs = now - 16;
            animDtMs = Math.max(4f, Math.min(48f, (float) (now - lastFrameMs)));
            lastFrameMs = now;
            smoothStamp++;
            if (formAnimStart != 0) {
                float tt = (now - formAnimStart) / 200f;
                if (tt >= 1f) {
                    formAnimStart = 0; animAlpha = 1f; animShift = 0f;
                    setAlpha(1f);
                } else {
                    float e = 1f - (1f - tt) * (1f - tt) * (1f - tt);
                    animAlpha = e;
                    animShift = (1f - e) * 12 * dp;
                    setAlpha(Math.max(0.05f, e));
                }
            }
            float target = ribbonExpanded ? 1f : 0f;
            if (Math.abs(target - ribbonAnim) > 0.002f) {
                ribbonAnim += (target - ribbonAnim) * (1f - (float) Math.exp(-animDtMs / 90f));
                if (Math.abs(target - ribbonAnim) <= 0.002f) ribbonAnim = target;
                if (form == FORM_RIBBON) requestLayout();
            }
        }

        @Override protected void onAttachedToWindow() {
            super.onAttachedToWindow();
            frameLoopOn = false;
            lastFrameMs = 0;
            updateFrameLoop();
        }
        @Override protected void onDetachedFromWindow() {
            frameLoopOn = false;
            removeCallbacks(frameTick);
            super.onDetachedFromWindow();
        }

        void setForm(int f) {
            this.form = (f >= FORM_HANDHELD && f <= FORM_RIBBON) ? f : -1;
            resetWidthHold();
            resetSmooth();
            gaugeNeedH = 0;
            drawerNeedH = 0;
            railMeasure = false;
            ribMeasure = false;
            if (this.form >= 0) {
                formAnimStart = SystemClock.uptimeMillis();
                animAlpha = 0f;
                animShift = 12 * dp;
                if (this.form == FORM_RIBBON) ribbonAnim = ribbonExpanded ? 1f : 0f;
            } else {
                formAnimStart = 0; animAlpha = 1f; animShift = 0f;
                setAlpha(1f);
            }
            updateFrameLoop();
            requestLayout();
            invalidate();
        }

        void setRibbonExpanded(boolean b) { this.ribbonExpanded = b; resetWidthHold(); requestLayout(); invalidate(); }

        private int[] formSize() {
            switch (form) {
                case FORM_HANDHELD: return new int[] { (int)(240 * dp), (int)(118 * dp) };
                case FORM_DRAWER:   return new int[] { (int)(240 * dp), (int)(340 * dp) };
                case FORM_CANVAS:   return new int[] { (int)(560 * dp), (int)(264 * dp) };
                case FORM_RIBBON:   return new int[] { (int)(600 * dp), (int)((24 + 20 * ribbonAnim) * dp) };
            }
            return new int[] { 400, (int)(40 * dp) };
        }

        // ==================== v4.2 绘制helper ====================

        private void text(Canvas c, String s, float x, float y, int size, int color, boolean bold) {
            paint.setTypeface(bold ? tfMonoBold : tfMono);
            paint.setTextSize(size);
            paint.setColor(color);
            paint.clearShadowLayer();
            if (glowEnabled && bgAlpha < 0x4D) paint.setShadowLayer(bgAlpha < 0x1A ? 3 * dp : 2 * dp, 0, 0, 0x99000000);
            c.drawText(s, x, y, paint);
            paint.clearShadowLayer();
        }
        private float textW2(String s, int size, boolean bold) {
            paint.setTypeface(bold ? tfMonoBold : tfMono);
            paint.setTextSize(size);
            return paint.measureText(s);
        }
        private void rightText(Canvas c, String s, float right, float y, int size, int color, boolean bold) {
            text(c, s, right - textW2(s, size, bold), y, size, color, bold);
        }
        /** 值太长就截断加省略号，避免压到标签上 */
        private String fitText(String s, float maxW, int size) {
            if (s == null || s.isEmpty()) return "-";
            if (textW2(s, size, false) <= maxW) return s;
            String cut = s;
            while (cut.length() > 1 && textW2(cut + "\u2026", size, false) > maxW) cut = cut.substring(0, cut.length() - 1);
            return cut + "\u2026";
        }
        /** 帧数：上万以后缩成 12.3k，省格子 */
        private String shortNum(long v) {
            if (v < 10000) return String.valueOf(v);
            return fmt1(v / 1000f) + "k";
        }
        private void hairBar(Canvas c, float x, float y, float w, float h, float frac, int color) {
            float rr = h / 2f;
            bgPaint.setColor(0x1FFFFFFF);
            c.drawRoundRect(new RectF(x, y, x + w, y + h), rr, rr, bgPaint);
            float f = Math.max(0f, Math.min(1f, frac));
            if (f > 0.004f) {
                bgPaint.setColor(color);
                c.drawRoundRect(new RectF(x, y, x + Math.max(h, w * f), y + h), rr, rr, bgPaint);
            }
        }
        private void rowKV(Canvas c, float x0, float xr, float base, String label, String value, int valueColor) {
            text(c, label, x0, base, tSmall, inkDim(), false);
            rightText(c, value, xr, base, tBody, valueColor, true);
        }

        // ==================== v4.2 背景：scrim 渐变 ====================
        private LinearGradient scrimGrad;
        private int scrimKind = -1, scrimAlpha = -1;
        private float scrimW = -1, scrimH = -1;

        private LinearGradient scrimGrad(int kind, float w, float h) {
            if (scrimGrad != null && scrimKind == kind && scrimAlpha == bgAlpha && Math.abs(scrimW - w) < 1f && Math.abs(scrimH - h) < 1f) return scrimGrad;
            int rgb = 0x0B1119;
            int a = Math.max(0, Math.min(255, bgAlpha));
            int ea = Math.min(255, Math.round(a * 1.2f)); // 玻璃底板略提不透明度，保证亮色画面上文字可读
            if (kind == 1) {
                scrimGrad = new LinearGradient(0, 0, w, h,
                        new int[] { (ea << 24) | rgb, (((int) (ea * 0.97f)) << 24) | rgb, (((int) (ea * 0.9f)) << 24) | rgb },
                        new float[] { 0f, 0.55f, 1f }, Shader.TileMode.CLAMP);
            } else if (kind == 2) {
                scrimGrad = new LinearGradient(0, 0, w, 0,
                        new int[] { (ea << 24) | rgb, (ea << 24) | rgb, (((int) (ea * 0.95f)) << 24) | rgb },
                        new float[] { 0f, 0.55f, 1f }, Shader.TileMode.CLAMP);
            } else if (kind == 3) {
                scrimGrad = new LinearGradient(0, 0, 0, h,
                        new int[] { (a << 24) | 0x0E141D, (a << 24) | 0x070A10 },
                        null, Shader.TileMode.CLAMP);
            } else if (kind == 4) {
                scrimGrad = new LinearGradient(0, 0, w, 0,
                        new int[] { (((int) (ea * 0.82f)) << 24) | rgb, (ea << 24) | rgb, (ea << 24) | rgb, (((int) (ea * 0.82f)) << 24) | rgb },
                        new float[] { 0f, 0.05f, 0.95f, 1f }, Shader.TileMode.CLAMP);
            } else {
                int ca = Math.min(255, Math.round(a * 1.22f)); // 画布整板：面积大，再多一档不透明
                scrimGrad = new LinearGradient(0, 0, w, h,
                        new int[] { (ca << 24) | rgb, (ca << 24) | rgb, (((int) (ca * 0.97f)) << 24) | rgb },
                        new float[] { 0f, 0.55f, 1f }, Shader.TileMode.CLAMP);
            }
            scrimKind = kind; scrimAlpha = bgAlpha; scrimW = w; scrimH = h;
            return scrimGrad;
        }

        private LinearGradient edgeGrad;
        private float edgeH = -1;
        private int edgeColor = 0;
        private void drawEdgeAccent(Canvas c, float w, float h, int color) {
            if (edgeGrad == null || edgeColor != color || Math.abs(edgeH - h) > 0.5f) {
                edgeGrad = new LinearGradient(0, 0, 0, h, (color & 0xFFFFFF) | 0xE6000000, (color & 0xFFFFFF) | 0x14000000, Shader.TileMode.CLAMP);
                edgeH = h; edgeColor = color;
            }
            bgPaint.setColor(0xFFFFFFFF); // Paint 自带 alpha 会乘进 shader，这里必须重置为不透明
            bgPaint.setShader(edgeGrad);
            c.drawRect(0, 0, w, h, bgPaint);
            bgPaint.setShader(null);
        }

        // ==================== v4.2 平滑滚动折线 ====================
        private long graphStampMs = 0;
        private LinearGradient sparkGrad;
        private float sparkGradH = -1;
        private int sparkGradColor = 0;

        private void drawSpark(Canvas c, float x, float y, float w, float h, int color) {
            int len = graphData.length;
            int n = Math.min(graphCount, len);
            if (n < 2 || w < 8 || h < 4) return;
            long now = SystemClock.uptimeMillis();
            float frac = Math.max(0f, Math.min(1f, (now - graphStampMs) / 500f));
            int pts = Math.min(n, 30); // 最多展示最近 15 秒，样本少时也铺满整段宽度
            float stepX = w / Math.max(1, pts - 1);
            float lo = Float.MAX_VALUE, hi = -Float.MAX_VALUE;
            for (int k = 0; k < pts; k++) {
                float v = graphData[(graphIdx - 1 - k + len * 2) % len];
                if (v > 0) { if (v < lo) lo = v; if (v > hi) hi = v; }
            }
            if (lo > hi) return;
            float mid = (lo + hi) / 2f;
            float half = Math.max(hi - lo, 10f) * 0.6f;
            float topFps = mid + half, botFps = Math.max(0f, mid - half);
            float span = Math.max(topFps - botFps, 1f);
            graphPath.reset();
            boolean first = true;
            float startX = x, endX = x, newestX = x + w, newestY = y + h * 0.5f;
            for (int k = pts - 1; k >= 0; k--) {
                float px = x + w - (k + frac) * stepX;
                float v = graphData[(graphIdx - 1 - k + len * 2) % len];
                float py = y + h - ((v - botFps) / span) * h;
                py = Math.max(y + 1.5f * dp, Math.min(y + h - 0.5f, py));
                if (px < x) px = x;
                if (first) { graphPath.moveTo(px, py); startX = px; first = false; }
                else graphPath.lineTo(px, py);
                if (k == 0) { newestX = px; newestY = py; }
                endX = px;
            }
            if (first) return;
            graphFillPath.set(graphPath);
            graphFillPath.lineTo(endX, y + h);
            graphFillPath.lineTo(startX, y + h);
            graphFillPath.close();
            if (sparkGrad == null || sparkGradColor != color || Math.abs(sparkGradH - h) > 0.5f) {
                sparkGrad = new LinearGradient(0, y, 0, y + h, (color & 0xFFFFFF) | 0x59000000, (color & 0xFFFFFF), Shader.TileMode.CLAMP);
                sparkGradH = h; sparkGradColor = color;
            }
            paint.setShader(sparkGrad);
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(color);
            c.drawPath(graphFillPath, paint);
            paint.setShader(null);
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(1.6f * dp);
            paint.setStrokeJoin(Paint.Join.ROUND);
            paint.setStrokeCap(Paint.Cap.ROUND);
            paint.setColor(color);
            c.drawPath(graphPath, paint);
            paint.setStyle(Paint.Style.FILL);
            paint.setStrokeWidth(1);
            paint.setStrokeCap(Paint.Cap.BUTT);
            bgPaint.setColor((color & 0xFFFFFF) | 0x40000000);
            c.drawCircle(newestX, newestY, 4.2f * dp, bgPaint);
            bgPaint.setColor(color);
            c.drawCircle(newestX, newestY, 1.9f * dp, bgPaint);
        }

        // ==================== 经典横/竖条底板（未改） ====================
        private LinearGradient panelGrad;
        private float panelGradW = -1, panelGradH = -1;
        private int panelGradAlpha = -1;

        /** 非画布形态的底板：上亮下暗的渐变 + 一圈细描边 + 顶部高光线 */
        private void drawPanelBg(Canvas canvas, float w, float h) {
            // 透明度变了要重建渐变，否则滑块动了面板不变
            if (panelGrad == null || panelGradAlpha != bgAlpha || Math.abs(panelGradW - w) > 1 || Math.abs(panelGradH - h) > 1) {
                int top = (bgAlpha << 24) | 0x111926;
                int bottom = (bgAlpha << 24) | 0x05070B;
                panelGrad = new LinearGradient(0, 0, 0, h, top, bottom, Shader.TileMode.CLAMP);
                panelGradW = w;
                panelGradH = h;
                panelGradAlpha = bgAlpha;
            }
            bgPaint.setColor(0xFFFFFFFF); // Paint 自带 alpha 会乘进 shader，这里必须重置为不透明
            bgPaint.setShader(panelGrad);
            canvas.drawRoundRect(bgRect, 10 * dp, 10 * dp, bgPaint);
            bgPaint.setShader(null);
            strokePaint.setStrokeWidth(1);
            strokePaint.setColor(Color.argb((int) (0x28 + outlineIntensity * 0x24), 255, 255, 255));
            canvas.drawRoundRect(bgRect, 10 * dp, 10 * dp, strokePaint);
            paint.setColor(0x12FFFFFF);
            paint.setStrokeWidth(1);
            canvas.drawLine(bgRect.left + 14 * dp, bgRect.top + 0.5f, bgRect.right - 14 * dp, bgRect.top + 0.5f, paint);
        }

// ==================== v4.3 四形态渲染器 ====================
        // 四形态不再共用同一组读数换排布：每种形态有独立定位、专属值和排版规则。
        // HANDHELD 主仪表 / DRAWER 调参排障台 / CANVAS 分析录屏看板 / RIBBON 状态信号条。
        private final RectF scr = new RectF();
        private final Path ribPath = new Path();

        private void drawForm(Canvas canvas, SystemMetrics m, FrameTracker t, int w, int h) {
            ensureTokens();
            canvas.save();
            canvas.scale(hudScale, hudScale);
            float nw = w / hudScale, nh = h / hudScale;
            if (animShift > 0.01f) canvas.translate(animShift, 0);
            switch (form) {
                case FORM_HANDHELD: drawCornerBlock(canvas, m, t, nw, nh); break;
                case FORM_DRAWER:   drawSideRail(canvas, m, t, nw, nh); break;
                case FORM_CANVAS:   drawDetailPanel(canvas, m, t, nw, nh); break;
                case FORM_RIBBON:   drawRibbonV2(canvas, m, t, nw, nh); break;
                default: break;
            }
            canvas.restore();
        }

        private void caption(Canvas c, String s, float x, float y) {
            paint.setTypeface(tfMono);
            paint.setTextSize(tLabel);
            paint.setColor(accent());
            paint.clearShadowLayer();
            paint.setLetterSpacing(0.16f);
            c.drawText(s, x, y, paint);
            paint.setLetterSpacing(0f);
        }

        private void fillRR(Canvas c, float l, float t, float r, float b, float rad, int color) {
            scr.set(l, t, r, b);
            bgPaint.setShader(null);
            bgPaint.setColor(color);
            c.drawRoundRect(scr, rad, rad, bgPaint);
        }

        private void hairLine(Canvas c, float x0, float x1, float y) {
            paint.setColor(0x1FFFFFFF);
            paint.setStrokeWidth(1);
            c.drawLine(x0, y, x1, y, paint);
        }

        /** 右上角状态胶囊：结论词 + 语义色，返回占用宽度（右对齐绘制） */
        private float pill(Canvas c, float right, float top, String label, int color) {
            float tw = textW2(label, tLabel, true);
            float ph = 14 * dp, pw = tw + 11 * dp;
            float l = right - pw;
            fillRR(c, l, top, right, top + ph, ph / 2f, withAlpha(color, 0.20f));
            text(c, label, l + 5.5f * dp, top + 10.2f * dp, tLabel, color, true);
            return pw;
        }

        private void bigWithUnit(Canvas c, float x, float base, String big, String unit, int color, int bigSize) {
            text(c, big, x, base, bigSize, color, true);
            if (unit != null && !unit.isEmpty()) {
                float ux = x + textW2(big, bigSize, true) + 4 * dp;
                text(c, unit, ux, base - 2 * dp, tSmall, inkDim(), false);
            }
        }

        private String thermalName(SystemMetrics m) {
            int st = Math.max(0, Math.min(m.thermalStatus, SystemMetrics.THERMAL_LABELS.length - 1));
            return SystemMetrics.THERMAL_LABELS[st];
        }

        private int thermalColor(SystemMetrics m) {
            return m.thermalStatus >= 3 ? K_BAD : K_WARN;
        }

        /** 温度取整：传感器精度只有 ±1°C，留一位小数是假精度 */
        private String fmtTemp(float v) {
            if (v < 0) return "-";
            return fmt0(v) + "\u00B0C";
        }

        /** 内存占用 / 总量：只给占用和百分比时用户不知道机器是 12G 还是 16G */
        private String ramUsedText(float used, float total) {
            return total > 0 ? fmt1(used) + " / " + fmt1(total) + "G" : fmt1(used) + "G";
        }

        /** 功耗：只报瓦数。电量变化的 %/h 要看电池容量才换算得回来，和充电器标的 W 对不上，不上屏 */
        private String batPowerText(SystemMetrics m) {
            if (m.batPower < 0) return "";
            // 满电后充电 IC 会切到涓流，读出来只有 0.1W 上下。这个数字对看 HUD 的人没有信息量，
            // 但直接隐藏又像丢了数据，所以照实说它是涓流
            if (m.charging && m.batPower < 0.5f) return "涓流";
            return fmt1(m.batPower) + "W";
        }

        /** 时钟口径说明：整机口径才有 CPU 负载，读不到 /proc/stat 时只能给进程占用 */
        private boolean cpuIsProcessScope(SystemMetrics m) {
            return m.sysCpuLoad < 0 && m.cpuScope == 2;
        }

        /** 全核频率比口径：整机负载的近似值，不是 /proc/stat 的真负载，标签要单独标出来 */
        private boolean cpuIsClockScope(SystemMetrics m) {
            return m.sysCpuLoad < 0 && m.cpuScope == 1;
        }

        /** CPU 读数口径标签，跟着数值来源走，避免同一个百分比在不同口径下被混读 */
        private String cpuScopeLabel(SystemMetrics m) {
            if (m.sysCpuLoad >= 0) return "整机";
            if (m.cpuScope == 1) return "核频";
            if (m.cpuScope == 2) return "进程";
            return "";
        }

        /** 渲染环境串：DX · 引擎 */
        private String envRender() {
            String dx = has(SHOW_DX_VERSION) ? sDxVersion : "";
            String eng = has(SHOW_ENGINE) ? sEngine : "";
            if (!dx.isEmpty() && !eng.isEmpty()) return dx + " \u00B7 " + eng;
            return !dx.isEmpty() ? dx : eng;
        }

        /** 容器内部分辨率。刷新率是手机屏幕的，和容器分辨率不是一个来源，不再用 @ 拼成「显示模式」 */
        private String resText(SystemMetrics m) {
            if (!has(SHOW_RESOLUTION)) return "";
            String r = sResolution == null ? "" : sResolution.trim();
            int at = r.indexOf('@');
            if (at > 0) r = r.substring(0, at);
            return r;
        }

        /** 屏幕刷新率：单独成项，不和容器分辨率混在一起（标签由调用方给，值里不再重复「屏」字） */
        private String hzText(SystemMetrics m) {
            if (!has(SHOW_REFRESH_RATE) || m.refreshRate <= 0) return "";
            return fmt0(m.refreshRate) + "Hz";
        }

        private String envWine() {
            if (!has(SHOW_WINE_VERSION)) return "";
            String wv = wineValue();
            if ("-".equals(wv)) return "";
            return wineLabel() + " " + wv;
        }

        /** CPU 大核当前频率：按每核最大频率分组，取最高频那一组的当前平均，单位 GHz。
         *  旧实现把三个簇按「3×1.3 4×2.3 1×0.9」并列，N× 没人看得懂，三簇同时跳读数又像随机数。 */
        private String clusterFreq(SystemMetrics m) {
            int n = Math.min(m.coreCount, m.coreClock.length);
            int[] key = new int[n];
            int[] cnt = new int[n];
            long[] sum = new long[n];
            int ng = 0;
            for (int i = 0; i < n; i++) {
                int mx = m.maxCoreClock[i];
                int cur = m.coreClock[i];
                if (mx <= 0 || cur <= 0) continue;
                int g = -1;
                for (int k = 0; k < ng; k++) if (Math.abs(key[k] - mx) <= mx / 20) { g = k; break; }
                if (g < 0) { g = ng++; key[g] = mx; cnt[g] = 0; sum[g] = 0; }
                cnt[g]++;
                sum[g] += cur;
            }
            if (ng <= 0) return "";
            // 按最大频率升序排：小核在前、超大核在后
            for (int i = 1; i < ng; i++) {
                int kk = key[i], cc = cnt[i]; long ss = sum[i];
                int j = i - 1;
                while (j >= 0 && key[j] > kk) { key[j + 1] = key[j]; cnt[j + 1] = cnt[j]; sum[j + 1] = sum[j]; j--; }
                key[j + 1] = kk; cnt[j + 1] = cc; sum[j + 1] = ss;
            }
            // 只取最高频那一组（性能核/超大核）：单值不会三簇一起跳
            // 报「当前 / 硬件上限」：只给一个 0.9GHz，看不出是被降到 0.9 还是本来就 0.9
            int top = ng - 1;
            float cur = sum[top] / (cnt[top] * 1000f);
            float cap = key[top] / 1000f;
            if (cap > 0 && cap > cur) return fmt1(cur) + " / " + fmt1(cap) + "GHz";
            return fmt1(cur) + "GHz";
        }

        /** 逐核负载小竖条（/proc/stat 可读时才有） */
        private void coreBars(Canvas c, float left, float right, float bottom, float h, SystemMetrics m) {
            int n = Math.min(8, m.coreCount);
            if (n <= 0) return;
            float gap = 3 * dp;
            float bw = Math.min(9 * dp, (right - left - gap * (n - 1)) / n);
            if (bw < 2 * dp) return;
            float total = bw * n + gap * (n - 1);
            float sx = right - total;
            for (int i = 0; i < n; i++) {
                float load = Math.max(0f, Math.min(100f, m.coreLoad[i]));
                scr.set(sx, bottom - h, sx + bw, bottom);
                bgPaint.setShader(null);
                bgPaint.setColor(0x22FFFFFF);
                c.drawRoundRect(scr, bw / 2f, bw / 2f, bgPaint);
                float bh = Math.max(1.5f * dp, h * load / 100f);
                scr.set(sx, bottom - bh, sx + bw, bottom);
                bgPaint.setColor(barByLoad(load));
                c.drawRoundRect(scr, bw / 2f, bw / 2f, bgPaint);
                sx += bw + gap;
            }
        }

        private int statusColor(SystemMetrics m, FrameTracker t) {
            float fps = (float) displayFps(t);
            int gRed = SystemMetrics.MetricSources.gpuRedC;
            if (fps < 30f || m.gpuTemp >= gRed || m.thermalStatus >= 3) return K_BAD;
            if (fps < 50f || m.gpuTemp >= gRed - 15 || m.thermalStatus > 0) return K_WARN;
            return accent();
        }

        // ---------- 形态 1：掌机仪表（角落主仪表） ----------
        private float gaugeNeedH = 0;

        private void drawCornerBlock(Canvas canvas, SystemMetrics m, FrameTracker t, float w, float h) {
            boolean showFps = has(SHOW_FPS), showFt = has(SHOW_FRAMETIME);
            boolean graph = has(SHOW_GRAPH);
            float fpsS = av(SM_FPS, (float) displayFps(t));
            float ftS = av(SM_FT, (float) t.frameTime);
            int cpuL = has(SHOW_CPU_LOAD) ? cpuMainLoad(m) : -1;
            boolean hasCpu = cpuL >= 0;
            boolean hasGpuT = has(SHOW_GPU_TEMP) && m.gpuTemp >= 0;
            boolean hasGpuL = has(SHOW_GPU_LOAD) && m.gpuLoad >= 0;
            boolean hasGpu = hasGpuT || hasGpuL;
            boolean hasLow = has(SHOW_1PC_LOW) && t.low1 > 0;
            int rows = (hasCpu ? 1 : 0) + (hasGpu ? 1 : 0) + (hasLow ? 1 : 0);
            boolean any = showFps || showFt || graph || rows > 0;
            gaugeNeedH = any ? (graph ? 118 * dp : 92 * dp) : 24 * dp;
            if (!any) return;

            // 玻璃圆角块 + 细描边 + 左缘主色细线
            scr.set(0, 0, w, h);
            bgPaint.setColor(0xFFFFFFFF);
            bgPaint.setShader(scrimGrad(1, w, h));
            canvas.drawRoundRect(scr, 16 * dp, 16 * dp, bgPaint);
            bgPaint.setShader(null);
            strokePaint.setStyle(Paint.Style.STROKE);
            strokePaint.setStrokeWidth(1);
            strokePaint.setColor(0x24FFFFFF);
            canvas.drawRoundRect(scr, 16 * dp, 16 * dp, strokePaint);
            strokePaint.setStyle(Paint.Style.FILL);
            fillRR(canvas, 0, 14 * dp, 2.6f * dp, h - 14 * dp, 1.3f * dp, accent());

            float padL = 16 * dp, padR = 14 * dp;
            int heroSize = tHero - (int)(4 * dp);
            if (showFps) {
                text(canvas, "FPS", padL, 23 * dp, tLabel, inkDim(), false);
                String hv = String.valueOf(Math.round(fpsS));
                text(canvas, hv, padL, 60 * dp, heroSize, colByFps(fpsS), true);
                float sx = padL + textW2(hv, heroSize, true) + 8 * dp;
                if (showFt) text(canvas, fmt1(ftS) + "ms", sx, 60 * dp, tMid, ink(), true);
            } else if (showFt) {
                text(canvas, "FRAME", padL, 23 * dp, tLabel, inkDim(), false);
                String hv = fmt1(ftS);
                text(canvas, hv, padL, 60 * dp, heroSize, colByFps(fpsS), true);
                float sx = padL + textW2(hv, heroSize, true) + 6 * dp;
                text(canvas, "ms", sx, 60 * dp, tMid, ink(), true);
            }

            float rx0 = w - 104 * dp, rxr = w - padR;
            float ry = 27 * dp;
            if (hasCpu) {
                float v = av(SM_CPU_L, cpuL);
                // 进程口径只说明这个进程占了多少核，核频口径是频率利用率，两者都不参与告警配色
                cornerRow(canvas, rx0, rxr, ry, cpuMainLabel(m), Math.round(v) + "%",
                        (cpuIsProcessScope(m) || cpuIsClockScope(m)) ? ink() : colByLoad(v));
                ry += 21 * dp;
            }
            if (hasGpu) {
                // v4.4: 负载是瓶颈判断的唯一依据，温度回答烫不烫，两者不同问题、都要留一列。
                // 原来「有温度就不显示负载」等于把 GPU 最重要的那个数藏起来。
                StringBuilder gv = new StringBuilder(12);
                int gcol;
                if (hasGpuL) {
                    float v = av(SM_GPU_L, m.gpuLoad);
                    gv.append(Math.round(v)).append('%');
                    gcol = colByLoad(v);
                } else {
                    float v = av(SM_GPU_T, m.gpuTemp);
                    gv.append(fmtTemp(v));
                    gcol = colByTempGpu(v);
                }
                if (hasGpuL && hasGpuT) gv.append(' ').append(fmtTemp(av(SM_GPU_T, m.gpuTemp)));
                cornerRow(canvas, rx0, rxr, ry, "GPU", gv.toString(), gcol);
                ry += 21 * dp;
            }
            if (hasLow) {
                float v = av(SM_L1, (float) t.low1);
                cornerRow(canvas, rx0, rxr, ry, "1% LOW", fmt0(v), ink());
            }
            if (graph) drawSpark(canvas, padL, h - 30 * dp, w - padL - padR, 22 * dp, accent());
        }

        private void cornerRow(Canvas c, float labelX, float valueRight, float base, String label, String value, int valueColor) {
            text(c, label, labelX, base, tSmall, inkDim(), false);
            rightText(c, value, valueRight, base, tBody, valueColor, true);
        }

        // ---------- 形态 2：侧栏抽屉（调参排障台） ----------
        private float drawerNeedH = 0;
        private boolean railMeasure = false;
        private float railPitch = 1f;

        private void drawSideRail(Canvas canvas, SystemMetrics m, FrameTracker t, float w, float h) {
            railPitch = 1f;
            railMeasure = true;
            float need = railBody(null, m, t, w);
            railMeasure = false;
            drawerNeedH = Math.max(need, 72 * dp);
            // 底部留 12dp 余量：横屏贴边时最后一行（分辨率/屏幕）会被屏幕圆角和手势条吃掉半个字高
            if (h < drawerNeedH && drawerNeedH > 0) railPitch = Math.max(0.68f, (h - 12 * dp) / drawerNeedH);

            scr.set(0, 0, w, h);
            bgPaint.setColor(0xFFFFFFFF);
            bgPaint.setShader(scrimGrad(2, w, h));
            canvas.drawRoundRect(scr, 14 * dp, 14 * dp, bgPaint);
            bgPaint.setShader(null);
            strokePaint.setStyle(Paint.Style.STROKE);
            strokePaint.setStrokeWidth(1);
            strokePaint.setColor(0x22FFFFFF);
            canvas.drawRoundRect(scr, 14 * dp, 14 * dp, strokePaint);
            strokePaint.setStyle(Paint.Style.FILL);
            fillRR(canvas, 0, 12 * dp, 2.2f * dp, h - 12 * dp, 1.1f * dp, accent());
            railBody(canvas, m, t, w);
        }

        /** 分节标题 + 分隔线，返回首行基线 */
        private float railHead(Canvas c, boolean d, float x0, float xr, float y, float pf, String title, String trailing, boolean divider) {
            y += 4 * dp * pf;
            if (d && divider) hairLine(c, x0, xr, y);
            y += 9 * dp * pf;
            if (d) {
                caption(c, title, x0, y);
                if (trailing != null && !trailing.isEmpty()) rightText(c, trailing, xr, y, tLabel, inkFaint(), false);
            }
            return y + 10 * dp * pf;
        }

        /** 抽屉正文：紧凑行距，常规手机横屏（约 320dp 可用高）不加压缩也能完整放下 */
        private float railBody(Canvas c, SystemMetrics m, FrameTracker t, float w) {
            float x0 = 14 * dp, xr = w - 14 * dp, cw = xr - x0;
            float pf = railMeasure ? 1f : railPitch;
            boolean d = !railMeasure;
            float y = 13 * dp;
            boolean first = true;

            // FRAME：核心流畅度（大字 + lows + 迷你折线）
            boolean frameOn = has(SHOW_FPS) || has(SHOW_FRAMETIME) || has(SHOW_AVG_FPS)
                    || has(SHOW_1PC_LOW) || has(SHOW_01PC_LOW) || has(SHOW_GRAPH);
            if (frameOn) {
                float fpsS = av(SM_FPS, (float) displayFps(t));
                float ftS = av(SM_FT, (float) t.frameTime);
                if (d) caption(c, "FRAME", x0, y);
                y += 23 * dp * pf;
                if (d) {
                    int bigSize = tBig + (int)(6 * dp);
                    String big = has(SHOW_FPS) ? String.valueOf(Math.round(fpsS)) : fmt1(ftS);
                    text(c, big, x0, y, bigSize, colByFps(fpsS), true);
                    float tx = x0 + textW2(big, bigSize, true) + 7 * dp;
                    if (has(SHOW_FPS)) {
                        text(c, "FPS", tx, y - 14 * dp, tLabel, inkDim(), false);
                        if (has(SHOW_FRAMETIME)) text(c, fmt1(ftS) + "ms", tx, y, tMid, ink(), true);
                    } else if (has(SHOW_FRAMETIME)) {
                        text(c, "ms", tx, y, tMid, ink(), true);
                    }
                }
                if (has(SHOW_1PC_LOW) || has(SHOW_AVG_FPS) || has(SHOW_01PC_LOW)) {
                    y += 12 * dp * pf;
                    if (d) {
                        float sx = x0;
                        if (has(SHOW_1PC_LOW) && t.low1 > 0) {
                            float lv = av(SM_L1, (float) t.low1);
                            text(c, "1%", sx, y, tLabel, inkDim(), false);
                            sx += textW2("1%", tLabel, false) + 3 * dp;
                            String sv = fmt0(lv);
                            text(c, sv, sx, y, tBody, ink(), true);
                            sx += textW2(sv, tBody, true) + 8 * dp;
                        }
                        // 会话均值几乎不动，和当前帧率差不出 10 帧时只是噪音
                        float avgS = av(SM_AVG, (float) t.avgFps);
                        if (has(SHOW_AVG_FPS) && Math.abs(avgS - fpsS) > 10f) {
                            text(c, "AVG", sx, y, tLabel, inkDim(), false);
                            sx += textW2("AVG", tLabel, false) + 3 * dp;
                            String sv = fmt0(avgS);
                            text(c, sv, sx, y, tBody, ink(), true);
                            sx += textW2(sv, tBody, true) + 8 * dp;
                        }
                        if (has(SHOW_01PC_LOW) && t.low01 > 0) {
                            float v = av(SM_L01, (float) t.low01);
                            text(c, "0.1%", sx, y, tLabel, inkDim(), false);
                            sx += textW2("0.1%", tLabel, false) + 3 * dp;
                            text(c, fmt0(v), sx, y, tBody, ink(), true);
                        }
                    }
                }
                if (has(SHOW_GRAPH)) {
                    float gy = y + 4 * dp * pf;
                    if (d) drawSpark(c, x0, gy, cw, 13 * dp, accent());
                    y = gy + 13 * dp;
                } else {
                    y += 2 * dp;
                }
                first = false;
            }

            // CPU：负载条 + 温度 + 大小核簇频 + 逐核负载
            String clf = clusterFreq(m);
            boolean cpuAny = (has(SHOW_CPU_LOAD) && cpuMainLoad(m) >= 0)
                    || (has(SHOW_CPU_TEMP) && m.cpuTemp >= 0)
                    || (has(SHOW_CPU_CLOCK) && !clf.isEmpty())
                    || (has(SHOW_CPU_CORES) && m.coreLoadValid);
            if (cpuAny) {
                String scope = cpuScopeLabel(m);
                y = railHead(c, d, x0, xr, y, pf, "CPU", scope, !first);
                first = false;
                int cpuL = cpuMainLoad(m);
                boolean sysScope = !cpuIsProcessScope(m);
                if (has(SHOW_CPU_LOAD) && cpuL >= 0) {
                    if (sysScope) {
                        float v = av(SM_CPU_L, cpuL);
                        if (d) {
                            railRow(c, x0, xr, y, "负载", Math.round(v) + "%", colByLoad(v));
                            hairBar(c, x0, y + 3 * dp, cw, 2.2f * dp, v / 100f, barByLoad(v));
                        }
                        y += 17 * dp * pf;
                        // v4.4: 不再同时挂「进程 xx%」。真机实拍里「负载 41% / 进程 13%」两行并列，
                        // 读者第一反应是两个数打架（其实一个是整机、一个是本进程），
                        // 排障真要进程占用时看 CPU 分节标题右侧的口径标记已足够；
                        // 少这一行也正好让抽屉在横屏 320dp 高度内不再裁掉 ENV 末行。
                    } else if (m.cpuLoad >= 0) {
                        // 兜底口径：拿不到 /proc/<pid> 时只剩核频比，标签必须和数值来源一致
                        if (d) railRow(c, x0, xr, y, m.cpuScope == 1 ? "核频" : "进程", m.cpuLoad + "%", ink());
                        y += 15 * dp * pf;
                    }
                }
                if (has(SHOW_CPU_TEMP) && m.cpuTemp >= 0) {
                    float v = av(SM_CPU_T, m.cpuTemp);
                    if (d) railRow(c, x0, xr, y, "温度", fmtTemp(v), colByTemp(v));
                    y += 15 * dp * pf;
                }
                if (has(SHOW_CPU_CLOCK) && !clf.isEmpty()) {
                    if (d) railRow(c, x0, xr, y, "频率", clf, ink());
                    y += 15 * dp * pf;
                }
                if (has(SHOW_CPU_CORES) && m.coreLoadValid) {
                    if (d) {
                        text(c, "逐核", x0, y, tBody, inkDim(), false);
                        coreBars(c, x0 + 40 * dp, xr, y + 1.5f * dp, 13 * dp, m);
                    }
                    y += 15 * dp * pf;
                }
                y += 1 * dp;
            }

            // GPU：负载条 + 温度 + 频率 + 显存（不再塞 GPU 型号）
            boolean gpuAny = (has(SHOW_GPU_LOAD) && m.gpuLoad >= 0)
                    || (has(SHOW_GPU_TEMP) && m.gpuTemp >= 0)
                    || (has(SHOW_GPU_CLOCK) && m.gpuClock >= 0)
                    || (has(SHOW_VRAM) && m.vramGib >= 0);
            if (gpuAny) {
                y = railHead(c, d, x0, xr, y, pf, "GPU", m.gpuName, !first);
                first = false;
                if (has(SHOW_GPU_LOAD) && m.gpuLoad >= 0) {
                    float v = av(SM_GPU_L, m.gpuLoad);
                    if (d) {
                        railRow(c, x0, xr, y, "负载", Math.round(v) + "%", colByLoad(v));
                        hairBar(c, x0, y + 3 * dp, cw, 2.2f * dp, v / 100f, barByLoad(v));
                    }
                    y += 17 * dp * pf;
                }
                if (has(SHOW_GPU_TEMP) && m.gpuTemp >= 0) {
                    float v = av(SM_GPU_T, m.gpuTemp);
                    if (d) railRow(c, x0, xr, y, "温度", fmtTemp(v), colByTempGpu(v));
                    y += 15 * dp * pf;
                }
                if (has(SHOW_GPU_CLOCK) && m.gpuClock >= 0) {
                    if (d) railRow(c, x0, xr, y, "频率", m.gpuClock + "MHz", ink());
                    y += 15 * dp * pf;
                }
                if (has(SHOW_VRAM) && m.vramGib >= 0) {
                    float v = av(SM_VRAM, m.vramGib);
                    if (d) railRow(c, x0, xr, y, "显存", fmt1(v) + "G", ink());
                    y += 15 * dp * pf;
                }
                y += 1 * dp;
            }

            // MEMORY：内存占用 / 总量（不再显示系统 Swap，那不是游戏占的）
            if (has(SHOW_RAM)) {
                y = railHead(c, d, x0, xr, y, pf, "MEMORY", "", !first);
                first = false;
                if (has(SHOW_RAM)) {
                    float ramG = av(SM_RAM_G, m.ramGib), ramP = av(SM_RAM_P, m.ramPercent);
                    if (d) {
                        railRow(c, x0, xr, y, "内存", ramUsedText(ramG, m.ramTotalGib) + " \u00B7 " + Math.round(ramP) + "%", ink());
                        hairBar(c, x0, y + 3 * dp, cw, 2.2f * dp, ramP / 100f, accent());
                    }
                    y += 17 * dp * pf;
                }
                y += 1 * dp;
            }

            // POWER：电量、充放电速率（来自电量实际变化）、续航；节流只在真的触发时显示
            String bp = batPowerText(m);
            boolean powerAny = has(SHOW_BATTERY) || !bp.isEmpty()
                    || (has(SHOW_BAT_TIME) && m.batTimeMin >= 0) || m.thermalStatus != 0;
            if (powerAny) {
                y = railHead(c, d, x0, xr, y, pf, "POWER", "", !first);
                first = false;
                if (has(SHOW_BATTERY)) {
                    if (d) {
                        String bv = m.batPercent + "%" + (m.batTemp >= 0 ? " \u00B7 " + fmtTemp(m.batTemp) : "");
                        railRow(c, x0, xr, y, "电池", bv, m.batPercent <= 15 ? K_BAD : ink());
                    }
                    y += 15 * dp * pf;
                }
                if (!bp.isEmpty()) {
                    // 读不到就整行不出现，不填 0 也不猜
                    if (d) railRow(c, x0, xr, y, m.charging ? "充电" : "耗电", bp, ink());
                    y += 15 * dp * pf;
                }
                if (has(SHOW_BAT_TIME) && m.batTimeMin >= 0) {
                    if (d) railRow(c, x0, xr, y, "续航", fmtTime((int) m.batTimeMin), ink());
                    y += 15 * dp * pf;
                }
                if (m.thermalStatus != 0) {
                    if (d) railRow(c, x0, xr, y, "节流", thermalName(m), thermalColor(m));
                    y += 15 * dp * pf;
                }
                y += 1 * dp;
            }

            // NETWORK：可选，默认不启用，手动打开才出现
            if (has(SHOW_NETWORK) && m.netValid) {
                y = railHead(c, d, x0, xr, y, pf, "NETWORK", "", !first);
                first = false;
                if (d) railRow(c, x0, xr, y, "网络", fmt1(m.netDownKB) + "\u2193 " + fmt1(m.netUpKB) + "\u2191KB/s", ink());
                y += 15 * dp * pf;
                y += 1 * dp;
            }

            // ENV：容器环境
            // 第一行运行时（DX · 引擎 · Wine），第二行显示参数（容器分辨率 · 屏幕刷新率）
            String er = envRender(), ew = envWine(), ers = resText(m), ehz = hzText(m);
            StringBuilder runSb = new StringBuilder(40);
            if (!er.isEmpty()) runSb.append(er);
            if (!ew.isEmpty()) { if (runSb.length() > 0) runSb.append(" \u00B7 "); runSb.append(ew); }
            String envA = runSb.toString();
            String envB = ers;
            // 刷新率是手机屏幕的，不是容器渲染分辨率，加「屏」字区分两个来源
            if (!ehz.isEmpty()) envB = envB.isEmpty() ? ("屏幕 " + ehz) : envB + " \u00B7 屏幕 " + ehz;
            if (!envA.isEmpty() || !envB.isEmpty()) {
                if (!first) {
                    y += 4 * dp * pf;
                    if (d) hairLine(c, x0, xr, y);
                } else {
                    y += 1 * dp;
                }
                if (!envA.isEmpty()) {
                    y += 10 * dp * pf;
                    if (d) text(c, fitText(envA, cw, tLabel), x0, y, tLabel, inkFaint(), false);
                }
                if (!envB.isEmpty()) {
                    y += 10 * dp * pf;
                    if (d) text(c, fitText(envB, cw, tLabel), x0, y, tLabel, inkFaint(), false);
                }
                y += 1 * dp;
            }
            return y + 4 * dp * pf;
        }

        private void railRow(Canvas c, float x0, float xr, float base, String label, String value, int valueColor) {
            text(c, label, x0, base, tBody, inkDim(), false);
            rightText(c, value, xr, base, tBody, valueColor, true);
        }

        // ---------- 形态 3：模块画布（分析录屏看板） ----------
        private void tileBg(Canvas c, float x, float y, float w, float h) {
            fillRR(c, x, y, x + w, y + h, 12 * dp, 0x14FFFFFF);
            scr.set(x, y, x + w, y + h);
            strokePaint.setStyle(Paint.Style.STROKE);
            strokePaint.setStrokeWidth(1);
            strokePaint.setColor(0x24FFFFFF);
            c.drawRoundRect(scr, 12 * dp, 12 * dp, strokePaint);
            strokePaint.setStyle(Paint.Style.FILL);
            fillRR(c, x + 12 * dp, y, x + 44 * dp, y + 1.5f * dp, 0.75f * dp, withAlpha(accent(), 0.85f));
        }

        private void subRow(Canvas c, float x0, float xr, float base, String label, String value, int valueColor) {
            if (label != null && !label.isEmpty()) text(c, label, x0, base, tSmall, inkDim(), false);
            rightText(c, fitText(value, xr - x0 - 40 * dp, tBody), xr, base, tBody, valueColor, true);
        }

        private void drawDetailPanel(Canvas canvas, SystemMetrics m, FrameTracker t, float w, float h) {
            float pad = 12 * dp, gap = 8 * dp;
            float tw = (w - pad * 2 - gap * 2) / 3f;
            float th = (h - pad * 2 - gap) / 2f;
            // 整块深色玻璃底板，保证 6 个磁贴在亮色游戏画面上也有足够对比度
            scr.set(0, 0, w, h);
            bgPaint.setColor(0xFFFFFFFF);
            bgPaint.setShader(scrimGrad(5, w, h));
            canvas.drawRoundRect(scr, 16 * dp, 16 * dp, bgPaint);
            bgPaint.setShader(null);
            strokePaint.setStyle(Paint.Style.STROKE);
            strokePaint.setStrokeWidth(1);
            strokePaint.setColor(0x22FFFFFF);
            canvas.drawRoundRect(scr, 16 * dp, 16 * dp, strokePaint);
            strokePaint.setStyle(Paint.Style.FILL);

            float fpsS = av(SM_FPS, (float) displayFps(t));
            float ftS = av(SM_FT, (float) t.frameTime);
            float low1 = t.low1 > 0 ? av(SM_L1, (float) t.low1) : -1f;
            float low01 = t.low01 > 0 ? av(SM_L01, (float) t.low01) : -1f;
            int bigSize = tBig + (int)(4 * dp);
            int cpuL = cpuMainLoad(m);

            for (int i = 0; i < 6; i++) {
                float x = pad + (i % 3) * (tw + gap);
                float y = pad + (i / 3) * (th + gap);
                tileBg(canvas, x, y, tw, th);
                float ix = x + 12 * dp, ir = x + tw - 12 * dp, iw = ir - ix;
                float titleY = y + 17 * dp;
                float mainY = y + 48 * dp;
                float sub1Y = y + 66 * dp;
                float sub2Y = y + 82 * dp;
                float barY = y + 103 * dp;

                if (i == 0) {
                    // FLOW：流不流畅
                    caption(canvas, "FLOW", ix, titleY);
                    boolean fpsOn = has(SHOW_FPS), ftOn = has(SHOW_FRAMETIME);
                    // 不再挂「流畅/掉帧/卡顿」胶囊：整体判定和主值颜色经常打架（54fps 黄字配红胶囊），
                    // 结论交给 lows 数字自己着色，读的是「最低帧够不够」，不是给整个会话下判决
                    if (fpsOn) bigWithUnit(canvas, ix, mainY, String.valueOf(Math.round(fpsS)), "fps", colByFps(fpsS), bigSize);
                    else if (ftOn) bigWithUnit(canvas, ix, mainY, fmt1(ftS), "ms", colByFps(fpsS), bigSize);
                    else if (has(SHOW_1PC_LOW) && low1 > 0) bigWithUnit(canvas, ix, mainY, fmt0(low1), "1% low", colByFps(low1), bigSize);
                    else text(canvas, "\u2014", ix, mainY, bigSize, inkDim(), true);
                    // 副行：帧时间 / AVG + lows
                    if (fpsOn && ftOn) subRow(canvas, ix, ir, sub1Y, "帧时间", fmt1(ftS) + "ms", ink());
                    else if (has(SHOW_AVG_FPS)) subRow(canvas, ix, ir, sub1Y, "AVG", fmt0(av(SM_AVG, (float) t.avgFps)) + " fps", ink());
                    StringBuilder sb = new StringBuilder(24);
                    if (has(SHOW_1PC_LOW) && low1 > 0) sb.append("1% ").append(fmt0(low1));
                    if (has(SHOW_01PC_LOW) && low01 > 0) { if (sb.length() > 0) sb.append("  "); sb.append("0.1% ").append(fmt0(low01)); }
                    if (sb.length() > 0) {
                        // lows 取 1% 与 0.1% 里更差的那个着色：<25 红，<40 黄，其余中性
                        float worst = -1f;
                        if (has(SHOW_1PC_LOW) && low1 > 0) worst = low1;
                        if (has(SHOW_01PC_LOW) && low01 > 0 && (worst < 0 || low01 < worst)) worst = low01;
                        int lc = worst < 0 ? ink() : (worst < 25f ? K_BAD : (worst < 40f ? K_WARN : ink()));
                        subRow(canvas, ix, ir, sub2Y, "", sb.toString(), lc);
                    }
                    if (has(SHOW_GRAPH)) drawSpark(canvas, ix, y + 90 * dp, iw, 17 * dp, accent());
                } else if (i == 1) {
                    // GPU：烫不烫、有没有瓶颈；型号进副行，标题不再硬塞
                    caption(canvas, "GPU", ix, titleY);
                    boolean loadOn = has(SHOW_GPU_LOAD) && m.gpuLoad >= 0;
                    boolean tempOn = has(SHOW_GPU_TEMP) && m.gpuTemp >= 0;
                    boolean clkOn = has(SHOW_GPU_CLOCK) && m.gpuClock >= 0;
                    boolean vramOn = has(SHOW_VRAM) && m.vramGib >= 0;
                    boolean anyGpu = loadOn || tempOn || clkOn || vramOn;
                    boolean gpuFlagOn = has(SHOW_GPU_LOAD) || has(SHOW_GPU_TEMP) || has(SHOW_GPU_CLOCK) || has(SHOW_VRAM);
                    if (anyGpu) {
                        int gRed = SystemMetrics.MetricSources.gpuRedC;
                        int st = (m.gpuTemp >= gRed || m.gpuLoad >= 90) ? 2 : ((m.gpuTemp >= gRed - 15 || m.gpuLoad >= 75) ? 1 : 0);
                        // 常态不占胶囊位：全绿的「正常」是视觉噪音，只有真的偏高才出现
                        if (st > 0) pill(canvas, ir, y + 7 * dp, st == 2 ? (m.gpuTemp >= SystemMetrics.MetricSources.gpuRedC ? "过热" : "满载") : "偏高",
                                st == 2 ? K_BAD : K_WARN);
                        int mainKind; // 0=load 1=temp 2=clock 3=vram
                        String mainS; String unit; int mainC = ink();
                        if (loadOn) {
                            mainKind = 0; float v = av(SM_GPU_L, m.gpuLoad);
                            mainS = String.valueOf(Math.round(v)); unit = "%"; mainC = colByLoad(v);
                        } else if (tempOn) {
                            mainKind = 1; float v = av(SM_GPU_T, m.gpuTemp);
                            mainS = fmt0(v); unit = "\u00B0C"; mainC = colByTempGpu(v);
                        } else if (clkOn) {
                            mainKind = 2; mainS = String.valueOf(m.gpuClock); unit = "MHz";
                        } else {
                            mainKind = 3; mainS = fmt1(av(SM_VRAM, m.vramGib)); unit = "G VRAM";
                        }
                        bigWithUnit(canvas, ix, mainY, mainS, unit, mainC, bigSize);
                        int row = 0;
                        float ry = sub1Y;
                        if (tempOn && mainKind != 1 && row < 2) {
                            float v = av(SM_GPU_T, m.gpuTemp);
                            subRow(canvas, ix, ir, ry, "温度", fmtTemp(v), colByTempGpu(v));
                            ry += 16 * dp; row++;
                        }
                        if (loadOn && mainKind != 0 && row < 2) {
                            float v = av(SM_GPU_L, m.gpuLoad);
                            subRow(canvas, ix, ir, ry, "负载", Math.round(v) + "%", colByLoad(v));
                            ry += 16 * dp; row++;
                        }
                        if (clkOn && mainKind != 2 && row < 2) {
                            subRow(canvas, ix, ir, ry, "频率", m.gpuClock + "MHz", ink());
                            ry += 16 * dp; row++;
                        }
                        if (vramOn && mainKind != 3 && row < 2) {
                            subRow(canvas, ix, ir, ry, "显存", fmt1(av(SM_VRAM, m.vramGib)) + "G", ink());
                            row++;
                        }
                        // 型号优先级最低：有富余行才显示
                        if (!m.gpuName.isEmpty() && row < 2) {
                            subRow(canvas, ix, ir, ry, "型号", m.gpuName, inkDim());
                            row++;
                        }
                        // 条只表示负载占比；温度有数字就够，画成条既不直观又像「没数据的空条」
                        if (loadOn) hairBar(canvas, ix, barY, iw, 3 * dp, m.gpuLoad / 100f, barByLoad(m.gpuLoad));
                    } else if (gpuFlagOn && !m.gpuName.isEmpty()) {
                        // 无动态数据时回退显示 GPU 型号（受 GPU 相关开关控制，不再无条件出现）
                        text(canvas, fitText(m.gpuName, iw, tMid), ix, mainY, tMid, ink(), true);
                    } else {
                        text(canvas, "\u2014", ix, mainY, bigSize, inkDim(), true);
                    }
                } else if (i == 2) {
                    // CPU：负载 + 温度 + 簇频
                    caption(canvas, "CPU", ix, titleY);
                    String clf = clusterFreq(m);
                    boolean loadOn = has(SHOW_CPU_LOAD) && cpuL >= 0;
                    boolean tempOn = has(SHOW_CPU_TEMP) && m.cpuTemp >= 0;
                    boolean realSys = m.sysCpuLoad >= 0;
                    boolean approxScope = cpuIsClockScope(m) || cpuIsProcessScope(m);
                    if (loadOn || tempOn || (has(SHOW_CPU_CLOCK) && !clf.isEmpty())) {
                        if (loadOn && realSys) {
                            float v = av(SM_CPU_L, cpuL);
                            int st = v >= 90f ? 2 : (v >= 75f ? 1 : 0);
                            // 正常态不占胶囊位，出现即代表值得看
                            if (st > 0) pill(canvas, ir, y + 7 * dp, st == 2 ? "满载" : "偏忙", st == 2 ? K_BAD : K_WARN);
                        } else if (loadOn && approxScope) {
                            // 近似口径（核频比/进程）不参与告警阈值判定，只用灰胶囊写明来源
                            String sl = cpuScopeLabel(m);
                            if (!sl.isEmpty()) pill(canvas, ir, y + 7 * dp, sl, inkFaint());
                        }
                    }
                    if (loadOn) bigWithUnit(canvas, ix, mainY, String.valueOf(Math.round(av(SM_CPU_L, cpuL))), "%",
                            realSys ? colByLoad(av(SM_CPU_L, cpuL)) : ink(), bigSize);
                    else if (tempOn) bigWithUnit(canvas, ix, mainY, fmt0(av(SM_CPU_T, m.cpuTemp)), "\u00B0C", colByTemp(av(SM_CPU_T, m.cpuTemp)), bigSize);
                    else if (has(SHOW_CPU_CLOCK) && !clf.isEmpty()) text(canvas, fitText(clf, iw, tMid), ix, mainY, tMid, ink(), true);
                    else text(canvas, "\u2014", ix, mainY, bigSize, inkDim(), true);
                    float ry = sub1Y;
                    int rows = 0;
                    if (tempOn && loadOn) {
                        float v = av(SM_CPU_T, m.cpuTemp);
                        subRow(canvas, ix, ir, ry, "温度", fmtTemp(v), colByTemp(v));
                        ry += 16 * dp; rows++;
                    }
                    if (has(SHOW_CPU_CLOCK) && !clf.isEmpty() && rows < 2) {
                        text(canvas, "频率", ix, ry, tLabel, inkDim(), false);
                        float lw = textW2("频率", tLabel, false) + 6 * dp;
                        rightText(canvas, fitText(clf, iw - lw, tLabel), ir, ry, tLabel, ink(), false);
                        rows++;
                    }
                    if (has(SHOW_CPU_CORES) && m.coreLoadValid) coreBars(canvas, ix, ir, barY + 1 * dp, 14 * dp, m);
                    else if (loadOn) hairBar(canvas, ix, barY, iw, 3 * dp, av(SM_CPU_L, cpuL) / 100f,
                            realSys ? barByLoad(av(SM_CPU_L, cpuL)) : inkFaint());
                } else if (i == 3) {
                    // MEMORY：占用率主值 + 占用/总量副值；系统 Swap 不是游戏占的，不显示
                    caption(canvas, "MEMORY", ix, titleY);
                    boolean vramOn = has(SHOW_VRAM) && m.vramGib >= 0;
                    boolean ramOn = has(SHOW_RAM);
                    float ramP = av(SM_RAM_P, m.ramPercent);
                    if (ramOn) {
                        // Android 会主动把内存吃到七成上下，低于 90% 标「偏高」是误报
                        if (ramP >= 90f) pill(canvas, ir, y + 7 * dp, "紧张", K_BAD);
                    } else if (vramOn) {
                        pill(canvas, ir, y + 7 * dp, "显存", inkFaint());
                    }
                    if (vramOn) bigWithUnit(canvas, ix, mainY, fmt1(av(SM_VRAM, m.vramGib)), "G VRAM", ink(), bigSize);
                    else if (ramOn) bigWithUnit(canvas, ix, mainY, String.valueOf(Math.round(ramP)), "%", ink(), bigSize);
                    else text(canvas, "\u2014", ix, mainY, bigSize, inkDim(), true);
                    float ry = sub1Y;
                    if (ramOn) {
                        float ramG = av(SM_RAM_G, m.ramGib);
                        // 主值是占用率时，副值补「占用 / 总量」；主值是显存时，副值补内存占用
                        String memSub = vramOn
                                ? (ramUsedText(ramG, m.ramTotalGib) + " \u00B7 " + Math.round(ramP) + "%")
                                : ramUsedText(ramG, m.ramTotalGib);
                        subRow(canvas, ix, ir, ry, "内存", memSub, ink());
                        ry += 16 * dp;
                    }
                    if (ramOn) hairBar(canvas, ix, barY, iw, 3 * dp, ramP / 100f, accent());
                    else if (vramOn) hairBar(canvas, ix, barY, iw, 3 * dp, Math.min(1f, av(SM_VRAM, m.vramGib) / 12f), accent());
                } else if (i == 4) {
                    // POWER：电池 / 充电 / 节流状态
                    caption(canvas, "POWER", ix, titleY);
                    boolean batOn = has(SHOW_BATTERY);
                    String bp = batPowerText(m);
                    // 胶囊只在有结论时出现：节流 > 低电 > 充电；「放电」是常态，不占位
                    if (m.thermalStatus > 0) pill(canvas, ir, y + 7 * dp, "节流", thermalColor(m));
                    else if (batOn && m.batPercent <= 15) pill(canvas, ir, y + 7 * dp, "低电", K_BAD);
                    else if (m.charging) pill(canvas, ir, y + 7 * dp, "充电", K_GOOD);
                    if (batOn) bigWithUnit(canvas, ix, mainY, String.valueOf(m.batPercent), "%", m.batPercent <= 15 ? K_BAD : ink(), bigSize);
                    else text(canvas, "\u2014", ix, mainY, bigSize, inkDim(), true);
                    float ry = sub1Y;
                    if (batOn) {
                        // 温度与充放电速率并一行，把第二行留给续航
                        StringBuilder bv = new StringBuilder(16);
                        if (m.batTemp >= 0) bv.append(fmtTemp(m.batTemp));
                        if (!bp.isEmpty()) {
                            if (bv.length() > 0) bv.append(" \u00B7 ");
                            // 副行没有标签位，「29°C · 涓流」看不出在说什么
                            bv.append("涓流".equals(bp) ? "涓流充电" : bp);
                        }
                        if (bv.length() > 0) { subRow(canvas, ix, ir, ry, "", bv.toString(), ink()); ry += 16 * dp; }
                    }
                    if (m.thermalStatus > 0) {
                        subRow(canvas, ix, ir, ry, "温控", thermalName(m), thermalColor(m));
                    } else if (has(SHOW_BAT_TIME) && m.batTimeMin >= 0) {
                        subRow(canvas, ix, ir, ry, "续航", fmtTime((int) m.batTimeMin), ink());
                    }
                    if (batOn) hairBar(canvas, ix, barY, iw, 3 * dp, m.batPercent / 100f, m.batPercent <= 15 ? K_BAD : accent());
                } else {
                    // ENV：容器环境 + 帧生成输入→输出（容器提供时）；「就绪」这种没有定义的状态胶囊已去掉
                    caption(canvas, "ENV", ix, titleY);
                    String er = envRender(), ehz = hzText(m);
                    String ewv = has(SHOW_WINE_VERSION) ? wineValue() : "";
                    if ("-".equals(ewv)) ewv = "";
                    // 容器分辨率与手机屏幕刷新率是两个来源，分两行放，拼一起会被卡片宽度裁掉后半段
                    String edisp = resText(m);
                    boolean gen = t.getExternalFps() > 0 && t.fps > 0 && Math.abs(t.getExternalFps() - t.fps) > 1.5;
                    boolean anyEnv = !er.isEmpty() || !ewv.isEmpty() || !edisp.isEmpty() || !ehz.isEmpty() || gen;
                    if (!anyEnv) pill(canvas, ir, y + 7 * dp, "未设", inkFaint());
                    float ry = y + 42 * dp;
                    if (!er.isEmpty()) { subRow(canvas, ix, ir, ry, "渲染", er, ink()); ry += 16 * dp; }
                    if (!ewv.isEmpty()) { subRow(canvas, ix, ir, ry, wineLabel(), ewv, ink()); ry += 16 * dp; }
                    if (!edisp.isEmpty()) { subRow(canvas, ix, ir, ry, "分辨率", edisp, ink()); ry += 16 * dp; }
                    if (!ehz.isEmpty()) { subRow(canvas, ix, ir, ry, "屏幕", ehz, ink()); ry += 16 * dp; }
                    if (gen) { subRow(canvas, ix, ir, ry, "帧生成", fmt0(t.fps) + "\u2192" + fmt0(t.getExternalFps()), accent()); ry += 16 * dp; }
                    if (!anyEnv) text(canvas, "\u2014", ix, mainY, bigSize, inkDim(), true);
                }
            }
        }

        // ---------- 形态 4：遥测带（状态信号条） ----------
        private float ribbonNeedW = 0;
        private boolean ribMeasure = false;
        private final String[] ribSL = new String[16];
        private final String[] ribSV = new String[16];
        private final int[] ribSC = new int[16];
        private int ribSN = 0;

        private float ribKVW(String label, String value) {
            float lw = (label == null || label.isEmpty()) ? 0 : textW2(label, tLabel, false) + 4 * dp;
            return lw + textW2(value, tBody, true);
        }

        /** 帧时间小曲线：由 500ms FPS 采样换算成 ms 并反向绘制（越慢越高），替代无刻度直方图 */
        private void drawRibbonPulse(Canvas c, float x, float y, float w, float h, int color) {
            int len = graphData.length;
            int n = Math.min(graphCount, len);
            if (w < 8 * dp || h < 4 * dp) return;
            if (n < 2) {
                paint.setColor(0x33FFFFFF);
                paint.setStrokeWidth(1);
                c.drawLine(x, y + h - 2 * dp, x + w, y + h - 2 * dp, paint);
                return;
            }
            int maxPts = Math.min(n, 36);
            float lo = Float.MAX_VALUE, hi = -Float.MAX_VALUE;
            for (int k = 0; k < maxPts; k++) {
                float v = graphData[(graphIdx - 1 - k + len * 2) % len];
                if (v <= 0.01f) continue;
                float ms = 1000f / v;
                if (ms < lo) lo = ms;
                if (ms > hi) hi = ms;
            }
            if (lo > hi) return;
            float mid = (lo + hi) / 2f;
            float half = Math.max(hi - lo, 4f) * 0.62f;
            float top = mid + half, bot = Math.max(0f, mid - half);
            float span = Math.max(top - bot, 1f);
            long now = SystemClock.uptimeMillis();
            float frac = Math.max(0f, Math.min(1f, (now - graphStampMs) / 500f));
            float step = w / maxPts;
            ribPath.reset();
            boolean first = true;
            float lastX = x, lastY = y + h / 2f;
            for (int i = 0; i < maxPts; i++) {
                int idx = (graphIdx - 1 - (maxPts - 1 - i) + len * 2) % len;
                float v = graphData[idx];
                if (v <= 0.01f) continue;
                float ms = 1000f / v;
                float px = x + (i + 1 - frac) * step;
                if (px < x) px = x;
                float py = y + h - ((ms - bot) / span) * h;
                py = Math.max(y + 1.5f * dp, Math.min(y + h - 0.5f * dp, py));
                if (first) { ribPath.moveTo(px, py); first = false; }
                else ribPath.lineTo(px, py);
                if (i == maxPts - 1) { lastX = px; lastY = py; }
            }
            if (first) return;
            paint.setShader(null);
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(1.4f * dp);
            paint.setStrokeJoin(Paint.Join.ROUND);
            paint.setStrokeCap(Paint.Cap.ROUND);
            paint.setColor(color);
            c.drawPath(ribPath, paint);
            paint.setStyle(Paint.Style.FILL);
            paint.setStrokeWidth(1);
            paint.setStrokeCap(Paint.Cap.BUTT);
            bgPaint.setColor(color);
            c.drawCircle(lastX, lastY, 1.7f * dp, bgPaint);
        }

        private void buildRibbonSub(SystemMetrics m, FrameTracker t) {
            int n = 0;
            if (has(SHOW_1PC_LOW) && t.low1 > 0) {
                float v = av(SM_L1, (float) t.low1);
                ribSL[n] = "1%"; ribSV[n] = fmt0(v); ribSC[n++] = ink();
            }
            if (has(SHOW_01PC_LOW) && t.low01 > 0) {
                float v = av(SM_L01, (float) t.low01);
                ribSL[n] = "0.1%"; ribSV[n] = fmt0(v); ribSC[n++] = ink();
            }
            float avgS = av(SM_AVG, (float) t.avgFps);
            float fpsS = av(SM_FPS, (float) displayFps(t));
            // 会话均值几乎不动，和当前帧率差不出 10 帧时不上带
            if (has(SHOW_AVG_FPS) && Math.abs(avgS - fpsS) > 10f) {
                ribSL[n] = "AVG"; ribSV[n] = fmt0(avgS); ribSC[n++] = ink();
            }
            if (has(SHOW_CPU_TEMP) && m.cpuTemp >= 0) {
                float v = av(SM_CPU_T, m.cpuTemp);
                ribSL[n] = "CPU温度"; ribSV[n] = fmtTemp(v); ribSC[n++] = colByTemp(v);
            }
            if (m.thermalStatus != 0) {
                ribSL[n] = "节流"; ribSV[n] = thermalName(m); ribSC[n++] = thermalColor(m);
            }
            if (has(SHOW_BATTERY)) {
                ribSL[n] = "电量"; ribSV[n] = m.batPercent + "%" + (m.batTemp >= 0 ? " " + fmtTemp(m.batTemp) : ""); ribSC[n++] = m.batPercent <= 15 ? K_BAD : ink();
            }
            String bp = batPowerText(m);
            if (!bp.isEmpty()) {
                ribSL[n] = m.charging ? "充电" : "耗电"; ribSV[n] = bp; ribSC[n++] = ink();
            }
            if (has(SHOW_BAT_TIME) && m.batTimeMin >= 0) {
                ribSL[n] = "续航"; ribSV[n] = fmtTime((int) m.batTimeMin); ribSC[n++] = ink();
            }
            if (has(SHOW_RAM)) {
                float ramG = av(SM_RAM_G, m.ramGib);
                ribSL[n] = "内存"; ribSV[n] = fmt1(ramG) + "/" + fmt0(m.ramTotalGib) + "G"; ribSC[n++] = ink();
            }
            if (has(SHOW_VRAM) && m.vramGib >= 0) {
                ribSL[n] = "显存"; ribSV[n] = fmt1(av(SM_VRAM, m.vramGib)) + "G"; ribSC[n++] = ink();
            }
            if (has(SHOW_GPU_LOAD) && m.gpuLoad >= 0) {
                float v = av(SM_GPU_L, m.gpuLoad);
                ribSL[n] = "GPU负载"; ribSV[n] = Math.round(v) + "%"; ribSC[n++] = colByLoad(v);
            }
            if (has(SHOW_GPU_CLOCK) && m.gpuClock >= 0) {
                ribSL[n] = "GPU频率"; ribSV[n] = m.gpuClock + "MHz"; ribSC[n++] = ink();
            }
            if (has(SHOW_NETWORK) && m.netValid) {
                ribSL[n] = "网络"; ribSV[n] = fmt1(m.netDownKB) + "\u2193 " + fmt1(m.netUpKB) + "\u2191K/s"; ribSC[n++] = ink();
            }
            String ew = envWine();
            if (!ew.isEmpty()) {
                ribSL[n] = wineLabel(); ribSV[n] = wineValue(); ribSC[n++] = ink();
            }
            ribSN = n;
        }

        private void drawRibbonV2(Canvas canvas, SystemMetrics m, FrameTracker t, float w, float h) {
            float bandH = 24 * dp;
            float rr = bandH / 2f;
            // 主带：胶囊形，两端渐隐
            scr.set(0, 0, w, bandH);
            bgPaint.setColor(0xFFFFFFFF);
            bgPaint.setShader(scrimGrad(4, w, bandH));
            canvas.drawRoundRect(scr, rr, rr, bgPaint);
            bgPaint.setShader(null);
            strokePaint.setStyle(Paint.Style.STROKE);
            strokePaint.setStrokeWidth(1);
            strokePaint.setColor(0x1FFFFFFF);
            canvas.drawRoundRect(scr, rr, rr, strokePaint);
            strokePaint.setStyle(Paint.Style.FILL);

            float base = 16.5f * dp;

            // 主带内容：状态点 + FPS + 帧时间 + 帧时间曲线 + CPU + GPU 温度
            buildRibbonSub(m, t);
            float subNeed = 14 * dp;
            for (int i = 0; i < ribSN; i++) subNeed += (i == 0 ? 0 : 12 * dp) + ribKVW(ribSL[i], ribSV[i]);
            subNeed += 14 * dp;

            StringBuilder tail = new StringBuilder(24);
            if (has(SHOW_DX_VERSION) && !sDxVersion.isEmpty()) tail.append(sDxVersion);
            String rt = resText(m);
            if (!rt.isEmpty()) {
                if (tail.length() > 0) tail.append(" \u00B7 ");
                tail.append(rt);
            }
            String ts = tail.toString();

            ribMeasure = true;
            float endX = ribbonMain(null, m, t, 14 * dp, base);
            ribMeasure = false;
            float tailW = ts.isEmpty() ? 0 : textW2(ts, tLabel, false);
            float mainNeed = endX + (tailW > 0 ? 14 * dp + tailW : 0) + 14 * dp;
            boolean wide = ribbonExpanded || ribbonAnim > 0.01f;
            float need = wide ? Math.max(mainNeed, subNeed) : mainNeed;
            long nowMs = SystemClock.uptimeMillis();
            if (need >= ribbonNeedW || nowMs - ribbonHoldAt > 6000) { ribbonNeedW = need; ribbonHoldAt = nowMs; }

            ribbonMain(canvas, m, t, 14 * dp, base);
            if (tailW > 0 && endX + 14 * dp + tailW <= w + 0.5f) {
                rightText(canvas, ts, w - 14 * dp, base, tLabel, inkDim(), false);
            }

            // 展开副带：只补折叠里没有的值
            if (ribbonAnim > 0.01f && h > bandH + 3) {
                float subTop = bandH + 2 * dp;
                canvas.save();
                canvas.clipRect(0, bandH, w, h);
                scr.set(0, subTop, w, h);
                bgPaint.setShader(null);
                bgPaint.setColor(0xEC0B1119);
                canvas.drawRoundRect(scr, 10 * dp, 10 * dp, bgPaint);
                strokePaint.setStyle(Paint.Style.STROKE);
                strokePaint.setStrokeWidth(1);
                strokePaint.setColor(0x1FFFFFFF);
                canvas.drawRoundRect(scr, 10 * dp, 10 * dp, strokePaint);
                strokePaint.setStyle(Paint.Style.FILL);
                canvas.translate(0, -(1f - ribbonAnim) * 8 * dp);
                float sb = bandH + 15 * dp;
                float sx = 14 * dp;
                float limit = w - 14 * dp;
                for (int i = 0; i < ribSN; i++) {
                    if (i > 0) {
                        paint.setColor(0x2EFFFFFF);
                        paint.setStrokeWidth(1);
                        paint.setStyle(Paint.Style.STROKE);
                        canvas.drawLine(sx + 6 * dp, sb - 10 * dp, sx + 6 * dp, sb - 1.5f * dp, paint);
                        paint.setStyle(Paint.Style.FILL);
                        sx += 12 * dp;
                    }
                    float iw = ribKVW(ribSL[i], ribSV[i]);
                    if (sx + iw > limit) break;
                    text(canvas, ribSL[i], sx, sb, tLabel, inkDim(), false);
                    float lx = sx + textW2(ribSL[i], tLabel, false) + 4 * dp;
                    text(canvas, ribSV[i], lx, sb, tBody, ribSC[i], true);
                    sx += iw;
                }
                canvas.restore();
            }
        }

        /** 主带内容（测量阶段 c=null，只累加宽度） */
        private float ribbonMain(Canvas c, SystemMetrics m, FrameTracker t, float x, float base) {
            boolean any = false;
            boolean anyData = false;
            float fpsS = av(SM_FPS, (float) displayFps(t));
            if (has(SHOW_FPS)) {
                int col = colByFps(fpsS);
                if (!ribMeasure) {
                    int dot = statusColor(m, t);
                    bgPaint.setColor(withAlpha(dot, 0.26f));
                    c.drawCircle(x + 4.5f * dp, base - 4.5f * dp, 5.4f * dp, bgPaint);
                    bgPaint.setColor(dot);
                    c.drawCircle(x + 4.5f * dp, base - 4.5f * dp, 2.6f * dp, bgPaint);
                }
                x += 13 * dp;
                String fpsStr = String.valueOf(Math.round(fpsS));
                int fs = tMid + (int)(2 * dp);
                if (!ribMeasure) text(c, fpsStr, x, base, fs, col, true);
                x += textW2(fpsStr, fs, true) + 3 * dp;
                if (!ribMeasure) text(c, "FPS", x, base, tLabel, inkDim(), false);
                x += textW2("FPS", tLabel, false);
                any = true; anyData = true;
            }
            if (has(SHOW_FRAMETIME)) {
                x = ribGap(c, x, base, any);
                x = ribKV(c, x, base, "", fmt1(av(SM_FT, (float) t.frameTime)) + "ms", ink());
                any = true; anyData = true;
            }
            if (has(SHOW_GRAPH)) {
                x = ribGap(c, x, base, any);
                float pw = 36 * dp;
                if (!ribMeasure) drawRibbonPulse(c, x, base - 9.5f * dp, pw, 10 * dp, accent());
                x += pw;
                any = true; anyData = true;
            }
            int cpuL = cpuMainLoad(m);
            if (has(SHOW_CPU_LOAD) && cpuL >= 0) {
                float v = av(SM_CPU_L, cpuL);
                x = ribGap(c, x, base, any);
                x = ribKV(c, x, base, cpuMainLabel(m), Math.round(v) + "%", colByLoad(v));
                any = true;
            }
            if (has(SHOW_GPU_TEMP) && m.gpuTemp >= 0) {
                float v = av(SM_GPU_T, m.gpuTemp);
                x = ribGap(c, x, base, any);
                x = ribKV(c, x, base, "GPU", fmtTemp(v), colByTempGpu(v));
                any = true;
            }
            if (!anyData && !any) {
                if (!ribMeasure) text(c, "\u2014", x, base, tBody, inkDim(), true);
                x += 14 * dp;
            }
            return x;
        }

        private float ribGap(Canvas c, float x, float base, boolean any) {
            if (!any) return x;
            if (!ribMeasure) {
                paint.setColor(0x2EFFFFFF);
                paint.setStrokeWidth(1);
                paint.setStyle(Paint.Style.STROKE);
                c.drawLine(x + 6 * dp, base - 10 * dp, x + 6 * dp, base - 1.5f * dp, paint);
                paint.setStyle(Paint.Style.FILL);
            }
            return x + 12 * dp;
        }

        private float ribKV(Canvas c, float x, float base, String label, String value, int valueColor) {
            if (label != null && !label.isEmpty()) {
                if (!ribMeasure) text(c, label, x, base, tLabel, inkDim(), false);
                x += textW2(label, tLabel, false) + 4 * dp;
            }
            if (!ribMeasure) text(c, value, x, base, tBody, valueColor, true);
            x += textW2(value, tBody, true);
            return x;
        }

        // ==================== v3.5 仪表盘进度条 ====================

        /**
         * 绘制水平进度条（仪表盘）。
         * @param canvas 画布
         * @param x 左上角 x
         * @param y 左上角 y
         * @param width 总宽度
         * @param fraction 填充比例 0-1（负值不填充）
         * @param color 填充色
         */
        private void drawGaugeBar(Canvas canvas, float x, float y, float width, float fraction, int color) {
            float barH = 3 * dp;
            float radius = barH / 2;
            // 背景轨道
            bgPaint.setColor(0x33FFFFFF);
            canvas.drawRoundRect(x, y, x + width, y + barH, radius, radius, bgPaint);
            // 填充
            if (fraction > 0) {
                float fillW = Math.min(width, width * Math.max(0, Math.min(1, fraction)));
                bgPaint.setColor(color);
                canvas.drawRoundRect(x, y, x + fillW, y + barH, radius, radius, bgPaint);
            }
        }

        // ==================== v3.6 帧时间直方图 ====================

        /**
         * 绘制帧时间直方图（PC MangoHud 招牌功能）。
         * 10 个 bin，0-50ms，每 bin 5ms。柱高表示该区间帧数量占比。
         * 颜色：<16.7ms(60fps) 绿，<33.3ms(30fps) 黄，其余红。
         */
        private void drawHistogram(Canvas canvas, float x, float y, float width, float height, FrameTracker t) {
            int[] hist = t.getHistogram();
            int total = t.getHistTotal();
            if (total < 10) return; // 样本不足不画
            float binW = width / hist.length;
            float maxH = 0;
            for (int v : hist) if (v > maxH) maxH = v;
            if (maxH <= 0) return;
            for (int i = 0; i < hist.length; i++) {
                float h = (hist[i] / maxH) * height;
                float bx = x + i * binW;
                float by = y + height - h;
                // 颜色按帧时间区间
                int color;
                if (i < 4) color = 0xFF4CAF50;       // 0-20ms 绿
                else if (i < 7) color = 0xFFFFC107;   // 20-35ms 黄
                else color = 0xFFF44336;                // 35-50ms 红
                bgPaint.setColor(color);
                canvas.drawRect(bx + 1, by, bx + binW - 1, y + height, bgPaint);
            }
            // 标签
            paint.setColor(C_DIM);
            paint.setTextSize(smallTextSize);
            canvas.drawText("0ms", x, y + height + smallTextSize + 2, paint);
            String rightLabel = "50ms";
            float rw = paint.measureText(rightLabel);
            canvas.drawText(rightLabel, x + width - rw, y + height + smallTextSize + 2, paint);
        }

        // ==================== 竖向竖列绘制 ====================
        private void drawVertical(Canvas canvas, SystemMetrics m, FrameTracker t) {
            float y = 0;
            paint.setTypeface(tfMono);
            paint.setTextSize(textSize);

            if (density == DENSITY_COMPACT) {
                y = drawVRow(canvas, y, L("FPS"), fpsText(t, false), fpsColor(displayFps(t)), fpsTextSize);
                y = drawVRow(canvas, y, L("GPU"), (m.gpuLoad >= 0 ? m.gpuLoad + "%" : "-") + " " + (m.gpuTemp >= 0 ? fmt1(m.gpuTemp) + "°C" : "-") + " " + (m.gpuClock >= 0 ? m.gpuClock + "MHz" : "-"), C_GPU);
                y = drawVRow(canvas, y, cpuMainLabel(m), (cpuMainLoad(m) >= 0 ? cpuMainLoad(m) + "%" : "-") + " " + (m.cpuTemp >= 0 ? fmt1(m.cpuTemp) + "°C" : "-") + " " + (m.cpuClock >= 0 ? (m.cpuClock / 1000f) + "GHz" : "-"), C_CPU);
                y = drawVRow(canvas, y, L("RAM"), fmt1(m.ramGib) + "G " + m.ramPercent + "%", C_RAM);
                y = drawVRow(canvas, y, L("BAT"), m.batPercent + "% " + (m.batTemp >= 0 ? fmt1(m.batTemp) + "°C" : "-"), C_BAT);
            } else if (density == DENSITY_NORMAL) {
                y = drawVRow(canvas, y, L("FPS"), fpsText(t, true) + "  " + fmt1(t.frameTime) + "ms", fpsColor(displayFps(t)), fpsTextSize);
                if (has(SHOW_GRAPH)) {
                    drawGraph(canvas, 0, y, 140 * dp, graphH, t);
                    y += graphH + 2;
                }
                if (has(SHOW_AVG_FPS) || has(SHOW_1PC_LOW) || has(SHOW_01PC_LOW)) {
                    sb.setLength(0);
                    if (has(SHOW_AVG_FPS)) sb.append("AVG ").append(fmt(t.avgFps)).append("  ");
                    if (has(SHOW_1PC_LOW) && t.low1 > 0) sb.append("1% ").append(fmt0(t.low1)).append("  ");
                    if (has(SHOW_01PC_LOW) && t.low01 > 0) sb.append("0.1% ").append(fmt0(t.low01));
                    y = drawVRow(canvas, y, "", sb.toString(), C_DIM, smallTextSize);
                }
                y = drawVRow(canvas, y, L("GPU"),
                        (m.gpuLoad >= 0 ? m.gpuLoad + "%" : "-") + " " +
                        (m.gpuTemp >= 0 ? fmt1(m.gpuTemp) + "°C" : "-") + " " +
                        (m.gpuClock >= 0 ? m.gpuClock + "MHz" : "-"), C_GPU);
                if (has(SHOW_VRAM) && m.vramGib >= 0) {
                    y = drawVRow(canvas, y, L("VRAM"), fmt1(m.vramGib) + " GiB", C_GPU, smallTextSize);
                }
                y = drawVRow(canvas, y, cpuMainLabel(m),
                        (cpuMainLoad(m) >= 0 ? cpuMainLoad(m) + "%" : "-") + " " +
                        (m.cpuTemp >= 0 ? fmt1(m.cpuTemp) + "°C" : "-") + " " +
                        (m.cpuClock >= 0 ? (m.cpuClock / 1000f) + "GHz" : "-"), C_CPU);
                y = drawVRow(canvas, y, L("RAM"), fmt1(m.ramGib) + "G " + m.ramPercent + "%", C_RAM);
                if (has(SHOW_SWAP) && m.swapGib >= 0) {
                    y = drawVRow(canvas, y, L("SWP"), fmt1(m.swapGib) + "G", C_RAM, smallTextSize);
                }
                y = drawVRow(canvas, y, L("BAT"),
                        m.batPercent + "% " +
                        (m.batTemp >= 0 ? fmtTemp(m.batTemp) : "-") +
                        (batPowerText(m).isEmpty() ? "" : " " + batPowerText(m)) +
                        (has(SHOW_BAT_TIME) && m.batTimeMin >= 0 ? " " + fmtTime((int)m.batTimeMin) : ""), C_BAT);
                if (has(SHOW_NETWORK) && m.netValid) {
                    y = drawVRow(canvas, y, L("NET"), fmt1(m.netDownKB) + "↓ " + fmt1(m.netUpKB) + "↑", C_DIM, smallTextSize);
                }
                if (has(SHOW_ENGINE) && !sEngine.isEmpty()) {
                    y = drawVRow(canvas, y, "", sEngine, C_DIM, smallTextSize);
                }
                if (has(SHOW_EXE_NAME) && !m.exeName.isEmpty()) {
                    y = drawVRow(canvas, y, "", m.exeName, C_DIM, smallTextSize);
                }
                if (has(SHOW_DURATION)) {
                    y = drawVRow(canvas, y, "", fmtDuration(t.elapsedSec), C_DIM, smallTextSize);
                }
            } else {
                // DETAILED / MEGA
                y = drawVRow(canvas, y, L("FPS"), fpsText(t, true) + "  " + fmt1(t.frameTime) + "ms", fpsColor(displayFps(t)), fpsTextSize);
                if (has(SHOW_GRAPH)) {
                    drawGraph(canvas, 0, y, 160 * dp, graphH, t);
                    y += graphH + 2;
                }
                // v3.6: 帧时间直方图（PC MangoHud 招牌，详细/MEGA 模式）
                if (t.getHistTotal() >= 10) {
                    float histH = 28 * dp;
                    drawHistogram(canvas, 0, y, 160 * dp, histH, t);
                    y += histH + 2;
                    // v3.9: 实时帧时间频谱条
                    if (t.getSpectrumCount() >= 10) {
                        float specH = 18 * dp;
                        drawSpectrum(canvas, 0, y, 160 * dp, specH, t);
                        y += specH + smallTextSize + 4;
                    } else {
                        y += smallTextSize + 4;
                    }
                }
                sb.setLength(0);
                sb.append("AVG ").append(fmt(t.avgFps));
                if (t.low1 > 0) sb.append("  1% ").append(fmt0(t.low1));
                if (t.low01 > 0) sb.append("  0.1% ").append(fmt0(t.low01));
                y = drawVRow(canvas, y, "", sb.toString(), C_DIM, smallTextSize);

                // v3.5: GPU 动态颜色 + 仪表盘进度条
                int gpuCol = loadColor(m.gpuLoad);
                y = drawVRow(canvas, y, L("GPU"),
                        (m.gpuLoad >= 0 ? m.gpuLoad + "%" : "-") + " " +
                        (m.gpuTemp >= 0 ? fmt1(m.gpuTemp) + "°C" : "-") + " " +
                        (m.gpuClock >= 0 ? m.gpuClock + "MHz" : "-"), gpuCol);
                drawGaugeBar(canvas, 42 * dp, y - 4 * dp, 100 * dp, m.gpuLoad / 100f, gpuCol);
                if (m.vramGib >= 0) y = drawVRow(canvas, y, L("VRAM"), fmt1(m.vramGib) + " GiB", gpuCol, smallTextSize);

                // v3.5: CPU 动态颜色 + 仪表盘进度条
                int cpuMain = cpuMainLoad(m);
                int cpuCol = loadColor(cpuMain);
                y = drawVRow(canvas, y, cpuMainLabel(m),
                        (cpuMain >= 0 ? cpuMain + "%" : "-") + " " +
                        (m.cpuTemp >= 0 ? fmt1(m.cpuTemp) + "°C" : "-") + " " +
                        (m.cpuClock >= 0 ? (m.cpuClock / 1000f) + "GHz" : "-"), cpuCol);
                drawGaugeBar(canvas, 42 * dp, y - 4 * dp, 100 * dp, cpuMain / 100f, cpuCol);
                if (has(SHOW_CPU_CORES)) {
                    for (int i = 0; i < Math.min(8, m.coreCount); i++) {
                        if (m.coreClock[i] > 0) {
                            y = drawVRow(canvas, y, L("C") + i, m.coreClock[i] + "MHz", cpuCol, smallTextSize);
                        }
                    }
                }

                // v3.5: RAM 动态颜色 + 仪表盘进度条
                int ramCol = loadColor((int)m.ramPercent);
                y = drawVRow(canvas, y, L("RAM"), fmt1(m.ramGib) + "G " + m.ramPercent + "%", ramCol);
                drawGaugeBar(canvas, 42 * dp, y - 4 * dp, 100 * dp, m.ramPercent / 100f, ramCol);
                if (m.swapGib >= 0) y = drawVRow(canvas, y, L("SWP"), fmt1(m.swapGib) + "G", ramCol, smallTextSize);

                y = drawVRow(canvas, y, L("BAT"),
                        m.batPercent + "% " +
                        (m.batTemp >= 0 ? fmtTemp(m.batTemp) : "-") +
                        (batPowerText(m).isEmpty() ? "" : " " + batPowerText(m)) +
                        (m.batTimeMin >= 0 ? " " + fmtTime((int)m.batTimeMin) : ""), C_BAT);
                if (m.netValid) y = drawVRow(canvas, y, L("NET"), fmt1(m.netDownKB) + "↓ " + fmt1(m.netUpKB) + "↑", C_DIM, smallTextSize);
                // v3.6: 热节流状态（>0 时红色显示）
                if (m.thermalStatus > 0) {
                    int tColor = m.thermalStatus >= 3 ? 0xFFF44336 : (m.thermalStatus >= 2 ? 0xFFFFC107 : 0xFFFF9800);
                    y = drawVRow(canvas, y, L("THROTTLE"), SystemMetrics.THERMAL_LABELS[m.thermalStatus], tColor, smallTextSize);
                }
                // v3.6: 磁盘 I/O（尽力而为，读不到不显示）
                if (m.diskReadKBs >= 0 || m.diskWriteKBs >= 0) {
                    String diskStr = (m.diskReadKBs >= 0 ? fmt1(m.diskReadKBs) + "↓" : "-") + " " +
                                     (m.diskWriteKBs >= 0 ? fmt1(m.diskWriteKBs) + "↑" : "-");
                    y = drawVRow(canvas, y, L("DISK"), diskStr, C_DIM, smallTextSize);
                }
                if (has(SHOW_REFRESH_RATE) && m.refreshRate > 0) {
                    y = drawVRow(canvas, y, L("DISP"), "@" + (int)m.refreshRate + "Hz", C_DIM, smallTextSize);
                }
                if (!sEngine.isEmpty()) y = drawVRow(canvas, y, "", sEngine, C_DIM, smallTextSize);
                if (!m.exeName.isEmpty()) y = drawVRow(canvas, y, "", m.exeName, C_DIM, smallTextSize);
                if (!sWineVersion.isEmpty()) y = drawVRow(canvas, y, L("Wine"), sWineVersion, C_DIM, smallTextSize);
                // MEGA 专属：DX 版本
                if (density == DENSITY_MEGA && has(SHOW_DX_VERSION) && !sDxVersion.isEmpty()) {
                    y = drawVRow(canvas, y, L("DX"), sDxVersion, C_DIM, smallTextSize);
                }
                y = drawVRow(canvas, y, "", fmtDuration(t.elapsedSec), C_DIM, smallTextSize);
            }
        }

        private float drawVRow(Canvas canvas, float y, String label, String value, int color) {
            return drawVRow(canvas, y, label, value, color, textSize);
        }

        private float drawVRow(Canvas canvas, float y, String label, String value, int color, int size) {
            paint.setTextSize(size);
            if (!label.isEmpty()) {
                paint.setTypeface(tfMono);
                paint.setColor(C_LABEL);
                canvas.drawText(label, 0, y + rowH - 4, paint);
            }
            paint.setTypeface(tfMonoBold);
            paint.setColor(color);
            float valW = paint.measureText(value);
            float contentW = getWidth() - pad * 2;
            canvas.drawText(value, contentW - valW, y + rowH - 4, paint);
            return y + rowH;
        }

        // ==================== 波形图 ====================
        // ==================== v3.9 实时帧时间频谱 ====================
        private void drawSpectrum(Canvas canvas, float x, float y, float width, float height, FrameTracker t) {
            int[] spec = t.getSpectrum();
            if (t.getSpectrumCount() < 10) return;
            int max = 1;
            for (int v : spec) max = Math.max(max, v);
            int n = spec.length;
            float barW = width / n;
            for (int i = 0; i < n; i++) {
                float h = height * spec[i] / max;
                float ratio = (float) i / (n - 1);
                int color;
                if (ratio < 0.5f) color = 0xFF4CAF50;
                else if (ratio < 0.8f) color = 0xFFFFC107;
                else color = 0xFFF44336;
                bgRect.set(x + i * barW + 1, y + height - h, x + (i + 1) * barW - 1, y + height);
                bgPaint.setColor(color);
                canvas.drawRoundRect(bgRect, 1, 1, bgPaint);
            }
            bgPaint.setColor((bgAlpha << 24) | 0x000000);
        }

        private void drawGraph(Canvas canvas, float x, float y, float w, float h, FrameTracker t) {
            bgRect.set(x, y, x + w, y + h);
            bgPaint.setColor(C_GRAPH_BG);
            canvas.drawRoundRect(bgRect, 2, 2, bgPaint);
            bgPaint.setColor((bgAlpha << 24) | 0x000000);
            int n = Math.min(graphCount, graphData.length);
            if (n < 2) return;
            // v4.1: 量程围绕窗口内的最小/最大帧率自适应（至少留 10fps 跨度、不跌破 0）。
            // 原来固定 0~max 打底，满帧时折线整条贴着上边缘，下面填充糊成一块实心色块看不出趋势
            float lo = Float.MAX_VALUE, hi = -Float.MAX_VALUE;
            for (int i = 0; i < n; i++) {
                float v = graphData[(graphIdx - n + i + graphData.length) % graphData.length];
                if (v < lo) lo = v;
                if (v > hi) hi = v;
            }
            float mid = (lo + hi) / 2f;
            float half = Math.max(hi - lo, 10f) * 0.6f;
            float topFps = mid + half;
            float bottomFps = Math.max(0f, mid - half);
            float spanFps = Math.max(topFps - bottomFps, 1f);
            float stepX = w / (graphData.length - 1);
            float sx = x + w - (n - 1) * stepX;   // 最新点贴右端，历史向左铺开
            graphPath.reset();
            graphFillPath.reset();
            float ex = sx, ey = y + h;
            for (int i = 0; i < n; i++) {
                float v = graphData[(graphIdx - n + i + graphData.length) % graphData.length];
                float px = sx + i * stepX;
                float py = y + h - ((v - bottomFps) / spanFps) * h;
                py = Math.max(y + 1, Math.min(y + h - 1, py));
                if (i == 0) {
                    graphPath.moveTo(px, py);
                    graphFillPath.moveTo(px, y + h);
                    graphFillPath.lineTo(px, py);
                } else {
                    graphPath.lineTo(px, py);
                    graphFillPath.lineTo(px, py);
                }
                ex = px; ey = py;
            }
            graphFillPath.lineTo(ex, y + h);
            graphFillPath.close();
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(0x334CAF50);
            canvas.drawPath(graphFillPath, paint);
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(1.5f);
            paint.setColor(C_GRAPH);
            canvas.drawPath(graphPath, paint);
            paint.setStyle(Paint.Style.FILL);
            paint.setStrokeWidth(1);
            bgPaint.setColor(C_GRAPH);
            canvas.drawCircle(ex, ey, 2.2f * dp, bgPaint);
            bgPaint.setColor((bgAlpha << 24) | 0x000000);
        }

        void pushGraph(double fps) {
            graphStampMs = SystemClock.uptimeMillis();
            graphData[graphIdx] = (float) fps;
            graphIdx = (graphIdx + 1) % graphData.length;
            if (graphCount < graphData.length) graphCount++;
        }

        // ==================== 手势 ====================
        @Override
        public boolean onTouchEvent(MotionEvent ev) {
            // v4.0 fix: 非编辑（movable=false）时整块触摸穿透，不能占着矩形区域把下面的按钮/游戏触摸全吞掉。
            // v4.4 fix: 遥测带的「点一下展开副带」是它唯一的交互，跟着一起被禁掉就永远展不开了
            //（真机实测：默认锁定态下点带子毫无反应）。带子本身只有一条 24dp 高的胶囊，
            // 吃掉这条上的触摸不会影响下面任何控件，所以只有它例外。
            if (!movable && form >= 0 && form != FORM_RIBBON) return false;
            switch (ev.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    downX = ev.getRawX();
                    downY = ev.getRawY();
                    downTime = System.currentTimeMillis();
                    dragging = false;
                    dragCard = -1;
                    return true;
                case MotionEvent.ACTION_MOVE:
                    // v4.0: 模块画布逐卡拖动（setHudMovable 开启时）
                    if (form == FORM_CANVAS && movable && !locked) {
                        float lx = ev.getX() / hudScale - pad;
                        float ly = ev.getY() / hudScale - pad;
                        if (dragCard < 0) {
                            for (int i = 0; i < cardRects.length; i++) {
                                if (cardRects[i] != null && cardRects[i].contains(lx, ly)) {
                                    dragCard = i; downX = ev.getRawX(); downY = ev.getRawY(); break;
                                }
                            }
                        }
                        if (dragCard >= 0) {
                            cardDX[dragCard] += (ev.getRawX() - downX) / hudScale;
                            cardDY[dragCard] += (ev.getRawY() - downY) / hudScale;
                            // 卡片拖动边界 clamp（至少 24dp 留在画布网格内，防止拖丢）
                            float dcw = 108 * dp, dch = 100 * dp, dgap = 8 * dp, dkeep = 24 * dp;
                            int slot = cardSlot[dragCard];
                            float x0 = (slot % 4) * (dcw + dgap), y0 = (slot / 4) * (dch + dgap);
                            cardDX[dragCard] = Math.max(dkeep - dcw - x0,
                                Math.min((4 * dcw + 3 * dgap) - dkeep - x0, cardDX[dragCard]));
                            cardDY[dragCard] = Math.max(dkeep - dch - y0,
                                Math.min((2 * dch + dgap) - dkeep - y0, cardDY[dragCard]));
                            downX = ev.getRawX(); downY = ev.getRawY();
                            invalidate();
                            return true;
                        }
                    }
                    if (!locked && movable && !dragging
                            && (Math.abs(ev.getRawX() - downX) > TOUCH_SLOP * dp || Math.abs(ev.getRawY() - downY) > TOUCH_SLOP * dp)) {
                        dragging = true;
                        posFromUser = true;
                    }
                    if (!locked && movable && dragging) {
                        posX += ev.getRawX() - downX;
                        posY += ev.getRawY() - downY;
                        downX = ev.getRawX();
                        downY = ev.getRawY();
                        clampPos();
                        applyPos();
                        invalidate();
                    }
                    return true;
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    long dt = System.currentTimeMillis() - downTime;
                    boolean isUp = ev.getActionMasked() == MotionEvent.ACTION_UP;
                    if (locked) {
                        // 锁定状态下，长按仍可解锁
                        if (isUp && dt >= LONG_PRESS) {
                            locked = false;
                            triggerLockBadge(false);
                            savePrefs();
                        }
                        return true;
                    }
                    if (dragCard >= 0) { dragCard = -1; return true; }
                    if (!dragging && dt < CLICK_TIMEOUT && isUp) {
                        // v4.0: 形态模式点击行为
                        if (form == FORM_RIBBON) {
                            ribbonExpanded = !ribbonExpanded;
                            requestLayout(); invalidate();
                            return true;
                        }
                        if (form >= 0) return true;
                        float dotX = getWidth() - pad - 6 * dp;
                        float dotY = pad + 6 * dp;
                        if (Math.abs(ev.getX() - dotX) < 14 * dp && Math.abs(ev.getY() - dotY) < 14 * dp) {
                            selfCheckMode = !selfCheckMode;
                            invalidate();
                        } else {
                            long now = System.currentTimeMillis();
                            if (now - lastClickTime < 300) {
                                setOrientation(orientation == ORIENT_HORIZONTAL ? ORIENT_VERTICAL : ORIENT_HORIZONTAL);
                                lastClickTime = 0;
                            } else {
                                setDensity((density + 1) % 4);
                                lastClickTime = now;
                            }
                        }
                    } else if (!dragging && dt >= LONG_PRESS && isUp) {
                        locked = true;
                        triggerLockBadge(true);
                        savePrefs();
                    } else if (dragging) {
                        savePrefs();
                    }
                    return true;
            }
            return false;
        }
    }

    // ==================== 格式化工具 ====================
    private static String fmt(double v) {
        if (v < 0) return "-";
        if (v >= 1000) return String.format(Locale.US, "%.0f", v);
        return String.format(Locale.US, "%.1f", v);
    }

    /** v4.0: 显示用 FPS——统一走帧追踪器单源 */
    private static double displayFps(FrameTracker t) {
        return t.displayFps();
    }

    /** v3.9: 整数格式化（1% low 等） */
    private static String fmt0(double v) {
        if (v < 0) return "-";
        return String.format(Locale.US, "%.0f", v);
    }

    private static String fmt1(double v) {
        if (v < 0) return "-";
        return String.format(Locale.US, "%.1f", v);
    }

    /** v4.1: 功耗格式化——0.1W 以下留两位小数，满电涓流 0.03W 不会被四舍五入成 0.0W */
    private static String fmtPower(float w) {
        if (w < 0) return "-";
        if (w < 0.1f) return String.format(Locale.US, "%.2fW", w);
        return fmt1(w) + "W";
    }

    private static String fmtTime(int min) {
        if (min < 0) return "-";
        int h = min / 60;
        int m = min % 60;
        return h > 0 ? h + "h" + m + "m" : m + "m";
    }

    private static String fmtDuration(long sec) {
        int h = (int)(sec / 3600);
        int m = (int)((sec % 3600) / 60);
        int s = (int)(sec % 60);
        return h > 0 ? String.format(Locale.US, "%02d:%02d:%02d", h, m, s)
                     : String.format(Locale.US, "%02d:%02d", m, s);
    }

    // ==================== 帧追踪器 ====================
    private static final class FrameTracker {
        private static final int WINDOW = 1000;
        private final double[] frameTimes = new double[WINDOW];
        // v4.1: 统计节流 + 复用排序缓冲（原来每帧都 new double[] + Arrays.sort，高帧率下 HUD 自己在制造卡顿）
        private final double[] sortBuf = new double[WINDOW];
        private long lastStatsNs = 0;
        private int ftIdx = 0;
        private int ftCount = 0;
        private long lastFrameNs = 0;
        private long startMs = System.currentTimeMillis();

        double fps = 0;
        double smoothFps = 0; // v3.9 EMA 平滑显示值
        double avgFps = 0;
        double low1 = 0;
        double low01 = 0;
        double frameTime = 0;
        double minFrameMs = 0, maxFrameMs = 0;
        long elapsedSec = 0;
        long frames = 0;
        private SystemMetrics metrics;

        // v3.6: 帧时间直方图（10 bin，0-50ms，每 bin 5ms）
        private static final int HIST_BINS = 10;
        private static final float HIST_MAX_MS = 50f;
        private final int[] histogram = new int[HIST_BINS];
        private int histTotal = 0;
        // v3.9: 实时帧时间频谱（最近60帧滑动窗口）
        private static final int SPECTRUM_WINDOW = 60;
        private final int[] spectrumBins = new int[SPECTRUM_WINDOW];
        private int spectrumIdx = 0;
        private int spectrumCount = 0;
        private final int[] spectrumHistogram = new int[HIST_BINS];
        int[] getSpectrum() { return spectrumHistogram; }
        int getSpectrumCount() { return spectrumCount; }

        int[] getHistogram() { return histogram; }
        int getHistTotal() { return histTotal; }

        void setMetrics(SystemMetrics m) { this.metrics = m; }

        // v4.0: 单源帧率——所有显示端统一从 displayFps() 取值，
        // 外部速率（setPresentedFps，帧生成场景）只作为输入提示，不再单独供显示。
        private volatile float externalFps = 0f;

        void setExternalFps(float f) { externalFps = f > 0 ? f : 0f; }
        float getExternalFps() { return externalFps; }

        /** v4.0: 帧率显示单源取值：外部速率（帧生成）优先，否则 EMA 平滑值、瞬时值 */
        float displayFps() {
            float ext = externalFps;
            return ext > 0 ? ext : (float) (smoothFps > 0 ? smoothFps : fps);
        }

        synchronized void recordFrame() {
            frames++;
            long now = System.nanoTime();
            if (lastFrameNs > 0) {
                double dtMs = (now - lastFrameNs) / 1_000_000.0;
                if (dtMs > 0 && dtMs < 1000) {
                    if (minFrameMs <= 0 || dtMs < minFrameMs) minFrameMs = dtMs;
                    if (dtMs > maxFrameMs) maxFrameMs = dtMs;
                    frameTimes[ftIdx] = dtMs;
                    ftIdx = (ftIdx + 1) % WINDOW;
                    if (ftCount < WINDOW) ftCount++;
                    fps = 1000.0 / dtMs;
                    // v4.1: 按 0.65s 时间常数的 EMA 平滑（原来 0.75/0.25 逐帧系数，一遇长帧要抖好几帧才回稳）；
                    // 显示帧时间直接由平滑帧率换算，和 FPS 自洽
                    double k = 1.0 - Math.exp(-dtMs / 650.0);
                    smoothFps = smoothFps <= 0 ? fps : smoothFps + (fps - smoothFps) * k;
                    frameTime = 1000.0 / smoothFps;
                    // v3.6: 更新帧时间直方图
                    int bin = Math.min(HIST_BINS - 1, (int)(dtMs / (HIST_MAX_MS / HIST_BINS)));
                    histogram[bin]++;
                    histTotal++;
                    // v3.9: 滑动窗口频谱
                    if (spectrumCount == SPECTRUM_WINDOW) {
                        spectrumHistogram[spectrumBins[spectrumIdx]]--;
                    }
                    spectrumBins[spectrumIdx] = bin;
                    spectrumIdx = (spectrumIdx + 1) % SPECTRUM_WINDOW;
                    if (spectrumCount < SPECTRUM_WINDOW) spectrumCount++;
                    spectrumHistogram[bin]++;
                }
            }
            lastFrameNs = now;
            elapsedSec = (System.currentTimeMillis() - startMs) / 1000;
            if (now - lastStatsNs >= 200_000_000L) { lastStatsNs = now; calcStats(); }
        }

        private void calcStats() {
            if (ftCount < 2) { avgFps = fps; low1 = -1; low01 = -1; return; }
            double[] sorted = sortBuf;
            System.arraycopy(frameTimes, 0, sorted, 0, ftCount);
            Arrays.sort(sorted, 0, ftCount);
            double sum = 0;
            for (int i = 0; i < ftCount; i++) sum += sorted[i];
            avgFps = 1000.0 / (sum / ftCount);
            // v4.4: 分位要有样本量才成立。1% 至少 120 帧（≈2s@60），0.1% 至少 900 帧。
            // 原来窗口 240 帧时 0.1% 只等于 0.24 帧，两个分位落在同一两帧上，
            // 于是出现「1% 21 / 0.1% 20」这种自相矛盾的读数——宁可不显示，也不给假精度。
            int p1 = Math.max(0, (int)(ftCount * 0.99));
            int p01 = Math.max(0, (int)(ftCount * 0.999));
            low1 = ftCount >= 120 ? 1000.0 / sorted[Math.min(p1, ftCount - 1)] : -1;
            low01 = ftCount >= 900 ? 1000.0 / sorted[Math.min(p01, ftCount - 1)] : -1;
        }
    }

    // ==================== 系统指标采集 ====================
    // ==================== v4.0 环境自动探测 ====================
    // 识别方式对齐生态项目：Wine/Proton 名从运行进程 cmdline/exe 路径取（同 DroidDeck 从
    // /proc/<pid>/environ 工具路径取名的思路）；DX API/转译层从 wine 进程 maps 的 d3d*.dll
    // 映射判（展示口径同 FusionHUD 的 "DXVK 2.4.1" 式）；分辨率刷新率走 Display 自动读。
    // 宿主 setGameInfo / setTargetPid 传入值优先，探测只补空缺；探不到按 ~2s 周期重试，
    // 容器进程一起来就填上，不长期停在空值。

    private static final class EnvProbe {
        private static int sTicks = 0;
        private static boolean sEnvDone = false;
        private static int sMapsTries = 0;

        static void tick() {
            if (++sTicks < 4) return; // 采样 500ms × 4 ≈ 2s 一轮
            sTicks = 0;
            if (sEnvDone && (sPidHostSet || sTargetPid > 0)) return;
            try { probe(); } catch (Throwable ignored) { }
        }

        private static void probe() {
            // 自动发现的进程退出后复位重找（宿主显式指定的不动）
            if (!sPidHostSet && sTargetPid > 0 && !new File("/proc/" + sTargetPid).exists()) {
                sTargetPid = -1;
                if (sMetrics != null) sMetrics.resetSamplingBaseline();
            }

            String wineLabel = null, wrapper = null, dxApi = null;
            int bestPid = -1;
            String[] pids = new File("/proc").list();
            if (pids != null) {
                for (String s : pids) {
                    int pid;
                    try { pid = Integer.parseInt(s); } catch (NumberFormatException e) { continue; }
                    String cmd = readProcFile(pid, "cmdline");
                    if (cmd.isEmpty()) continue;
                    String low = cmd.toLowerCase(Locale.US);
                    if (wineLabel == null && (low.contains("wine") || low.contains("proton"))) {
                        String id = wineIdentifier(low);
                        if (id == null) id = wineIdentifier(readExe(pid));
                        if (id != null) wineLabel = wineDisplayName(id);
                    }
                    String exe = exeToken(cmd);
                    if (exe.toLowerCase(Locale.US).endsWith(".exe") && !isExcluded(exe)) {
                        if (pid > bestPid) bestPid = pid; // 最近启动的 .exe 更可能是游戏本体
                    }
                }
            }
            // DX API / 转译层：看游戏（或 wine）进程的模块映射，只认映射到的事实
            int mapsPid = bestPid > 0 ? bestPid : sTargetPid;
            if (mapsPid > 0 && (dxApi == null || wrapper == null) && sMapsTries < 60) {
                sMapsTries++;
                String low = readProcFileLimited(mapsPid, "maps", 2 * 1024 * 1024).toLowerCase(Locale.US);
                if (!low.isEmpty()) {
                    if (low.contains("d3d12core.dll") || low.contains("/d3d12.dll")) dxApi = "DX12";
                    else if (low.contains("d3d11.dll")) dxApi = "DX11";
                    else if (low.contains("d3d9.dll")) dxApi = "DX9";
                    if (low.contains("vkd3d")) wrapper = "VKD3D";
                    else if (low.contains("dxvk")) wrapper = "DXVK";
                }
            }
            if (sWineVersion.isEmpty() && wineLabel != null) sWineVersion = wineLabel;
            if (sEngine.isEmpty() && wrapper != null) sEngine = wrapper;
            if (sDxVersion.isEmpty() && dxApi != null) sDxVersion = dxApi;
            if (sResolution.isEmpty() && sView != null) {
                try {
                    // 只存容器/屏幕像素尺寸；刷新率不是分辨率的一部分，另由 SHOW_REFRESH_RATE 单独输出
                    DisplayMetrics dm = sView.getResources().getDisplayMetrics();
                    sResolution = dm.widthPixels + "x" + dm.heightPixels;
                } catch (Throwable ignored) { }
            }
            if (!sPidHostSet && sTargetPid <= 0 && bestPid > 0) {
                sTargetPid = bestPid;
                if (sMetrics != null) sMetrics.resetSamplingBaseline();
            }
            sEnvDone = !sWineVersion.isEmpty() && !sDxVersion.isEmpty() && !sEngine.isEmpty();
        }

        /** exe/wine 路径里取 wine 包标识符：.../<id>/bin/wine → <id>；/opt/<id>/... → <id> */
        private static String wineIdentifier(String lowPath) {
            if (lowPath == null || lowPath.isEmpty()) return null;
            String base = null;
            int i = lowPath.indexOf("/bin/wine");
            if (i > 0) base = lowPath.substring(0, i);
            else {
                int j = lowPath.indexOf("/opt/");
                if (j >= 0) {
                    int k = lowPath.indexOf(' ', j + 5);
                    base = lowPath.substring(j + 5, k > 0 ? k : lowPath.length());
                    int slash = base.indexOf('/');
                    if (slash > 0) base = base.substring(0, slash);
                }
            }
            if (base == null || base.isEmpty()) return null;
            int cut = base.lastIndexOf('/');
            String id = cut >= 0 ? base.substring(cut + 1) : base;
            return id.isEmpty() ? null : id;
        }

        /** 标识符 → 展示名："wine-10.2" → "Wine 10.2"；"proton-9.0-4" → "Proton 9.0-4" */
        private static String wineDisplayName(String id) {
            String low = id.toLowerCase(Locale.US);
            String type = low.contains("proton") ? "Proton" : "Wine";
            String rest = id;
            for (String pre : new String[] { "wine-", "proton-", "wine", "proton" }) {
                if (low.startsWith(pre)) { rest = id.substring(pre.length()); break; }
            }
            rest = rest.replace('_', '-').trim();
            if (rest.isEmpty() || rest.equals("-")) return type;
            return type + " " + rest;
        }

        private static String exeToken(String cmd) {
            String[] parts = cmd.split(" ");
            for (int i = parts.length - 1; i >= 0; i--) {
                if (parts[i].toLowerCase(Locale.US).endsWith(".exe")) return parts[i];
            }
            return "";
        }

        private static boolean isExcluded(String exe) {
            String low = exe.toLowerCase(Locale.US);
            for (String x : new String[] { "services.exe", "explorer.exe", "plugplay.exe", "rpcss.exe",
                    "svchost.exe", "winedevice.exe", "taskkill.exe", "start.exe", "cmd.exe" }) {
                if (low.endsWith("/" + x) || low.equals(x)) return true;
            }
            return false;
        }

        private static String readExe(int pid) {
            try {
                return new File("/proc/" + pid + "/exe").getCanonicalPath().toLowerCase(Locale.US);
            } catch (Throwable e) {
                return "";
            }
        }

        private static String readProcFile(int pid, String name) {
            return readProcFileLimited(pid, name, 64 * 1024);
        }

        private static String readProcFileLimited(int pid, String name, int maxBytes) {
            java.io.FileInputStream in = null;
            try {
                in = new java.io.FileInputStream("/proc/" + pid + "/" + name);
                byte[] buf = new byte[maxBytes];
                int n = in.read(buf);
                if (n <= 0) return "";
                return new String(buf, 0, n, "UTF-8").replace((char) 0, ' ');
            } catch (Throwable e) {
                return "";
            } finally {
                if (in != null) try { in.close(); } catch (Throwable ignored) { }
            }
        }
    }

    private static final class SystemMetrics {
        private final Context context;
        int coreCount = Runtime.getRuntime().availableProcessors();
        int[] coreClock = new int[coreCount];

        int gpuLoad = -1, gpuTemp = -1, gpuClock = -1;
        float vramGib = -1;
        String gpuName = "";
        int cpuLoad = -1, cpuTemp = -1, cpuClock = -1;
        int sysCpuLoad = -1;
        int[] coreLoad = new int[coreCount];
        boolean coreLoadValid = false;
        private final int[] coreHist = new int[5];   // v4.7: 跨采样周期的整机负载环形缓冲（取中位）
        private int coreHistN = 0, coreHistPos = 0;
        float procMemMb = -1;
        boolean charging = false;
        private long prevSysTotal = -1, prevSysIdle = -1;
        private long[] prevCoreTotal = new long[coreCount];
        private long[] prevCoreIdle = new long[coreCount];
        float ramGib = 0, ramPercent = 0, swapGib = -1, ramTotalGib = 0;
        int batPercent = 0, batTemp = -1;
        float batPower = -1, batTimeMin = -1;
        // 放电速率（%/h，正=放电，负=充电）：CURRENT_NOW 在部分机型只是估算值、精度差，
        // 换算出的瓦数既不准也不代表整机功耗。改用「电量随时间的实际变化」推，窗口不够就留空。
        float batRatePctH = -1;
        /** cpuLoad 的来源：1=全核频率比（整机近似），2=进程占用（已按核数归一），0=无 */
        int cpuScope = 0;
        /** 进程占用（/proc/&lt;pid&gt;/stat 差分，已按核心数归一成占整机百分比），和 cpuLoad 分开存，互不覆盖 */
        float procLoad = -1;
        float netDownKB = 0, netUpKB = 0;
        boolean netValid = false;
        private long lastNetRx = 0, lastNetTx = 0, lastNetTime = 0;
        float refreshRate = 0;
        String exeName = "";

        // v3.6: 热节流状态（0=none, 1=light, 2=moderate, 3=severe, 4=critical, 5=emergency, 6=shutdown）
        int thermalStatus = 0;
        private static final String[] THERMAL_LABELS = {"", "LIGHT", "MOD", "SEVERE", "CRIT", "EMERG", "SHUT"};

        // v3.6: 磁盘 I/O（v4.0 起按目标进程 /proc/<pid>/io 读取；未指定时自动发现游戏进程，拿不到显示 -）
        float diskReadKBs = -1, diskWriteKBs = -1;
        private long lastDiskRead = -1, lastDiskWrite = -1, lastDiskTime = 0;

        private long prevProcCpuTicks = -1;
        private long prevProcWallMs = 0;
        private int[] maxCoreClock = new int[coreCount];
        private boolean maxClockReady = false;

        private List<String> gpuLoadPaths;
        private List<String> gpuClockPaths;

        // v4.1: 读数平滑状态（-1 = 暂无基线）。负载/频率 EMA：新值权重 0.5 / 0.4；
        // 电池功耗额外过 5 点中值滤波去毛刺，再按 0.65 / 0.35 EMA（FusionHUD 同款系数）。
        private float emaGpuLoad = -1, emaGpuClock = -1, emaCpuLoad = -1, emaSysCpu = -1, emaCpuClock = -1;
        private float emaBatPower = -1, emaNetDown = -1, emaNetUp = -1, emaDiskR = -1, emaDiskW = -1;
        private final float[] batPowerRing = new float[5];
        private final float[] batPowerSort = new float[5];
        private int batPowerRingIdx = 0, batPowerRingCount = 0;
        private long batPowerMissingAt = 0;
        private boolean prevCharging = false;
        // 电量采样历史：30s 一点、20 点，最长 10 分钟窗口
        private final long[] batHistMs = new long[20];
        private final int[] batHistPct = new int[20];
        private int batHistIdx = 0, batHistCount = 0;
        private long batHistLastMs = 0;
        private float emaBatRate = -1;
        private boolean rateCharging = false;

        // v3.8: 数据源自检状态（0=正常, 1=部分可用, 2=不可用）
        private static final String[] SELF_CHECK_NAMES = {
            "GPU负载", "GPU温度", "GPU频率", "VRAM",
            "CPU负载", "CPU温度", "CPU频率", "内存",
            "电池", "电池速率", "热节流", "磁盘IO", "网络"
        };
        private final int[] selfCheckStatus = new int[SELF_CHECK_NAMES.length];
        private final String[] selfCheckValue = new String[SELF_CHECK_NAMES.length];

        /** v3.8: 更新自检状态（在 update() 末尾调用） */
        private void updateSelfCheck() {
            int i = 0;
            selfCheckStatus[i] = gpuLoad >= 0 ? 0 : 2;
            selfCheckValue[i] = gpuLoad >= 0 ? gpuLoad + "%" : "N/A"; i++;
            selfCheckStatus[i] = gpuTemp >= 0 ? 0 : 2;
            selfCheckValue[i] = gpuTemp >= 0 ? gpuTemp + "°C" : "N/A"; i++;
            selfCheckStatus[i] = gpuClock >= 0 ? 0 : 2;
            selfCheckValue[i] = gpuClock >= 0 ? gpuClock + "MHz" : "N/A"; i++;
            selfCheckStatus[i] = vramGib >= 0 ? 0 : 1;
            selfCheckValue[i] = vramGib >= 0 ? fmt1(vramGib) + "G" : "N/A"; i++;
            selfCheckStatus[i] = cpuLoad >= 0 ? 0 : 2;
            selfCheckValue[i] = cpuLoad >= 0 ? cpuLoad + "%" : "N/A"; i++;
            selfCheckStatus[i] = cpuTemp >= 0 ? 0 : 1;
            selfCheckValue[i] = cpuTemp >= 0 ? cpuTemp + "°C" : "N/A"; i++;
            selfCheckStatus[i] = cpuClock >= 0 ? 0 : 2;
            selfCheckValue[i] = cpuClock >= 0 ? (cpuClock/1000f) + "GHz" : "N/A"; i++;
            selfCheckStatus[i] = ramPercent > 0 ? 0 : 2;
            selfCheckValue[i] = ramPercent + "%"; i++;
            selfCheckStatus[i] = batPercent > 0 ? 0 : 2;
            selfCheckValue[i] = batPercent + "%"; i++;
            boolean rateOk = charging || Math.abs(batRatePctH) >= 0.2f;
            selfCheckStatus[i] = rateOk ? 0 : 1;
            selfCheckValue[i] = charging ? "充电中" : (rateOk ? fmt1(batRatePctH) + "%/h" : "N/A"); i++;
            selfCheckStatus[i] = 0;
            selfCheckValue[i] = THERMAL_LABELS[thermalStatus]; i++;
            selfCheckStatus[i] = diskReadKBs >= 0 ? 0 : 1;
            selfCheckValue[i] = diskReadKBs >= 0 ? fmt1(diskReadKBs) + "↓" : "N/A"; i++;
            selfCheckStatus[i] = netValid ? 0 : 1;
            selfCheckValue[i] = netValid ? fmt1(netDownKB) + "↓" : "N/A";
        }

        // v3.9: 整体数据源状态（0=绿, 1=黄, 2=红）
        int overallStatus() {
            int[] criticalIdx = {0, 3, 6, 9, 10};
            boolean anyRed = false, anyYellow = false;
            for (int idx : criticalIdx) {
                if (idx < selfCheckStatus.length) {
                    if (selfCheckStatus[idx] == 2) anyRed = true;
                    else if (selfCheckStatus[idx] == 1) anyYellow = true;
                }
            }
            if (anyRed) return 2;
            if (anyYellow) return 1;
            return 0;
        }

        SystemMetrics(Context ctx) {
            this.context = ctx;
            // 显式 Runnable：ecj/-source 1.8 下对无参 lambda 的构造器推断偶发报 "constructor undefined"，
            // 换成匿名类后本地校验稳定复现通过（同一份代码连跑多次不再忽绿忽红）
            new Thread(new Runnable() {
                @Override public void run() {
                    for (int i = 0; i < coreCount; i++) {
                        long max = readLong("/sys/devices/system/cpu/cpu" + i + "/cpufreq/cpuinfo_max_freq");
                        maxCoreClock[i] = max > 0 ? (int)(max / 1000) : 2800;
                    }
                    maxClockReady = true;
                }
            }).start();
            try {
                WindowManager wm = (WindowManager) ctx.getSystemService(Context.WINDOW_SERVICE);
                refreshRate = wm.getDefaultDisplay().getRefreshRate();
            } catch (Exception e) { refreshRate = 0; }
        }

        synchronized void update() {
            readGpu();
            readCpu();
            readRam();
            readBattery();
            readNetwork();
            readExeName();
            readThermal();   // v3.6
            readDiskIO();    // v3.6
            updateSelfCheck(); // v3.8
        }

        // ==================== v4.0 多厂商指标源 ====================
        // 节点清单与温区排名取自生态里覆盖最广的几份实现（GameNative SystemMetricsReader、
        // CronyX SystemSensorPaths、Bannerlator HudMetrics、Ludashi WinlatorHUD），并集后
        // 再按"只认能读到的事实"裁剪：非结温区（电池/充电/皮肤/显示/PMIC）不参与 CPU/GPU 温度，
        // devfreq 里的总线节点（gpubw/busmon/llc）不当 GPU 负载。

        private static final class MetricSources {
            private static List<String[]> zones;      // {type, tempPath}
            private static List<String> gpuLoadPaths;
            private static String gpuModel;
            private static boolean gpuModelTried;
            private static long infoBusyMs, infoTotalMs, infoWallMs;
            private static boolean infoReady;

            private static final String[] NON_DIE = {
                "ocp", "vdroop", "soft_", "bcl", "socd", "batt", "battery", "usb", "skin", "quiet",
                "neutral", "disp", "modem", "charger", "pa-", "ntc", "pm8", "pmic"
            };

            /** 两个 thermal 根都扫（部分厂商只在一处暴露），按 type 缓存 */
            private static synchronized List<String[]> zones() {
                if (zones != null) return zones;
                java.util.ArrayList<String[]> out = new java.util.ArrayList<String[]>();
                java.util.HashSet<String> seen = new java.util.HashSet<String>();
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
                zones = out;
                return zones;
            }

            private static boolean nonDie(String type) {
                for (String t : NON_DIE) if (type.contains(t)) return true;
                return false;
            }

            /** CPU 温区优先级；null = 不是 CPU 候选 */
            private static Integer cpuRank(String type) {
                if (nonDie(type)) return null;
                if (type.contains("cpu-silicon")) return 0;
                // cpuss-* 是 CPU 子系统代表温区（高通命名）。必须排在下面通用 "cpu" 之前，
                // 否则会被 cpu-0-* 抢走——那是 cluster0 小核组，不是整颗 CPU 的温度。
                if (type.contains("cpuss")) return 1;
                if (type.contains("cputop")) return 4;   // 要先于通用 "cpu"，否则被 2 档截走
                if (type.contains("s5p-tmu")) return 3;
                if (type.contains("cpu-1-")) return 2;   // 高通命名：cluster1 = 大核/超大核组
                if (type.contains("cpu-0-")) return 3;   // cluster0 = 小核组
                // mtktscpu 等其余含 "cpu" 的，一并走这一档
                if (type.contains("cpu") && !type.contains("gpu")) return 2;
                if (type.contains("tsens")) return 5;
                if (type.contains("cluster")) return 6;
                if (type.contains("big") || type.contains("mid") || type.contains("little")) return 7;
                if (type.equals("soc") || type.startsWith("soc_") || type.startsWith("soc-")) return 8;
                return null;
            }

            /** GPU 温区优先级；null = 不是 GPU 候选 */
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

            private static java.util.ArrayList<String> ranked(Integer kind) {
                java.util.ArrayList<String[]> hits = new java.util.ArrayList<String[]>();
                for (String[] z : zones()) {
                    Integer r = kind == 0 ? cpuRank(z[0]) : gpuRank(z[0]);
                    if (r != null) hits.add(new String[] { String.valueOf(r), z[1] });
                }
                java.util.Collections.sort(hits, new java.util.Comparator<String[]>() {
                    @Override public int compare(String[] a, String[] b) {
                        int c = Integer.parseInt(a[0]) - Integer.parseInt(b[0]);
                        return c != 0 ? c : a[1].compareTo(b[1]);
                    }
                });
                java.util.ArrayList<String> paths = new java.util.ArrayList<String>(hits.size());
                for (String[] h : hits) paths.add(h[1]);
                return paths;
            }

            static List<String> cpuTempPaths() { return ranked(0); }

            static List<String[]> zonesView() { return zones(); }

            static String scaleTempDesc(int raw) {
                int c = scaleTempC(raw);
                return c > 0 ? c + "°C" : "超范围";
            }

            static boolean maliInfoReady() { return infoReady; }

            static String maliInfoFile() {
                File f = new File("/sys/class/misc/mali0/device/gpuinfo");
                return f.canRead() ? "gpuinfo 可读" : "gpuinfo 不可读或不存在";
            }

            static List<String> gpuTempPaths() {
                java.util.ArrayList<String> paths = new java.util.ArrayList<String>();
                // 驱动直读节点优先，读不到再走温区
                String[] fixed = {
                    "/sys/class/kgsl/kgsl-3d0/temp",
                    "/sys/class/kgsl/kgsl-3d0/devfreq/temp",
                    "/sys/class/misc/mali0/device/temp"
                };
                for (String p : fixed) if (new File(p).canRead()) paths.add(p);
                paths.addAll(ranked(1));
                return paths;
            }

            /** 温度单位自适应：整数度(<=150)、十分度(<=1500)、毫度，超范围丢弃 */
            private static int scaleTempC(int raw) {
                if (raw <= 0) return -1;
                int c;
                if (raw <= 150) c = raw;
                else if (raw <= 1500) c = (raw + 5) / 10;
                else c = (raw + 500) / 1000;
                return (c >= 1 && c <= 150) ? c : -1;
            }

            static int readTempC(List<String> paths) {
                for (String p : paths) {
                    int raw = (int) readLong(p);
                    int c = scaleTempC(raw);
                    if (c > 0) return c;
                }
                return -1;
            }

            // 选中的温区固定住：主温区偶尔读空时不要漂到 cluster/soc 上去，否则数值会跳
            private static String cpuZone, gpuZone;

            static int readCpuTemp() {
                // 同族多点取最热：cpuss-0..3 是同一颗 CPU 的多个探测点，只取排在最前的一个
                // 等于随机挑一个偏凉的点，实测同组能差 5~7°C。
                int fam = familyMaxTemp("cpuss", false);
                if (fam > 0) { cpuZone = null; return fam; }
                int c = readOneTemp(cpuZone);
                if (c > 0) return c;
                for (String p : cpuTempPaths()) {
                    c = readOneTemp(p);
                    if (c > 0) { cpuZone = p; applyTripThresholds(p, false); return c; }
                }
                int hw = hwmonTemp(false);
                if (hw > 0) return hw;
                return -1;
            }

            static int readGpuTemp() {
                // 驱动直读节点单点即代表值，优先
                int fam = familyMaxTemp("gpuss", true);
                if (fam > 0) { gpuZone = null; return fam; }
                for (String p : new String[] {
                        "/sys/class/kgsl/kgsl-3d0/temp",
                        "/sys/class/kgsl/kgsl-3d0/devfreq/temp",
                        "/sys/class/misc/mali0/device/temp" }) {
                    int d = readOneTemp(p);
                    if (d > 0) { gpuZone = p; return d; }
                }
                int c = readOneTemp(gpuZone);
                if (c > 0) return c;
                for (String p : gpuTempPaths()) {
                    c = readOneTemp(p);
                    if (c > 0) { gpuZone = p; applyTripThresholds(p, true); return c; }
                }
                int hw = hwmonTemp(true);
                if (hw > 0) return hw;
                return -1;
            }

            /** 同一族温区（gpuss-* / cpuss-*）取最高值，代表该部件最热点 */
            private static int familyMaxTemp(String family, boolean gpu) {
                int max = -1;
                String best = null;
                for (String[] z : zones()) {
                    if (!z[0].startsWith(family)) continue;
                    int c = readOneTemp(z[1]);
                    if (c > max) { max = c; best = z[1]; }
                }
                if (best != null) applyTripThresholds(best, gpu);
                return max;
            }

            // v4.7: 温度红/黄门限不再写死 80/60。生态（DroidDeck HudMetrics）是从 thermal zone 的
            // trip_point_*_temp 读厂商自己配的降频/保护门限——不同机型能差 10°C 以上，写死会把
            // 「已经降频了」显示成正常色。只采信 70~115°C 的合理值，读不到保持默认。
            static volatile int cpuRedC = 80, gpuRedC = 80;

            private static void applyTripThresholds(String zoneTempPath, boolean gpu) {
                try {
                    File dir = new File(zoneTempPath).getParentFile();
                    if (dir == null) return;
                    int max = -1;
                    for (int i = 0; i < 12; i++) {
                        int t = scaleTempC((int) readLong(new File(dir, "trip_point_" + i + "_temp").getAbsolutePath()));
                        if (t > max) max = t;
                    }
                    if (max < 70 || max > 115) return;
                    if (gpu) gpuRedC = max; else cpuRedC = max;
                } catch (Exception ignored) { }
            }

            /** v4.7: thermal_zone 全不可读时的兜底——hwmon 的 temp*_input（生态 CronyX 同款路径） */
            private static int hwmonTemp(boolean gpu) {
                try {
                    File[] ds = new File("/sys/class/hwmon").listFiles();
                    if (ds == null) return -1;
                    int max = -1;
                    for (File d : ds) {
                        String name = readFirstLine(d.getAbsolutePath() + "/name");
                        if (name == null) continue;
                        name = name.toLowerCase(Locale.US);
                        boolean isGpu = name.contains("gpu") || name.contains("kgsl")
                                || name.contains("adreno") || name.contains("mali");
                        boolean isCpu = name.contains("cpu") || name.contains("soc") || name.contains("tsens");
                        if (gpu ? !isGpu : !isCpu) continue;
                        File[] fs = d.listFiles();
                        if (fs == null) continue;
                        for (File f : fs) {
                            String n = f.getName();
                            if (!n.startsWith("temp") || !n.endsWith("_input")) continue;
                            int c = scaleTempC((int) readLong(f.getAbsolutePath()));
                            if (c > max) max = c;
                        }
                    }
                    return max;
                } catch (Exception e) { return -1; }
            }

            private static int readOneTemp(String p) {
                if (p == null) return -1;
                int raw = (int) readLong(p);
                return scaleTempC(raw);
            }

            /** GPU 负载节点：静态并集 + devfreq 遍历（排除总线节点），只收可读的 */
            private static synchronized List<String> gpuLoadPaths() {
                if (gpuLoadPaths != null) return gpuLoadPaths;
                java.util.LinkedHashSet<String> set = new java.util.LinkedHashSet<String>();
                String[] candidates = {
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
                    // MediaTek GED
                    "/sys/kernel/ged/hal/gpu_utilization",
                    "/sys/module/ged/parameters/gpu_loading",
                    "/proc/mtk_mali/utilization",
                };
                for (String p : candidates) if (new File(p).canRead()) set.add(p);
                String[] busTokens = { "gpubw", "busmon", "bwmon", "llcc", "ddr", "bus" };
                File dir = new File("/sys/class/devfreq");
                File[] devs = dir.listFiles();
                if (devs != null) {
                    for (File d : devs) {
                        String name = d.getName().toLowerCase(Locale.US);
                        boolean bus = false;
                        for (String t : busTokens) if (name.contains(t)) bus = true;
                        if (bus) continue; // 总线带宽节点不是 GPU 占用
                        boolean gpuNode = name.contains("gpu") || name.contains("kgsl")
                                || name.contains("3d") || name.contains("mali") || name.contains("g3d");
                        String[] files = { "load", "gpu_busy", "utilisation", "utilization", "gpu_busy_percentage" };
                        for (String f : files) {
                            String p = d.getAbsolutePath() + "/" + f;
                            if (!new File(p).canRead()) continue;
                            if (gpuNode || f.equals("gpu_busy_percentage")) set.add(p);
                        }
                    }
                }
                gpuLoadPaths = new java.util.ArrayList<String>(set);
                return gpuLoadPaths;
            }

            /** 单值百分比：行内第一个独立整数，0-100 之外不算百分比 */
            private static int percentOf(String line) {
                String s = line.trim();
                if (s.isEmpty()) return -1;
                java.util.regex.Matcher m = java.util.regex.Pattern.compile("(?<![0-9.])(\\d{1,3})(?![0-9.])").matcher(s);
                if (!m.find()) return -1;
                int v = Integer.parseInt(m.group(1));
                return (v >= 0 && v <= 100) ? v : -1;
            }

            // 两列计数节点（kgsl gpubusy: "busy total"）的上一拍读数；total=0 时设备不给计数，不能当 0%
            private static String gpuDeltaPath = null;
            private static long gpuPrevBusy = 0, gpuPrevTotal = 0;

            static int readGpuLoad() {
                for (String p : gpuLoadPaths()) {
                    try {
                        String line = readFirstLine(p);
                        if (line == null) continue;
                        line = line.trim();
                        if (line.contains(" ") || line.contains("\t")) {
                            String[] parts = line.split("\\s+");
                            if (parts.length >= 2) {
                                long busy = -1, total = -1;
                                try { busy = Long.parseLong(parts[0]); total = Long.parseLong(parts[1]); } catch (Exception ignored) { }
                                if (busy >= 0 && total >= 0) {
                                    // gpubusy 两列：多数机型是单调累计毫秒，相邻两拍增量才是当前占用。
                                    // 但部分高通 kgsl（实测 iQOO Neo9）给的是滚动窗口计数，busy/total 会
                                    // 双向跳变，增量算出负数。这种情况下退回驱动给的窗口比例本身，
                                    // 仍是内核真实统计，只是时间窗不同，不做任何换算或补值。
                                    if (total <= 0) { if (p.equals(gpuDeltaPath)) gpuDeltaPath = null; continue; }
                                    int snap = (int) Math.max(0, Math.min(100, busy * 100 / total));
                                    if (p.equals(gpuDeltaPath)) {
                                        long db = busy - gpuPrevBusy, dt = total - gpuPrevTotal;
                                        gpuPrevBusy = busy; gpuPrevTotal = total;
                                        if (dt > 0 && db >= 0 && db <= dt) return (int)(100 * db / dt);
                                        return snap;
                                    }
                                    gpuDeltaPath = p; gpuPrevBusy = busy; gpuPrevTotal = total;
                                    return snap; // 首拍直接用窗口比例，不空等一拍
                                }
                            }
                            // GED loading/block/idle 这类多列：第一列就是占用百分比
                            int v = percentOf(parts[0]);
                            if (v >= 0) return v;
                            continue;
                        }
                        int v = percentOf(line);
                        if (v >= 0) return v;
                    } catch (Exception ignored) { /* 下一个节点 */ }
                }
                return -1;
            }

            /** Mali gpuinfo 有两种格式，都要两次采样差分 */
            static int readMaliInfoDelta() {
                try {
                    String first = readFirstLine("/sys/class/misc/mali0/device/gpuinfo");
                    if (first == null) return -1;
                    long busy = 0, total = 0;
                    String[] parts = first.split("[,\\s]+");
                    for (int i = 0; i < parts.length - 1; i++) {
                        if (parts[i].equalsIgnoreCase("busy") || parts[i].equalsIgnoreCase("gpu_busy")) {
                            busy = Long.parseLong(parts[i + 1].replaceAll("[^0-9]", ""));
                        }
                        if (parts[i].equalsIgnoreCase("total") || parts[i].equalsIgnoreCase("gpu_total")) {
                            total = Long.parseLong(parts[i + 1].replaceAll("[^0-9]", ""));
                        }
                    }
                    if (total > 0) {
                        if (infoReady && total > infoTotalMs && busy >= infoBusyMs) {
                            int load = (int)(100 * (busy - infoBusyMs) / (total - infoTotalMs));
                            infoBusyMs = busy; infoTotalMs = total;
                            return Math.max(0, Math.min(100, load));
                        }
                        infoBusyMs = busy; infoTotalMs = total; infoReady = true;
                        return -1;
                    }
                    // 格式二：第二行末位是累计 GPU 毫秒，对墙钟差分
                    String second = readNthLine("/sys/class/misc/mali0/device/gpuinfo", 1);
                    if (second == null) return -1;
                    String[] p2 = second.trim().split("\\s+");
                    if (p2.length == 0) return -1;
                    long cumMs = Long.parseLong(p2[p2.length - 1].replaceAll("[^0-9]", ""));
                    long now = SystemClock.elapsedRealtime();
                    long dMs = cumMs - infoBusyMs;
                    long dWall = now - infoWallMs;
                    infoBusyMs = cumMs;
                    infoWallMs = now;
                    if (!infoReady || dWall <= 0 || dMs < 0) { infoReady = true; return -1; }
                    return (int) Math.min(100, (dMs * 100L) / dWall);
                } catch (Exception ignored) { }
                return -1;
            }

            /** 读第 index 行（从 0 起） */
            private static String readNthLine(String path, int index) {
                java.io.BufferedReader br = null;
                try {
                    br = new java.io.BufferedReader(new java.io.FileReader(path));
                    String line = null;
                    for (int i = 0; i <= index; i++) {
                        line = br.readLine();
                        if (line == null) return null;
                    }
                    return line;
                } catch (Exception e) {
                    return null;
                } finally {
                    if (br != null) try { br.close(); } catch (Exception ignored) { }
                }
            }

            /** GPU 型号：优先 GL_RENDERER（一次离屏 EGL），取不到退回 SoC/硬件标识 */
            static synchronized String gpuModel() {
                if (gpuModelTried) return gpuModel;
                gpuModelTried = true;
                String raw = null;
                android.opengl.EGLDisplay dpy = android.opengl.EGL14.eglGetDisplay(android.opengl.EGL14.EGL_DEFAULT_DISPLAY);
                android.opengl.EGLConfig[] cfg = new android.opengl.EGLConfig[1];
                android.opengl.EGLContext ctx = android.opengl.EGL14.EGL_NO_CONTEXT;
                android.opengl.EGLSurface surf = android.opengl.EGL14.EGL_NO_SURFACE;
                try {
                    int[] ver = new int[2];
                    if (dpy != null && android.opengl.EGL14.eglInitialize(dpy, ver, 0, ver, 1)) {
                        int[] cfgAttr = {
                            android.opengl.EGL14.EGL_RENDERABLE_TYPE, android.opengl.EGL14.EGL_OPENGL_ES2_BIT,
                            android.opengl.EGL14.EGL_SURFACE_TYPE, android.opengl.EGL14.EGL_PBUFFER_BIT,
                            android.opengl.EGL14.EGL_RED_SIZE, 8,
                            android.opengl.EGL14.EGL_GREEN_SIZE, 8,
                            android.opengl.EGL14.EGL_BLUE_SIZE, 8,
                            android.opengl.EGL14.EGL_NONE
                        };
                        int[] num = new int[1];
                        if (android.opengl.EGL14.eglChooseConfig(dpy, cfgAttr, 0, cfg, 0, 1, num, 0) && num[0] > 0) {
                            int[] ctxAttr = { android.opengl.EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, android.opengl.EGL14.EGL_NONE };
                            ctx = android.opengl.EGL14.eglCreateContext(dpy, cfg[0], android.opengl.EGL14.EGL_NO_CONTEXT, ctxAttr, 0);
                            int[] pbAttr = { android.opengl.EGL14.EGL_WIDTH, 1, android.opengl.EGL14.EGL_HEIGHT, 1, android.opengl.EGL14.EGL_NONE };
                            surf = android.opengl.EGL14.eglCreatePbufferSurface(dpy, cfg[0], pbAttr, 0);
                            if (ctx != android.opengl.EGL14.EGL_NO_CONTEXT && surf != android.opengl.EGL14.EGL_NO_SURFACE
                                    && android.opengl.EGL14.eglMakeCurrent(dpy, surf, surf, ctx)) {
                                raw = android.opengl.GLES20.glGetString(android.opengl.GLES20.GL_RENDERER);
                            }
                        }
                    }
                } catch (Throwable ignored) { }
                try {
                    if (dpy != null && dpy != android.opengl.EGL14.EGL_NO_DISPLAY) {
                        android.opengl.EGL14.eglMakeCurrent(dpy, android.opengl.EGL14.EGL_NO_SURFACE,
                            android.opengl.EGL14.EGL_NO_SURFACE, android.opengl.EGL14.EGL_NO_CONTEXT);
                        if (surf != android.opengl.EGL14.EGL_NO_SURFACE) android.opengl.EGL14.eglDestroySurface(dpy, surf);
                        if (ctx != android.opengl.EGL14.EGL_NO_CONTEXT) android.opengl.EGL14.eglDestroyContext(dpy, ctx);
                        android.opengl.EGL14.eglTerminate(dpy);
                    }
                } catch (Throwable ignored) { }
                String clean = sanitizeGpu(raw);
                if (clean.isEmpty()) clean = sanitizeGpu(readFirstLine("/sys/class/kgsl/kgsl-3d0/gpu_model"));
                if (clean.isEmpty()) {
                    String soc = Build.VERSION.SDK_INT >= 31 ? Build.SOC_MODEL : "";
                    clean = soc != null && !soc.isEmpty() ? soc : Build.HARDWARE;
                }
                gpuModel = clean == null ? "" : clean;
                return gpuModel;
            }

            /** "Adreno (TM) 750" → "Adreno 750"；"Mali-G715-Immortalis MC11" → "Mali-G715" */
            private static String sanitizeGpu(String raw) {
                if (raw == null) return "";
                String s = raw.replace("(TM)", "").replace("(R)", "").replaceAll("\\s+", " ").trim();
                if (s.isEmpty()) return "";
                String low = s.toLowerCase(Locale.US);
                if (low.equals("unknown") || low.equals("device") || low.equals("n/a")) return "";
                java.util.regex.Matcher m = java.util.regex.Pattern
                    .compile("(?i)(adreno)\\s*(\\d{3,4})").matcher(s);
                if (m.find()) return "Adreno " + m.group(2);
                m = java.util.regex.Pattern.compile("(?i)(immortalis|mali)[-\\s]*(g\\d+)").matcher(s);
                if (m.find()) {
                    String v = m.group(1).toLowerCase(Locale.US);
                    return (v.startsWith("immortalis") ? "Immortalis-" : "Mali-") + m.group(2).toUpperCase(Locale.US);
                }
                m = java.util.regex.Pattern.compile("(?i)(xclipse)\\s*(\\d{3,4})").matcher(s);
                if (m.find()) return "Xclipse " + m.group(2);
                m = java.util.regex.Pattern.compile("(?i)(powervr|rogue|sgx)\\s*([a-z0-9]+)?").matcher(s);
                if (m.find()) return "PowerVR";
                return s.length() > 24 ? s.substring(0, 24) : s;
            }
        }

        private void readGpu() {
            if (gpuName.isEmpty()) gpuName = MetricSources.gpuModel();
            int rawLoad = readGpuLoad();
            if (rawLoad >= 0) {
                emaGpuLoad = emaGpuLoad < 0 ? rawLoad : emaGpuLoad + (rawLoad - emaGpuLoad) * 0.5f;
                gpuLoad = Math.round(emaGpuLoad);
            } else { emaGpuLoad = -1; gpuLoad = -1; }
            int rawClk = readGpuClock();
            if (rawClk >= 0) {
                emaGpuClock = emaGpuClock < 0 ? rawClk : emaGpuClock + (rawClk - emaGpuClock) * 0.4f;
                gpuClock = Math.round(emaGpuClock);
            } else { emaGpuClock = -1; gpuClock = -1; }
            gpuTemp = MetricSources.readGpuTemp();
            vramGib = readVram();
        }

        private int readGpuLoad() {
            int v = MetricSources.readGpuLoad();
            if (v >= 0) return v;
            return MetricSources.readMaliInfoDelta();
        }

        private int readGpuClock() {
            if (gpuClockPaths == null) {
                gpuClockPaths = new ArrayList<>();
                String[] candidates = {
                    "/sys/class/kgsl/kgsl-3d0/gpuclk",
                    "/sys/class/kgsl/kgsl-3d0/devfreq/cur_freq",
                    "/sys/class/kgsl/kgsl-3d0/gpu_clock",
                    "/sys/class/kgsl/kgsl-3d0/clock_mhz",
                    "/sys/kernel/gpu/gpu_clock",
                    "/sys/kernel/gpu/gpuclk",
                    "/sys/kernel/gpu/clock",
                    "/sys/devices/platform/kgsl-3d0.0/kgsl/kgsl-3d0/gpuclk",
                    "/sys/devices/platform/gpusysfs/gpu_clock",
                    // v3.2: Mali
                    "/sys/class/misc/mali0/device/clock",
                    "/sys/class/misc/mali0/device/gpu_clock",
                };
                for (String p : candidates) if (new File(p).canRead()) gpuClockPaths.add(p);
                try {
                    File dir = new File("/sys/class/devfreq");
                    if (dir.isDirectory()) {
                        File[] devs = dir.listFiles();
                        if (devs != null) for (File d : devs) {
                            String name = d.getName().toLowerCase();
                            if (name.contains("gpu") || name.contains("kgsl") || name.contains("3d") || name.contains("mali")) {
                                String p = d.getAbsolutePath() + "/cur_freq";
                                if (new File(p).canRead()) gpuClockPaths.add(p);
                            }
                        }
                    }
                } catch (Exception e) { /* ignore */ }
            }
            for (String p : gpuClockPaths) {
                try {
                    long raw = readLong(p);
                    if (raw <= 0) continue;
                    if (raw > 10_000_000) return (int)(raw / 1_000_000);
                    if (raw > 10_000) return (int)(raw / 1_000);
                    return (int) raw;
                } catch (Exception e) { /* try next */ }
            }
            return -1;
        }

        private float readVram() {
            try {
                File dir = new File("/sys/class/kgsl/kgsl/proc");
                if (dir.isDirectory()) {
                    File[] procs = dir.listFiles();
                    if (procs != null) {
                        long total = 0;
                        for (File proc : procs) {
                            long v = readLong(proc.getAbsolutePath() + "/gpumem_mapped");
                            if (v > 0) total += v;
                        }
                        if (total > 0) return total / 1_073_741_824f;
                    }
                }
            } catch (Exception e) { /* ignore */ }
            String[] paths = {
                "/sys/class/kgsl/kgsl-3d0/gpumem",
                "/sys/class/kgsl/kgsl-3d0/gpumem_mapped",
                "/sys/class/kgsl/kgsl-3d0/gpu_memory",
                "/sys/class/kgsl/kgsl-3d0/mem_mapped",
                "/sys/class/kgsl/kgsl-3d0/mem_used",
            };
            for (String p : paths) {
                long v = readLong(p);
                if (v > 0) return v / 1_073_741_824f;
            }
            return -1;
        }

        private void readCpu() {
            readCpuLoad();
            // v4.7 fix: 原来写成 if (!coreLoadValid) readCoreCtl()，core_ctl 第一次读成功把
            // coreLoadValid 置 true 之后就再也不会刷新——整机 CPU 会永远停在启动那一拍的读数
            // （真机 logcat 里 10 秒只有一条 one=56，之后 sys 一直 56，用户看到的就是"数据不动/不准"）。
            // 现在按"这拍 /proc/stat 到底读没读到"决定要不要走 core_ctl。
            if (!readSystemCpu()) readCoreCtl();
            // v4.1: 负载 / 频率做 EMA，2Hz 采样下不再两三个百分点地来回跳
            if (cpuLoad >= 0) { emaCpuLoad = emaCpuLoad < 0 ? cpuLoad : emaCpuLoad + (cpuLoad - emaCpuLoad) * 0.5f; cpuLoad = Math.round(emaCpuLoad); }
            else emaCpuLoad = -1;
            // v4.7: 系数 0.5 → 0.3。core_ctl 单拍噪声大（见 readCoreCtl 注释），已经做了三拍中位，
            // 这里再收一点，避免残留尖峰一路顶到显示值上。
            if (sysCpuLoad >= 0) { emaSysCpu = emaSysCpu < 0 ? sysCpuLoad : emaSysCpu + (sysCpuLoad - emaSysCpu) * 0.3f; sysCpuLoad = Math.round(emaSysCpu); }
            else emaSysCpu = -1;
            readProcMem();
            readCpuClocks();
            if (cpuClock >= 0) { emaCpuClock = emaCpuClock < 0 ? cpuClock : emaCpuClock + (cpuClock - emaCpuClock) * 0.4f; cpuClock = Math.round(emaCpuClock); }
            else emaCpuClock = -1;
            // v3.2: 温度优先级排序
            cpuTemp = MetricSources.readCpuTemp();
        }

        /** 整机 CPU 负载 + 每核负载：/proc/stat 差分；进程口径读不到时也能给出可用值 */
        private boolean readSystemCpu() {
            boolean ok = false;
            BufferedReader r = null;
            try {
                r = new BufferedReader(new FileReader("/proc/stat"));
                String line;
                while ((line = r.readLine()) != null) {
                    if (!line.startsWith("cpu")) break;
                    String[] p = line.trim().split("\\s+");
                    if (p.length < 5) continue;
                    long total = 0, idle = 0;
                    try {
                        for (int k = 1; k < p.length; k++) {
                            long v = Long.parseLong(p[k]);
                            total += v;
                            if (k == 4 || k == 5) idle += v; // idle + iowait
                        }
                    } catch (NumberFormatException e) { continue; }
                    if (p[0].equals("cpu")) {
                        ok = true;
                        coreLoadValid = true;
                        if (prevSysTotal >= 0 && total > prevSysTotal) {
                            long dt = total - prevSysTotal, di = idle - prevSysIdle;
                            sysCpuLoad = (int) Math.max(0, Math.min(100, (dt - di) * 100 / dt));
                        }
                        prevSysTotal = total;
                        prevSysIdle = idle;
                    } else if (p[0].length() > 3) {
                        int idx;
                        try { idx = Integer.parseInt(p[0].substring(3)); } catch (NumberFormatException e) { continue; }
                        if (idx < 0 || idx >= coreLoad.length) continue;
                        if (prevCoreTotal[idx] > 0 && total > prevCoreTotal[idx]) {
                            long dt = total - prevCoreTotal[idx], di = idle - prevCoreIdle[idx];
                            coreLoad[idx] = (int) Math.max(0, Math.min(100, (dt - di) * 100 / dt));
                        }
                        prevCoreTotal[idx] = total;
                        prevCoreIdle[idx] = idle;
                    }
                }
            } catch (Exception e) {
                /* /proc/stat 被限制时留空，不编造 */
            } finally {
                if (r != null) try { r.close(); } catch (Exception ignored) { }
            }
            return ok;
        }

        // v4.4: Android 10+ 起 /proc/stat 对普通应用关闭（实测 iQOO Neo9 报 Permission denied），
        // 改读高通 core_ctl 的 global_state——逐核 Busy% 由内核自己统计，不是我们换算出来的。
        // paused / offline 的核不参与平均：这台机器常态有 3~4 个核被下线，算进去会把整机负载
        // 静默拉低一半（实测全 8 核均值 18.5%，只算在线核 37%）。
        // v4.7: core_ctl 的 Busy% 是内核按 tick 窗口算的瞬时值。真机连拍实测同一个核在
        // 10% 和 100% 之间跳（5 次采样逐核 Busy%：13/30/84/28/40 → 53/63/72/0/56 → 25/17/50/41/64/58），
        // 单拍当整机负载用会被一个尖峰拉起十几到几十个点：HUD 曾显示 77%，同时刻 5 拍在线核均值
        // 只有 32.5 / 40.7 / 42.5 / 39.7 / 38.5。所以这里连采 3 拍、逐核取中位再平均，
        // 压掉单拍尖峰；仍然只统计在线且未被 pause 的核。
        private void readCoreCtl() {
            final int N = 3;
            int[][] hist = new int[N][coreCount];
            for (int i = 0; i < N; i++) java.util.Arrays.fill(hist[i], -1);
            int ok = 0;
            for (int s = 0; s < N; s++) {
                if (parseCoreCtlOnce(hist[s])) ok++;
            }
            if (ok == 0) return;
            int sum = 0, counted = 0;
            boolean any = false;
            for (int i = 0; i < coreCount; i++) {
                int best = median3(hist[0][i], hist[1][i], hist[2][i]);
                if (best < 0) continue;
                // hist 里存的是「在线核的 Busy%」，被 pause/offline 的核写 -2
                if (best == -2) { coreLoad[i] = 0; continue; }
                coreLoad[i] = best;
                sum += best;
                counted++;
                any = true;
            }
            // v4.7: 内核是边写边让我们读的，读到的可能是一次撕裂快照（少了几个核）。
            // 缺核时 sum/counted 会由剩下一两个大核决定，读数直接冲到 60~80。
            // 要求至少覆盖三分之一在线核才采信这一拍，否则整拍丢弃、沿用上一次的值。
            int need = Math.max(2, coreCount / 3);
            if (!any || counted < need) return;
            coreLoadValid = true;
            if (counted > 0) {
                // v4.7: core_ctl 的波动是「秒级」的，毫秒级连采三拍压不住。真机手动 6 拍 × 0.5s 采样的
                // 在线核均值是 31.2 / 51.7 / 28.2 / 46.5 / 35.7 / 53.3（中位 41），而 HUD 三连采后仍报 59%。
                // 所以再加一层跨采样周期的 5 拍环形中位，让显示值与「按 3 秒窗口人工读数」对齐。
                int one = Math.max(0, Math.min(100, sum / counted));
                coreHist[coreHistPos] = one;
                coreHistPos = (coreHistPos + 1) % coreHist.length;
                if (coreHistN < coreHist.length) coreHistN++;
                int[] cp = new int[coreHistN];
                System.arraycopy(coreHist, 0, cp, 0, coreHistN);
                java.util.Arrays.sort(cp);
                sysCpuLoad = cp[coreHistN / 2];
            }
        }

        /** 三值中位，忽略 -1（该拍没读到这个核） */
        private static int median3(int a, int b, int c) {
            int n = 0;
            int[] v = new int[3];
            if (a != -1) v[n++] = a;
            if (b != -1) v[n++] = b;
            if (c != -1) v[n++] = c;
            if (n == 0) return -1;
            // 只有一拍读到这个核时不采信：那多半是撕裂快照里剩下的核，值不可信
            if (n == 1) return -1;
            if (n == 2) return Math.min(v[0], v[1]);   // 只有两拍：取小，不往高报
            int x = v[0], y = v[1], z = v[2];
            return Math.max(Math.min(x, y), Math.min(Math.max(x, y), z));
        }

        /**
         * 读一拍 core_ctl，把逐核写入 out：在线核为 Busy%，被 pause/offline 的核写 -2，
         * 这一拍没出现的核留 -1。
         */
        private boolean parseCoreCtlOnce(int[] out) {
            String text = readAllText("/sys/devices/system/cpu/cpu0/core_ctl/global_state");
            if (text == null) return false;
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
                boolean idleCore = pOff.matcher(b).find() || pPause.matcher(b).find();
                if (idleCore) { out[idx] = -2; any = true; continue; }
                java.util.regex.Matcher mb = pBusy.matcher(b);
                if (!mb.find()) continue;
                int busy;
                try { busy = Integer.parseInt(mb.group(1)); } catch (Exception e) { continue; }
                out[idx] = Math.max(0, Math.min(100, busy));
                any = true;
            }
            return any;
        }

        /** 目标进程常驻内存（statm 的 resident 页数），没有目标 pid 就不显示 */
        private void readProcMem() {
            if (sTargetPid <= 0) { procMemMb = -1; return; }
            try {
                String s = readFirstLine("/proc/" + sTargetPid + "/statm");
                if (s == null) { procMemMb = -1; return; }
                String[] p = s.trim().split("\\s+");
                if (p.length < 2) { procMemMb = -1; return; }
                long pages = Long.parseLong(p[1]);
                int pageSize = 4096;
                try { pageSize = (int) android.system.Os.sysconf(android.system.OsConstants._SC_PAGESIZE); } catch (Throwable ignored) { }
                procMemMb = pages * pageSize / 1048576f;
            } catch (Exception e) {
                procMemMb = -1;
            }
        }

        // v4.0: CPU 负载改进程口径——/proc/<pid>/stat 的 utime+stime 对墙钟差值，
        // 默认自身进程，setTargetPid() 可指定游戏子进程；多线程进程占比截断到 0-100 显示。
        private void readCpuLoad() {
            // 口径顺序对齐生态（Ludashi/GameNative）：系统负载 > 全核频率比（整机近似）> 进程占用。
            // 进程占用必须按核心数归一，否则多线程进程单核打满就会显示 100%，被读成整机满载。
            cpuScope = 0;
            // 进程占用先算并存进 procLoad（独立字段），它不会再顶掉 cpuLoad；sysCpuLoad 可读时两者并列展示
            if (readProcessCpuLoad()) { cpuScope = 2; cpuLoad = Math.round(procLoad); return; }
            if (maxClockReady) {
                int sum = 0, counted = 0;
                for (int i = 0; i < coreCount; i++) {
                    if (coreClock[i] > 0 && maxCoreClock[i] > 0) {
                        sum += (int)(100 * coreClock[i] / maxCoreClock[i]);
                        counted++;
                    }
                }
                if (counted > 0) {
                    cpuLoad = Math.min(100, sum / counted);
                    cpuScope = 1;
                    return;
                }
            }
            cpuLoad = -1;
        }

        /** v4.0: 切换监控目标 pid 时重置采样基线 */
        void resetSamplingBaseline() {
            prevProcCpuTicks = -1;
            prevProcWallMs = 0;
            lastDiskRead = -1;
            lastDiskWrite = -1;
            lastDiskTime = 0;
            emaGpuLoad = emaGpuClock = emaCpuLoad = emaSysCpu = emaCpuClock = -1;
            emaBatPower = emaNetDown = emaNetUp = emaDiskR = emaDiskW = -1;
            batPowerRingIdx = 0;
            batPowerRingCount = 0;
        }

        private boolean readProcessCpuLoad() {
            try {
                int pid = sTargetPid > 0 ? sTargetPid : android.os.Process.myPid();
                String line = readFirstLine("/proc/" + pid + "/stat");
                if (line == null) return false;
                int rp = line.lastIndexOf(')');
                if (rp < 0) return false;
                String[] f = line.substring(rp + 2).trim().split("\\s+");
                if (f.length < 13) return false;
                long ticks = Long.parseLong(f[11]) + Long.parseLong(f[12]); // utime+stime（USER_HZ=100）
                long nowMs = System.currentTimeMillis();
                if (prevProcCpuTicks >= 0 && ticks >= prevProcCpuTicks && nowMs > prevProcWallMs) {
                    // 1 tick = 10ms：占比% = dTicks*10 / dMs * 100 = dTicks*1000 / dMs
                    // 再除核心数：口径从「占单核」换成「占整机」，和系统负载/MangoHud 对齐
                    int nc = Math.max(1, coreCount);
                    double pct = (ticks - prevProcCpuTicks) * 1000.0 / (nowMs - prevProcWallMs) / nc;
                    procLoad = (int) Math.max(0, Math.min(100, Math.round(pct)));
                    prevProcCpuTicks = ticks;
                    prevProcWallMs = nowMs;
                    return true;
                }
                prevProcCpuTicks = ticks;
                prevProcWallMs = nowMs;
            } catch (Exception e) { /* fall through */ }
            return false;
        }

        private void readCpuClocks() {
            long sum = 0;
            int counted = 0;
            for (int i = 0; i < coreCount; i++) {
                long freq = readLong("/sys/devices/system/cpu/cpu" + i + "/cpufreq/scaling_cur_freq");
                if (freq > 0) {
                    int mhz = (int)(freq / 1000);
                    coreClock[i] = mhz;
                    sum += mhz;
                    counted++;
                } else {
                    coreClock[i] = -1;
                }
            }
            cpuClock = counted > 0 ? (int)(sum / counted) : -1;
        }

        private void readRam() {
            try {
                android.app.ActivityManager.MemoryInfo mi = new android.app.ActivityManager.MemoryInfo();
                android.app.ActivityManager am = (android.app.ActivityManager) context.getSystemService(Context.ACTIVITY_SERVICE);
                am.getMemoryInfo(mi);
                long used = mi.totalMem - mi.availMem;
                ramGib = used / 1_073_741_824f;
                ramTotalGib = mi.totalMem / 1_073_741_824f;
                ramPercent = mi.totalMem > 0 ? (int)(100 * used / mi.totalMem) : 0;
            } catch (Exception e) { ramGib = 0; ramPercent = 0; }
            try {
                BufferedReader br = new BufferedReader(new FileReader("/proc/meminfo"));
                String line;
                while ((line = br.readLine()) != null) {
                    if (line.startsWith("SwapTotal:")) {
                        long total = parseKb(line);
                        line = br.readLine();
                        if (line != null && line.startsWith("SwapFree:")) {
                            long free = parseKb(line);
                            swapGib = (total - free) / 1_048_576f;
                        }
                        break;
                    }
                }
                br.close();
            } catch (Exception e) { swapGib = -1; }
        }

        private long parseKb(String line) {
            String[] parts = line.trim().split("\\s+");
            return parts.length >= 2 ? Long.parseLong(parts[1]) : 0;
        }

        // v3.6: 功耗三级回退（参考 Xnick417x/WinNative FrameRating）
        // 1. BatteryManager 官方 API  2. /sys/class/power_supply/battery/current_now  3. /sys/class/power_supply/bms/current_now
        /** 功耗：power_now（µW）优先，其次电流×电压；算出来不在 0.1-30W 的直接丢弃 */
        private float readBatteryPowerW(int voltageMilliV) {
            String[] powerPaths = {
                "/sys/class/power_supply/battery/power_now",
                "/sys/class/power_supply/bms/power_now",
                "/sys/class/power_supply/main/power_now"
            };
            for (String p : powerPaths) {
                long raw = readLong(p);
                if (raw > 0) {
                    float w = raw / 1_000_000f;
                    if (w >= 0.005f && w <= 30f) return w;
                }
            }
            long currentRaw = 0;
            try {
                BatteryManager bm = (BatteryManager) context.getSystemService(Context.BATTERY_SERVICE);
                if (bm != null) currentRaw = bm.getLongProperty(BatteryManager.BATTERY_PROPERTY_CURRENT_NOW);
            } catch (Exception e) { /* fall through */ }
            if (currentRaw == 0 || currentRaw == Long.MIN_VALUE) currentRaw = readLong("/sys/class/power_supply/battery/current_now");
            if (currentRaw == 0 || currentRaw == Long.MIN_VALUE) currentRaw = readLong("/sys/class/power_supply/bms/current_now");
            if (currentRaw == 0 || currentRaw == Long.MIN_VALUE) return -1f;
            if (voltageMilliV <= 0) return -1f;
            // v4.1: 统一按 µA 解（Android API 契约；本机实测 CURRENT_NOW 为 -87000..+9000 µA）。
            // 旧版把同一个读数按 µA 和 mA 各算一遍、落进 0.1-30W 就收：满电涓流 6000µA 按 µA 只有 0.027W
            // 掉到阈值下，又被 mA 分支解成 6A×4.45V=26.7W，读数就在 0.2W 和 26.7W 之间来回跳。
            float watts = Math.abs(currentRaw) / 1_000_000f * (voltageMilliV / 1000f);
            if (watts < 0.005f || watts > 30f) return -1f;
            return watts;
        }

        /** 电池容量（Wh）：charge_full（µAh）或 energy_full（µWh），都没有就返回 -1 */
        private float batteryCapacityWh(int voltageMilliV) {
            String[] chargePaths = {
                "/sys/class/power_supply/battery/charge_full",
                "/sys/class/power_supply/bms/charge_full"
            };
            for (String p : chargePaths) {
                long uah = readLong(p);
                if (uah > 0 && voltageMilliV > 0) {
                    float wh = (uah / 1_000_000f) * (voltageMilliV / 1000f);
                    if (wh > 1f && wh < 200f) return wh;
                }
            }
            String[] energyPaths = {
                "/sys/class/power_supply/battery/energy_full",
                "/sys/class/power_supply/bms/energy_full"
            };
            for (String p : energyPaths) {
                long uwh = readLong(p);
                if (uwh > 0) {
                    float wh = uwh / 1_000_000f;
                    if (wh > 1f && wh < 200f) return wh;
                }
            }
            return -1f;
        }

        private void readBattery() {
            try {
                IntentFilter f = new IntentFilter(Intent.ACTION_BATTERY_CHANGED);
                Intent battery = context.registerReceiver(null, f);
                if (battery != null) {
                    int level = battery.getIntExtra(BatteryManager.EXTRA_LEVEL, -1);
                    int scale = battery.getIntExtra(BatteryManager.EXTRA_SCALE, -1);
                    batPercent = scale > 0 ? (int)(100 * level / scale) : 0;
                    batTemp = battery.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, -1);
                    if (batTemp > 100) batTemp = batTemp / 10;
                    int voltage = battery.getIntExtra(BatteryManager.EXTRA_VOLTAGE, -1);
                    int status = battery.getIntExtra(BatteryManager.EXTRA_STATUS, -1);
                    charging = status == BatteryManager.BATTERY_STATUS_CHARGING
                            || status == BatteryManager.BATTERY_STATUS_FULL;
                    updateBatPower(readBatteryPowerW(voltage));
                    updateBatRate(batPercent);
                    // 剩余时间改由放电速率推：CURRENT_NOW 换算的功率在部分机型只是估算值，
                    // 拿它算续航会把误差放大。采样窗口不足时留空，不填假设值。
                    if (!charging && batRatePctH > 0.2f && batPercent > 0) {
                        int estMin = (int)(batPercent / batRatePctH * 60f);
                        batTimeMin = (estMin > 0 && estMin < 24 * 60) ? estMin : -1;
                    } else {
                        batTimeMin = -1;
                    }
                }
            } catch (Exception e) { /* ignore */ }
        }

        /**
         * 放电速率：每 30s 记一次电量，用最老样本和当前值算 %/h。
         * 至少跨 2 分钟、且电量确实变过才出值——整数百分比在短窗口下会把噪声放大成几十个百分点。
         * 充电时返回负值（充入速率），同样有意义。
         */
        private void updateBatRate(int pct) {
            if (pct <= 0) { batRatePctH = -1; return; }
            // 充电中不采样：满电后环形里还压着 99% 的旧样本，会一直算出假充电速率（曾出现 100% 显示 +1.0%/h）
            if (charging) {
                if (!rateCharging) { rateCharging = true; batHistCount = 0; emaBatRate = -1; batHistLastMs = 0; }
                batRatePctH = -1;
                return;
            }
            if (rateCharging) {
                // 刚拔掉电源：旧样本方向反了，清空重记
                rateCharging = false;
                batHistCount = 0;
                emaBatRate = -1;
                batHistLastMs = 0;
                batRatePctH = -1;
            }
            long now = SystemClock.uptimeMillis();
            if (batHistCount == 0 || now - batHistLastMs >= 30000) {
                batHistMs[batHistIdx] = now;
                batHistPct[batHistIdx] = pct;
                batHistIdx = (batHistIdx + 1) % batHistMs.length;
                if (batHistCount < batHistMs.length) batHistCount++;
                batHistLastMs = now;
            }
            if (batHistCount < 2) { batRatePctH = -1; return; }
            int oldest = (batHistIdx - batHistCount + batHistMs.length) % batHistMs.length;
            long dt = now - batHistMs[oldest];
            int drop = batHistPct[oldest] - pct;
            if (dt < 120000 || drop == 0) { batRatePctH = -1; return; }
            float rate = drop * 3600000f / dt;
            // 充放电切换会让旧样本反向，阶跃幅度大会被 EMA 拖住，这里先重置
            if (emaBatRate < 0 || Math.abs(rate - emaBatRate) > 30f) emaBatRate = rate;
            else emaBatRate = emaBatRate * 0.7f + rate * 0.3f;
            batRatePctH = emaBatRate;
        }

        /** v4.1: 功耗先 5 点中值滤波去掉单次毛刺，再 0.65/0.35 EMA；充放电状态切换或读不到时重新起算 */
        private void updateBatPower(float raw) {
            if (charging != prevCharging) {
                prevCharging = charging;
                emaBatPower = -1;
                batPowerRingIdx = 0;
                batPowerRingCount = 0;
                batPowerMissingAt = 0;
            }
            if (raw < 0) {
                // 本机 CURRENT_NOW 会周期性返回 0（实测 15s 内 7 次）：单次没读到就清空读数会让「功耗」行不停闪。
                // 保持上一次的值，连续 6s 都读不到才判不可用。
                long now = SystemClock.uptimeMillis();
                if (batPower >= 0) {
                    if (batPowerMissingAt == 0) batPowerMissingAt = now;
                    else if (now - batPowerMissingAt > 6000) {
                        batPower = -1;
                        emaBatPower = -1;
                        batPowerRingIdx = 0;
                        batPowerRingCount = 0;
                        batPowerMissingAt = 0;
                    }
                } else {
                    batPowerMissingAt = 0;
                    emaBatPower = -1;
                    batPowerRingIdx = 0;
                    batPowerRingCount = 0;
                }
                return;
            }
            batPowerMissingAt = 0;
            batPowerRing[batPowerRingIdx] = raw;
            batPowerRingIdx = (batPowerRingIdx + 1) % batPowerRing.length;
            if (batPowerRingCount < batPowerRing.length) batPowerRingCount++;
            System.arraycopy(batPowerRing, 0, batPowerSort, 0, batPowerRingCount);
            Arrays.sort(batPowerSort, 0, batPowerRingCount);
            float med = batPowerSort[batPowerRingCount / 2];
            emaBatPower = emaBatPower < 0 ? med : emaBatPower * 0.65f + med * 0.35f;
            batPower = emaBatPower;
        }

        // v3.6: 热节流状态（PowerManager API 29+）
        private void readThermal() {
            if (android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.Q) {
                thermalStatus = 0;
                return;
            }
            try {
                android.os.PowerManager pm = (android.os.PowerManager) context.getSystemService(Context.POWER_SERVICE);
                int status = pm != null ? pm.getCurrentThermalStatus() : 0;
                thermalStatus = Math.max(0, Math.min(status, THERMAL_LABELS.length - 1));
            } catch (Exception e) { thermalStatus = 0; }
        }

        // v4.0: 磁盘 I/O 改按目标进程读取（/proc/<pid>/io，setTargetPid 指定游戏进程）。
        // 未指定 pid 时显示 N/A，不再读宿主进程 /proc/self/io 冒充游戏数据。
        private void readDiskIO() {
            if (sTargetPid <= 0) {
                diskReadKBs = -1;
                diskWriteKBs = -1;
                lastDiskRead = -1;
                lastDiskWrite = -1;
                lastDiskTime = 0;
                return;
            }
            try {
                BufferedReader br = new BufferedReader(new FileReader("/proc/" + sTargetPid + "/io"));
                long readBytes = -1, writeBytes = -1;
                String line;
                while ((line = br.readLine()) != null) {
                    if (line.startsWith("read_bytes:")) {
                        readBytes = Long.parseLong(line.split(":")[1].trim());
                    } else if (line.startsWith("write_bytes:")) {
                        writeBytes = Long.parseLong(line.split(":")[1].trim());
                    }
                }
                br.close();
                long now = System.currentTimeMillis();
                if (lastDiskTime > 0 && readBytes >= 0 && writeBytes >= 0) {
                    long dt = now - lastDiskTime;
                    if (dt > 0) {
                        float dr = (readBytes - lastDiskRead) / 1024f / (dt / 1000f);
                        float dw = (writeBytes - lastDiskWrite) / 1024f / (dt / 1000f);
                        if (dr < 0) dr = 0;
                        if (dw < 0) dw = 0;
                        emaDiskR = emaDiskR < 0 ? dr : emaDiskR + (dr - emaDiskR) * 0.4f;
                        emaDiskW = emaDiskW < 0 ? dw : emaDiskW + (dw - emaDiskW) * 0.4f;
                        diskReadKBs = emaDiskR;
                        diskWriteKBs = emaDiskW;
                    }
                }
                lastDiskRead = readBytes;
                lastDiskWrite = writeBytes;
                lastDiskTime = now;
            } catch (Exception e) { diskReadKBs = -1; diskWriteKBs = -1; }
        }

        private void readNetwork() {
            try {
                long rx = android.net.TrafficStats.getTotalRxBytes();
                long tx = android.net.TrafficStats.getTotalTxBytes();
                long now = System.currentTimeMillis();
                if (lastNetTime > 0) {
                    long dt = now - lastNetTime;
                    if (dt > 0) {
                        float dn = Math.max(0f, (rx - lastNetRx) / 1024f / (dt / 1000f));
                        float up = Math.max(0f, (tx - lastNetTx) / 1024f / (dt / 1000f));
                        emaNetDown = emaNetDown < 0 ? dn : emaNetDown + (dn - emaNetDown) * 0.4f;
                        emaNetUp = emaNetUp < 0 ? up : emaNetUp + (up - emaNetUp) * 0.4f;
                        netDownKB = emaNetDown;
                        netUpKB = emaNetUp;
                        netValid = true;
                    }
                }
                lastNetRx = rx;
                lastNetTx = tx;
                lastNetTime = now;
            } catch (Exception e) { netValid = false; }
        }

        private void readExeName() {
            try {
                File procDir = new File("/proc");
                File[] procs = procDir.listFiles(new FileFilter() {
                    @Override public boolean accept(File f) {
                        return f.isDirectory() && f.getName().matches("\\d+");
                    }
                });
                if (procs == null) return;
                String found = "";
                for (File p : procs) {
                    try {
                        String cmdline = readFirstLine(p.getAbsolutePath() + "/cmdline");
                        if (cmdline == null) continue;
                        cmdline = cmdline.replace('\0', ' ').trim();
                        if (cmdline.contains("wine") || cmdline.contains("box64") || cmdline.contains("box86")) {
                            int exeIdx = cmdline.toLowerCase().indexOf(".exe");
                            if (exeIdx > 0) {
                                int start = cmdline.lastIndexOf(' ', exeIdx) + 1;
                                int end = exeIdx + 4;
                                if (start < end) {
                                    found = cmdline.substring(start, end);
                                    break;
                                }
                            }
                        }
                    } catch (Exception e) { /* skip */ }
                }
                if (!found.isEmpty()) exeName = found;
            } catch (Exception e) { /* ignore */ }
        }

        // ==================== 诊断报告 ====================
        String buildDiagnosticsReport(Context ctx) {
            StringBuilder r = new StringBuilder(4096);
            String nl = "\n";
            r.append("=== WinlatorHUD v3.2 诊断报告 ===").append(nl);
            r.append("生成时间: ").append(new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(new Date())).append(nl);
            r.append("设备型号: ").append(Build.MODEL).append(" (").append(Build.MANUFACTURER).append(")").append(nl);
            r.append("Android版本: ").append(Build.VERSION.RELEASE).append(" (SDK ").append(Build.VERSION.SDK_INT).append(")").append(nl);
            r.append("CPU核心数: ").append(coreCount).append(nl);
            r.append("屏幕刷新率: ").append(refreshRate > 0 ? ((int)refreshRate + " Hz") : "未知").append(nl);
            r.append(nl);

            r.append("--- GPU 探测 ---").append(nl);
            r.append("GPU使用率节点(已探测):").append(nl);
            for (String p : MetricSources.gpuLoadPaths()) {
                String val = readFirstLine(p);
                r.append("  ").append(p).append(" = ").append(val != null ? val.trim() : "空/不可读").append(nl);
            }
            if (MetricSources.gpuLoadPaths().isEmpty()) r.append("  未发现任何可读节点").append(nl);
            r.append("Mali gpuinfo: ").append(MetricSources.maliInfoFile())
             .append(" / 差分").append(MetricSources.maliInfoReady() ? "已就绪" : "未就绪(首次采样)").append(nl);
            r.append("当前GPU使用率: ").append(gpuLoad >= 0 ? gpuLoad + "%" : "读取失败(-1)").append(nl);
            r.append("当前GPU频率: ").append(gpuClock >= 0 ? gpuClock + " MHz" : "读取失败(-1)").append(nl);
            r.append("当前GPU温度: ").append(gpuTemp >= 0 ? gpuTemp + "°C" : "读取失败(-1)").append(nl);
            r.append("当前VRAM: ").append(vramGib >= 0 ? fmt1(vramGib) + " GiB" : "读取失败(-1)").append(nl);
            r.append(nl);

            r.append("--- CPU 探测 ---").append(nl);
            String statPath = sTargetPid > 0 ? "/proc/" + sTargetPid + "/stat" : "/proc/self/stat";
            File procStat = new File(statPath);
            r.append(statPath).append(": ").append(procStat.exists() ? (procStat.canRead() ? "存在且可读" : "存在但不可读") : "不存在").append(nl);
            r.append("CPU使用率方式: ").append(prevProcCpuTicks >= 0 ? "进程口径(/proc/pid/stat utime+stime差分)" : (maxClockReady ? "频率归一化回退" : "未就绪")).append(nl);
            r.append("当前CPU使用率: ").append(cpuLoad >= 0 ? cpuLoad + "%" : "读取失败(-1)").append(nl);
            r.append("当前CPU温度: ").append(cpuTemp >= 0 ? cpuTemp + "°C" : "读取失败(-1)").append(nl);
            r.append("各核心频率:").append(nl);
            for (int i = 0; i < coreCount; i++) {
                r.append("  cpu").append(i).append(": ")
                 .append(coreClock[i] > 0 ? coreClock[i] + " MHz" : "读取失败")
                 .append(" (max: ").append(maxCoreClock[i] > 0 ? maxCoreClock[i] + " MHz" : "未知").append(")").append(nl);
            }
            r.append(nl);

            r.append("--- 温度探测 ---").append(nl);
            try {
                List<String[]> list = MetricSources.zones();
                if (list.isEmpty()) r.append("  两个 thermal 根都没枚举到温区").append(nl);
                for (String[] z : list) {
                    int temp = (int) readLong(z[1]);
                    r.append("  ").append(z[0]).append(" = ").append(temp).append(" raw -> ")
                     .append(MetricSources.scaleTempDesc(temp)).append(nl);
                }
                r.append("  CPU温区优先序列: ").append(MetricSources.cpuTempPaths()).append(nl);
                r.append("  GPU温区优先序列: ").append(MetricSources.gpuTempPaths()).append(nl);
            } catch (Exception e) { r.append("  无法枚举thermal_zone").append(nl); }
            r.append(nl);

            r.append("--- 电池 ---").append(nl);
            r.append("电量: ").append(batPercent).append("%").append(nl);
            r.append("温度: ").append(batTemp >= 0 ? batTemp + "°C" : "读取失败").append(nl);
            r.append("功率: ").append(batPower >= 0 ? fmtPower(batPower) + " " : "读取失败").append(nl);
            r.append("剩余时间: ").append(batTimeMin >= 0 ? fmtTime((int)batTimeMin) : "估算中或充电中").append(nl);
            r.append(nl);

            r.append("--- 内存 ---").append(nl);
            r.append("已用: ").append(fmt1(ramGib)).append(" GiB (").append(ramPercent).append("%)").append(nl);
            r.append("Swap: ").append(swapGib >= 0 ? fmt1(swapGib) + " GiB" : "读取失败").append(nl);
            r.append(nl);

            r.append("--- 网络 ---").append(nl);
            r.append("状态: ").append(netValid ? "正常" : "未就绪或无流量").append(nl);
            if (netValid) {
                r.append("下载: ").append(fmt1(netDownKB)).append(" KB/s").append(nl);
                r.append("上传: ").append(fmt1(netUpKB)).append(" KB/s").append(nl);
            }
            r.append(nl);

            r.append("--- 进程 ---").append(nl);
            r.append("EXE名称: ").append(exeName.isEmpty() ? "未检测到wine/box64进程" : exeName).append(nl);
            r.append("引擎信息: ").append(sEngine.isEmpty() ? "未设置(setGameInfo)" : sEngine).append(nl);
            r.append("Wine版本: ").append(sWineVersion.isEmpty() ? "未设置" : sWineVersion).append(nl);
            r.append("DX版本: ").append(sDxVersion.isEmpty() ? "未设置(setDxVersion)" : sDxVersion).append(nl);
            r.append(nl);

            r.append("--- 帧生成 ---").append(nl);
            float extFps = sTracker != null ? sTracker.getExternalFps() : sPresentedFps;
            r.append("presentedFps: ").append(extFps > 0 ? extFps + " (帧生成模式)" : "未设置(禁用)").append(nl);
            r.append("HUD线程: ").append(isRunning() ? "运行中" : "未运行").append(nl);
            r.append(nl);

            r.append("=== 报告结束 ===").append(nl);
            return r.toString();
        }

        private static String readFirstLine(String path) {
            try {
                BufferedReader br = new BufferedReader(new FileReader(path), 256);
                String line = br.readLine();
                br.close();
                return line;
            } catch (Exception e) { return null; }
        }

        /** 整文件读成字符串；core_ctl/global_state 这类多行状态节点要用 */
        private static String readAllText(String path) {
            BufferedReader br = null;
            try {
                br = new BufferedReader(new FileReader(path), 2048);
                StringBuilder sb = new StringBuilder(1024);
                String line;
                while ((line = br.readLine()) != null) {
                    sb.append(line).append('\n');
                    if (sb.length() > 65536) break; // 防御：异常节点不要无限读
                }
                return sb.length() == 0 ? null : sb.toString();
            } catch (Exception e) {
                return null;
            } finally {
                if (br != null) try { br.close(); } catch (Exception ignored) { }
            }
        }

        private static long readLong(String path) {
            try {
                String line = readFirstLine(path);
                if (line != null) return Long.parseLong(line.trim());
            } catch (Exception e) { /* ignore */ }
            return -1;
        }
    }

    // ==================== v3.3 性能记录会话 ====================

    /**
     * 性能记录会话。在 IO 线程采样，存储 17 项指标的时间序列，
     * 支持导出为 CSV（Excel/Origin 可直接打开）或 JSON。
     * 每个数据点用 float[] 存储，timestamp 存在 [0]，毫秒精度。
     */
    private static final class RecordingSession {
        private static final int COL_COUNT = 21;
        private static final String[] COLUMNS = {
            "timestamp_ms", "fps", "frame_time_ms", "avg_fps",
            "low_1pct", "low_01pct", "presented_fps",
            "gpu_load", "gpu_temp", "gpu_clock_mhz",
            "cpu_load", "cpu_temp", "cpu_clock_mhz",
            "ram_percent", "ram_gib", "bat_percent", "bat_power_w",
            "thermal_status", "disk_read_kbs", "disk_write_kbs",
            "session_elapsed_s"
        };

        private final List<float[]> points = new ArrayList<>(1024);
        private volatile boolean active = true;
        private final long startTimeMs = SystemClock.uptimeMillis();
        private long endTimeMs = 0;

        boolean isActive() { return active; }
        void stop() { active = false; endTimeMs = SystemClock.uptimeMillis(); }
        int getPointCount() { return points.size(); }

        long getDurationMs() {
            long end = endTimeMs > 0 ? endTimeMs : SystemClock.uptimeMillis();
            return end - startTimeMs;
        }

        /** 从当前帧追踪器和系统指标采集一个数据点（帧率列统一取自追踪器单源） */
        void addPoint(FrameTracker tracker, SystemMetrics metrics) {
            if (!active || tracker == null || metrics == null) return;
            float[] p = new float[COL_COUNT];
            long now = SystemClock.uptimeMillis();
            p[0] = (float)(now - startTimeMs); // 相对时间戳（毫秒）
            p[1] = (float) tracker.fps;
            p[2] = (float) tracker.frameTime;
            p[3] = (float) tracker.avgFps;
            p[4] = (float) tracker.low1;
            p[5] = (float) tracker.low01;
            p[6] = tracker.getExternalFps();
            p[7] = metrics.gpuLoad;
            p[8] = metrics.gpuTemp;
            p[9] = metrics.gpuClock;
            p[10] = metrics.cpuLoad;
            p[11] = metrics.cpuTemp;
            p[12] = metrics.cpuClock;
            p[13] = metrics.ramPercent;
            p[14] = metrics.ramGib;
            p[15] = metrics.batPercent;
            p[16] = metrics.batPower;
            p[17] = metrics.thermalStatus;       // v3.7: 热节流状态
            p[18] = metrics.diskReadKBs;         // v3.7: 磁盘读速率
            p[19] = metrics.diskWriteKBs;        // v3.7: 磁盘写速率
            p[20] = (float)((now - startTimeMs) / 1000.0); // 会话经过秒数
            points.add(p);
        }

        /** 导出为 CSV，第一行为列名 */
        boolean exportCSV(File file) {
            if (points.isEmpty()) return false;
            try {
                FileWriter w = new FileWriter(file);
                // 表头
                StringBuilder sb = new StringBuilder(256);
                for (int i = 0; i < COL_COUNT; i++) {
                    if (i > 0) sb.append(',');
                    sb.append(COLUMNS[i]);
                }
                sb.append('\n');
                w.write(sb.toString());
                // 数据行
                for (float[] p : points) {
                    sb.setLength(0);
                    for (int i = 0; i < COL_COUNT; i++) {
                        if (i > 0) sb.append(',');
                        float v = p[i];
                        if (v < 0) {
                            sb.append("NA"); // 不可用值标记为 NA，Excel 可识别
                        } else if (i == 0 || i == 17) {
                            sb.append((long) v); // 时间戳用整数
                        } else if (v == (long) v && v < 10000) {
                            sb.append((long) v); // 整数值不写小数
                        } else {
                            sb.append(String.format(Locale.US, "%.2f", v));
                        }
                    }
                    sb.append('\n');
                    w.write(sb.toString());
                }
                w.close();
                return true;
            } catch (Exception e) {
                return false;
            }
        }

        /** 导出为 JSON，包含元信息和数据数组 */
        boolean exportJSON(File file) {
            if (points.isEmpty()) return false;
            try {
                FileWriter w = new FileWriter(file);
                StringBuilder sb = new StringBuilder(points.size() * 128 + 512);
                sb.append("{\n");
                sb.append("  \"version\": \"3.3\",\n");
                sb.append("  \"format\": \"WinlatorHUD recording\",\n");
                sb.append("  \"start_time_ms\": ").append(startTimeMs).append(",\n");
                sb.append("  \"end_time_ms\": ").append(endTimeMs > 0 ? endTimeMs : SystemClock.uptimeMillis()).append(",\n");
                sb.append("  \"duration_ms\": ").append(getDurationMs()).append(",\n");
                sb.append("  \"point_count\": ").append(points.size()).append(",\n");
                sb.append("  \"columns\": [");
                for (int i = 0; i < COL_COUNT; i++) {
                    if (i > 0) sb.append(", ");
                    sb.append('"').append(COLUMNS[i]).append('"');
                }
                sb.append("],\n");
                sb.append("  \"data\": [\n");
                for (int pi = 0; pi < points.size(); pi++) {
                    float[] p = points.get(pi);
                    sb.append("    [");
                    for (int i = 0; i < COL_COUNT; i++) {
                        if (i > 0) sb.append(", ");
                        float v = p[i];
                        if (v < 0) {
                            sb.append("null");
                        } else if (i == 0 || i == 17) {
                            sb.append((long) v);
                        } else if (v == (long) v && v < 10000) {
                            sb.append((long) v);
                        } else {
                            sb.append(String.format(Locale.US, "%.2f", v));
                        }
                    }
                    sb.append(']');
                    if (pi < points.size() - 1) sb.append(',');
                    sb.append('\n');
                }
                sb.append("  ]\n");
                sb.append("}\n");
                w.write(sb.toString());
                w.close();
                return true;
            } catch (Exception e) {
                return false;
            }
        }
    }
}
