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
- CPU 子系统：整机口径使用率优先（/proc/stat 差分，带每核负载）；读不到时用全核「当前频率 / 最大频率」的平均值做整机近似，标签标成「核频」；进程占用单独采集（/proc/pid/stat 的 utime+stime 对墙钟差分，按核心数归一成占整机百分比），只在整机口径可用时作为附注。另有每核心频率 + 两个 thermal 根的温区枚举（电池/充电/皮肤等非结温区排除，按 cpu-silicon / cpu-0 / cpuss / s5p-tmu / tsens 排序）
- 磁盘 I/O：按目标进程读 /proc/pid/io 读写速率；未显式指定时自动发现游戏 .exe 进程兜底，进程拿不到时显示 -，不拿宿主进程数据充数
- 内存子系统：/proc/meminfo 实时解析 + Swap 统计
- 电源管理：BatteryManager 状态监听；功耗按 CURRENT_NOW（µA）× 电压算，先 5 点中值滤波再做 EMA 平滑，读不到时整行隐藏而不是显示 0；剩余时间指数平滑预测（alpha=0.65）
- 显示子系统：DisplayManager 刷新率实时同步。刷新率是手机屏幕的，和容器渲染分辨率是两个来源，UI 里分行显示（「分辨率 1920x1080」/「屏幕 120Hz」），不拼成 1920x1080@120Hz 那样容易被读成一个显示模式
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
| CPU | 使用率（整机优先，读不到退回核频近似并标「核频」）/ 温度 / 频率 / 每核心详情 |
| 系统 | 内存 / 电池电量与温度 / 放电速率与续航 / 网络 |
| 容器 | 渲染引擎 / 分辨率 / 屏幕刷新率 / Wine 版本 / 运行时长 / 温控状态 |

## 密度模式

| 模式 | 触发 | 内容 |
|------|------|------|
| 精简 | 单击 | FPS + GPU + CPU + RAM |
| 标准 | 单击 | 默认开启常用指标 |
| 详细 | 单击 | 全部指标 |
| MEGA | 单击 | 详细 + DX 版本等长尾信息 |

## 形态与外观

- 四种形态各自独立界面、独立读数集，不再共用同一套字段：
  - 掌机仪表（FORM_HANDHELD）：角落玻璃仪表块，左侧大号 FPS 与帧时间，右侧 CPU 负载、GPU 温度（无则 GPU 负载）、1% Low 三行，底部连续帧率折线；不显示 AVG/0.1%/功耗/会话/程序名
  - 侧栏抽屉（FORM_DRAWER）：分节排障卡（FRAME / CPU / GPU / MEMORY / POWER / NETWORK / ENV），含 1%/AVG/0.1%、CPU 频率与逐核条、显存、电池温度、节流状态；高随内容并在超出屏高时压缩行距，默认不放网络
  - 模块画布（FORM_CANVAS）：3×2 磁贴看板（FLOW/GPU/CPU/MEMORY/POWER/ENV），每格一个问题式标题 + 语义色结论胶囊 + 主值 + 副值 + 底部可视化；0.1% Low、VRAM、节流文字、帧生成输入→输出只在对应格出现
  - 边缘遥测带（FORM_RIBBON）：胶囊主带放状态点、FPS、帧时间、迷你快照曲线、CPU 负载、GPU 温度与右对齐的 DX/分辨率@Hz；点按展开副带，只补折叠里没有的 1%/0.1%/AVG、CPU 温度、节流、电量、功率、内存、显存、GPU 负载/频率、网络与 Wine
- 配色阈值：帧率 ≥55 绿 / ≥30 黄 / 以下红；负载 ≥75 黄 / ≥90 红；温度 ≥60 黄 / ≥80 红。各形态圆点、条与结论胶囊共用同一口径
- 四种形态默认值集由 setFormPreset() 分别设置；程序名、会话时长与磁盘 I/O 不进四形态默认面板
- 读数仍按 500ms 采样；形态可见时用逐帧回调做插值重绘：数值、直方图柱高、折线逐帧滚动（最新点随 500ms 采样间隔平滑左移），展开高度约 90ms 阻尼，形态切换 200ms 淡入+位移；经典横/竖条不参与逐帧重绘
- 逐值开关 setMetricVisible()，关闭后同组自动重排，四种形态各自按 showMask 过滤行
- 逐值开关 setMetricVisible()，关闭后同组自动重排
- 读数变长时面板先撑开，变短后要连续 6s 才收，避免数值位数变化让面板抽动
- 外观：整体缩放 0.6-1.4、背景透明度、三套皮肤（Classic / Neon / Mono）、描边三档、低透明度文字光晕（背景低于 30%/10% 两档自动加强，可关）
- 配置随 prefs 持久化

## 已知限制

- GPU 负载在无 sysfs 权限的设备上显示 -；未引入 native 层（Mali 计数器、kgsl）兜底，保持单文件纯 Java
- 磁盘 I/O 依赖目标进程：默认自动发现游戏 .exe 进程；SELinux 挡住 /proc 读时显示 -
- CPU 使用率整机口径依赖 /proc/stat；读不到时按全核当前频率与最大频率的比值估算，标签标「核频」——这是频率利用率，不是真负载，别当同一个数看。进程占用一律按核心数归一成占整机百分比，不会出现单核打满就跳到 100% 的情况。
- 电池功耗不显示：`CURRENT_NOW × VOLTAGE` 在多数机型上只是估算值，充满后还会残留假充电速率，这类数字宁可不给。放电速率由电量实际变化推算（20 点环形、≥2 分钟且变化 ≥1% 才出值），充电时不采样也不显示。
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

