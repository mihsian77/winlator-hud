# WinlatorHUD

[![License: MIT](https://img.shields.io/badge/License-MIT-yellow.svg)](https://opensource.org/licenses/MIT)
[![Android](https://img.shields.io/badge/Android-API%2024+-green.svg)](https://developer.android.com)
[![Winlator](https://img.shields.io/badge/Winlator-all%20versions-blue.svg)](https://github.com/brunodev85/winlator)

> 基于 Android View 的 Winlator 性能监控叠加层。不依赖 Vulkan layer，不介入渲染管线，单文件纯 Java 实现，除 Android SDK 外不依赖任何 Winlator 类。

## 形态与主题

四种形态靠单击 HUD 本体循环切换，每套主题下都有各自的版式：

| 形态 | 定位 |
|------|------|
| 掌机仪表 | 左上角玻璃/纸/金属仪表块：FPS 大数字、帧时间、CPU/GPU/RAM/PWR/BAT 行、帧时间波形或量条 |
| 微光胶囊 | 顶部内容区居中的小胶囊，只回答“现在流畅吗” |
| 边缘轨 | 吸附在内容区侧边的竖轨，可拖到左右边缘折叠成细签 |
| 诊断台 | 按需打开的详细面板：1%/0.1% Low、AVG、最大帧时间、绘图区、底部的环境行与数据源口径行 |

三套内置主题：G2 曜石脉冲（默认）、H2 素笺排印、E2 冷银航电。主题通过 `setTheme(int)` 切换并持久化；设置界面和令牌级自定义主题尚未实现。

## 交互

- 单击 HUD 本体：按 掌机仪表 → 微光胶囊 → 边缘轨 → 诊断台 循环。
- 长按 HUD 本体：锁定/解锁。解锁后可拖动，位置限制在游戏内容区矩形内并持久化；锁定态下 HUD 区域外的触摸穿透。
- 边缘轨解锁后拖到内容区左/右缘 26dp 内松手：吸附折叠；折叠后单击先展开。
- 宿主可通过 `setVisibilityGate(...)` 在抽屉等覆盖层打开时隐藏 HUD。

## 数据采集与口径

- 帧统计：`recordFrame()` 由渲染回调逐帧驱动；512 帧 1s 滑动窗口算 FPS，最近 20 帧算帧时间；超过 1.5s 没有新帧显示 `--`，不冻结旧值；历史曲线每 500ms 记一点、120 点滚动。
- 诊断台统计：AVG、1% Low（至少 120 帧样本）、0.1% Low（至少 900 帧样本）、最大帧时间，样本不足显示 `--`；帧预算基线取屏幕刷新率与 60Hz 中的较大间隔（高刷屏仍按 60fps 预算判定超线）。
- CPU：按 `/proc/stat` 整机 → `core_ctl` 在线核中位 → 目标进程 `/proc/<pid>/stat` → cpufreq 频率比的顺序探测并标注口径。整机、频率比是估算值，不冒充精确负载。
- GPU：多厂商负载节点并集（Adreno kgsl、Mali gpuinfo、MTK GED、PowerVR/Xclipse、devfreq 等）；温度走多温区排序 + `familyMax` + kgsl/mali/hwmon 兜底，阈值取该温区 `trip_point`（70–115°C 范围内采信）；GPU 频率/显存读得到才显示。
- 内存、电池状态走 Android 公共 API；热状态走 `PowerManager.getCurrentThermalStatus`（API 29+）。
- 功耗：仅放电时读 `power_now` 或 `CURRENT_NOW/current_now × 电压`，0 电流不显示 0W；充电中只显示充电状态，不显示充电功耗。
- 能力自适应：读不到的项整行隐藏并重排，普通形态不给假占位；诊断台底部列出当前数据源口径与不可用项。

## 集成

### 源码或 AAR

复制 `winlator-hud/src/main/java/com/winlator/hud/WinlatorHUD.java` 到目标项目的 `com.winlator.hud` 包下，或依赖构建出的 AAR。库本身不引用 Winlator 类。

```java
// XServerDisplayActivity：xServerView 创建之后
WinlatorHUD.setGameInfo("DXVK", containerResolution, wineVersion);
WinlatorHUD.setContentView(xServerView);

// 可选：渲染器提供 getRenderer().getContentRect(Rect) 时用于锚定真实视口（反射调用，缺了退回 xServerView 全矩形）
// 可选：抽屉打开时隐藏
WinlatorHUD.setVisibilityGate(() -> drawerLayout.isDrawerOpen(GravityCompat.START));

if (WinlatorHUD.init(this)) {
    WinlatorHUD.setFormPreset(WinlatorHUD.FORM_HANDHELD);
    WinlatorHUD.setTheme(WinlatorHUD.THEME_OBSIDIAN);
}

// 渲染循环呈现后
WinlatorHUD.recordFrame();

// 退出时
WinlatorHUD.release();
```

其他方法见 `docs/API_REFERENCE.md`，接入步骤见 `docs/INTEGRATION_GUIDE.md`。

## 测试台（demo/）

`demo/` 是可独立安装的测试台 APK：游戏场景底图 + 模拟帧率，可切换四形态与三套主题、锁定/解锁、启停模拟帧率、收起面板截图。

```bash
gradle :winlator-hud:assembleRelease :demo:assembleDebug
adb install -r demo/build/outputs/apk/debug/demo-debug.apk
```

校验脚本：`./scripts/verify-local.sh`（ecj 编译核心库）、`./scripts/api-smoke.sh`（javap 检查公共 API 签名）。

## 已知限制

- v5.0 已在 iQOO Neo9（V2338A，Android 14，SM8550 / Adreno 740）上完成测试台与 Winlator Pulse 集成真机验收：测试台覆盖四形态×三套主题、点击切换、锁定/解锁、拖动与静止帧；Pulse 集成在 1280×720 容器中验证内容区锚定、形态切换、抽屉避让、充电功耗口径与锁定提示背景。其他主题/分辨率/容器与其他厂商 SoC（Mali/Immortalis、Xclipse、MediaTek、PowerVR 等）尚未逐项实测。
- 未实现主题切换 UI、令牌级自定义主题编辑、静态预览/重置、JSON 导入导出、每容器主题覆盖；`docs/screenshots/` 仍为旧版界面截图，待用 v5 真机画面更新。
- GPU 负载、频率、显存依赖厂商 sysfs，部分零售机不可读时会隐藏；未引入 native 层。
- CPU 整机口径在 `/proc/stat` 被 SELinux 拒绝的机型会降级为在线核近似、进程或频率比，并在诊断台标注来源。
- 边缘轨只在松手时判定吸附折叠，拖动过程中没有实时折叠预览。
- 电池功耗是系统节点的估算值，只能看趋势；读不到或充电时不显示瓦数。
- 与旧版 API 不兼容：v4 的 `setMetricVisible`、`setHudScale/Opacity`、`setSkin`、`overlay`、`recording`、`export` 接口已移除。

## 许可证

MIT License — 详见 LICENSE。

`fusion/` 目录为 GPL-3.0（含 FusionHUD 上游署名要求），详见 `fusion/LICENSE` 与 `fusion/README.md`。该目录是独立 Gradle 工程，不参与主库构建，也不与 MIT 主库互相链接。

## 致谢

数据采集路径与多厂商节点策略参考了 Winlator 社区多个开源实现，核心渲染与帧统计为独立实现。