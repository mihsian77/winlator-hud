package com.winlator.hud.demo;

import android.app.Activity;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import com.winlator.hud.WinlatorHUD;

import java.util.Random;

/**
 * HUD v5 测试台：不接 Winlator，用假游戏画面和模拟帧率验证四形态、三套主题、
 * 单击切换、长按锁定/解锁、拖动、内容区锚定与静止帧保护。
 */
public class MainActivity extends Activity {

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Random random = new Random();

    private TextView status;
    private ScrollView panel;
    private Button panelFab;
    private ImageView bgImage;
    private FrameLayout rootFrame;
    private boolean simulating;
    private boolean hudOn;
    private boolean movable;

    private static final String[] FORM_NAMES = {"掌机仪表", "微光胶囊", "边缘轨", "诊断台"};
    private static final int[] FORM_IDS = {
            WinlatorHUD.FORM_HANDHELD, WinlatorHUD.FORM_CAPSULE,
            WinlatorHUD.FORM_RAIL, WinlatorHUD.FORM_DIAGNOSTIC
    };
    private static final String[] THEME_NAMES = {"G2 曜石脉冲", "H2 素笺排印", "E2 冷银航电"};
    private static final int[] THEME_IDS = {
            WinlatorHUD.THEME_OBSIDIAN, WinlatorHUD.THEME_LEDGER, WinlatorHUD.THEME_AVIONICS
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
        rootFrame = new FrameLayout(this);
        setContentView(buildUi());
        status("先点「启动 HUD」；单击 HUD 本体切形态，长按锁定/解锁后可拖动。点「收起面板」看无遮挡效果");
    }

    // ==================== UI ====================

    private int dp(float v) {
        return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, getResources().getDisplayMetrics());
    }

    private View buildUi() {
        bgImage = new ImageView(this);
        bgImage.setImageResource(R.drawable.game_scene);
        bgImage.setScaleType(ImageView.ScaleType.CENTER_CROP);
        rootFrame.addView(bgImage, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        View scrim = new View(this);
        scrim.setBackgroundColor(0x33000000);
        rootFrame.addView(scrim, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(0xE60B0D14);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(14), dp(12), dp(14), dp(24));
        scroll.addView(root);

        TextView title = new TextView(this);
        title.setText("HUD v5 测试台");
        title.setTextColor(0xFFFFFFFF);
        title.setTextSize(18);
        root.addView(title);

        status = new TextView(this);
        status.setTextColor(0xFF9FE8C0);
        status.setTextSize(12);
        status.setPadding(0, dp(6), 0, dp(10));
        root.addView(status);

        root.addView(row(
                button("启动 HUD", v -> startHud()),
                button("释放", v -> stopHud()),
                button("锁定/解锁", v -> toggleMovable()),
                button("模拟帧率 开/关", v -> toggleSim())
        ));

        root.addView(label("形态（也可以直接点 HUD 本体循环切换）"));
        root.addView(row(
                button("掌机仪表", v -> setForm(0)),
                button("微光胶囊", v -> setForm(1)),
                button("边缘轨", v -> setForm(2)),
                button("诊断台", v -> setForm(3))
        ));

        root.addView(label("主题"));
        root.addView(row(
                button("G2 曜石脉冲", v -> applyTheme(0)),
                button("H2 素笺排印", v -> applyTheme(1)),
                button("E2 冷银航电", v -> applyTheme(2))
        ));

        root.addView(label("画面 / 截图"));
        root.addView(row(
                button("纯色/场景", v -> {
                    bgImage.setVisibility(bgImage.getVisibility() == View.VISIBLE ? View.GONE : View.VISIBLE);
                    status(bgImage.getVisibility() == View.VISIBLE ? "背景：游戏场景" : "背景：纯色");
                }),
                button("收起面板（截图用）", v -> togglePanel(false))
        ));

        FrameLayout.LayoutParams plp = new FrameLayout.LayoutParams(dp(320), ViewGroup.LayoutParams.MATCH_PARENT);
        plp.gravity = Gravity.START;
        rootFrame.addView(scroll, plp);
        panel = scroll;

        panelFab = button("面板", v -> togglePanel(true));
        FrameLayout.LayoutParams flp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        flp.gravity = Gravity.BOTTOM | Gravity.END;
        flp.rightMargin = dp(8);
        flp.bottomMargin = dp(8);
        panelFab.setVisibility(View.GONE);
        rootFrame.addView(panelFab, flp);

        return rootFrame;
    }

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
                line.addView(new View(this), new LinearLayout.LayoutParams(0, 1, 1f));
            }
            col.addView(line);
        }
        return col;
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

    private void startHud() {
        if (WinlatorHUD.isRunning()) stopHud();
        movable = false;
        boolean ok = WinlatorHUD.init(this);
        hudOn = ok;
        if (ok) {
            WinlatorHUD.setContentView(rootFrame);
            WinlatorHUD.setGameInfo("DXVK", "1280x720", "Wine 10.2");
            WinlatorHUD.setVisibilityGate(new WinlatorHUD.VisibilityGate() {
                @Override public boolean shouldHide() {
                    return panel != null && panel.getVisibility() == View.VISIBLE;
                }
            });
            WinlatorHUD.setHudMovable(movable);
            if (!simulating) {
                simulating = true;
                handler.post(simTick);
            }
        }
        status(ok ? "HUD 已启动：形态=" + FORM_NAMES[WinlatorHUD.getForm()]
                + "，主题=" + THEME_NAMES[Math.max(0, Math.min(2, WinlatorHUD.getTheme()))]
                : "HUD 启动失败，看 logcat");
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
        status("当前形态：" + FORM_NAMES[index]);
    }

    private void applyTheme(int index) {
        if (!hudOn) {
            toast("先启动 HUD");
            return;
        }
        WinlatorHUD.setTheme(THEME_IDS[index]);
        status("当前主题：" + THEME_NAMES[index]);
    }

    private void toggleMovable() {
        if (!hudOn) {
            toast("先启动 HUD");
            return;
        }
        movable = !movable;
        WinlatorHUD.setHudMovable(movable);
        status(movable ? "已解锁：拖动 HUD 可移动，拖边缘轨到左右边缘可折叠" : "已锁定位置");
    }

    private void toggleSim() {
        if (simulating) {
            simulating = false;
            handler.removeCallbacks(simTick);
            status("模拟已停止：超过 1.5s 无新帧后 FPS/帧时间应变 --");
        } else {
            simulating = true;
            handler.post(simTick);
            status("模拟中：帧率随机波动，偶发长帧");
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