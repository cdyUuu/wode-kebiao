# 我的课表

湖南水利水电职业技术学院 · 我的课表（Android，v1.0.1）。

纯 Kotlin 原生 Android 课表应用：表格式周课表、本期课表、教学周历、校园 SSO 登录、课前提醒、桌面小组件、教务消息、按周导入系统日历、分享课表（一天 / 一周 → 微信 / QQ）、应用内检查更新等。

## 目录

- [`android/`](android/) — Android 工程源码
- [`dist/`](dist/) — 当前版本安装包（`我的课表-v1.0.1.apk`）
- [Releases](../../releases) — 每个版本的全架构版与分架构版 APK

## 安装包说明

每次打 `v*` 标签，GitHub Actions 自动编译并签名发布：

- `wode-kebiao-<版本>-universal.apk` — 全架构通用版（所有手机都能安装）
- `wode-kebiao-<版本>-arm64-v8a.apk` — 64 位手机专用（体积更小）
- `wode-kebiao-<版本>-armeabi-v7a.apk` — 32 位手机专用（体积更小）

## 检查更新

应用内「设置 → 检查更新」或「更多 → 检查更新」读取 GitHub Releases 最新版本，发现新版本可一键前往下载。

## 构建

见 [`android/README.md`](android/README.md)。
