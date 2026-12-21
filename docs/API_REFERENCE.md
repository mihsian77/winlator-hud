# API 参考（v5.0）

`com.winlator.hud.WinlatorHUD`，全部为静态方法，无单例实例。

## 生命周期

| 方法 | 说明 |
|------|------|
| `boolean init(Activity)` | 把 HUD View 加到 Activity decor 顶层并启动采样线程；已在运行返回 false |
| `boolean isRunning()` | 当前是否已启动 |
| `void release()` | 停止采样、保存偏好、从 decor 移除视图；可重复调用 |
| `void recordFrame()` | 每渲染一帧调用一次；未启动时忽略 |

## 宿主信息与挂接

| 方法 | 说明 |
|------|------|
| `void setGameInfo(String engine, String resolution, String wineVersion)` | 诊断台显示的环境信息 |
| `void setContentView(View v)` | 游戏内容视图（如 XServerView），默认位置锚定到它的内容矩形；若该 View 提供 `getRenderer().getContentRect(Rect)` 会反射取真实渲染视口矩形，否则用 View 全矩形 |
| `void setVisibilityGate(VisibilityGate gate)` | 每次刷新回调判断是否隐藏；`VisibilityGate` 只有 `boolean shouldHide()` |
| `void setTargetPid(int pid)` | 指定 CPU 进程/频率比口径读取的 pid；-1 自动 |

## 形态与主题

| 常量 | 值 | 说明 |
|------|----|------|
| `FORM_HANDHELD` | 0 | 掌机仪表 |
| `FORM_CAPSULE` | 1 | 微光胶囊 |
| `FORM_RAIL` | 2 | 边缘轨 |
| `FORM_DIAGNOSTIC` | 3 | 诊断台 |
| `THEME_OBSIDIAN` | 0 | G2 曜石脉冲（默认） |
| `THEME_LEDGER` | 1 | H2 素笺排印 |
| `THEME_AVIONICS` | 2 | E2 冷银航电 |

| 方法 | 说明 |
|------|------|
| `void setFormPreset(int form)` | 切到指定形态（越界回退为 FORM_HANDHELD）并持久化 |
| `int getForm()` | 当前形态；未启动时返回待应用值 |
| `void setTheme(int theme)` | 切主题（越界回退为 THEME_OBSIDIAN）并持久化 |
| `int getTheme()` | 当前主题 |
| `void setHudMovable(boolean movable)` | true 解锁可拖动；false 锁定 |

## 交互与持久化

- 单击 HUD 本体按 `FORM_HANDHELD → FORM_CAPSULE → FORM_RAIL → FORM_DIAGNOSTIC` 循环。
- 长按切换锁定/解锁；解锁后可拖动并在松手后保存位置；未拖动前位置随形态默认布局变化。
- 位置与形态、主题、锁定状态存在 SharedPreferences `winlator_hud_v5`。
- 断点：未提供位置重置 API、主题切换 UI、逐指标开关、缩放/透明度、系统悬浮窗。

## 不兼容变更（相对 v4）

移除：`init(Activity, int, int)`、`getInstance()`、`setPresentedFps`、`setMetricVisible`、`setFormPreset` 旧形态（DRAWER/CANVAS/RIBBON）、`setRibbonExpanded`、`getGpuModel`、`setGlowEnabled`、`setHudScale`、`setHudOpacity`、`setSkin`、`setOutlineLevel`、`setDxVersion`、`setLanguage`、`initOverlay`、`canDrawOverlays`、`startRecording`、`stopRecording`、`exportDiagnostics`、`exportRecordingCSV`。