# Monthbird 产品使用说明书
> 本文档由 `docs/features.json` 自动生成，请勿手工编辑。修改功能描述请改 catalog 后运行 `python tools/gen_manual.py`。
## 挂墙日历（平板）
### 月视图挂墙日历  
`基础版`
整月日历铺满屏幕，日期下方最多显示 3 个来源色点，可区分不同订阅。今天与选中日有底色高亮。
### 周视图  
`基础版`
7 列并排显示一周日程，事件按来源色点标识。点事件打开详情。
### 月/周切换  
`基础版`
状态栏右侧可随时切换月视图与周视图；切换时自动检查订阅是否需要刷新。手机控制端也能远程切换。
### 滑动与翻页  
`基础版`
月视图左右滑动翻月，周视图左右拖动翻周；也可用标题两侧箭头或「今天」回到当前日期。
### 自定义状态栏  
`基础版`
顶部常驻：日期与实时时间（跟随时区与 12/24 小时设置）、天气温度、刷新按钮、月/周切换、设置入口。无操作时不打扰日历。
### 日历订阅（ICS）  
`基础版`
在设置中粘贴只读 ICS 订阅链接即可添加日历，可添加多个；每个订阅在日历中有固定的来源颜色，删除订阅不影响其他订阅。
### 自动与手动刷新  
`基础版`
后台每 6 小时自动同步订阅；状态栏刷新按钮、设置页与控制端可随时强制刷新。切换视图、退出屏保、回到挂墙界面时也会自动检查过期订阅。
### 同步异常提示  
`基础版`
某个订阅拉取失败（链接过期、不是 ICS、网络不可达）时，设置页对应订阅下方直接显示原因，同时顶部提示当前展示的是缓存事件。
### 事件详情  
`基础版`
点日程条目弹出详情：日期时间（按时区与 12/24 小时显示）、地点、备注与提醒设置。
### 多提醒与通知  
`基础版`
支持 ICS 中单个事件的多个提醒（VALARM，提前 1 分钟到 7 天）。到点弹出高优先级通知，点击通知回到应用；可在设置或控制端整体开关。
### 皮肤与深浅色  
`基础版`
经典与 Mono 两套皮肤，自动跟随系统深浅色；换肤同时作用于日历方格与所有界面。
### 显示与语言  
`基础版`
统一入口设置字号（4 档）、界面语言（跟随系统/English/中文）、时钟制式（12/24 小时）、一周起始（跟随地区/周一/周日）、温度单位（°C/°F）与时区。日历、状态栏、屏保同步生效。
### 界面分辨率缩放  
`基础版`
像操作系统一样选择界面分辨率：只列出与当前屏幕同比例的档位（16:10 只给 16:10），整套界面的 dp 一起放大，字号保持独立。
### 隐私政策  
`基础版`
应用内提供完整隐私政策：本地优先、无账号与广告，逐项说明日历订阅、天气、局域网遥控、照片、提醒、崩溃报告与反馈邮件分别把什么数据送出本机。
### 问题反馈  
`基础版`
“邮件反馈”生成一封带诊断信息的草稿（版本、设备、角色、订阅数、上次同步、显示设置），不含日历内容；没有邮件应用时改为复制诊断信息。
### 关于与帮助  
`基础版`
设置内提供四组常见问题（添加日历、日程不显示、连接手机、作为挂墙屏使用）、版本号与开源许可说明。
### 照片屏保  
`基础版`
无操作达到设定时长（1/3/5/10/15 分钟）后进入照片屏保：大时钟、日期、天气与最新留言。照片、间隔（30 秒到 30 分钟）与轮播顺序（顺序/随机）都在屏保开启时设置，关闭后保留、再次开启沿用。轻点屏幕可退出或进入设置。
### 天气  
`基础版`
设置里搜索城市后，状态栏与屏保显示当前天气与今日温度区间（Open-Meteo，免费、无需密钥），每 30 分钟自动更新。
### 留言板  
`基础版`
手机控制端可以把一句话留言发到墙屏（也可在墙屏设置里直接写）。最新一条显示在屏保左下角，墙屏保留最近 20 条。
### 二维码配对  
`基础版`
墙屏设置页显示本机局域网地址与配对二维码，手机控制端扫码即可绑定，无需输入 IP。
### 常亮与亮度  
`基础版`
可让屏幕常亮，并把应用亮度调到 10%–100%（不修改系统亮度）；两项都可由控制端远程调整。
### 首次运行向导  
`基础版`
第一次以墙屏角色启动时引导粘贴第一个订阅链接（可跳过），并请求通知权限，装好即可收提醒。
### 双角色切换  
`基础版`
同一个应用可以是挂墙日历或手机控制端，首次启动选择，之后可在两端随时切换角色。
### 中文 / English  
`基础版`
完整双语界面（112+ 文案条目），语言可跟随系统或应用内单独指定，日期与星期随语言本地化。
### 本地崩溃记录  
`基础版`
应用意外退出会记录崩溃信息（保留最近 5 份），设置页可查看摘要、一键复制详情或忽略，不上传任何数据。
## 手机控制端
### 隐私政策  
`基础版`
应用内提供完整隐私政策：本地优先、无账号与广告，逐项说明日历订阅、天气、局域网遥控、照片、提醒、崩溃报告与反馈邮件分别把什么数据送出本机。
### 问题反馈  
`基础版`
“邮件反馈”生成一封带诊断信息的草稿（版本、设备、角色、订阅数、上次同步、显示设置），不含日历内容；没有邮件应用时改为复制诊断信息。
### 关于与帮助  
`基础版`
设置内提供四组常见问题（添加日历、日程不显示、连接手机、作为挂墙屏使用）、版本号与开源许可说明。
### 设备发现与绑定  
`基础版`
自动发现局域网中的挂墙日历，也可扫码或手动输入 IP；绑定过的设备会保留，可随时解绑或切换。
### 远程设置  
`基础版`
在手机上远程调整墙屏的常亮、亮度、提醒开关、月/周视图、屏保（开关/空闲/间隔/顺序）以及字号、语言、时钟、周起始、温度单位、时区；改动即时生效并回读确认。
### 远程订阅与刷新  
`基础版`
查看墙屏现有订阅、增删订阅链接、触发强制刷新。
### 连接状态与离线保护  
`基础版`
顶栏实时显示已连接/未连接；断开后任何修改都会直接提示未连接而不是发送无效请求，并提供一键重连。
## 规划与 Pro 版
### 子设备镜像同步  
`Pro 版 · 规划中`
多块挂墙屏作为同一日历组的子设备，由主设备统一同步设置与订阅（Pro 版规划中，当前版本不包含）。
## 附录：功能与代码对照
| 功能 | 版本 | 代码 | 协议字段 |
|---|---|---|---|
| 月视图挂墙日历 | 基础版 | `ui/MonthGridView.kt`, `ui/CalendarScreen.kt` | — |
| 周视图 | 基础版 | `ui/WeekView.kt` | `view_mode` |
| 月/周切换 | 基础版 | `ui/WallStatusBar.kt`, `ui/MonthbirdViewModel.kt` | `view_mode` |
| 滑动与翻页 | 基础版 | `ui/MonthGridView.kt`, `ui/WeekView.kt`, `ui/CalendarScreen.kt` | — |
| 自定义状态栏 | 基础版 | `ui/WallStatusBar.kt`, `ui/InfoWidgets.kt` | — |
| 日历订阅（ICS） | 基础版 | `data/IcsRepository.kt`, `ui/FeedsScreen.kt` | `feeds` |
| 自动与手动刷新 | 基础版 | `data/RefreshWorker.kt`, `ui/MonthbirdViewModel.kt`, `lan/ControlServer.kt` | `refresh` |
| 同步异常提示 | 基础版 | `data/IcsRepository.kt`, `ui/FeedsScreen.kt` | — |
| 事件详情 | 基础版 | `ui/CalendarScreen.kt` | — |
| 多提醒与通知 | 基础版 | `data/ReminderScheduler.kt` | `reminders_enabled` |
| 皮肤与深浅色 | 基础版 | `ui/theme/DesignSystem.kt`, `ui/theme/Theme.kt` | `skin` |
| 显示与语言 | 基础版 | `data/Localization.kt`, `ui/DisplaySettings.kt` | `display` |
| 界面分辨率缩放 | 基础版 | `data/DisplayScale.kt`, `ui/DisplaySettings.kt`, `ui/theme/Theme.kt` | `ui_scale` |
| 隐私政策 | 基础版 | `ui/AboutSettings.kt`, `res/raw/privacy.txt`, `res/raw-zh/privacy.txt` | — |
| 问题反馈 | 基础版 | `ui/AboutSettings.kt` | — |
| 关于与帮助 | 基础版 | `ui/AboutSettings.kt`, `res/drawable/ic_launcher_foreground.xml` | — |
| 照片屏保 | 基础版 | `ui/ScreensaverScreen.kt`, `data/SettingsStore.kt` | `screensaver`, `screensaver_interval_s`, `screensaver_idle_min`, `screensaver_mode`, `screensaver_photos` |
| 天气 | 基础版 | `data/WeatherStore.kt`, `ui/ExtrasSettings.kt` | — |
| 留言板 | 基础版 | `data/SettingsStore.kt`, `ui/ExtrasSettings.kt`, `lan/ControlServer.kt` | `message` |
| 二维码配对 | 基础版 | `control/Pairing.kt`, `MainActivity.kt` | — |
| 常亮与亮度 | 基础版 | `MainActivity.kt`, `ui/FeedsScreen.kt` | `keep_screen_on`, `brightness` |
| 首次运行向导 | 基础版 | `MainActivity.kt` | — |
| 双角色切换 | 基础版 | `MonthbirdApp.kt`, `MainActivity.kt`, `control/ControlScreen.kt` | — |
| 中文 / English | 基础版 | `res/values/strings.xml`, `res/values-zh/strings.xml` | `language` |
| 本地崩溃记录 | 基础版 | `data/CrashReporter.kt`, `ui/DisplaySettings.kt` | — |
| 设备发现与绑定 | 基础版 | `control/ControlViewModel.kt`, `control/ControlScreen.kt` | `status` |
| 远程设置 | 基础版 | `control/ControlScreen.kt`, `lan/ControlServer.kt` | `settings`, `display`, `screensaver` |
| 远程订阅与刷新 | 基础版 | `control/ControlScreen.kt`, `control/ControlViewModel.kt` | `feeds`, `refresh` |
| 连接状态与离线保护 | 基础版 | `control/ControlViewModel.kt`, `control/ControlScreen.kt` | — |
| 子设备镜像同步 | Pro 版 | — | — |
