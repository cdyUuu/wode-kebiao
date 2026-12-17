# 我的课表

湖南水利水电职业技术学院 · 我的课表（Android，v1.0.4）。

纯 Kotlin 原生 Android 课表应用：表格式周课表、本期课表、教学周历、校园 SSO 登录（含本机加密账号自动续期 + 校验码离线 OCR）、课前/下课提醒、桌面小组件、教务消息、成绩/考试、系统日历导入、门禁/消费二维码（智校乐）、故障报修（微哨）、分享课表、应用内检查更新等。

## 目录

- [`android/`](android/) — Android 工程源码（Kotlin 原生界面）
  - `android/app/src/main/assets/captcha_ocr.bin` — 校验码离线 OCR 模型（620KB）
  - [`android/tools/captcha-ocr/`](android/tools/captcha-ocr/) — OCR 模型制作工具（标注 / 合成 / 训练 / 导出）
- [Releases](../../releases) — 各版本的全架构版与分架构版 APK（以这里为准）

## 安装包说明

每次打 `v*` 标签，GitHub Actions 自动编译并签名发布：

- `wode-kebiao-<版本>-universal.apk` — 全架构通用版（所有手机都能安装）
- `wode-kebiao-<版本>-arm64-v8a.apk` — 64 位手机专用（体积更小）
- `wode-kebiao-<版本>-armeabi-v7a.apk` — 32 位手机专用（体积更小）

## 校验码 OCR 模型

`captcha_ocr.bin` 是面向学校统一身份认证蓝色 4 位校验码的轻量 CTC 网络权重，推理端为纯 Kotlin（无第三方依赖）。制作 / 重训方法见 [`android/tools/captcha-ocr/README.md`](android/tools/captcha-ocr/README.md)。

## 检查更新

应用内「设置 → 检查更新」或「更多 → 检查更新」读取 GitHub Releases 最新版本，发现新版本可一键前往下载。

## 构建

见 [`android/README.md`](android/README.md)。签名凭据通过 GitHub Secrets 注入，源码仓库不含 keystore 与账号密码。

> 提醒准时性：vivo / 小米等机型需在系统设置中为本应用开启「允许后台耗电」与「自启动」，否则后台进程会被冻结导致提醒延迟到打开应用时才发出。应用内「设置 → 通知与后台」有一键跳转入口。
