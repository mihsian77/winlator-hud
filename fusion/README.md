# FusionHUD port (GPL-3.0)

This directory is a GPL-3.0 port of FusionHUD for Winlator Pulse, kept separate from the MIT-licensed
WinlatorHUD library in the parent repository. It is a standalone Gradle project under `fusion/`; the
parent `winlator-hud` and `demo` modules do not depend on it.

- `fusionhud/` — upstream FusionHUD library, kept verbatim from
  [The412Banner/FusionHUD](https://github.com/The412Banner/FusionHUD) (upstream `main` at `0d05bb95`).
- `pulse-bridge/` — Winlator Pulse host adapter: content-rect anchoring, preferences, drawer visibility
  gate, frame ticking and container form presets.
- `bridge-demo/` — standalone verification app using a fake `XServerView` and frame loop.

## License and attribution

GPL-3.0 — see [LICENSE](LICENSE). FusionHUD is © The412Banner and is used under GPL-3.0 with the
additional §7(b) attribution requirement in [ATTRIBUTION.md](ATTRIBUTION.md). Any app that ships this HUD
must keep the credit to The412Banner and the upstream link in its documentation and in an in-app
credits/about screen.

## Build

From this directory:

```bash
./gradlew :pulse-bridge:assembleRelease :bridge-demo:assembleDebug
```

See [PORTING.md](PORTING.md) for the bridge surface, container HUD mode mapping, preference precedence,
wiring checklist and known limitations.