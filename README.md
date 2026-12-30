# MyEmby TV

用遥控器浏览 Emby 媒体库、选集和原画直放的 Android TV 应用。默认从最清晰的片源开始播放（4K 优先），并按设备解码能力推荐可用版本。

**[标准版 APK](https://github.com/Fineyx/MyEmby/releases/download/v0.8.0/MyEmby-TV-0.8.0-debug.apk)** · **[可共存预览版 APK](https://github.com/Fineyx/MyEmby/releases/download/v0.8.0/MyEmby-TV-0.8.0-preview.apk)** · [电脑 Helper](https://github.com/Fineyx/MyEmby/releases/download/v0.8.0/MyEmby-Helper-0.1.2.zip) · [Releases（更新说明与历史版本）](https://github.com/Fineyx/MyEmby/releases) · [使用指南](docs/guide.md)

适用于 Android 6.0 及以上。需要自备可用的 Emby 账号和 HTTPS 服务器。当前为调试签名测试版。

## 主要功能

- **播放**：原画直放、禁止转码、按码率智能缓冲、按帧率匹配刷新率、实时网速与播放诊断、断点续播、自动连播、播放中选集、切换版本、睡眠定时、手动跳过片头、长按快进节流。
- **字幕与音轨**：外语自动匹配中文字幕、永久关闭自动字幕、字幕大小/样式/位置设置、导入外部字幕（SRT/ASS/SSA/WebVTT）、音轨与字幕按剧集记忆。
- **浏览**：首页海报墙、媒体库、收藏、搜索（自动搜索与历史记录）、影片详情、选季选集、图片磁盘缓存。
- **网络**：网络异常自动重连与播放链接刷新、解码失败自动降级、可选电脑 Helper 局域网缓存转发与自动发现。
- **更新**：打开首页设置时检查 GitHub Releases，发现新版本会给出提示。

## 界面预览

以下为设计效果图，部分功能与当前测试版有差异。

![首页设计效果图](docs/images/home-v1.png)

| 媒体库 | 影片详情 |
| :---: | :---: |
| ![媒体库海报墙](docs/images/library-v1.png) | ![影片详情与版本选择](docs/images/details-v1.png) |
| **剧集选择** | **播放控制** |
| ![选季与选集](docs/images/episodes-v1.png) | ![播放控制栏与实时网速](docs/images/player-v2.png) |

## 安装与操作

1. 首次安装可选标准版。已安装旧版时推荐预览版，可保留原应用和登录状态，预览版需单独登录。将 APK 复制到 U 盘，在电视或投影仪的文件管理器里打开安装包。
2. 打开 MyEmby，填写你的 Emby 服务器地址（完整 HTTPS 地址，例如 `https://media.example.com`），再输入账号和密码。服务器地址和用户名会记住，下次只需输入密码。
3. 用方向键选中海报，按确认进入详情。在「版本」「音轨」「字幕」中选好播放选项，再按「播放」。

| 播放中 | 操作 |
| --- | --- |
| 确认 | 呼出控制栏或执行高亮操作 |
| 上、下 | 选择进度条、返回播放按钮 |
| 左、右 | 进度条或隐藏控制栏时按快进步长跳转（默认 10 秒，可设为 30 秒），按钮行内切换焦点 |
| 音轨、字幕、倍速 | 按确认循环切换，字幕包含关闭选项；按剧集记忆 |
| 选集 / 下一集 | 控制栏直接切换季和集，或直接播放下一集 |
| 切换版本 | 控制栏进入「设置 → 切换版本」，选择其他直放片源，按返回取消 |
| 自动连播 | 本集结束前 10 秒提示下一集，按返回取消；可在「设置」中开关 |
| 睡眠定时 / 跳过片头 | 「设置」中开启睡眠定时或配置片头秒数，片头区间控制栏出现「跳过片头 ›」 |
| 返回 | 收起控制栏，再按返回详情 |

外语音轨默认选择可解码的中文字幕。网速按播放器每秒收到的字节计算，缓冲充足时可能为零。播放进度在开始、暂停、跳转、播放期间每约 10 秒和退出时上报。网络异常会自动重试并刷新播放链接；解码失败时会推荐可切换的 H.264/1080p 版本。缓冲大小按片源码率自动调整。「设置」中可调整字幕大小、样式（白字黑边/黄字黑边/白字黑底）、位置、快进步长，清空搜索历史或图片缓存，并查看视频规格、解码器、帧数和缓冲诊断。搜索页输入时自动搜索，并保留最近 10 条搜索历史。

## 电脑辅助缓存（Helper）

`helper/` 目录提供 Windows 局域网缓存转发服务：按需缓存当前播放的原始媒体数据并转发给电视，不转码、不预拉下一集，不保存账号或令牌。

1. 在电脑上将 `helper/config.example.json` 复制为 `helper/config.json`，填写自己的 Emby 根地址（含 `/emby`）。双击 `helper/start-helper.bat`，记下控制台显示的地址，例如 `http://192.168.1.20:8099`。
2. 在电视应用首页右上角齿轮进入「设置」，点击「自动发现」或填写 Helper 地址并选择「保存并测试」。Helper 地址按服务器和账号分别保存。
3. 连接成功后播放会走 Helper，播放页左上角显示「直放 · Helper」。可在设置中随时「关闭 Helper」恢复直连。

配置项、接口和测试见 [helper/README.md](helper/README.md)。

## 测试范围

模拟器已验证登录（记住服务器与账号）、剧集浏览、1080p H.264 与 4K HEVC 原画直放、中文字幕切换、自动连播、播放中选集与「下一集」、偏好记忆、字幕样式/位置/字号、快进步长、搜索历史与自动搜索、图片磁盘缓存、硬盘预缓冲、永久关闭字幕、导入外部字幕、睡眠定时倒计时、手动跳过片头、Helper 设置页连通与自动发现、Helper 不可达自动回退直连、网络重试与链接刷新、失败页重试和播放诊断面板。Helper 播放与进度上报通过本地测试服务器验证。极米 NEW Z6X 真机兼容性尚待验证。

## 构建

项目使用 Kotlin、Compose 和 Media3。Windows 使用 JDK 17、Android SDK 35、Build Tools 35.0.0，设置 JAVA_HOME、ANDROID_HOME 后运行以下命令。

```powershell
.\gradlew.bat :app:assembleDebug :app:testDebugUnitTest :app:lintDebug
```

产物在 `app/build/outputs/apk/debug/app-debug.apk`。覆盖安装需要相同的签名密钥。自行构建的调试包通常无法直接覆盖 Releases 中的 APK。请勿提交密钥或用户会话。

需要保留现有安装时，使用以下命令构建「MyEmby 预览」（包名 `tv.myemby.preview`）。预览包独立保存登录信息和偏好。两个命令使用相同的输出路径，构建另一个版本前请先复制 APK。

```powershell
.\gradlew.bat :app:assembleDebug -PsideBySide=true
```
