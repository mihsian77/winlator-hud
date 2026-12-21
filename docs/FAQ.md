# 常见问题

## HUD 不显示
确认 `WinlatorHUD.init(this)` 在 Activity 的 `setContentView()` 之后调用，且 `WinlatorHUD.java` 位于 `com.winlator.hud` 包下；查看 logcat 是否有 `WinlatorHUD` 相关异常。

## FPS 一直是 `--`
HUD 超过 1.5s 没有收到 `recordFrame()` 就把 FPS/帧时间置为 `--`，避免冻结旧值。确认在渲染呈现后逐帧调用 `WinlatorHUD.recordFrame()`，且调用发生在 `init()` 之后、`release()` 之前。

## 1% Low / 0.1% Low 不显示
诊断台要求足够样本：1% Low 至少 120 帧，0.1% Low 至少 900 帧；样本不足显示 `--`。

## HUD 位置不对 / 压到黑边
调用 `WinlatorHUD.setContentView(xServerView)`。若渲染器有 `getContentRect(Rect)` 方法（winlator-pulse 已加），HUD 会反射取真实渲染视口矩形并锚定其内；没有该方法时退回内容 View 全矩形。用户手动拖过后位置会持久化，不会自动重排。

## CPU 显示 14% 但 adb 看是 40%
口径不同。零售机上 `/proc/stat` 常被 SELinux 拒绝，HUD 会退回 `core_ctl` 在线核近似或进程/频率比，并在诊断台 `SRC` 行标注；adb shell 能读全核 `/proc/stat`，两者不是同一个分母。

## GPU 负载 / 频率 / 显存不显示
这些依赖厂商 sysfs 节点，部分机型节点被 SELinux 锁住。读不到的项整行隐藏，普通形态不显示假占位，诊断台 `SRC` 行会列为不可用。本项目不含 native 兜底。

## 充电时为什么没有功耗
充电时电池节点的电流反映的是充电电流，不是整机放电功耗。HUD 只在放电时估算并显示 PWR，充电时显示充电状态；读数为 0 或超出 0.05–30W 也视为不可用。

## 为什么没有旧版的导出、悬浮窗、皮肤/缩放按钮
v5 重写了渲染与交互层，旧 v4 的 recording、export、overlay、皮肤/缩放/逐值开关接口已移除，不属于本版范围。

## 与 MangoHud 的区别
MangoHud 走 Vulkan layer 注入；WinlatorHUD 在 Android View 层独立绘制，不介入渲染管线。两者性能口径与可读节点也不完全相同。

## 性能开销
采样线程每 500ms 读一次系统节点；帧统计只在 `recordFrame()` 里记录时间戳。未在真实 Winlator 游戏负载下做帧耗时基准，结果待真机验收补充。