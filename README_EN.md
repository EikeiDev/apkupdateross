<div align="center">

<img src="app/src/main/res/mipmap-xxxhdpi/ic_launcher.png" width="96" alt="APKUpdater OSS" />

# APKUpdater OSS

**Open-source Android app update manager across independent stores and git repositories**

<p>
  <a href="https://github.com/EikeiDev/apkupdateross/releases/latest">
    <img src="https://img.shields.io/github/v/release/EikeiDev/apkupdateross?style=flat-square&logo=github&label=Release&color=74D7B2" alt="Latest Release" />
  </a>
  <a href="https://github.com/EikeiDev/apkupdateross/releases">
    <img src="https://img.shields.io/github/downloads/EikeiDev/apkupdateross/total?style=flat-square&label=Downloads&color=4E9AF1" alt="Downloads" />
  </a>
  <img src="https://img.shields.io/badge/Android-7.0%2B%20(API%2024)-3DDC84?style=flat-square&logo=android&logoColor=white" alt="Android 7.0+" />
  <img src="https://img.shields.io/badge/Kotlin-Jetpack%20Compose-7F52FF?style=flat-square&logo=kotlin&logoColor=white" alt="Kotlin & Jetpack Compose" />
  <a href="LICENSE">
    <img src="https://img.shields.io/badge/License-GPL%20v3.0-blue?style=flat-square" alt="GPL v3.0" />
  </a>
</p>

<p>
  <a href="README.md">🇷🇺 Русский</a> &nbsp;·&nbsp; <strong>🇬🇧 English</strong>
</p>

<p>
  <a href="#features">Features</a> &nbsp;·&nbsp;
  <a href="#update-sources">Sources</a> &nbsp;·&nbsp;
  <a href="#settings">Settings</a> &nbsp;·&nbsp;
  <a href="#installation">Installation</a> &nbsp;·&nbsp;
  <a href="#build-from-source">Build</a> &nbsp;·&nbsp;
  <a href="#support-development">Support</a>
</p>

</div>

---

**APKUpdater OSS** helps you discover, download, and install Android app updates without being locked into a single store. It queries multiple independent sources in parallel, groups matching updates into one clean card per app, and gives you full control over where your updates come from.

