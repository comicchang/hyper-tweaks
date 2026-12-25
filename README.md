<div align="center">

<img src="docs/assets/icon.svg" width="84" height="84" alt="HyperTweaks Icon" />

# hyper-tweaks（HyperOS 轻量增强合集）

**极简、零依赖、约 160 KB 的 HyperOS 专属 Xposed / Vector 合集：单 APK 集成 CarWith 全应用投屏解锁、全局搜索 Google 直达与本地智能召回排序、NFC 门禁多卡离场轮询、iOS ANCS 双向通知增强，不进 `system_server`，按需勾选作用域即可独立生效**

**简体中文** | [English](README.en.md)

[![License: MITNC-1.1](https://img.shields.io/badge/License-MITNC--1.1-red.svg)](LICENSE)
[![Xposed / Vector](https://img.shields.io/badge/Hook-LSPosed%20%2F%20Vector-orange.svg)](#三步上手)
[![Target: HyperOS](https://img.shields.io/badge/Target-HyperOS-blue.svg)](#包含模块)
[![EvaUI](https://img.shields.io/badge/UI-EvaUI%20Dual%20Skin-3482ff.svg)](#包含模块)

[包含模块](#包含模块) · [架构概览](#架构概览) · [三步上手](#三步上手) · [构建与校验](#构建与校验)

</div>

---

## 包含模块

本仓库合并并接替原独立 HyperOS 轻量插件，现含 4 个按需模块：

| 标签页 | 宿主作用域 | 核心能力 | 原独立仓库（已归档） |
|---|---|---|---|
| **CarWith** | `com.miui.carlink` | 解除车机应用投屏白名单与全屏限制，支持自定义黑白名单、原厂白名单自动隐藏及银行/金融应用默认防误投屏 | [carwith-all-apps](https://github.com/comicchang/carwith-all-apps) |
| **全局搜索** | `com.android.quicksearchbox` | 注入并锁定 Google 搜索引擎（默认浏览器直达）、本地拦截 H5 云端联想、子进程全量补召回（中文/拼音首字母简写/简全混拼/包名段/1 步错字容错）、离线 7 维零词智能推荐（频次/近期/时段熵/位置/序列转移/每日缺口/硬件锚点）、3 天精确点击 Top Hit 学习、内置算法细节与模拟试算面板、屏蔽广告与小游戏 | [hyper-search-plus](https://github.com/comicchang/hyper-search-plus) |
| **NFC 门禁** | `com.android.nfc`、`com.miui.tsmclient` | 仅限门禁卡（自动排除公交卡/银行卡/车钥匙）；贴靠读卡器期间锁定当前卡，显式拿开确认离场后自动循环切到下一张卡，息屏可用 | [hyper-nfc-cycle](https://github.com/comicchang/hyper-nfc-cycle) |
| **iOS 通知** | `com.milink.service` | 解锁 HyperOS 4 仅限 4 应用的 ANCS 双向通知白名单，源头过滤重连 `PreExisting` 旧消息、内存 SHA-256 去重、75+ 本地 App 离线图标匹配与未装应用彩色首字母徽标（零额外权限/零外联） | Clean-Room 内置 |

## 架构概览

<p align="center">
  <img src="docs/assets/architecture-overview.svg" alt="HyperTweaks 架构图" width="100%" />
</p>

- 入口 [MainHook.java](src/com/ooxxcc/hypertweaks/MainHook.java) 按宿主包名严格隔离分发，未勾选的宿主零加载开销。
- 配置 App [MainActivity.java](src/com/ooxxcc/hypertweaks/MainActivity.java) 与全系列模块共享 [EvaUI](https://github.com/comicchang/eva-ui-android) 双皮肤（默认现代简洁原生界面，底部可一键切换 EVA 三态主题），顶部「重启生效」按钮按当前标签页定向重启对应宿主。

## 三步上手

1. 安装 `HyperTweaks.apk`（如曾安装过旧 3 个独立模块请先卸载，避免重复 Hook）。
2. 在 Vector / LSPosed 中启用 **HyperTweaks**，仅勾选需要使用的宿主作用域：
   - CarWith：`智能出行 (com.miui.carlink)`
   - 全局搜索：`搜索 (com.android.quicksearchbox)`（并授予 HyperTweaks「使用情况访问权限」）
   - NFC 门禁：`NFC 服务 (com.android.nfc)` + `小米智能卡 (com.miui.tsmclient)`
   - iOS 通知：`小米互联通信服务 (com.milink.service)`
3. 打开 HyperTweaks，在对应标签页完成配置并点击顶部「重启生效」。

## 构建与校验

```bash
cp .env.example .envs/config/build.env
# 填写 AOSP_PREBUILTS 与 ANDROID_BUILD_TOOLS 路径
make check
ALLOW_NEW_KEYSTORE=1 ./build.sh
```

## 许可协议

本项目基于 [MITNC-1.1](LICENSE)（MIT + No Capture License，`LicenseRef-MITNC-1.1`）发布，另见 [NOTICE](NOTICE)。
