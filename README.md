# Neko

Neko 是基于 [MatsuriDayo/NekoBoxForAndroid](https://github.com/MatsuriDayo/NekoBoxForAndroid) 与 [NekoPro](https://github.com/oh5uosnvh/NekoPro) 优化的 Android 代理客户端，采用 AI Coding 辅助开发。

## 下载

- 最新正式版：[GitHub Releases](https://github.com/oh5uosnvh/Neko/releases/latest)
- 当前版本：`v0.1.8-pre4`（versionCode `1010`）
- arm64：[neko-v0.1.8-android-arm64.apk](https://github.com/oh5uosnvh/Neko/releases/download/v0.1.8/neko-v0.1.8-android-arm64.apk)
- armv7：[neko-v0.1.8-android-armv7.apk](https://github.com/oh5uosnvh/Neko/releases/download/v0.1.8/neko-v0.1.8-android-armv7.apk)
- Android 包名：`mod.nb4a.mg`

### v0.1.8-pre4 预览版

- **修复首次打开网站一直转圈**：BitBoo 边缘会吞掉某些请求流（新建连接或空闲连接后的第一条），导致浏览器无限等待、刷新（命中热连接）才加载。D 系列现在给每个请求流加 4 秒响应头看门狗，超时自动丢弃连接并重试，不再卡死。
- 其余改动继承 v0.1.8-pre3。

### v0.1.8-pre3 预览版

- **导出顺序跟随卡片顺序**：导出剪切板、导出配置文件和节点链接受当前分组的实际排列影响——自定义模板排序（按自定义区规则）、按延迟、按名称或手动拖动后的顺序导出；YAML 导出仍原样输出，不做任何重排。
- 其余改动继承 v0.1.8-pre2。

### v0.1.8-pre2 预览版

- **D 系列连接复用**：同一节点只建立一条 HTTP/2 连接，所有请求在该连接上多路复用，不再为每个网站连接重新做一次慢速 TLS 握手（此前首次打开网页会卡住、刷新后才恢复的问题即由此引起）。
- **握手优化**：TLS 曲线固定 X25519/P-256 并启用会话缓存，失败自动重试一次。
- **超时生效**：读写截止时间现在会真正中断卡死的流，避免应用层无限等待。
- R 系列仍为预览状态，240KB 流控限制未解决。

### v0.1.8-pre1 预览版

- **BitBoo D 系列兼容**：VLESS 节点 uuid 加上 `#bitboo-D` 即按 BitBoo XHTTP 协议连接（xhttp stream-one + `x-bt-sig` 签名 + `psk` 参数）。
- **BitBoo R 系列兼容（预览）**：uuid 加上 `#bitboo-R` 即按 bitmux 协议连接（mTLS + 帧分多路复用 + identity header）。
- D 系列可正常使用；R 系列已能握手、测速并出网，但**下载约 240KB 后会被服务器流控暂停**（流控确认帧尚未实现，已知问题，后续版本修复）。
- 其余改动继承 v0.1.8 正式版。

同包名、同签名的旧版本（包括 `versionCode 985` 的 v0.1.8）可覆盖安装。

### v0.1.8 正式版改动

- **落地 IP**：仅使用 IPX 查询，恢复注册地、原生性、类型、黑名单四宫格；失败时不切换到其他服务。
- **DNS 与入口归属**：优化三网多地 DNS 查询和入口 IP 归属查询。
- **订阅与过滤**：订阅链接可按行批量导入，支持并发拉取；订阅组和配置组独立保存过滤规则，编辑框随包含、排除或组合模式切换。
- **VPN 通知栏**：新增当前代理模式按钮，显示智能分流或全局代理；点击切换并自动重连。
- **自定义区**：集中设置卡片拖动速度、页面过渡时长和滑动切换分组；关闭滑动后仍可点标签切换。
- **测速与兼容性**：修复 URL 测试冷启动占用节点超时的问题，并改进 VLESS Vision REALITY 的 Chrome 指纹兼容性。

同包名、同签名的旧版本（包括 `versionCode 980` 的测试版）可覆盖安装。校验和见发布附件 `SHA256SUMS.txt`。

## 项目说明

Neko 是独立维护的二创版本，参考并借鉴以下开源项目：

- [MatsuriDayo/NekoBoxForAndroid](https://github.com/MatsuriDayo/NekoBoxForAndroid)
- [NekoPro](https://github.com/Siu-Leung/NekoPro)

除上述来源说明外，本文档和发布内容均以 Neko 为主体；Neko 与相关项目及其维护者不存在官方隶属或背书关系。

## License

Neko 使用 GPL-3.0-or-later。完整许可正文见 [`LICENSE`](LICENSE)，第三方组件和上游声明见 [`NOTICE`](NOTICE)。
