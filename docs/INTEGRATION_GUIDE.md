# WinlatorHUD 接入指南（v5.0）

适用于官方 Winlator 及基于它修改的 fork（pulse / bionic / glibc 等）。HUD 只依赖 Android SDK，不引用任何 Winlator 类。

## 1. 添加代码或 AAR

- 源码：复制 `winlator-hud/src/main/java/com/winlator/hud/WinlatorHUD.java` 到目标项目同包路径。
- AAR：把 `winlator-hud-release.aar` 放到 `app/libs/` 后加 `implementation files('libs/winlator-hud-release.aar')`。

## 2. 初始化

在 `XServerDisplayActivity` 里，确认 `xServerView` 已创建（setupUI 内、创建完 XServerView 之后）：

```java
import com.winlator.hud.WinlatorHUD;

WinlatorHUD.setGameInfo("DXVK", containerResolution, wineInfo != null ? wineInfo.toString() : "");
WinlatorHUD.setContentView(xServerView);
WinlatorHUD.setTargetPid(gamePid); // 可选

// 可选：打开抽屉时隐藏 HUD，避免盖住抽屉头部
WinlatorHUD.setVisibilityGate(() -> drawerLayout.isDrawerOpen(GravityCompat.START));

if (WinlatorHUD.init(this)) {
    WinlatorHUD.setFormPreset(hudMode - Container.HUD_MODE_WINLATOR_HANDHELD);
    WinlatorHUD.setTheme(WinlatorHUD.THEME_OBSIDIAN);
}
```

容器设置里的 HUD 下拉可以映射到 `FORM_HANDHELD/CAPSULE/RAIL/DIAGNOSTIC` 四个值；也可以不接容器设置，直接用默认 `FORM_HANDHELD`。

## 3. 渲染帧回调

在 `GLRenderer.onDrawFrame()` 末尾调用：

```java
WinlatorHUD.recordFrame();
```

`XServerView` 是 `RENDERMODE_WHEN_DIRTY` 时，静止桌面不产生新帧；v5 会在 1.5s 后把 FPS/帧时间显示为 `--`。

## 4. 内容区锚定（可选但推荐）

HUD 默认把 `setContentView()` 传入的 View 当作内容区。如果宿主渲染器能给出真实视口矩形，可新增：

```java
public void getContentRect(Rect out) {
    if (isFullscreen) out.set(0, 0, getWidth(), getHeight());
    else {
        out.set(viewTransformation.viewOffsetX, viewTransformation.viewOffsetY,
                viewTransformation.viewOffsetX + viewTransformation.viewWidth,
                viewTransformation.viewOffsetY + viewTransformation.viewHeight);
    }
}
```

HUD 通过反射调用 `contentView.getRenderer().getContentRect(Rect)`，缺少该方法时退回内容 View 全矩形。宿主开启 R8/ProGuard 混淆时需保留这个反射入口，例如：

```proguard
-keepclassmembers class com.winlator.renderer.GLRenderer {
    public void getContentRect(android.graphics.Rect);
}
```

## 5. 释放

```java
@Override
protected void onDestroy() {
    WinlatorHUD.release();
    super.onDestroy();
}
```

## 6. 验证清单

1. 启动后能看到默认掌机仪表，位置在内容区左上角而不是物理屏边。
2. 单击 HUD 本体依次切到微光胶囊、边缘轨、诊断台，再回掌机仪表。
3. 长按 HUD 显示锁定/解锁提示；解锁后可拖动；拖边缘轨到左右缘 26dp 内松手折叠。
4. 停止喂帧超过 1.5s，FPS 与帧时间变为 `--`。
5. 打开抽屉时 HUD 隐藏，关闭后恢复。
6. 切换三套主题（通过 `setTheme()` 或测试台按钮）重启后仍保持。
7. 诊断台 `SRC` 行能显示 CPU 口径与不可用项。

注意：v5.0 已在 iQOO Neo9（Android 14）上完成测试台与 Winlator Pulse 集成的主路径真机验收（四形态切换、三主题测试台、触控锁定/拖动、内容区锚定、抽屉避让、静止帧与充放电功耗口径）；其他厂商 SoC 的数据节点与旧架构设备尚未实测，接入目标机型后仍需按以上清单逐项验证。