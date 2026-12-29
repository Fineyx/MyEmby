# MyEmby TV · 0.1.0

Android 6.0+ 独立测试版，使用 Kotlin、Compose 和 Media3。按原始文件直放，不请求转码。预填予初 HTTPS 地址，支持修改。设备端输入账号密码，登录后用 Android Keystore 保护会话。

## 安装与操作

通过投影仪允许的 APK 安装入口安装调试包。覆盖安装需使用同一签名。首次登录后，用方向键浏览首页、媒体库、继续观看和搜索。详情页按版本按钮循环切换原始片源。

| 播放中 | 操作 |
| --- | --- |
| 确认 | 呼出控制栏或执行高亮操作 |
| 上、下 | 选择进度条、返回播放按钮 |
| 左、右 | 进度条或隐藏控制栏时跳转 10 秒，按钮行内切换焦点 |
| 音轨、字幕、倍速 | 按确认循环切换，字幕包含关闭选项 |
| 返回 | 收起控制栏，再按返回详情 |

外语音轨默认选择可解码的中文字幕。网速按播放器每秒收到的字节计算，缓冲充足时可能为零。播放进度在开始、暂停、跳转、播放期间每约 10 秒和退出时上报。设备不支持的编码需手动换片源。

## 构建

Windows 使用 JDK 17、Android SDK 35、Build Tools 35.0.0，设置 JAVA_HOME、ANDROID_HOME 后运行：

```powershell
.\gradlew.bat :app:assembleDebug :app:testDebugUnitTest :app:lintDebug
```

产物在 `app/build/outputs/apk/debug/app-debug.apk`。本机首次构建使用 `.tools/androiduser/debug.keystore`，覆盖安装时保持相同的 ANDROID_USER_HOME。不要提交密钥或用户会话。
