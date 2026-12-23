# BitwardenWatch

一个轻量、纯原生 Kotlin + Jetpack Compose 编写的 **Wear OS 独立 TOTP 验证码查看器**，专为自建 **Vaultwarden**（特别是开启了 OIDC SSO / Authentik + `SSO_ONLY=true` 与内部 2FA 的实例）设计。

> *声明：本项目为非官方开源社区工具，与 Bitwarden Inc. 无任何隶属或授权关系。*

手表端**仅同步并展示 TOTP 验证码**（R8 正式安装包仅约 **3 MB**，冷启动约 **0.5 秒**），不保存明文密码与笔记，支持表盘 **Wear OS Tile 快捷卡片**、顶部下拉刷新、详情页原生侧滑返回动画、默认前 10 条折叠展示与 100% 离线算码。

---

## 界面预览（Wear OS 5）

| 启动器图标 | 列表页（隐藏验证码防偷窥） | 验证码详情页（环形倒计时） | 表盘快捷 Tile 卡片 |
| :---: | :---: | :---: | :---: |
| ![启动器图标](docs/screenshots/wear-launcher.png) | ![列表页](docs/screenshots/wear-list.png) | ![详情页](docs/screenshots/wear-detail.png) | ![Tile 卡片](docs/screenshots/wear-tile.png) |

---

## 核心特性

- **原生兼容 `SSO_ONLY=true`（Authentik / Keycloak / Authelia 等 OIDC）**：
  - 手机一次性配对工具直连 Vaultwarden `/identity/connect/authorize`（`client_id=cli` + 本地回环回调 `localhost:8065..8070`），无需手动填 SSO 标识符，也不与官方 Bitwarden 手机 App 冲突。
  - 支持 Vaultwarden 内部 6 位 TOTP 二步验证（`twoFactorProvider=0`）与 PBKDF2-SHA256 / Argon2id 主密钥派生。
- **配对后手表完全独立**：
  - 手机端在内存中解出 64 字节 `UserKey` 后通过 Wear OS 蓝牙 Data Layer 仅发送 `{serverUrl, refreshToken, userKey, deviceIdentifier, clientId}`，**主密码不落盘、不发给手表**。配对完成后手机端即可关闭或卸载。
  - 手表通过蓝牙代理（无需常开手表 Wi-Fi）或 Wi-Fi 独立调用 `refresh_token` 与 `/api/sync` 同步；列表划至顶部继续下拉即可刷新，并附带每天 1 次 WorkManager 后台静默同步。
- **极速、省电、防偷窥**：
  - 全链路 R8 精简优化，手表端剥离 BouncyCastle 与冗余图标库，APK 体积仅约 **3 MB**，Keystore 解密与 WorkManager 全异步初始化，列表 60fps 流畅滚动。
  - 凭证与 TOTP 缓存经由手表 **Android Keystore（AES-256-GCM）** 硬件加密存储；解锁跟随 Wear OS 离腕锁屏。
  - 列表页仅显示网站图标与账户名（默认展示置顶/收藏优先的前 10 条，其余一键「显示全部」展开），点进详情页才显示大号验证码与外圈倒计时环。
- **完整 TOTP 支持**：RFC 6238（SHA1 / SHA256 / SHA512、自定义位数与周期）、`otpauth://` URI、裸 Base32 密钥及 **Steam Guard**（`steam://`）5 位令牌。
- **Wear OS Tile 快捷卡片**：表盘左右滑动即可直达置顶/收藏的常用服务验证码。

---

## 工程结构

- `:core` — 纯 JVM Kotlin 共享模块：Bitwarden 客户端对称加密协议、Vaultwarden OIDC/Token/Sync 客户端、TOTP 引擎与单元测试。
- `:mobile` — 一次性手机配对端（Compose Material 3）：Authentik SSO + 2FA + PBKDF2/Argon2id 主密钥派生 + Wear OS 蓝牙推送。
- `:wear` — 独立 Wear OS App（Wear Compose Material 3 + ProtoLayout Tile，`minSdk = 30`，`targetSdk = 35`，兼容 Wear OS 3~5+）。

---

## 安装与首次配对

> **注意**：Wear OS 蓝牙配对通道要求手机端和手表端使用相同签名和相同 `applicationId`（`dev.vwtotp.app`），请安装同一 Release 中成对发布的两个 APK。从 `v1.0.0` debug 版升级到 `v1.1.0+` release 签名版时需先卸载旧版一次，之后版本均支持直接覆盖升级。

1. **安装手机端**：从 [Releases](../../releases) 下载并安装 `BitwardenWatch-mobile-*.apk`。
2. **安装手表端（无线 ADB 调试）**：
   - 手表 `设置 → 系统 → 关于 → 版本号` 连续点 7 次开启开发者选项；
   - 进入 `开发者选项` 开启 **ADB 调试** 和 **无线调试**（临时连与电脑同一 Wi-Fi）；
   - 电脑执行：
     ```bash
     adb pair <手表配对IP:端口> <6位配对码>
     adb connect <手表无线调试IP:端口>
     adb -s <手表无线调试IP:端口> install -r BitwardenWatch-wear-*.apk
     ```
   - 装完后即可关闭手表 Wi-Fi 和无线调试，日常纯蓝牙连接手机即可同步。
3. **首次配对**：
   - 手表打开 **BitwardenWatch**，手机打开 **BitwardenWatch 配对**；
   - 输入 Vaultwarden 服务器地址（HTTPS）与邮箱 → 通过浏览器完成 Authentik SSO 登录（授权后自动返回 App）；
   - 按提示输入 Vaultwarden 二步验证 6 位码与一次主密码 → 自动解出密钥并蓝牙传给手表；
   - 看到「手表配对完成」后即可关闭或卸载手机端 App，并在手表表盘添加 **BitwardenWatch** 快捷卡片。

---

## 本地构建

环境要求：JDK 21 + Android SDK（API 36）。

```bash
# 运行单元测试
./gradlew :core:test :mobile:testDebugUnitTest

# 打包 R8 精简 Release APK（未配置 keystore.properties 时自动回退 debug 签名）
./gradlew :mobile:assembleRelease :wear:assembleRelease
```

---

## License

本项目采用 [AGPL-3.0](LICENSE) 协议开源。
