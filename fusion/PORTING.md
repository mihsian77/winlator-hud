# Winlator Pulse port (pulse-bridge)

This directory is a GPL-3.0 port derived from
[The412Banner/FusionHUD](https://github.com/The412Banner/FusionHUD). FusionHUD is © The412Banner and is
used under GPL-3.0 with the additional §7(b) attribution requirement in [`ATTRIBUTION.md`](ATTRIBUTION.md).
Any app that ships this HUD must keep the credit to The412Banner and the upstream link in its
documentation and in an in-app credits/about screen.

It builds as a standalone Gradle project under `fusion/` so it does not link with the MIT-licensed
WinlatorHUD modules.

- `fusionhud/` — upstream library, kept verbatim so fixes can sync by copying files.
- `pulse-bridge/` — Pulse-only host adapter (GPL-3.0, not wired into the Pulse tree yet).
- `bridge-demo/` — standalone verification app with a fake `XServerView` and frame loop.

## What the bridge adds on top of upstream

Upstream `FusionHudView` is a plain overlay view: it self-refreshes metrics, cycles sizes on tap,
drags on scroll and locks on long-press. The bridge supplies what a Winlator-style host still needs:

- `init(Activity)` / `release()` / `recordFrame()` / `setContentView(XServerView)` /
  `setVisibilityGate(...)` / `setFormPreset(0..3)` / `setGameInfo(...)`.
- Drawer visibility gate: HUD becomes `INVISIBLE` while the gate returns true.
- Content-rect anchoring: reads `XServerView.getRenderer().getContentRect(Rect)` by reflection (same
  contract as the built-in WinlatorHUD, so Pulse's existing `proguard-rules.pro` keep rule applies);
  falls back to the full XServerView when absent.
- Prefs `winlator_hud_fusion`: `hudSize`, `hudLocked`, `posFromUser`, `posX`, `posY`.
- Frame tick: Pulse calls `PulseFusionHud.recordFrame()` from `GLRenderer` where it currently calls
  `WinlatorHUD.recordFrame()`.

## Container preset mapping

Pulse container HUD modes 3..6 are four slots; FusionHUD ships six sizes. The bridge seeds one of four
sizes from the container mode, after which a tap on the HUD still cycles all six sizes:

| Pulse mode | Form | FusionHUD size token |
|---|---|---|
| 3 | 掌机仪表 | `full` |
| 4 | 微光胶囊 | `pill` |
| 5 | 边缘轨 | `bar` |
| 6 | 诊断台 | `mega` |

FusionHUD has no vertical rail or full diagnostic table; `bar` is its single-line strip and `mega` its
most detailed layout. Do not call the mapping pixel-equivalent to WinlatorHUD.

`setFormPreset()` writes the mapped size into prefs. `init()` restores the saved size, lock and
position. To let a user's tap-cycled size survive the next launch, call `setFormPreset()` only when the
container's configured HUD mode changes (or on first launch), not unconditionally after every `init()`.
The bridge demo omits it for this reason.

`bar` is forced to `hudScale=70` in the bridge config: at 100% the single-line strip is wider than a
2240 px content rect at 560 dpi (iQOO Neo9, 2800x1260). At 70% it measures about 1980 px wide and is
centered with roughly 130 px margins inside the content rect. Other sizes keep 100%.

## Wiring checklist for Pulse (not applied yet)

1. Add `include ':fusionhud'`, `include ':pulse-bridge'` and the two module directories to the Pulse
   Gradle build (names can be prefixed if needed to avoid collisions).
2. In `XServerDisplayActivity` replace the `WinlatorHUD.*` block for a test build with:
   `PulseFusionHud.setGameInfo(...)`, `setContentView(xServerView)`, `setVisibilityGate(...)`,
   `if (PulseFusionHud.init(this)) PulseFusionHud.setFormPreset(hudMode - 3)`; call
   `setFormPreset` only when the container HUD mode is seeded/changed if tap-cycled size should persist.
3. Call `PulseFusionHud.release()` in `onDestroy` next to the existing `WinlatorHUD.release()`.
4. In `GLRenderer`, replace `WinlatorHUD.recordFrame()` with `PulseFusionHud.recordFrame()`.
5. Add the FusionHUD credit line (`PulseFusionHud.CREDIT`) to the app's about/credits screen.
6. Keep `GLRenderer.getContentRect(Rect)` in `proguard-rules.pro` so reflection survives R8.

## Known limitations

- Not compiled against the Pulse app yet; builds standalone against `:fusionhud` in `bridge-demo`.
- `resolution` in `setGameInfo` is stored but FusionHUD's resolution readout comes from the display,
  not the container size (observed `2680x1260 @120Hz` on a 2800x1260 screen for a 1280x720 container).
- Only three scalar preferences are bridged; the rest of FusionHUD's config string stays at the
  bridge's defaults (`showGpuTemp=1,showFPSGraph=1,showBatteryTemp=1`).
- Power readout is unreliable while charging on iQOO Neo9: observed `80.1W`, `35.6W`, `26.7W`,
  `0.1W` in quick succession while the battery stayed at 100%. It behaves like charge current × voltage
  without excluding charging; WinlatorHUD's own policy is to show charge state instead of a wattage
  while plugged. Treat the power figure as unreliable while charging; unlike WinlatorHUD's built-in
  HUD it does not switch to a charge-state label.
- No vertical rail / diagnostic table, and no three visual themes like WinlatorHUD's G2/H2/E2.
- GPL-3.0 obligations apply to any APK that links this bridge; the LGPL-2.1 Pulse tree stays untouched
  until a dedicated test branch integrates it.

## Verified behavior (iQOO Neo9 V2338A, Android 14, 2800x1260, 560 dpi)

Verified with `bridge-demo` (fake XServerView content rect 2240x1260 at x=340..2580):

- All six sizes render and tap-cycle: Tiles, Pill, Minimal, Mega, Bar, Full.
- Content-rect anchoring: Full sits 12dp inside the content rect (not physical screen edge); Pill is
  centered at the top of the content rect; Bar is centered at the bottom.
- Bar was clipped at 100% scale; after the 70% scale bridge workaround it fits fully inside the content
  rect (about x=469..2449, content x=340..2580).
- Drag moves the HUD and clamps inside the content rect; long-press toggles lock, and a locked HUD
  ignores drags.
- `hudSize`, `hudLocked`, `posFromUser`, `posX`, `posY` survive force-stop/relaunch when the host
  does not overwrite the size via `setFormPreset`; verified with Bar locked at the bottom.
- Build: `:bridge-demo:assembleDebug` succeeds.
- Not yet verified: integration inside the real Pulse app (Gradle merge, drawer gate, R8),
  high-refresh or non-16:9 content rects on other devices.
