#!/usr/bin/env bash
# 公共 API 签名冒烟校验：对编译产物跑 javap，确认对外 API 签名完整，
# 防止重构时悄悄改掉公开签名（ABI 回归闸门）。
# 用法：./scripts/api-smoke.sh   （内部会先调 verify-local.sh 产出 class）
set -euo pipefail
cd "$(dirname "$0")/.."

./scripts/verify-local.sh >/dev/null

OUT="$HOME/.cache/winlator-hud-verify/out"
[ -d "$OUT" ] || { echo "找不到编译产物 $OUT"; exit 1; }

JAVAP="${JAVAP:-}"
[ -n "$JAVAP" ] || JAVAP=$(command -v javap || true)
[ -n "$JAVAP" ] || JAVAP=$(find "$HOME/.cache/winlator-hud-verify" -name javap -type f 2>/dev/null | head -1 || true)
[ -n "$JAVAP" ] || JAVAP=$(ls "$HOME"/Doubao/chats/*/output/verify-tools/jdk-17*/bin/javap 2>/dev/null | head -1 || true)
[ -n "$JAVAP" ] || { echo "找不到 javap，请用 JAVAP=/path/to/javap 指定"; exit 1; }

API_DUMP=$("$JAVAP" -classpath "$OUT" -public com.winlator.hud.WinlatorHUD)

need() {
  if ! grep -qF "$1" <<<"$API_DUMP"; then
    echo "缺少 API: $1"
    exit 1
  fi
}

need "public static boolean init(android.app.Activity)"
need "public static boolean init(android.app.Activity, int, int, int)"
need "public static boolean isRunning()"
need "public static void release()"
need "public static void recordFrame()"
need "public static void setPresentedFps(float)"
need "public static void setTargetPid(int)"
need "public static void setGameInfo(java.lang.String, java.lang.String, java.lang.String)"
need "public static void setMetricVisible(int, boolean)"
need "public static void setFormPreset(int)"
need "public static void setRibbonExpanded(boolean)"
need "public static java.lang.String getGpuModel()"
need "public static void setGlowEnabled(boolean)"
need "public static void setHudMovable(boolean)"
need "public static void setHudScale(float)"
need "public static void setHudOpacity(float)"
need "public static void setSkin(int)"
need "public static void setOutlineLevel(int)"
need "FORM_HANDHELD"
need "FORM_DRAWER"
need "FORM_CANVAS"
need "FORM_RIBBON"
need "SKIN_NEON"

echo "API 冒烟通过"
