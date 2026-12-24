# PICO-GMS-VM（PICO 谷歌虚拟机）

专为 **PICO 设备（PICO OS 6.3+ / Android 16 / API 36, `arm64-v8a`）** 打造的 Android 应用虚拟机，核心目标：**解决在 PICO 设备中使用 Google 三件套（Google 服务框架 GSF + Google Play 服务 GMS + Google Play 商店）的问题**，让依赖 Google 服务的正版应用与游戏（已实测 Google Play 商店登录与直装、YouTube、《Pokémon Champions》等）可在 PICO 中免 Root 运行。

## 基于项目 / Upstream Attribution

本项目基于开源项目 **[Black00Z/Blacks-BlackBox](https://github.com/Black00Z/Blacks-BlackBox)**（上游源自 BlackBox / FBlackBox，Apache License 2.0）进行二次开发与 PICO OS / Android 16 专项适配。

原上游协议全文保留在 [THIRD_PARTY_LICENSE](THIRD_PARTY_LICENSE)。

## 核心解决的问题

- **PICO OS / Android 16 环境下 Google 三件套兼容**：
  - 修复 `queryIntentServices` 与 Android 13+ `long flags` 引发的 Direct Boot（`FileStorageUnavailableException`）崩溃。
  - 修复 Android 16 `checkPermissionForDevice` 权限校验与 `IUserManager` / `ICrossProfileApps` 代理。
  - 兼容 GMS v3 签名轮换与原生 `SigningInfo` 校验。
  - 基于真实 `/proc/<pid>/cmdline` 解析虚拟进程 UID，打通 GMS 一方服务鉴权与 GSF Gservices Checkin 写入。
  - 修复虚拟账号可见性（`BAccountManagerService`），支持官方 Google 账号登录与持久化。
- **Google Play 商店直接下载与虚拟机内静默安装**：
  - 修复多进程 `ContentProvider` 错装导致 `com.android.vending:background` 崩溃的问题。
  - 新增 `VirtualPackageInstallerProxy`，通过 `FileBridge` 接管 Play 商店下载的多分包（APK / Split APKs / Unity Asset Pack），免宿主机确认弹窗直接静默安装进虚拟机内部，并正确上报 `InstallSourceInfo`（`com.android.vending`）。
  - 优化多分包密度资源匹配逻辑，避免 PICO 屏幕密度下漏装资源分包。
- **PICO 空间单窗口体验**：
  - 保留虚拟应用独立根 Task（避免 `isTaskRoot()` 循环闪烁），并在拉起目标应用后自动关闭虚拟机过渡窗口，空间中只保留单个干净的应用窗口。

## 使用方式 / Usage

### 方式一：安装开源版 + 手动导入三件套（推荐）
1. 通过 `adb install` 或在 PICO 设备上直接安装编译好的 `PICO-GMS-VM` APK。
2. 自行准备与设备架构（`arm64-v8a`）匹配的官方正版 Google 三件套 APK：
   - `GoogleServicesFramework.apk`（Google 服务框架）
   - `GmsCore.apk`（Google Play 服务）
   - `Phonesky.apk`（Google Play 商店）
3. 打开 **PICO 谷歌虚拟机（PICO GMS VM）**，点击「添加应用」依次导入安装上述三个 APK。
4. 在虚拟机内打开 **Google Play 商店**，登录你本人的 Google 账号，即可直接在商店内搜索、下载并运行所需的正版应用与游戏。

### 方式二：本地自编译自动导入版（仅限个人学习与自用）
1. 克隆本仓库后，将自行准备的正版三件套 APK 放到本地目录 `app/src/main/assets/gms/`（文件名分别为 `GoogleServicesFramework.apk`、`GmsCore.apk`、`Phonesky.apk`）。
   - 该目录已在 [.gitignore](.gitignore) 中显式忽略，不会被提交至 Git 仓库。
2. 执行编译：
   ```bash
   ./gradlew :app:assembleDebug --no-daemon
   ```
3. 产物路径：`app/build/outputs/apk/debug/PICO-GMS-VM_<version>_arm64-v8a-debug.apk`。首次打开 App 时会自动将三件套安装进虚拟机内部。

## 合规声明 / Legal & Compliance Notice

- **不包含专有二进制**：本开源仓库**不包含、不分发、不提供下载**任何 Google 闭源专有软件（GSF / GMS / Google Play 商店 APK）或第三方应用安装包；所有专有组件均须由用户自行合法获取。
- **不绕过安全与版权机制**：本项目仅提供 Android 应用虚拟运行环境与系统 API 兼容层，不提供任何绕过 Google Play 正版校验（PairIP / LVL）、DRM 保护、付费限制或地区限制的功能。
- **使用责任**：本项目仅供技术研究与个人学习交流使用，请严格遵守所在地区法律法规以及 PICO、Google 与各应用开发者的服务条款。

## 开源协议 / License

- **本项目新增与改动的代码部分**采用 **[MIT but no Claude](LICENSE)** 协议（详见 [LICENSE](LICENSE)）。
- **上游 `Black00Z/Blacks-BlackBox` 原始代码部分**沿用 **Apache License 2.0**（详见 [THIRD_PARTY_LICENSE](THIRD_PARTY_LICENSE)）。
