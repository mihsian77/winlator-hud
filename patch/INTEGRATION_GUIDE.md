# 集成指南（补丁脚本）

`patch_winlator_hud.py` 面向任意 Winlator fork 生成最小初始化补丁：在 `XServerDisplayActivity.onCreate()` 的 `super.onCreate()` 后插入 `WinlatorHUD.init(this)`，在 `onDestroy()` 的 `super.onDestroy()` 前插入 `WinlatorHUD.release()`。

仓库内的 `winlator-hud-integration.patch` 只是旧版示意，不随 v5 更新；实际接入请以 `patch_winlator_hud.py` 对目标工程生成的结果为准。

## 源码集成（推荐）

1. 复制 `winlator-hud/src/main/java/com/winlator/hud/WinlatorHUD.java` 到 `app/src/main/java/com/winlator/hud/`。
2. 在 `xServerView` 创建后调用 `WinlatorHUD.setContentView(xServerView)` 与 `WinlatorHUD.setGameInfo(...)`，再 `WinlatorHUD.init(this)`；详细接线见 `docs/INTEGRATION_GUIDE.md`。
3. 渲染呈现后调用 `WinlatorHUD.recordFrame()`。
4. `onDestroy()` 调 `WinlatorHUD.release()`。

自动补丁只负责 init/release 两处，不会自动找到 `xServerView`、渲染回调与抽屉，需要手动补 `setContentView`、`recordFrame`、`VisibilityGate`。

## AAR 集成

1. 构建或下载 `winlator-hud-release.aar` 放入 `app/libs/`。
2. `app/build.gradle` 加 `implementation files('libs/winlator-hud-release.aar')`。

## 生成补丁

```bash
python3 patch/patch_winlator_hud.py /path/to/winlator-fork
```

## 验证

启动后内容区左上出现掌机仪表；单击 HUD 本体循环四形态；长按锁定/解锁；停止喂帧超过 1.5s FPS 显示 `--`。v5 的完整验收清单见 `docs/INTEGRATION_GUIDE.md`。