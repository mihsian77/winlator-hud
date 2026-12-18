package com.winlator.hud.demo;

import android.app.Activity;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewGroup.LayoutParams;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import com.winlator.hud.WinlatorHUD;

import java.io.File;
import java.util.Random;

/**
 * HUD 测试台：不接 Winlator，直接在本 Activity 里起 HUD，用来验证四种形态、皮肤、
 * 缩放、逐值开关和探测结果。帧率是模拟的，其余指标走真实读取。
 */
public class MainActivity extends Activity {

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Random random = new Random();

    private TextView status;
    private ScrollView panel;
    private Button panelFab;
    private ImageView bgImage;
    private boolean simulating;
    private boolean hudOn;
    private boolean movable;
    private boolean langEn;
    private float scale = 1.0f;
    private float opacity = 1.0f;
    private int skinIndex;
    private boolean ribbonExpanded;

    private static final String[] FORM_NAMES = {"掌机仪表", "侧栏抽屉", "模块画布", "边缘遥测带"};
    private static final int[] FORM_IDS = {
            WinlatorHUD.FORM_HANDHELD, WinlatorHUD.FORM_DRAWER,
            WinlatorHUD.FORM_CANVAS, WinlatorHUD.FORM_RIBBON
    };
    private static final String[] SKIN_NAMES = {"经典", "霓虹", "灰阶"};
    private static final int[] SKIN_IDS = {
            WinlatorHUD.SKIN_CLASSIC, WinlatorHUD.SKIN_NEON, WinlatorHUD.SKIN_MONO
    };

    private final Runnable simTick = new Runnable() {
        @Override public void run() {
            if (!simulating) return;
            WinlatorHUD.recordFrame();
            // 偶尔来一次长帧，让帧时间曲线和 1% Low 有东西可看
            long next = random.nextDouble() < 0.03 ? 42 : 15 + random.nextInt(4);
            handler.postDelayed(this, next);
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(buildUi());
        status("先点「启动 HUD」，再切形态逐张截图");
    }

    // ==================== UI ====================

    private int dp(float v) {
        return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, getResources().getDisplayMetrics());
    }

    private View buildUi() {
        FrameLayout frame = new FrameLayout(this);

        // 背景：假一条游戏实机画面，HUD 叠在上面才看得出真实观感（点「纯色/场景」可切回纯色）
        bgImage = new ImageView(this);
        bgImage.setImageResource(R.drawable.game_scene);
        bgImage.setScaleType(ImageView.ScaleType.CENTER_CROP);
        frame.addView(bgImage, new FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
        View scrim = new View(this);
        scrim.setBackgroundColor(0x33000000);
        frame.addView(scrim, new FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));

        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(0xE60B0D14);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(14), dp(12), dp(14), dp(24));
        scroll.addView(root);

        TextView title = new TextView(this);
        title.setText("HUD 测试台");
        title.setTextColor(0xFFFFFFFF);
        title.setTextSize(18);
        root.addView(title);

        status = new TextView(this);
        status.setTextColor(0xFF9FE8C0);
        status.setTextSize(12);
        status.setPadding(0, dp(6), 0, dp(10));
        root.addView(status);

        root.addView(row(
                button("启动 HUD", v -> startHud(false)),
                button("系统悬浮窗", v -> startHud(true)),
                button("释放", v -> stopHud()),
                button("移动锁定", v -> {
                    movable = !movable;
                    WinlatorHUD.setHudMovable(movable);
                    toast(movable ? "可拖动" : "已锁定位置");
                })
        ));

        root.addView(label("形态"));
        root.addView(row(
                button("掌机仪表", v -> setForm(0)),
                button("侧栏抽屉", v -> setForm(1)),
                button("模块画布", v -> setForm(2)),
                button("遥测带", v -> setForm(3))
        ));

