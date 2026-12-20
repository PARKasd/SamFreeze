# SamFreeze

An Android app to **freeze** (disable) and **unfreeze** (re-enable) installed apps without uninstalling them or touching `/system`. Freezing runs through **Root** or **Shizuku**, and three home-screen widgets let you toggle an app's frozen state, install or uninstall a chosen APK, or force-stop a group of apps in one tap.

SamFreeze is built for Samsung One UI devices but works on any Android 8.0+ device with a supported root solution or Shizuku.

## Features

### Freeze & Unfreeze
- Lists every installed app (user and system), with live state read directly from `PackageManager` — so it stays correct after reboots, system updates, or changes made by other tools.
- Freeze = `pm disable-user --user 0 <package>`, unfreeze = `pm enable --user 0 <package>`. The app stays installed and its data is left untouched.
- Search by app name or package name, and filter by **User**, **System**, **All**, or **Frozen**.
- Multi-select for batch freeze / unfreeze, with progress and a success/failure summary, plus an **Unfreeze All** action.
- App details screen: status, type, version, UID, whether it is currently running, storage size, APK path, freeze/unfreeze, open app, system App Info, force stop, per-app cache clear, and an optional soft uninstall for the current user (off by default).
- Star favorites from the app details screen; Settings offers package-name display, risk-level dots, confirm-before-freeze, and refresh-on-resume toggles.

### Root & Shizuku
- **Root** via `su` (Magisk, KernelSU, KernelSU-Next, APatch, etc.), using one persistent shell for speed and safety.
- **Official Shizuku support** through the official `dev.rikka.shizuku` API and a user service, for devices without root (Shizuku started via Wireless Debugging / ADB).
- Settings → **Execution mode**: **Auto** (prefers Root and falls back to Shizuku), **Root**, or **Shizuku**. The active backend and Shizuku status (not running / permission required / granted) are shown in Settings, with a button to request Shizuku permission.

### Samsung OTA Update Block
- Settings → **Samsung OTA Update Block** toggles Samsung's OTA update packages (`com.sec.android.soagent` and `com.wssyncmldm`) through Root or Shizuku, showing whether updates are **Blocked**, **Active**, **Partially blocked**, or **Not installed** (Samsung devices only).
- State is read back from `PackageManager` after each change. Blocking pauses OS and security updates until you turn it off again.

### Custom APK Install / Uninstall Toggle
- Settings → **APK Install / Uninstall Toggle** saves a copy of a user-picked `.apk` inside the app's internal storage and switches between installed and uninstalled with Root or Shizuku (`pm install -r -S <size>` streaming the APK over stdin/Binder FD, and `pm uninstall <package>`) without opening PackageInstaller.
- Shows the selected app's label, package name, version, and size, and verifies real install state via `PackageManager`. Critical and launcher packages are blocked from uninstall.

