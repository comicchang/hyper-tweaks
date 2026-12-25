<div align="center">

<img src="docs/assets/icon.svg" width="84" height="84" alt="HyperTweaks Icon" />

# hyper-tweaks (HyperTweaks)

**A lightweight (~160 KB), zero-dependency Xposed / Vector enhancement suite for Xiaomi HyperOS: combines CarWith cast unlock, Quick Search Box Google & local smart recall/ranking, NFC door-card cycling, and iOS ANCS bidirectional notification bridge in one modular APK without touching `system_server`.**

[简体中文](README.md) | **English**

[![License: MITNC-1.1](https://img.shields.io/badge/License-MITNC--1.1-red.svg)](LICENSE)
[![Xposed / Vector](https://img.shields.io/badge/Hook-LSPosed%20%2F%20Vector-orange.svg)](#setup)
[![Target: HyperOS](https://img.shields.io/badge/Target-HyperOS-blue.svg)](#included-modules)
[![EvaUI](https://img.shields.io/badge/UI-EvaUI%20Dual%20Skin-3482ff.svg)](#included-modules)

[Included Modules](#included-modules) · [Architecture](#architecture) · [Setup](#setup) · [Build & Verify](#build--verify)

</div>

---

## Included Modules

This repository consolidates and supersedes three former standalone HyperOS tweaks (all archived):

| Tab | Target Scope(s) | Capabilities | Former Repo (Archived) |
|---|---|---|---|
| **CarWith** | `com.miui.carlink` | Unlocks CarWith head-unit projection whitelist and fullscreen gate, with per-app allowlist and built-in banking/finance app safety filter | [carwith-all-apps](https://github.com/comicchang/carwith-all-apps) |
| **Search Plus** | `com.android.quicksearchbox` | Locks Google as web search engine (opens in system default browser), blocks H5 cloud suggestions locally, subprocess local app recall (Chinese, pinyin initials, mixed pinyin, package segments, 1-edit typo), offline 7-dimension zero-keyword recommendations, 3-day click Top Hit learning, built-in algorithm inspector & simulator, ad/mini-game removal | [hyper-search-plus](https://github.com/comicchang/hyper-search-plus) |
| **NFC Cycle** | `com.android.nfc`, `com.miui.tsmclient` | Door-access cards only (excludes transit, bank, car keys); holds active card during reader contact and cycles to the next card only after explicit removal confirmation, screen-off capable | [hyper-nfc-cycle](https://github.com/comicchang/hyper-nfc-cycle) |
| **iOS ANCS** | `com.milink.service` | Unlocks HyperOS 4 bidirectional iOS ANCS notification whitelist, filters BLE reconnect `PreExisting`/stale floods, in-memory SHA-256 LRU dedup, 75+ offline local app icon mappings, and deterministic offline initial badges (zero extra permissions/network) | Built-in Clean-Room |

## Architecture

<p align="center">
  <img src="docs/assets/architecture-overview.svg" alt="HyperTweaks Architecture" width="100%" />
</p>

- [MainHook.java](src/com/ooxxcc/hypertweaks/MainHook.java) dispatches strictly by target package name, keeping unchecked scopes at zero load overhead.
- [MainActivity.java](src/com/ooxxcc/hypertweaks/MainActivity.java) shares [EvaUI](https://github.com/comicchang/eva-ui-android) dual-skin styling (clean native standard UI by default, optional EVA theme) with a contextual host restart button per active tab.

## Setup

1. Install `HyperTweaks.apk` (uninstall any of the 3 former standalone modules first to avoid double-hooking).
2. Enable **HyperTweaks** in Vector / LSPosed and check only the scopes you need:
   - CarWith: `com.miui.carlink`
   - Search Plus: `com.android.quicksearchbox` (also grant Usage Access permission to HyperTweaks)
   - NFC Cycle: `com.android.nfc` + `com.miui.tsmclient`
   - iOS ANCS: `com.milink.service`
3. Open HyperTweaks, adjust each tab, and tap the top restart button.

## Build & Verify

```bash
cp .env.example .envs/config/build.env
# Configure AOSP_PREBUILTS and ANDROID_BUILD_TOOLS
make check
ALLOW_NEW_KEYSTORE=1 ./build.sh
```

## License

Licensed under the [MITNC-1.1](LICENSE) (MIT + No Capture License, `LicenseRef-MITNC-1.1`). See [NOTICE](NOTICE).