        root.addView(label("皮肤 / 缩放 / 透明度"));
        root.addView(row(
                button("换皮肤", v -> {
                    skinIndex = (skinIndex + 1) % SKIN_IDS.length;
                    WinlatorHUD.setSkin(SKIN_IDS[skinIndex]);
                    status("皮肤：" + SKIN_NAMES[skinIndex]);
                }),
                button("缩小", v -> {
                    scale = Math.max(0.6f, Math.round((scale - 0.1f) * 10) / 10f);
                    WinlatorHUD.setHudScale(scale);
                    status("缩放：" + scale);
                }),
                button("放大", v -> {
                    scale = Math.min(1.4f, Math.round((scale + 0.1f) * 10) / 10f);
                    WinlatorHUD.setHudScale(scale);
                    status("缩放：" + scale);
                }),
                button("透明度", v -> {
                    opacity = opacity > 0.95f ? 0.7f : (opacity > 0.65f ? 0.4f : 1.0f);
                    WinlatorHUD.setHudOpacity(opacity);
                    status("背景不透明度：" + Math.round(opacity * 100) + "%");
                })
        ));

        root.addView(row(
                button("遥测带展开/收起", v -> {
                    ribbonExpanded = !ribbonExpanded;
                    WinlatorHUD.setRibbonExpanded(ribbonExpanded);
                    status("遥测带：" + (ribbonExpanded ? "展开" : "收起"));
                }),
                button("中/EN", v -> {
                    langEn = !langEn;
                    WinlatorHUD.setLanguage(langEn ? WinlatorHUD.LANG_EN : WinlatorHUD.LANG_ZH);
                    status("语言：" + (langEn ? "EN" : "中文"));
                })
        ));

        root.addView(label("逐值开关（关掉后同组应自动重排）"));
        root.addView(metricRow("帧时间", WinlatorHUD.SHOW_FRAMETIME));
        root.addView(metricRow("1% Low", WinlatorHUD.SHOW_1PC_LOW));
        root.addView(metricRow("帧时间曲线", WinlatorHUD.SHOW_GRAPH));
        root.addView(metricRow("GPU 温度", WinlatorHUD.SHOW_GPU_TEMP));
        root.addView(metricRow("GPU 频率", WinlatorHUD.SHOW_GPU_CLOCK));
        root.addView(metricRow("每核负载", WinlatorHUD.SHOW_CPU_CORES));
        root.addView(metricRow("网络", WinlatorHUD.SHOW_NETWORK));
        root.addView(metricRow("EXE 名", WinlatorHUD.SHOW_EXE_NAME));
        root.addView(metricRow("DX 版本", WinlatorHUD.SHOW_DX_VERSION));

        root.addView(label("数据核对"));
        root.addView(row(
                button("导出诊断", v -> exportDiagnostics()),
                button("导出 CSV", v -> exportCsv()),
                button("开始记录", v -> {
                    WinlatorHUD.startRecording();
                    status("开始记录采样");
                }),
                button("停止记录", v -> WinlatorHUD.stopRecording())
        ));

        root.addView(row(
                button("模拟帧率 开/关", v -> toggleSim()),
                button("纯色/场景", v -> {
                    bgImage.setVisibility(bgImage.getVisibility() == View.VISIBLE ? View.GONE : View.VISIBLE);
                    status(bgImage.getVisibility() == View.VISIBLE ? "背景：游戏场景" : "背景：纯色");
                })
        ));

        root.addView(row(button("收起面板（截图用）", v -> togglePanel(false))));

        FrameLayout.LayoutParams plp = new FrameLayout.LayoutParams(dp(330), LayoutParams.MATCH_PARENT);
        plp.gravity = Gravity.START;
        frame.addView(scroll, plp);
        panel = scroll;

        panelFab = button("面板", v -> togglePanel(true));
        FrameLayout.LayoutParams flp = new FrameLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
        flp.gravity = Gravity.BOTTOM | Gravity.END;
        flp.rightMargin = dp(8);
        flp.bottomMargin = dp(8);
        panelFab.setVisibility(View.GONE);
        frame.addView(panelFab, flp);

