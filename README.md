# AimaTweak

LSPosed module for **爱玛出行** (`com.adb.useroperation`).

它做两件事：

1. **精简首页底部 Tab**：只保留「爱车」和「我的」，并在启动时跳过社区、福利、服务三个页面的构建。
2. **蓝牙钥匙后台保活**：维持前台服务/WakeLock，后台断连后自动重扫重连，并尽量在亮屏/解锁时立即补连。
3. **强制显示感应解锁入口/设置页（尽力而为）**：绕过车辆配置里的 `distanceAdjustment` / `customDistance` 支持判断，让没有该入口的车辆也能看到并尝试开启感应解锁。注意：这只改 UI/配置门槛，**不能给车辆增加不存在的硬件或固件能力**。

> 本项目不包含 爱玛出行 APK、`libapp.so` 或任何反编译/补丁后的专有二进制。模块在运行时从**已安装的 App** 中读取它自己的 `libapp.so`，按特征匹配后在本机打补丁。请自行确认你对目标 App 的使用和修改符合当地法律及 App 用户协议。

## 功能

- 底部导航：`爱车` + `我的`。
- 启动时跳过 `社区 / 福利 / 服务` 三个 Flutter 页面的 `PageRoutes.buildPage`。
- 蓝牙前台服务保活、WakeLock、FastBle 重连增强。
- 断连重扫退避：12 秒 → 60 秒 → 5 分钟。
- 亮屏/解锁立即触发一次重连。
- 5.9.6 使用内置已验证补丁库；其他版本使用**带掩码的指令特征**在设备上现场匹配并打补丁，匹配失败会安全跳过。
- 感应解锁强制入口同样是特征匹配；车辆实际不支持时可能显示入口但开关/指令失败。

## 环境要求

- Root + LSPosed（本项目在 LSPosed 2.2.1 兼容层上验证过）。
- 目标 App：`com.adb.useroperation`（爱玛出行）。
- 构建：JDK 17、Android SDK Build-Tools 35.0.0、Android Platform 35。

## 构建

```bash
git clone https://github.com/zionad1988/AimaTweak.git
cd AimaTweak

export ANDROID_HOME=/path/to/android-sdk
./scripts/build.sh
```

产物在 `dist/AimaTweak-LSP-<version>.apk`。

可选：如果你有一份自己合法提取并已按 5.9.6 处理好的 `libapp.so`，可以放到：

```text
module/native/lib/arm64-v8a/libapp.so
```

构建脚本会把它嵌入模块，作为 5.9.6 的快速路径。**不要提交或分发这个文件**（`.gitignore` 已忽略）。

也可以用环境变量覆盖 SDK 路径：

```bash
BUILD_TOOLS="$ANDROID_HOME/build-tools/35.0.0" \
ANDROID_JAR="$ANDROID_HOME/platforms/android-35/android.jar" \
./scripts/build.sh
```

## GitHub Actions 自动构建 Release

仓库自带 `.github/workflows/release.yml`：

- 推送 `v*` 标签（例如 `v3.2`）→ 自动构建 APK、生成 `SHA256SUMS.txt`、创建 GitHub Release 并上传附件。
- 在 Actions 页面手动 `workflow_dispatch` → 只构建 APK 并上传为 Artifact，不创建 Release。

```bash
git tag v3.2
git push origin v3.2
```

Release 使用的签名文件是仓库内的公开测试发布密钥 `signing/aima-release.p12`（密码见 `scripts/build.sh`）。它只用于保证同一仓库的 APK 可以覆盖升级，不是敏感密钥；如果要在正式商店发布，请换成自己的私有签名。

## 安装

1. 安装 `dist/AimaTweak-LSP-*.apk`。
2. 打开 LSPosed → 模块 → 启用 **AimaTweak**。
3. 作用域勾选 **爱玛出行**（`com.adb.useroperation`）。
4. 重启目标 App；首次启动保持前台几秒。
5. 允许通知权限；把目标 App 的电池优化设为「无限制 / 允许后台运行」。

## 日志

LSPosed 日志中搜索 `AimaTweak`：

- `hooked: ...`：Hook 安装成功。
- `using bundled patched AOT`：使用内置补丁库。
- `dynamic patch: ...` / `using on-device patched AOT`：当前版本现场补丁成功。
- `dynamic patch: pattern X not unique/found`：当前版本 Tab 代码结构变化，安全跳过。
- `BLE watchdog attached`：蓝牙看门狗启动。

## 目录结构

```text
module/
  AndroidManifest.xml
  assets/xposed_init
  res/values/
  src/com/aima/tweak/       Java 源码（Hook、BLE、动态补丁）
  stubs/                    Xposed API 编译桩（不打包进 dex）
scripts/build.sh            无 Gradle 的手动构建脚本
tools/gen_patterns.py       从 libapp.so 生成 PatchPatterns.java
docs/how-it-works.md        原理、补丁点、兼容层说明
```

## 感应解锁强制入口（3.3+）

模块会尝试把三个 Dart 能力判断改为 `true`：

- 「更多设置」里的感应解锁入口；
- 感应解锁设置页的 `customDistance` 支持判断；
- 首页感应解锁快捷入口。

这只能绕过 App 的配置/付费/车型判断。如果车辆本身没有对应的 BLE 服务或固件不支持，入口可能出现但开启会失败。该功能默认开启；不需要时用旧版或自行移除 `SensorPatcher` 调用。

## 版本适配说明

- **5.9.6 / 5090600**：优先使用内置补丁库（如果构建时提供）；否则走动态补丁。
- **其他版本**：`DynamicPatcher` 从已安装 APK 解出当前 `libapp.so`，用 9 组带掩码的 ARM64 指令特征定位补丁点：
  - 允许对象池偏移、`bl`/`b.eq` 分支偏移、`mov` 立即数变化；
  - 保留寄存器、栈槽位等关键字段做精确校验；
  - 9 个点必须全部唯一命中且通过布局/调用目标检查，才会应用。
- 如果新版本改了 Tab 页数、顺序或相关寄存器/栈布局，匹配会失败并**安全跳过**，不会修改或损坏 App。此时需要用新版 APK 重新生成特征和补丁。

## 免责声明

本项目仅供学习、研究和**个人设备上的互操作性修改**使用，与爱玛出行及其关联公司无关。请勿用于绕过付费、破坏安全机制或商业分发。使用本模块造成的任何问题由使用者自行承担；请先备份数据并确认可恢复。

## License

MIT，见 [LICENSE](LICENSE)。