### Freeze Levels (UAD-NG)
- **Freeze Levels** screen groups installed apps by [Universal Android Debloater Next Generation](https://github.com/Universal-Debloater-Alliance/universal-android-debloater-next-generation) removal-safety ratings: **Recommended**, **Advanced**, **Expert**, and **Unsafe**.
- Each package comes with a description of what it does, so you can decide before freezing. Apps in a level can be frozen in batch.
- A bundled snapshot works offline; **Update debloat list** in the Freeze Levels screen downloads the latest UAD-NG list from GitHub when you ask for it.

### Home-Screen Widgets
- **App Freeze Toggle widget** — bind one app to a 1×1 home-screen tile (chosen in a searchable configuration screen when the widget is placed, and reconfigurable later). Tapping the tile freezes or unfreezes that app, with **ACTIVE** / **FROZEN** badges and error states if the app is removed or protected.
- **Force Stop widget** — one tap runs your **Quick Stop list** and force-stops all apps in it in bulk, without opening the app.
- **APK Install Toggle widget** — a home-screen tile for the **Custom APK** selected in Settings. Tapping it installs the APK when it is not installed and uninstalls it when it is installed, via Root or Shizuku. With no APK selected (or the saved file missing), tapping opens SamFreeze's Settings tab.

### Quick Stop
- The **Quick Stop** tab lets you build a persistent list of apps to force-stop in bulk, with filters for **Running**, **User**, **System**, and **Selected** apps.
- Force-stopping only stops running processes; it is not the same as freezing, and the app explains the difference.

### Backup & Restore
- Export your frozen-app list and Quick Stop list to a JSON file, and import it later to restore them. Uses the system file picker (Storage Access Framework) and never touches app data.

### Appearance & Language
- Light, dark, or match-device theme, in a clean Material 3 / Samsung-style interface.
- **English, Korean, and Japanese** UI.

## Safety

- **Protected packages are hidden and hard-blocked.** Critical system packages (SystemUI, Settings, package installer, permission controllers, `android`, the active launcher) never appear in any list and are rejected before a command is built.
- **No arbitrary shell.** Every shell command is constructed in one file (`root/Commands.kt`), and each package name is validated against a strict package-name pattern before it can reach `su` or Shizuku.
- **State is always re-verified.** After each operation, the app re-reads the actual enabled state from `PackageManager` instead of assuming the command worked.
- **Nothing phones home.** There is no telemetry or analytics. The app declares `INTERNET` only for the optional, user-initiated UAD-NG debloat-list download in the Freeze Levels screen; app backups are stored wherever you choose.

## Requirements

- Android 8.0 (API 26) or newer
- One of:
  - Root access via Magisk, KernelSU, KernelSU-Next, APatch, or another `su` provider
  - [Shizuku](https://shizuku.rikka.app/) (started via Wireless Debugging / ADB) with permission granted to SamFreeze

## Installation

Download the latest APK from [GitHub Releases](https://github.com/PARKasd/SamFreeze/releases).

> The v2.1.0 release APK (`SamFreeze-v2.1.0-debug.apk`) is **debug-signed** (package `com.samfreeze.app.debug`) and is intended for testing; it will not upgrade over a release-signed install.

## Building

You need JDK 17 and the Android SDK (Platform 35, Build-Tools 35.x). The Gradle wrapper downloads Gradle 8.9 automatically.

```bash
./gradlew assembleDebug      # app/build/outputs/apk/debug/app-debug.apk
./gradlew assembleRelease    # requires signing env vars, see below
```

- The debug build uses the application ID suffix `.debug` (`com.samfreeze.app.debug`).
- The release build is minified with R8 and reads signing settings from environment variables (`KEYSTORE_FILE`, `KEYSTORE_PASSWORD`, `KEY_ALIAS`, `KEY_PASSWORD`). See `app/build.gradle.kts` for the `signingConfigs` block. Never commit a keystore.
- A sample tag-triggered release workflow is included at `.github/release-workflow.yml.example`.

## Project Structure

```
app/src/main/java/com/samfreeze/app/
├── SamFreezeApp.kt          — Application subclass holding shared repositories
├── root/                    — RootShell, ShizukuShell, PrivilegeExecutor, Commands, BootCompletedReceiver
├── shizuku/                 — ShellUserService (Shizuku UserService)
├── data/                    — PackageRepository, PreferencesRepository, UadListRepository, StatsRepository, CustomApkRepository
├── model/                   — AppInfo, FreezeLevel, UadPackageInfo
├── util/                    — PackageUtils (name validation), ProtectedPackages
├── ui/                      — MainActivity, AppDetailsActivity, LevelsActivity, SettingsActivity, theme
├── widget/                  — App Freeze Toggle, APK Install Toggle, and Force Stop widget providers + config activity
└── work/                    — CacheClearWorker (WorkManager)
```

## Credits

- Created and developed by [PARKasd](https://github.com/PARKasd)
- Debloat list and package descriptions from [Universal Android Debloater Next Generation (UAD-NG)](https://github.com/Universal-Debloater-Alliance/universal-android-debloater-next-generation)

---

Made with 🤍 by [PARKasd](https://github.com/PARKasd) · [github.com/PARKasd/SamFreeze](https://github.com/PARKasd/SamFreeze)
