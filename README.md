# MyEmby TV · 0.2.0

用遥控器浏览 Emby 媒体库、选集和原画直放。支持外语自动选择中文字幕、实时网速显示和断点续播。

**[下载 Android TV 测试版 APK（13.07 MiB）](https://github.com/Fineyx/MyEmby/releases/download/v0.2.0/MyEmby-TV-0.2.0-debug.apk)** · [发布说明](https://github.com/Fineyx/MyEmby/releases/tag/v0.2.0) · [使用指南](docs/guide.md)

适用于 Android 6.0 及以上。需要自备可用的 Emby 账号和 HTTPS 服务器。当前为调试签名测试版。

## 界面预览

以下为设计效果图，部分功能与当前测试版有差异。

![首页设计效果图](docs/images/home-v1.png)

| 媒体库 | 影片详情 |
| :---: | :---: |
| ![媒体库海报墙](docs/images/library-v1.png) | ![影片详情与版本选择](docs/images/details-v1.png) |
| **剧集选择** | **播放控制** |
| ![选季与选集](docs/images/episodes-v1.png) | ![播放控制栏与实时网速](docs/images/player-v2.png) |

## 测试范围

模拟器已验证登录、剧集浏览、1080p H.264 直放和中文字幕切换。测试的 4K HEVC 片源超出模拟器解码能力。极米 NEW Z6X 真机兼容性尚待验证。

## 安装与操作

1. 下载上方 APK，复制到 U 盘，在电视或投影仪的文件管理器里打开安装包。
2. 打开 MyEmby，核对预填的服务器地址。使用其他服务器时先修改地址，再输入账号和密码。
3. 用方向键选中海报，按确认进入详情。在「版本」「音轨」「字幕」中选好播放选项，再按「播放」。

| 播放中 | 操作 |
| --- | --- |
| 确认 | 呼出控制栏或执行高亮操作 |
| 上、下 | 选择进度条、返回播放按钮 |
| 左、右 | 进度条或隐藏控制栏时跳转 10 秒，按钮行内切换焦点 |
| 音轨、字幕、倍速 | 按确认循环切换，字幕包含关闭选项 |
| 返回 | 收起控制栏，再按返回详情 |

外语音轨默认选择可解码的中文字幕。网速按播放器每秒收到的字节计算，缓冲充足时可能为零。播放进度在开始、暂停、跳转、播放期间每约 10 秒和退出时上报。设备不支持的编码需手动换片源。

## 构建

项目使用 Kotlin、Compose 和 Media3。Windows 使用 JDK 17、Android SDK 35、Build Tools 35.0.0，设置 JAVA_HOME、ANDROID_HOME 后运行以下命令。

```powershell
.\gradlew.bat :app:assembleDebug :app:testDebugUnitTest :app:lintDebug
```

产物在 `app/build/outputs/apk/debug/app-debug.apk`。覆盖安装需要相同的签名密钥。自行构建的调试包通常无法直接覆盖 Releases 中的 APK。请勿提交密钥或用户会话。
