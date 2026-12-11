# Vaultwarden Wear OS TOTP

一个轻量、纯原生 Kotlin + Jetpack Compose 编写的 **Wear OS 独立 TOTP 验证码查看器**，专为自建 **Vaultwarden**（特别是开启了 OIDC SSO / Authentik + `SSO_ONLY=true` 与内部 2FA 的实例）设计。

手表端**只同步和展示 TOTP 验证码**，不保存也不显示明文密码和笔记，开箱支持表盘 **Wear OS Tile 快捷卡片** 与离线算码。

---

## 界面预览（Wear OS 5）

| 列表页（隐藏验证码防偷窥） | 验证码详情页（外圈倒计时环） | Steam 5 位令牌 | 表盘快捷 Tile 卡片 |
| :---: | :---: | :---: | :---: |
| ![列表页](docs/screenshots/wear-list.png) | ![详情页](docs/screenshots/wear-detail.png) | ![Steam 令牌](docs/screenshots/wear-steam.png) | ![Tile 卡片](docs/screenshots/wear-tile.png) |

---

## 核心特性

- **原生兼容 `SSO_ONLY=true`（Authentik / Keycloak / Authelia 等 OIDC）**：
  - 手机端一次性配对工具直连 Vaultwarden `/identity/connect/authorize`（`client_id=cli` + 本地回环回调 `localhost:8065..8070`），无需手动填 SSO 标识符，也不与官方 Bitwarden 手机 App 冲突。
  - 完整支持 Vaultwarden 内部 6 位 TOTP 二步验证（`twoFactorProvider=0`）与 PBKDF2-SHA256 / Argon2id 主密钥派生。
- **配对后手表完全独立**：
  - 手机配对工具在本地内存解出 64 字节 `UserKey` 后，通过 Wear OS 蓝牙 Data Layer 仅发送 `{serverUrl, refreshToken, userKey, deviceIdentifier, clientId}`，**主密码本身不落盘也不发给手表**。配对完成后手机端 App 可直接关闭或卸载。
  - 手表通过蓝牙代理（无需常开手表 Wi-Fi）或 Wi-Fi 独立调用 `refresh_token` 与 `/api/sync` 拉取更新；支持手动一键同步 + 每天 1 次 WorkManager 后台静默同步。
- **防偷窥与安全设计**：
  - 凭证与本地 TOTP 缓存全部经由手表 **Android Keystore（AES-256-GCM）** 硬件级加密存储；解锁跟随 Wear OS 系统离腕锁屏。
  - 同步时仅解密个人库中带 `login.totp` 的有效条目，密码/笔记/银行卡在内存中直接丢弃。
  - 列表页仅展示网站图标（来自 Vaultwarden `/icons/<domain>/icon.png` 并本地缓存）与服务/账户名，点击进入详情页才展示大号验证码与环形倒计时。
- **完整 TOTP 支持**：RFC 6238（SHA1 / SHA256 / SHA512、自定义位数与周期）、`otpauth://` URI、裸 Base32 密钥及 **Steam Guard**（`steam://`）5 位令牌，本地 100% 离线算码。
- **Wear OS Tile 快捷卡片**：表盘左右滑动即可直达置顶/收藏的常用服务验证码。

---

## 工程结构

- `:core` — 纯 JVM Kotlin 共享模块：Bitwarden 客户端加密协议、Vaultwarden OIDC/Token/Sync 客户端、TOTP 引擎与单元测试。
- `:mobile` — 一次性手机配对端（Compose Material 3）：Authentik SSO + 2FA + 本地解密钥 + Wear OS 蓝牙推送。
- `:wear` — 独立 Wear OS App（Wear Compose Material 3 + ProtoLayout Tile，`minSdk = 30`，`targetSdk = 35`，兼容 Wear OS 3~5+）。

---

## 安装与首次配对

> **注意**：Wear OS 蓝牙配对通道要求手机端和手表端使用相同签名和相同 `applicationId`（`dev.vwtotp.app`），请安装同一批次发布的两个 APK。

1. **安装手机端**：从 [Releases](../../releases) 下载并安装手机端 APK（`vw-totp-mobile-*.apk`）。
2. **安装手表端（无线 ADB 调试）**：
   - 在手表：`设置 → 系统 → 关于 → 版本号` 连续点 7 次开启开发者选项；
   - 进入 `开发者选项` 开启 **ADB 调试** 和 **无线调试**（手表临时连与电脑同一 Wi-Fi）；
   - 在电脑执行：
     ```bash
     adb pair <手表配对IP:端口> <6位配对码>
     adb connect <手表无线调试IP:端口>
     adb -s <手表无线调试IP:端口> install -r vw-totp-wear-*.apk
     ```
   - 装完后即可关闭手表 Wi-Fi 和无线调试，日常纯蓝牙连接手机即可正常同步。
3. **首次配对**：
   - 在手表打开 **VW TOTP**，在手机打开 **VW 手表配对**；
   - 输入 Vaultwarden 服务器地址（HTTPS）和邮箱 → 通过浏览器完成 Authentik SSO 登录（授权后自动返回 App）；
   - 若开启了 Vaultwarden 二步验证，输入 6 位 TOTP 码 → 输入一次主密码解出密钥并自动蓝牙传给手表；
   - 看到「手表配对完成」后即可关闭或卸载手机端 App，并在手表表盘添加 **VW TOTP 快捷码** 卡片。

---

## 本地构建与测试

环境要求：JDK 21 + Android SDK（API 36）。

```bash
# 运行核心加密与 TOTP 单元测试
./gradlew :core:test

# 打包手机端与手表端 APK
./gradlew :mobile:assembleDebug :wear:assembleDebug
```

---

## License

MIT License
