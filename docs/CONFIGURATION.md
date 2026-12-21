# 配置说明

v5.0 没有设置界面和逐项配置弹窗，配置入口是公开静态方法与 SharedPreferences。

## 初始化与切换

```java
WinlatorHUD.init(activity);
WinlatorHUD.setGameInfo("DXVK", "1280x720", "Wine 10.2");
WinlatorHUD.setContentView(xServerView);
WinlatorHUD.setFormPreset(WinlatorHUD.FORM_HANDHELD);
WinlatorHUD.setTheme(WinlatorHUD.THEME_OBSIDIAN);
WinlatorHUD.setHudMovable(false);
```

## SharedPreferences

文件：`winlator_hud_v5`（应用私有）。

| 键 | 类型 | 含义 |
|----|------|------|
| `theme` | int | 0/1/2 对应 G2/H2/E2 |
| `form` | int | 0/1/2/3 对应四种形态 |
| `locked` | boolean | HUD 是否锁定位置 |
| `pos_user` | boolean | 用户是否手动拖过位置 |
| `pos_x`, `pos_y` | float | 拖动后的位置（decor 坐标） |

`pos_user=false` 时按当前形态与内容区自动布局（内容区变化或旋转后重新贴位）；`pos_user=true` 时夹回内容区矩形内。

## 数据口径开关

v5 不提供逐指标位掩码开关。某项数据读不到时整行隐藏并按可用项重排；诊断台底部的 `SRC` 行显示当前数据源与不可用项。帧预算线随屏幕刷新率调整，最低按 60Hz（约 16.7ms）计算。

## 主题与自定义

三套内置主题由代码内 `Theme` 令牌定义（背景渐变、描边、文字、告警色、圆角等）。令牌级自定义主题编辑、静态预览、重置、JSON 导入导出和每容器主题覆盖尚未实现，待后续版本补充。