# Changelog

## 1.2.0

- 新增 iOS ANCS 双向通知增强标签页（`com.milink.service`）：解锁双向应用通知白名单、拦截蓝牙重连 `PreExisting`/陈旧通知洪峰、纯内存 SHA-256 去重、多字段反射兜底、75+ 本地 App 离线图标匹配与未安装应用离线彩色首字母徽标。
- 修复小米 `split_pinyin` 逗号分隔格式（`;zhi,fu,bao;`）解析，强化中文拼音首字母简写（如 `zfb` -> 支付宝）与简全混拼（`zhifb` / `gdditu`）召回排序，并新增 `a1.f.Q0` 客户端过滤放行保护。
- 新增「查看内部算法细节与模拟试算」面板：实时呈现运行参数与常量、下拉零词 7 维完整拆解、端侧点击学习表（3 天精确 Top Hit / 7 天衰减）及最近搜索逐候选打分拆解，支持内置实时输入试算与一键复制报告。
- 修复 `SearchPlusHook` 零词日志脱敏（仅记录位置类别标签，不输出 Wi-Fi SSID/BSSID 或坐标），补齐 `XSharedPreferences` 编译 stub。

## 1.1.0

- 升级本地搜索与零词推荐引擎：原生子进程补召回（包名段、简全混拼、多音字首字母、1 步错字容错）、CJK `0.91`/EN `0.60` 差异权重、词边界加分、3 天精确点击 Top Hit 学习，以及下拉零词香农熵抑制、一阶马尔可夫序列、DailyDose 缺口与轻量硬件锚点推荐。

## 1.0.0

- 合并原 `carwith-all-apps`、`hyper-search-plus`、`hyper-nfc-cycle` 为单一 HyperOS 轻量增强模块 `com.ooxxcc.hypertweaks`。
- 统一入口 `MainHook` 按宿主包名严格隔离分发，未勾选作用域零加载。
- 统一单窗口 3 标签配置界面（`MainActivity` + `EvaUi`），顶部支持定向重启当前标签对应宿主。
- 保留 `com.miui.tsmclient` 与 `com.android.quicksearchbox` 既有宿主侧持久化文件名，无痛承接已有 NFC 门禁队列与全局搜索 14 天样本库。
- 整合 3 套纯 JVM 回归测试（`AppFilterPolicyTest`、`SmartScoreEngineTest`、`CardRingRouterTest`）与仓库卫生校验。