        return frame;
    }

    /** 收起/展开左侧控制面板：收起后整屏只剩游戏画面和 HUD */
    private void togglePanel(boolean show) {
        if (panel != null) panel.setVisibility(show ? View.VISIBLE : View.GONE);
        if (panelFab != null) panelFab.setVisibility(show ? View.GONE : View.VISIBLE);
    }

    private TextView label(String text) {
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextColor(0xFF8FA3BF);
        tv.setTextSize(12);
        tv.setPadding(0, dp(12), 0, dp(4));
        return tv;
    }

    /** 按钮按两列排布，窄面板里不再被横向裁掉半截 */
    private View row(View... children) {
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        for (int i = 0; i < children.length; i += 2) {
            LinearLayout line = new LinearLayout(this);
            line.setOrientation(LinearLayout.HORIZONTAL);
            for (int j = i; j < Math.min(i + 2, children.length); j++) {
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
                lp.rightMargin = dp(6);
                lp.bottomMargin = dp(4);
                line.addView(children[j], lp);
            }
            if (children.length - i == 1) {
                View spacer = new View(this);
                line.addView(spacer, new LinearLayout.LayoutParams(0, 1, 1f));
            }
            col.addView(line);
        }
        return col;
    }

    private View metricRow(String name, final int flag) {
        CheckBox cb = new CheckBox(this);
        cb.setText(name);
        cb.setTextColor(0xFFE6E6E6);
        cb.setTextSize(12);
        cb.setChecked(true);
        cb.setOnCheckedChangeListener((b, checked) -> {
            WinlatorHUD.setMetricVisible(flag, checked);
            status(name + (checked ? " 开" : " 关"));
        });
        return cb;
    }

    private Button button(String text, View.OnClickListener l) {
        Button b = new Button(this);
        b.setText(text);
        b.setTextSize(12);
        b.setAllCaps(false);
        b.setGravity(Gravity.CENTER);
        b.setOnClickListener(l);
        return b;
    }

    // ==================== HUD 控制 ====================

    private void startHud(boolean overlay) {
        if (WinlatorHUD.isRunning()) stopHud();
        if (overlay && !WinlatorHUD.canDrawOverlays(this)) {
            status("需要「显示在其他应用上层」权限，去设置里给测试台打开");
            try {
                startActivity(new Intent(android.provider.Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                        Uri.parse("package:" + getPackageName())));
            } catch (Exception e) {
                toast("打不开悬浮窗权限设置");
            }
            return;
        }
        // 每次启动都从锁定状态起：可移动时 HUD 会吃掉覆盖区的触摸，把下面的按钮点不到
        movable = false;
        boolean ok = overlay ? WinlatorHUD.initOverlay(this) : WinlatorHUD.init(this);
        hudOn = ok;
        WinlatorHUD.setGameInfo("DXVK", "1920x1080", "Wine 10.2");
        WinlatorHUD.setDxVersion("DX11");
        WinlatorHUD.setHudMovable(movable);
        // 起来就喂假帧：不然 HUD 挂着 0 FPS，看着像坏的
        if (ok && !simulating) {
            simulating = true;
            handler.post(simTick);
        }
        status(ok ? (overlay ? "系统悬浮窗已启动（可切到桌面看）" : "HUD 已启动（点形态按钮切换）") : "HUD 启动失败，看日志");
    }

    private void stopHud() {
        simulating = false;
        handler.removeCallbacks(simTick);
        WinlatorHUD.release();
        hudOn = false;
        status("HUD 已释放");
    }

    private void setForm(int index) {
        if (!hudOn) {
            toast("先启动 HUD");
            return;
        }
        WinlatorHUD.setFormPreset(FORM_IDS[index]);
        status("当前形态：" + FORM_NAMES[index] + "（截图这一张）");
    }

    private void toggleSim() {
        if (simulating) {
            simulating = false;
            handler.removeCallbacks(simTick);
            status("模拟已停止");
        } else {
            simulating = true;
            handler.post(simTick);
            status("模拟中：帧率随机波动，偶发长帧");
        }
    }

    private void exportDiagnostics() {
        try {
            File f = WinlatorHUD.exportDiagnostics(this);
            status("诊断已导出：\n" + (f != null ? f.getAbsolutePath() : "返回空"));
            toast("把状态栏里的文件发回来");
        } catch (Exception e) {
            status("导出失败：" + e);
        }
    }

    private void exportCsv() {
        try {
            File f = WinlatorHUD.exportRecordingCSV(this);
            status("CSV 已导出：\n" + (f != null ? f.getAbsolutePath() : "无采样点"));
        } catch (Exception e) {
            status("导出失败：" + e);
        }
    }

    private void status(String text) {
        if (status != null) status.setText(text);
    }

    private void toast(String text) {
        Toast.makeText(this, text, Toast.LENGTH_SHORT).show();
    }

    @Override
    protected void onDestroy() {
        simulating = false;
        handler.removeCallbacksAndMessages(null);
        if (hudOn) WinlatorHUD.release();
        super.onDestroy();
    }
}
