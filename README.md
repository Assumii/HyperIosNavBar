# HyperIosNavBar (v1.1.0)

HyperOS 4 (Android 17) `system_server`-only LSPosed module (`libxposed` API 101–102).

### Changes in v1.1.0
- Control Home pill visibility directly via `NavigationBar0` `WindowToken` `SurfaceControl.setAlpha` so the pill stays visible during mid-swipe and appears on frame 0 of App launch without 200ms fade lag.
- Add `CompatChange.isEnabled` hook to disable forced Edge-to-Edge (`309578419`) for third-party apps alongside `MiuiNBIController`.

## Build

```powershell
powershell -ExecutionPolicy Bypass -File .\build.ps1
```