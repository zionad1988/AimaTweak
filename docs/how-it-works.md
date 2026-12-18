# How it works

## 1. Why a binary patch for the tabs?

爱玛出行 is a Flutter app. The tab bar and pages are Dart widgets compiled into
`lib/arm64-v8a/libapp.so` (AOT snapshot), not Java/Android views. An Xposed Java hook
cannot remove Dart widgets.

The module therefore ships (optionally) a patched `libapp.so`, and at runtime redirects
Flutter's AOT library path to a lib it controls. For other versions, it extracts the
**installed app's own** `libapp.so`, applies a small set of verified instruction patches
on-device, and uses that copy.

## 2. The nine patch points

In 5.9.6 the relevant code is `_MainStatefulWidgetState` (constructor and tab list setup)
and `_HomeTabBarWidgetState.build` (bottom bar item list). The patch:

| # | vaddr (5.9.6) | original | patched | purpose |
|---|---------------|----------|---------|---------|
| 0 | 0x176d13c | `bl PageRoutes.buildPage` | `mov x0, #0` | skip 社区 page build |
| 1 | 0x176d158 | `bl PageRoutes.buildPage` | `mov x0, #0` | skip 福利 page build |
| 2 | 0x176d174 | `bl PageRoutes.buildPage` | `mov x0, #0` | skip 服务 page build |
| 3 | 0x176d1b4 | `ldur x0, [fp, #-0x18]` | `ldur x0, [fp, #-8]` | page list slot 1 = 我的 |
| 4 | 0x176d1ec | `mov x2, #0xa` | `mov x2, #4` | page list length = 2 |
| 5 | 0x176d358 | `ldr x17, [x17, #0xa08]` | `ldr x17, [x17, #0xa20]` | tab label slot 1 = 我的 |
| 6 | 0x176d398 | `mov x0, #0xa` | `mov x0, #4` | tab label list length = 2 |
| 7 | 0x13e59a0 | `ldur x0, [fp, #-0x40]` | `ldur x0, [fp, #-0x58]` | bottom bar item 1 = 我的 |
| 8 | 0x13e59dc | `mov x0, #0xa` | `mov x0, #4` | bottom bar item count = 2 |

The first three patches leave `null` in pages 1..3 of the constructor; the later list
shrinking makes those entries unused. The bottom bar list and the PageView children
therefore both contain exactly two entries, in the same order: 爱车, 我的.

## 3. Dynamic patcher for other versions

`DynamicPatcher` does not trust fixed addresses:

1. Read the installed app's `ApplicationInfo.sourceDir` (and split APKs).
2. Find `lib/arm64-v8a/libapp.so` inside the APK and copy it to code cache.
3. For each of the nine sites, search for a **masked instruction signature** generated
   from 5.9.6:
   - `bl`/`b`/`b.cond` branch immediates are masked;
   - object-pool `add xN, x27, #page` and `ldr xN, [xN, #off]` immediates are masked;
   - `mov` immediates are masked;
   - registers, stack slots (`ldur/stur [fp, #...]`), `stp/str` and opcodes remain exact.
4. Every pattern must match exactly once. If a pattern is missing or ambiguous, abort.
5. Verify the three skipped `bl` instructions all target the same function (`PageRoutes.buildPage`).
6. Verify the matched sites are in the expected order/spans.
7. Apply patches, write the copy, and `System.load()`-probe it using a class from the
   target app's class loader. Only then point Flutter at it.

If anything fails, the original `libapp.so` is left untouched and the app keeps running.
Results are cached: `.ok` for a working patched copy; `.fail` for 24 hours when the
structure does not match.

## 4. Vendor LSPosed API compatibility

The target test device uses a reduced/obfuscated LSPosed compatibility layer. Its API
differs from standard Xposed in important signatures:

- `findAndHookMethod(...)` and `hookMethod(...)` return `XC_MethodHook$Unhook`, not `void`.
- `hookAllMethods(...)` returns `java.util.Set`, not `void`.
- `XC_MethodHook.beforeHookedMethod/afterHookedMethod` are `public`.
- `MethodHookParam` exposes public fields `args`, `thisObject`, `result`, `returnEarly`,
  `throwable`; there are no `getResult()/setResult()` methods.

`Module.SafeHook` wraps callbacks in try/catch. `Module.hook(...)` tries
`XposedBridge.hookAllMethods` → `XposedBridge.hookMethod` → string/class
`findAndHookMethod` overloads → reflective signature matching, so the module works on
both standard and reduced LSPosed builds.

## 5. Bluetooth keep-alive

- Hook `AimaApplication.onCreate` / `MainActivity.onResume` to start the app's existing
  `HeartbeatService` as a foreground service with a partial WakeLock.
- Hook `HeartbeatService.stopHeartbeat` so UI/navigation teardown does not kill the
  wake lock while a vehicle target is configured; internal timer replacement is allowed.
- `BleKeeper` periodically calls the plugin's own `scanRunable` when disconnected:
  12 s for the first 6 attempts, 60 s for the next 8, then 5 minutes.
- Register `ACTION_SCREEN_ON` / `ACTION_USER_PRESENT` to force an immediate retry.
- Increase FastBle retry count/connect timeout via reflection.
- Unbind/vehicle-switch (`clearBLE`, `unpair`, `other`) detaches the watchdog.

## 6. Sensor-unlock force gates

For 3.4+ three additional Dart `bl` calls that normally return a vehicle-config
bool are replaced with `mov x0,#0x20` (Dart true):

- `_autoUnlockWidget` visibility gate;
- `VehicleSingleFunctionSupportWidget` child for `customDistance`;
- `HomePreviewViewExtension.isSupportSensor` map closure.

This only removes the UI/config gates. If the vehicle firmware does not expose the
relevant BLE service, the switch may still fail. The sensor patch is independent:
if its signatures do not match, only the tab patch is applied.

## 7. Limitations

- The tab patch depends on the compiled Dart structure. If a new app version changes
  the tab code, the masked signatures will not match (safe skip), and the patterns must
  be regenerated from that version's `libapp.so` with `tools/gen_patterns.py`.
- The module does not bypass payment, signatures, server authorization, or security
  features.
- OEM battery managers may still kill the process; whitelist the app.
