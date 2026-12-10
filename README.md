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
| 文本渲染 | 预格式化到可复用 StringBuilder，减少运行时内存分配 |
| 帧统计 | 滑动窗口帧时间队列，支持 1% Low / 0.1% Low / stale 帧检测 |
| 布局引擎 | 值级布局原子 + 分组胶囊：关单值同组流式重排，整组空则撤胶囊，全关自动隐藏 |
| 交互系统 | 单击循环密度、双击切换方向、长按锁定、拖拽移动（setHudMovable 开启后生效） |

### 数据采集能力

- GPU 子系统：多厂商 sysfs 节点自动发现（Adreno / Mali / PowerVR / Xclipse / MediaTek GED），温区按 type 排优先级，支持使用率、频率、温度、显存三模式探测（kgsl own-pid / sysfs / ActivityManager）
- CPU 子系统：进程口径使用率（/proc/pid/stat 的 utime+stime 对墙钟差分，默认自身进程，可指定游戏子进程）+ 每核心频率 + 两个 thermal 根的温区枚举（电池/充电/皮肤等非结温区排除，按 cpu-silicon / cpu-0 / cpuss / s5p-tmu / tsens 排序）
- 磁盘 I/O：按目标进程读 /proc/pid/io 读写速率；未显式指定时自动发现游戏 .exe 进程兜底，进程拿不到时显示 -，不拿宿主进程数据充数
- 内存子系统：/proc/meminfo 实时解析 + Swap 统计
- 电源管理：BatteryManager 状态监听 + 剩余时间指数平滑预测（alpha=0.65）
- 显示子系统：DisplayManager 刷新率实时同步（@120Hz 等）
- 网络子系统：TrafficStats 累计流量统计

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

## 监控指标

| 分类 | 指标 |
|------|------|
| 帧统计 | FPS / Frametime / 平均 FPS / 1% Low / 0.1% Low / Frametime 图表 |
| GPU | 使用率 / 温度 / 频率 / 显存 |
| CPU | 使用率 / 温度 / 频率 / 每核心详情 |
| 系统 | 内存 / Swap / 电池 / 电池剩余时间 / 网络 |
| 容器 | 渲染引擎 / 分辨率（含刷新率）/ Wine 版本 / 运行时长 / 温控状态 |

## 密度模式

| 模式 | 触发 | 内容 |
|------|------|------|
| 精简 | 单击 | FPS + GPU + CPU + RAM |
| 标准 | 单击 | 默认开启常用指标 |
| 详细 | 单击 | 全部指标 |
| MEGA | 单击 | 详细 + DX 版本等长尾信息 |

## 形态与外观（v4.0）

- 四种形态各有专属渲染器：掌机仪表（FORM_HANDHELD，弧形负载表+中央FPS）、侧栏抽屉（FORM_DRAWER，分组行+负载条）、模块画布（FORM_CANVAS，悬浮卡片可逐卡拖动）、边缘遥测带（FORM_RIBBON，贴顶细带+趋势线，点按展开副带），按形态裁剪值集，拥挤时优先保形态特色
- 逐值开关 setMetricVisible()，关闭后同组自动重排
- 外观：整体缩放 0.6-1.4、背景透明度、三套皮肤（Classic / Neon / Mono）、描边三档、低透明度文字光晕（背景低于 30%/10% 两档自动加强，可关）
- 配置随 prefs 持久化

## 已知限制

- GPU 负载在无 sysfs 权限的设备上显示 -；未引入 native 层（Mali 计数器、kgsl）兜底，保持单文件纯 Java
- 磁盘 I/O 依赖目标进程：默认自动发现游戏 .exe 进程；SELinux 挡住 /proc 读时显示 -
- CPU 使用率为进程口径、按 0-100 显示，多线程打满多核时会被截到 100
- v4.0 的 init() 返回值由 void 改为 boolean，源码集成方需重新编译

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
> 主要是修口径（帧率单源 / CPU 进程口径 / 磁盘 I/O 按目标进程）、布局引擎重排和外观配置。

## 许可证

MIT License — 详见 LICENSE

## 致谢

本项目在数据采集策略和交互模式上参考了 Winlator 社区多个开源实现的工程经验。核心渲染架构和帧统计算法为独立实现。

