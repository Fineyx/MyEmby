# MyEmby TV · 0.4.3 测试版

用遥控器浏览 Emby 媒体库、选集和原画直放。默认从最清晰的片源开始播放（4K 优先）。支持外语自动选择中文字幕、实时网速显示、断点续播、自动连播、播放中选集、按剧集记忆播放偏好、网络异常自动重连与链接刷新、解码失败推荐兼容版本、按码率智能缓冲和播放诊断，并可通过电脑 Helper 在局域网缓存转发原画。

**[标准版 APK](https://github.com/Fineyx/MyEmby/releases/download/v0.4.3/MyEmby-TV-0.4.3-debug.apk)** · **[可共存预览版 APK](https://github.com/Fineyx/MyEmby/releases/download/v0.4.3/MyEmby-TV-0.4.3-preview.apk)** · [电脑 Helper 0.1.1](https://github.com/Fineyx/MyEmby/releases/download/v0.4.3/MyEmby-Helper-0.1.1.zip) · [发布说明](https://github.com/Fineyx/MyEmby/releases/tag/v0.4.3) · [使用指南](docs/guide.md)

适用于 Android 6.0 及以上。需要自备可用的 Emby 账号和 HTTPS 服务器。当前为调试签名测试版。

## 0.4.3 更新

- 播放中进入「设置 → 切换版本」，按分辨率、编码和码率选择片源，保留当前进度和暂停状态。初次播放仍优先 4K。
- 首页和选集优先使用详情返回的进度。慢网下连续快进、快退时保留最后一次跳转，减少暂停后续播位置不准的情况。
- 收藏页可以找到单集并查看季集号。切换筛选时清空旧列表，加载失败可重试。
- Helper 地址按服务器和账号分别保存。升级后需要重新「保存并测试」。请同时更新电脑上的 Helper 至 0.1.1 并重启，命中缓存也会向服务器核验访问权限。

## 界面预览

以下为设计效果图，部分功能与当前测试版有差异。

![首页设计效果图](docs/images/home-v1.png)

| 媒体库 | 影片详情 |
| :---: | :---: |
| ![媒体库海报墙](docs/images/library-v1.png) | ![影片详情与版本选择](docs/images/details-v1.png) |
| **剧集选择** | **播放控制** |
| ![选季与选集](docs/images/episodes-v1.png) | ![播放控制栏与实时网速](docs/images/player-v2.png) |

## 测试范围

此前版本已在模拟器验证登录、剧集浏览、1080p H.264 直放、中文字幕切换、自动连播、播放中选集、偏好记忆、Helper 设置页连通测试、网络重试与链接刷新、失败页重试和播放诊断面板。0.4.3 新增的切换版本操作仍需在设备上验证。极米 NEW Z6X 真机兼容性尚待验证。

## 安装与操作

1. 首次安装可选标准版。已安装旧版时推荐预览版，可保留原应用和登录状态，预览版需单独登录。将 APK 复制到 U 盘，在电视或投影仪的文件管理器里打开安装包。
2. 打开 MyEmby，填写你的 Emby 服务器地址（完整 HTTPS 地址，例如 `https://media.example.com`），再输入账号和密码。
3. 用方向键选中海报，按确认进入详情。在「版本」「音轨」「字幕」中选好播放选项，再按「播放」。

| 播放中 | 操作 |
| --- | --- |
| 确认 | 呼出控制栏或执行高亮操作 |
| 上、下 | 选择进度条、返回播放按钮 |
| 左、右 | 进度条或隐藏控制栏时跳转 10 秒，按钮行内切换焦点 |
| 音轨、字幕、倍速 | 按确认循环切换，字幕包含关闭选项；按剧集记忆 |
| 选集 | 控制栏选择「选集」，直接切换季和集 |
| 切换版本 | 控制栏进入「设置 → 切换版本」，选择其他直放片源，按返回取消 |
| 自动连播 | 本集结束前 10 秒提示下一集，按返回取消；可在「设置」中开关 |
| 返回 | 收起控制栏，再按返回详情 |

外语音轨默认选择可解码的中文字幕。网速按播放器每秒收到的字节计算，缓冲充足时可能为零。播放进度在开始、暂停、跳转、播放期间每约 10 秒和退出时上报。网络异常会自动重试并刷新播放链接；解码失败时会推荐可切换的 H.264/1080p 版本。缓冲大小按片源码率自动调整，「设置」中可查看视频规格、解码器、帧数和缓冲诊断。

## 电脑辅助缓存（Helper）

`helper/` 目录提供 Windows 局域网缓存转发服务：按需缓存当前播放的原始媒体数据并转发给电视，不转码、不预拉下一集，不保存账号或令牌。

1. 在电脑上将 `helper/config.example.json` 复制为 `helper/config.json`，填写自己的 Emby 根地址（含 `/emby`）。双击 `helper/start-helper.bat`，记下控制台显示的地址，例如 `http://192.168.1.20:8099`。
2. 在电视应用首页右上角齿轮进入「设置」，填写 Helper 地址并选择「保存并测试」。
3. 连接成功后播放会走 Helper，播放页左上角显示「直放 · Helper」。可在设置中随时「关闭 Helper」恢复直连。

配置项、接口和测试见 [helper/README.md](helper/README.md)。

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
