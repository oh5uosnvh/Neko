# Neko

Neko 是基于 [MatsuriDayo/NekoBoxForAndroid](https://github.com/MatsuriDayo/NekoBoxForAndroid) 与 [NekoPro](https://github.com/oh5uosnvh/NekoPro) 优化的 Android 代理客户端，采用 AI Coding 辅助开发。

## 下载

- 最新正式版：[GitHub Releases](https://github.com/oh5uosnvh/Neko/releases/latest)
- 当前版本：`v0.1.8-pre1`（versionCode `995`）
- arm64：[neko-v0.1.8-android-arm64.apk](https://github.com/oh5uosnvh/Neko/releases/download/v0.1.8/neko-v0.1.8-android-arm64.apk)
- armv7：[neko-v0.1.8-android-armv7.apk](https://github.com/oh5uosnvh/Neko/releases/download/v0.1.8/neko-v0.1.8-android-armv7.apk)
- Android 包名：`mod.nb4a.mg`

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
