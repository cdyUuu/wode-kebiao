# 我的课表（v1.0.1）

纯 Kotlin 原生 Android 课表应用（包名 `com.kb.local`，应用名「我的课表」）：界面全部由原生 View 构建，除校园 SSO 登录页和内置教务页使用 WebView 外不加载任何网页；APK 约 4.1MB。

## 功能

### 课表
- **本周课表**：星期 × 节次表格 + 左侧时间轴（1-10 节作息时间），自定义 `TimetableGridView` 绘制，当天列高亮，课程块按节次跨行显示，点击查看课程详情（教师、教室、周次、学分、考核方式）。
- **本期课表**：按星期分组列出本学期全部课程。
- **教学周历**：按周列出日期范围与每周课程数，可点击跳转到对应周。
- **周次切换**：上一周 / 下一周 / 本周；周次以教学周历按当天日期推断，离线也准确，刷新时以教务接口 `dqzc` 校准。
- **搜索**：按课程名 / 教师 / 教室搜索并定位到对应周。
- **现在 / 接下来**：顶栏实时显示正在上的课或下一节课、教室、剩余时间。
- **深色模式**：跟随系统。

### 教务与账号
- **内置 SSO 登录**：WebView 打开统一身份认证，登录完成后自动抓取并保存 Cookie（JSESSIONID 等），不内置任何账号或课表数据；首次安装为空状态引导。
- **内置打开教务**：应用内 WebView 打开教务首页，自动注入已保存的 Cookie；Cookie 失效时可在页面内重新登录并自动抓回。
- **选课入口**：内置 WebView 打开自主选课页面（自动注入 CK）。
- **教务数据**：成绩查询、考试安排、个人信息、教学周历。
- **教务消息**：原生列表读取教务通知（调课、补课等），点击查看全文并标记已读；前台与后台每 10 分钟轮询，出现新消息发送系统通知，「更多」按钮带未读提示。
- **自动刷新**：按设置间隔（30 分钟 / 1 小时 / 3 小时 / 12 小时 / 关闭）定时刷新课表与教务数据；刷新失败保留本地课表并轻提示。

### 提醒与桌面
- **课前提醒**：按设置提前 5 / 10 / 15 / 30 分钟发送通知，支持开机恢复。
- **桌面小组件**：显示今日课程列表（按当前周次过滤）与下一节课。
- **后台刷新**：AlarmManager 周期唤醒，后台探测登录态与当前周次变化，登录失效或周次变化时通知，开机 / 升级后自动恢复。
- **通知权限引导**：首次启动询问是否开启通知；设置里可查看权限状态、重新申请、跳转系统通知设置、发送测试通知。

### 数据与工具
- **导入系统日历**：可选择写入哪个系统日历、选择周次（可多选 / 仅本周 / 全选 / 清空）逐周写入；自动过滤生日、纪念日、节假日等日历，默认选中本地日历；只清理本应用写入的旧日程（`MYKB_` 标记），不影响用户自己的日程。
- **导出 .ics**、**数据备份 / 恢复**（系统文件选择器）。
- **分享课表**：生成文字课表，可分享「一天」或「一周」，可选周次与星期，一键发到微信 / QQ，未安装时回退系统分享面板，也可复制到剪贴板。
- **教学楼位置**：内置三栋教学楼坐标（一教、二教、三教），一键打开高德地图；课程详情中识别教室所在楼栋。
- **网络检测**：读取当前 WiFi 名称，判断是否校园网 **Shuiyuan** 并检测教务可达性。
- **应用锁**：指纹 / 设备密码解锁（BiometricPrompt）。
- **运行日志**：记录启动、登录、刷新、通知、后台、日历导入等关键事件，可查看 / 清空 / 导出。

## 项目结构

```
android/
├── app/build.gradle                 # Kotlin + Lottie + Bugly
├── app/src/main/java/com/kb/local/
│   ├── App.kt                       # Application：崩溃兜底/主题/通知渠道
│   ├── MainActivity.kt              # 主界面（全原生 View，无 XML 布局）
│   ├── TimetableGridView.kt         # 自定义课表网格 View
│   ├── LoginActivity.kt             # 内置 SSO WebView 登录抓 Cookie
│   ├── JwWebActivity.kt             # 内置教务 WebView（注入 Cookie / 选课）
│   ├── Models.kt / Store.kt         # 数据模型、周次匹配、本地存储
│   ├── Api.kt                       # HttpURLConnection 请求教务接口
│   ├── Events.kt                    # 展开整学期课程事件 / 生成提醒
│   ├── AlarmScheduler.kt            # 上课提醒 + 后台周期调度
│   ├── ReminderReceiver.kt          # 课前提醒通知
│   ├── BackgroundRefreshReceiver.kt # 后台刷新探测
│   ├── MessageCenter.kt             # 教务消息解析与已读
│   ├── MessageCheckReceiver.kt      # 消息 10 分钟轮询
│   ├── BootReceiver.kt              # 开机 / 升级恢复
│   ├── WidgetProvider.kt            # 桌面小组件
│   ├── Notify.kt                    # 通知统一发送
│   ├── CalendarExporter.kt          # 导入系统日历
│   ├── Logs.kt                      # 文件日志
│   └── Ui.kt                        # dp / 颜色 / 圆角工具
└── app/src/main/res/                # 颜色（含夜间）、主题、widget 布局、Lottie 动画
```

## 构建

环境：JDK 21、Android SDK 35（compileSdk 35 / targetSdk 34 / minSdk 23）。

```bash
cd android
./gradlew assembleRelease
# 产物：app/build/outputs/apk/release/app-release-unsigned.apk
# 再用 apksigner 签名（发布密钥不入库，保存在 GitHub Actions Secrets）
```

## 打包产物

`./gradlew assembleRelease` 会输出三种 APK（`app/build/outputs/apk/release/`）：

- `app-universal-release-unsigned.apk`：全架构通用版（arm64-v8a + armeabi-v7a）
- `app-arm64-v8a-release-unsigned.apk`：64 位手机专用版
- `app-armeabi-v7a-release-unsigned.apk`：32 位手机专用版

推 `v*` 标签后 GitHub Actions 会自动编译、签名并创建 Release 上传这三个安装包（文件名分别为 `wode-kebiao-<版本>-universal.apk`、`-arm64-v8a.apk`、`-armeabi-v7a.apk`）。

## 检查更新

应用内「设置 → 检查更新」与「更多 → 检查更新」会请求 GitHub Releases 最新版本（`api.github.com/repos/cdyUuu/wode-kebiao/releases/latest`），与当前 `BuildConfig.VERSION_NAME` 比较；启动时静默检查（最多每 12 小时一次），发现新版本弹窗展示更新说明并可前往下载。

发布包：[`dist/我的课表-v1.0.1.apk`](../dist/我的课表-v1.0.1.apk)。