This project is a heavily reworked fork of the original [APKUpdater](https://github.com/rumboalla/apkupdater) by [rumboalla](https://github.com/rumboalla). It uses the `com.apkupdateross` package ID so it can coexist alongside the original app, and supports phones, tablets, and Android TV devices.

---

## Features

### Update Discovery & Control
- **14 update sources in one place** — matching updates from multiple stores are grouped into a single card where you can switch sources in one tap.
- **Source priority, pinning & per-app filtering** — define your preferred ranking order when versions match, pin a source, hide specific sources for an app, or restrict an app to a single exclusive source (e.g. RuStore only).
- **Release type filtering** — localized `Stable`, `Beta`, `Alpha`, and `Pre-release` badges with independent toggles to hide pre-release builds.
- **Flexible sorting & filtering** — persistent sorting across restarts (including grouping updates by source), source filter chips, single-app checks from the `Apps` tab, scan cancellation, and per-source retry for failed checks.
- **Ignore controls & gestures** — hide specific versions, sources, or entire apps (including future updates) via menus or configurable swipe gestures.
- **4PDA integration** — optional source with build preference (originals / mods / ask), manual and batch topic binding, per-app exclusion, release post notes, and built-in sign-in for direct APK downloads.
- **Smart custom git repositories** — paste a GitHub, GitLab, or Codeberg URL (or share it directly from your browser) to automatically detect the package, releases, and compatible APK.

### Installation & Packages
- **Three install modes** — standard Android `Session Installer`, **Root**, and **Shizuku** with live permission/access diagnostics.
- **Batch updates** — install all available updates at once via the `Update all` action.
- **Local package installer** — install local `APK`, `XAPK`, `APKS`, and `APKM` archives using your active install mode, either from Settings or via Android's "Open with" menu.
- **APK backup** — export installed apps directly from the `Apps` tab to your downloads folder (including packing split APKs into `.apks`).
- **Clear failure diagnostics** — human-readable error messages for signature mismatches, low storage, device/Android incompatibility, downgrade blocks, and corrupted APKs.
- **History & self-updates** — full update/install activity log plus built-in self-update dialogs with formatted changelogs.

### Automation & Networking
- **Scheduled background checks** — configurable frequency, check hour, and Wi-Fi-only option.
- **Unattended auto-install** — automatically download and install updates in the background via Root or Shizuku (with an optional Wi-Fi-only install guard).
- **Granular notifications** — separate toggles for available updates, successful auto-installs, errors, and no-update checks.
- **Proxy & timeouts** — global HTTP / SOCKS5 proxy support (with optional credentials and built-in latency test), default source timeout, and dedicated Google Play timeout.

### Interface & Customization
- **Material 3 & Material You** — System, Dark, Light, and Custom themes (accent, background, cards, bottom bar) plus dynamic colors on Android 12+.
- **Flexible cards & layouts** — compact mode, expand cards by default, show "What's new" previews on collapsed cards, and customizable portrait/landscape grid column counts.
- **In-app language switcher** — switch between System, English, Russian, Simplified Chinese (`简体中文`), and Traditional Chinese (`繁體中文`) without changing the device language (plus Android 13+ system per-app language support).
- **Data & diagnostics** — custom download folder picker, download and store cache cleanup, settings backup/restore (excluding secrets), and one-tap app list / log export.

---

## Update Sources

### Code Repositories

| Source | Default | Capabilities |
| --- | :---: | --- |
| **GitHub** | On | Releases, `pre-release` detection, URL auto-detection, custom repositories, optional API token |
| **GitLab** | On | Releases, URL auto-detection, custom repositories, optional API token |
| **Codeberg** | On | Releases, URL auto-detection, custom repositories, optional API token |

### App Stores

| Source | Default | Capabilities |
| --- | :---: | --- |
| **Google Play** | On | Search & updates via Aurora GPlayApi, device language support, automatic session rotation on HTTP 429 |
| **RuStore** | On | Search, updates, changelogs, direct downloads, and 404 cache reset |
| **F-Droid / IzzyOnDroid** | On | Built-in and custom F-Droid repositories, suggested/stable release checks |
| **APKPure** | On | Search, updates, and release filtering |
| **Aptoide** | On | Search and updates from the public catalog |
| **APKMirror** | Off | Search, updates, `APKM` / split packages, ABI matching, and interactive Cloudflare verification |
| **APK20** | Off | Search, APK variants, and compatibility checks |
| **Uptodown** | Off | Search, `APK` / `XAPK` / `APKS`, direct download, and WebView fallback |
| **AppGallery (Huawei)** | Off | Search and updates with full region picker (`Auto` or any ISO country) |
| **Galaxy Store (Samsung)** | On | Search and updates for International and China (CN) catalogs |
| **4PDA** | Off | Search and updates from 4PDA forum topics, original/mod build filter, topic binding, release notes, and direct downloads after sign-in |

> [!NOTE]
> Sources marked **Off** can be enabled anytime in **Settings → Sources**. Third-party stores rely on public APIs or web pages and may occasionally rate-limit or change structure on their end.

---

## Settings

| Category | What's Inside |
| --- | --- |
| **Sources** | App stores (including 4PDA & build preferences), GitHub / GitLab / Codeberg tokens, custom git & F-Droid repositories, AppGallery & Galaxy Store regions |
| **Updates** | `Alpha` / `Beta` / `Pre-release` filters, source priority, pinned & hidden app sources, startup check, ignored updates, history, and metrics |
| **Notifications** | Background check schedule, Wi-Fi-only checks, automatic installation (Root / Shizuku), and notification event toggles |
| **Install** | Installation method (System installer, Root, Shizuku) and live access checks |
| **Interface** | In-app language, theme & Material You, custom colors, default card expansion & "What's new" preview, swipe gestures, text animations, compact mode, and grid columns |
| **Network** | Default source & Google Play timeouts, HTTP / SOCKS5 proxy configuration, and connection test |
| **Data & diagnostics** | Local package installer, save folder selection, cache cleanup, settings export/import, app list & log copy |
| **About** | App version, GitHub & donation links, GPL v3.0 license, and credits |

---

## Installation

1. Open **[Releases](https://github.com/EikeiDev/apkupdateross/releases/latest)**.
2. Download `com.apkupdateross-release.apk`.
3. Install the APK and allow installs from unknown sources if prompted by Android.

**Requirements:** Android **7.0 Nougat (API 24)** or newer.

> [!IMPORTANT]
> Debug and Release builds use different signing keys, so Android cannot install a release APK over a debug build. To switch, export your settings, uninstall the debug build, install the release APK, and import your settings back.

---

## Build from Source

Requires **JDK 17** and **Android SDK (compileSdk 35)**.

```bash
# Windows
.\gradlew.bat testDebugUnitTest assembleDebug
.\gradlew.bat assembleRelease

# Linux / macOS
./gradlew testDebugUnitTest assembleDebug
./gradlew assembleRelease
```

Output APKs are generated at:

```text
app/build/outputs/apk/debug/com.apkupdateross-debug.apk
app/build/outputs/apk/release/com.apkupdateross-release.apk
```

<details>
<summary><strong>Release signing configuration (local.properties)</strong></summary>

`assembleRelease` requires a signing keystore configured in `local.properties` at the project root:

```properties
keystore.file=release.jks
keystore.password=your_store_password
keystore.keyalias=your_key_alias
keystore.keypassword=your_key_password
```

Without these properties, `assembleRelease` will fail with a configuration error, while `assembleDebug` builds using the standard debug keystore.

</details>

---

## Security & Privacy

- **Zero ads, zero telemetry** — no ad SDKs, trackers, or analytics are included.
- **Direct from sources** — APKUpdater OSS is not an app store and does not host APK files; all metadata and downloads come directly from the sources you enable.
- **Safe settings export** — API tokens (GitHub, GitLab, Codeberg), proxy credentials, Google Play and 4PDA session data, and transient caches are automatically excluded from exported backups.
- **Transparent installs** — in standard mode, Android always prompts for install confirmation; unattended installs are only active when you explicitly configure Root or Shizuku.

> [!TIP]
> Always verify the selected source inside an update card before installing, especially when an update is sourced from a third-party catalog rather than the developer's official release page.

---

## Support Development

If **APKUpdater OSS** is useful to you, consider supporting continued development:

| Method | Details |
| --- | --- |
| **DonationAlerts** | [donationalerts.com/r/eikeidev](https://www.donationalerts.com/r/eikeidev) |
| **BTC** | `12E586ZRxrYDTPy6A1LDHQ1AvZku6Ggx9x` |
| **GRAM / TON** | `UQDgDs-0LDZFFq54ZR3UtJAIK_oSfT4cmkY-tyjeMSxcSX1i` |
| **USDT (BEP-20 / ERC-20)** | `0xc75986e1460cc232f74b9a600b9c0e41dfa644f7` |

<details open>
<summary><strong>QR codes for quick transfers</strong></summary>

<br />

| DonationAlerts | BTC | GRAM / TON | USDT (BEP-20 / ERC-20) |
| :---: | :---: | :---: | :---: |
| <img src="https://quickchart.io/qr?size=200&margin=2&ecLevel=M&dark=111315&light=ffffff&text=https%3A%2F%2Fwww.donationalerts.com%2Fr%2Feikeidev" width="140" alt="DonationAlerts QR" /> | <img src="https://quickchart.io/qr?size=200&margin=2&ecLevel=M&dark=111315&light=ffffff&text=12E586ZRxrYDTPy6A1LDHQ1AvZku6Ggx9x" width="140" alt="BTC QR" /> | <img src="https://quickchart.io/qr?size=200&margin=2&ecLevel=M&dark=111315&light=ffffff&text=UQDgDs-0LDZFFq54ZR3UtJAIK_oSfT4cmkY-tyjeMSxcSX1i" width="140" alt="GRAM / TON QR" /> | <img src="https://quickchart.io/qr?size=200&margin=2&ecLevel=M&dark=111315&light=ffffff&text=0xc75986e1460cc232f74b9a600b9c0e41dfa644f7" width="140" alt="USDT QR" /> |

</details>

> [!CAUTION]
> Always double-check the transfer network in your wallet before sending cryptocurrency.

---

## Translations & License

The app ships with full **English**, **Russian**, **Simplified Chinese (`简体中文`)**, and **Traditional Chinese (`繁體中文`)** localizations, verified for key and placeholder parity via automated unit tests.

- **APKUpdater OSS** — Copyright © 2026 [NotDev (EikeiDev)](https://github.com/EikeiDev)
- **Original APKUpdater** — Copyright © 2016–2024 [rumboalla](https://github.com/rumboalla)

Licensed under the **[GNU General Public License v3.0](LICENSE)**.
