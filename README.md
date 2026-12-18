# WinlatorHUD

[![License: MIT](https://img.shields.io/badge/License-MIT-yellow.svg)](https://opensource.org/licenses/MIT)
[![Android](https://img.shields.io/badge/Android-API%2024+-green.svg)](https://developer.android.com)
[![Winlator](https://img.shields.io/badge/Winlator-all%20versions-blue.svg)](https://github.com/brunodev85/winlator)

> 基于 Android View 渲染管线的 Winlator 性能监控叠加层 — 不依赖 Vulkan layer 注入，UI 层独立绘制，单文件自包含。

## 技术架构

WinlatorHUD 采用 Android UI 层叠加方案，在 SurfaceFlinger 合成阶段独立绘制监控面板，不介入 Vulkan/OpenGL 渲染管线。相比 Vulkan layer 注入方案，这种独立绘制方式可降低在 Wine present 机制下出现帧同步冲突（闪烁、黑屏或闪退）的风险。

### 核心技术栈

| 模块 | 实现方式 |
|------|----------|
| 渲染层 | android.view.View + Canvas 硬件加速绘制 |
| 数据采集 | 独立 HandlerThread，500ms 采样周期，不阻塞渲染线程 |
| 文本渲染 | 系统等宽字体 DroidSansMono（取不到退回 monospace），标签常规字重、数值合成粗体 + subpixel；预格式化到可复用 StringBuilder，减少运行时内存分配 |
| 帧统计 | 240 帧滑动窗口，1% Low / 0.1% Low 每 200ms 重算；FPS 按 0.65s 时间常数 EMA 平滑，显示帧时间由平滑帧率换算 |
| 布局引擎 | 值级布局原子 + 分组胶囊：关单值同组流式重排，整组空则撤胶囊，全关自动隐藏 |
| 交互系统 | 单击循环密度、双击切换方向、长按锁定、拖拽移动（setHudMovable 开启后生效） |

### 数据采集能力

- GPU 子系统：多厂商 sysfs 节点自动发现（Adreno / Mali / PowerVR / Xclipse / MediaTek GED），温区按 type 排优先级，支持使用率、频率、温度、显存三模式探测（kgsl own-pid / sysfs / ActivityManager）
- CPU 子系统：整机口径使用率优先（/proc/stat 差分，带每核负载），SELinux 拦了 /proc/stat 时退回进程口径（/proc/pid/stat 的 utime+stime 对墙钟差分，默认自身进程，可指定游戏子进程）并把标签标成「进程」；另有每核心频率 + 两个 thermal 根的温区枚举（电池/充电/皮肤等非结温区排除，按 cpu-silicon / cpu-0 / cpuss / s5p-tmu / tsens 排序）
- 磁盘 I/O：按目标进程读 /proc/pid/io 读写速率；未显式指定时自动发现游戏 .exe 进程兜底，进程拿不到时显示 -，不拿宿主进程数据充数
- 内存子系统：/proc/meminfo 实时解析 + Swap 统计
- 电源管理：BatteryManager 状态监听；功耗按 CURRENT_NOW（µA）× 电压算，先 5 点中值滤波再做 EMA 平滑，读不到时整行隐藏而不是显示 0；剩余时间指数平滑预测（alpha=0.65）
- 显示子系统：DisplayManager 刷新率实时同步（@120Hz 等）
- 网络子系统：TrafficStats 累计流量统计（EMA 平滑）
- 读数平滑：负载 / 频率 / 网速 / 磁盘读写过 EMA，读数不再是 2Hz 的瞬时值；面板尺寸带 6s 粘滞，读数位数变化不会让面板来回抽

## 快速集成

### AAR 依赖（推荐）

从 Releases 下载最新 AAR，放入 app/libs/：

```gradle
dependencies {
    implementation files('libs/WinlatorHUD-<version>.aar')
}
```

### 源码集成（零依赖）

复制 WinlatorHUD.java 到目标项目的 com.winlator.hud 包下，无需任何额外配置。

### 初始化

```java
// XServerDisplayActivity.onCreate 中
WinlatorHUD.init(this);   // v4.0 起返回 boolean，false 表示已在运行

// 渲染循环中（vkQueuePresentKHR / eglSwapBuffers 之后）
WinlatorHUD.recordFrame();

// 可选：设置容器信息。机型/分辨率刷新率自动识别；Wine/转译层/DX 版本默认由
// 自动探测从运行进程解析补上（约 2s 一轮，容器一起来就填），setGameInfo 传入值优先
WinlatorHUD.setGameInfo("DXVK", "1920x1080", "Wine 9.0");

// 可选：显式指定游戏进程 pid（CPU 口径、磁盘 I/O 口径；不指定则自动发现 .exe 进程）
WinlatorHUD.setTargetPid(gamePid);

// 可选：形态预设 / 逐值开关 / 外观
WinlatorHUD.setFormPreset(WinlatorHUD.FORM_HANDHELD);
WinlatorHUD.setMetricVisible(WinlatorHUD.SHOW_GPU_TEMP, false);
WinlatorHUD.setHudScale(1.1f);
WinlatorHUD.setHudOpacity(0.2f);
WinlatorHUD.setSkin(WinlatorHUD.SKIN_NEON);
```

### 系统悬浮窗模式

不并入游戏 Activity、想盖在其他应用上方时用系统悬浮窗（需要「显示在其他应用上层」权限）：

```java
if (WinlatorHUD.canDrawOverlays(context)) {
    WinlatorHUD.initOverlay(activity);                              // 或 initOverlay(activity, showMask, density, orientation)
}
WinlatorHUD.isOverlayMode();   // 当前是否跑在系统悬浮窗模式
WinlatorHUD.setHudMovable(true); // 允许拖拽移动；默认关（防误触），关着时四形态触摸穿透给下层
```

没有权限时 `initOverlay` 返回 false，不会悄悄退回 Activity 内嵌。

## 监控指标

| 分类 | 指标 |
|------|------|
| 帧统计 | FPS / Frametime / 平均 FPS / 1% Low / 0.1% Low / 帧时间直方图 / 60s 帧率折线 |
| GPU | 使用率 / 温度 / 频率 / 显存 |
| CPU | 使用率（整机优先，读不到退回进程口径并标「进程」）/ 温度 / 频率 / 每核心详情 |
| 系统 | 内存 / Swap / 电池 / 功耗 / 电池剩余时间 / 网络 |
| 容器 | 渲染引擎 / 分辨率（含刷新率）/ Wine 版本 / 运行时长 / 温控状态 |

## 密度模式

| 模式 | 触发 | 内容 |
|------|------|------|
| 精简 | 单击 | FPS + GPU + CPU + RAM |
| 标准 | 单击 | 默认开启常用指标 |
| 详细 | 单击 | 全部指标 |
| MEGA | 单击 | 详细 + DX 版本等长尾信息 |

## 形态与外观

- 四种形态各有专属渲染器，共用一套字阶/间距/阈值配色（数值默认白，帧率 <60/<30、负载 ≥60/≥85、温度 ≥60/≥80 才变色）：
  - 掌机仪表（FORM_HANDHELD）：角落块 300×134dp（关掉帧率折线时 98dp），左缘主色细线 + 斜向渐变底；左上大号 FPS 与帧时间，右侧四行关键读数，底部 28dp 平滑滚动折线
  - 侧栏抽屉（FORM_DRAWER）：宽 240dp、高随内容，超出屏高时压缩行距；顶部 FRAME 头 + 大号 FPS/帧时间 + AVG/1%/0.1%，下面依次负载条、温度、频率、显存、内存、Swap、功耗、电池、剩余、网络、磁盘、会话、程序，底部两行容器环境小字
  - 模块画布（FORM_CANVAS）：固定 560×264dp 详情面板，三列两行（FRAME/GPU/CPU 与 MEMORY/POWER/ENV）纯文字网格，分隔线替代卡片边框；FRAME 格含 20dp 折线，GPU/CPU 只展最多两行细节
  - 边缘遥测带（FORM_RIBBON）：高 24dp 圆角渐隐带（展开 +18dp），左起帧率（阈值色圆点）、帧时间、10 根微直方图、CPU、内存、功耗、GPU 温度，右对齐 DX/分辨率/时长；点按展开副带显示 1%/0.1%/GPU 温度/CPU 温度/电量/GPU 频率/网络/磁盘/温控/Wine
- 读数仍按 500ms 采样；形态可见时用逐帧回调做插值重绘：数值、直方图柱高、折线逐帧滚动（最新点随 500ms 采样间隔平滑左移），展开高度约 90ms 阻尼，形态切换 200ms 淡入+位移；经典横/竖条不参与逐帧重绘
- 逐值开关 setMetricVisible()，关闭后同组自动重排，四种形态各自按 showMask 过滤行
- 逐值开关 setMetricVisible()，关闭后同组自动重排
- 读数变长时面板先撑开，变短后要连续 6s 才收，避免数值位数变化让面板抽动
- 外观：整体缩放 0.6-1.4、背景透明度、三套皮肤（Classic / Neon / Mono）、描边三档、低透明度文字光晕（背景低于 30%/10% 两档自动加强，可关）
- 配置随 prefs 持久化

## 已知限制

- GPU 负载在无 sysfs 权限的设备上显示 -；未引入 native 层（Mali 计数器、kgsl）兜底，保持单文件纯 Java
- 磁盘 I/O 依赖目标进程：默认自动发现游戏 .exe 进程；SELinux 挡住 /proc 读时显示 -
- CPU 使用率整机口径依赖 /proc/stat，SELinux 拦掉时退回进程口径并在标签上标「进程」；进程口径按 0-100 显示，多线程打满多核时会被截到 100
- 功耗依赖 BatteryManager CURRENT_NOW（µA）或 power_now sysfs，都读不到时该行隐藏；传感器间歇返回 0 时保持上次读数最多 6s
- 帧率折线是 500ms 采样一点、120 点滚动窗口（60s），点与点之间靠逐帧插值平滑滚动，采样本身不是逐帧
- 四种形态可见时每帧重绘整幅 HUD（Canvas 软件绘制）；未在真实 Winlator 容器游戏负载下测过帧耗时
- 系统悬浮窗在横竖屏切换后会把位置夹回屏内（读全局显示方向，不跟 Activity 的 Display）；竖屏下经典横条宽度超过屏宽时右侧会裁掉，竖屏不是目标场景
- v4.0 的 init() 返回值由 void 改为 boolean，源码集成方需重新编译

## 测试台（demo/）

`demo/` 是可独立安装的测试台 APK：假游戏场景当底图，按钮切「启动 HUD / 系统悬浮窗 / 释放 / 移动锁定」、四种形态、皮肤 / 缩放 / 透明度、逐值开关、中英切换、帧率模拟和诊断导出，用来对照真机观感。

```bash
./gradlew :demo:assembleDebug
adb install -r demo/build/outputs/apk/debug/demo-debug.apk
```

## 构建与发布

本仓库的 setup-project.yml 同时承担项目初始化和版本发布两个职责：

- 手动触发（Actions -> Run workflow）：初始化项目结构
- 推送 tag（git tag v<version> && git push --tags）：自动编译 AAR 并发布到 Releases

```bash
git tag v<version>
git push origin v<version>
```

## 兼容性

- Android: API 24 (Android 7.0) 及以上
- Winlator: 全版本（官方 / bionic / glibc / Ludashi / Bannerlator / WinNative 等 fork）
- GPU: Adreno / Mali / PowerVR / MediaTek / Exynos 多厂商 sysfs 探测，指标覆盖随机型节点差异

## 版本迭代

> 版本号以 Releases 页面标记的 tag 为准。当前开发线为 v4.x（收官版本），
> 主要是修口径（帧率单源 / CPU 整机与进程口径分标 / 磁盘 I/O 按目标进程）、布局引擎重排和外观配置；v4.1 起字体换成系统等宽加数值粗体，读数带平滑，面板尺寸带粘滞。

## 许可证

MIT License — 详见 LICENSE

## 致谢

本项目在数据采集策略和交互模式上参考了 Winlator 社区多个开源实现的工程经验。核心渲染架构和帧统计算法为独立实现。

