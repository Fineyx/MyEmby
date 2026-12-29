# MyEmby Helper

运行在 Windows 电脑上的局域网缓存转发服务。电视仍使用自己的 Emby 账号和令牌播放原画，Helper 只做三件事：

- 按需缓存当前播放的原始媒体数据到电脑磁盘，重复观看、回拖和断线重试时从局域网读取。
- 转发原始字节，不转码、不预拉下一集、不并行测速。
- 不保存账号、密码或令牌；令牌仅随每次请求透传给已配置的 Emby 服务器。

## 快速开始

需要 Windows 和 Python 3.9 及以上（本机已安装 Python 3.11）。

1. 复制 `config.example.json` 为 `config.json`，把 `server` 改为你的 Emby 根地址，例如 `https://media.example.com/emby`。
2. 双击 `start-helper.bat`。首次启动若弹出 Windows 防火墙提示，勾选「专用网络」并允许。
3. 控制台会显示电视端使用的地址，例如 `http://192.168.1.20:8099`。保持窗口开启即可。
4. 手机或电脑浏览器打开该地址，看到 `{"ok":true,...}` 说明服务正常。

按 `Ctrl+C` 或关闭窗口停止服务。

## 配置项

| 字段 | 默认值 | 说明 |
| --- | --- | --- |
| `port` | `8099` | 局域网监听端口 |
| `bind` | `0.0.0.0` | 监听地址，仅本机使用可改为 `127.0.0.1` |
| `server` | 空 | 唯一允许代理的 Emby 根地址，含反向代理子路径，例如 `https://example.com/emby` |
| `cache_dir` | `cache` | 缓存目录，相对路径以 `config.json` 所在目录为准 |
| `cache_limit_gb` | `20` | 缓存上限（GB），超出后按最近最少使用清理；`0` 表示不限制 |
| `connect_timeout` | `15` | 连接 Emby 超时（秒） |
| `read_timeout` | `20` | 读取 Emby 超时（秒） |

也可以用命令行覆盖：`python myemby_helper.py --server https://example.com/emby --port 8099 --limit-gb 30`。

## 接口

### `GET /stream?url=<原始播放地址>`

`/proxy` 为同一接口的别名。电视端把原始 Emby 播放地址 URL 编码后放入 `url` 参数，并附带自己的认证头：

- `X-Emby-Token`
- `X-Emby-Authorization`

Helper 行为：

- 只允许 `server` 同源且路径在其之下的地址，其他地址返回 `403`。
- 支持单段 `Range` 请求，返回标准 `200`、`206`、`416`；已缓存区间直接读本地文件，缺失区间按需向上游请求对应 Range 并边下边写缓存。
- 上游返回 `401`、`403`、`429` 时原样返回状态码，`429` 保留 `Retry-After`。
- 跨域跳转（例如 CDN）不转发认证头，只缓存最终原始数据。
- 缓存键忽略 `PlaySessionId`、`api_key`、`token` 等会话或凭据参数，同一片源重新播放可命中缓存。

### `GET /health`

返回服务状态、版本和缓存统计，不包含服务器地址、令牌或带签名参数：

```json
{
  "ok": true,
  "version": "0.1.0",
  "configured": true,
  "active_streams": 0,
  "cache": { "entries": 0, "cached_bytes": 0, "limit_bytes": 21474836480 }
}
```

可选参数 `?server=<URL 编码的 Emby 地址>` 用于让电视端核对服务器是否一致，返回 `"server_match": true/false`。

## 电视端接入约定

Android TV 端设置页已支持：

1. 设置中填写 Helper 地址，例如 `http://192.168.1.20:8099`，点击「保存并测试」会请求 `/health?server=...` 并核对服务器。
2. 启用后，`Emby.stream()` 返回 `Helper地址/stream?url=<编码后的原播放地址>`，不再直接请求 Emby。
3. 网络拦截器对 Helper 地址同样附加 `X-Emby-Token` 与 `X-Emby-Authorization` 请求头。
4. 外挂字幕通过 `/proxy?url=...` 走缓存。

## 缓存与安全

- 缓存按 `cache/<sha256>/` 存放，`meta.json` 记录来源地址（已去除会话与令牌参数）和已缓存区间，数据按 4 MiB 分块保存。
- 删除 `cache` 目录即可清空缓存。
- 日志只打印请求路径和缓存/上游字节数，不打印查询参数、令牌或带签名的播放地址。
- Helper 不存储任何 Emby 凭据。没有有效 Emby 令牌的请求会在上游得到 `401`，无法借此访问服务器。

## 测试

```powershell
python helper\test_helper.py
```

覆盖缓存命中、跨会话缓存键、分段与跳转填充、认证头转发、跨域跳转去认证、`401/403/429/416`、HEAD、拒绝非配置服务器地址、LRU 清理等 8 项测试。
