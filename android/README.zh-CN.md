# zaprett Android 版

[Русский](README.md) · [English](README.en.md) · **中文**

zaprett Android 版直接在手机上让 YouTube、Discord 等被封锁的网站恢复访问。无需 root：应用在设备本机运行一个本地
VPN，流量直接出网，不经过任何第三方服务器。内部使用 [zapret](https://github.com/bol-van/zapret) 的 `tpws`，
服务目录和网站列表与路由器版相同。

<p>
<img src="docs/img/home-en.png" width="240" alt="首页：绕过已开启">
<img src="docs/img/strategies-en.png" width="240" alt="策略与自动选择">
<img src="docs/img/home-dark-ru.png" width="240" alt="深色主题">
</p>

## 功能

- **一个按钮**：首页大开关，显示状态、运行时间和流量速度。
- **10 种 `tpws` 策略**，专为免 root 模式挑选，从最常用到最激进排列，每种都有通俗说明。
- **自动选择**：先在不绕过的情况下检测所选服务，再逐一测试每种策略，推荐最佳策略。如果没有封锁，会直接说明，
  不会随意挑选。
- **网站**：路由器目录中的 13 个现成服务（YouTube、Discord、Telegram、RuTracker 等）、自定义域名和排除项。
  绕过只作用于所选网站，其余流量照常。
- **应用**：「除所选外全部」（例如让银行应用绕开 zaprett）或「仅所选」。
- **网站检测**：显示哪些网站通过绕过可以打开，以及运营商在不绕过时封锁了什么。
- **QUIC**：默认阻止 UDP 443，浏览器和 YouTube 会改用 TCP，绕过在 TCP 上生效。其他 UDP（DNS、游戏、通话）正常通过。
- 桌面**小部件**（小号和大号）、快捷设置**磁贴**、应用图标上的「开 / 关」**快捷方式**。
- **开机自动启动**，支持系统「始终开启的 VPN」。
- **应用内更新**（来自 GitHub）：下载、校验签名并安装，一分钟完成。
- 引擎**日志**，可在反馈问题时分享。
- 浅色和深色主题，Material 3，中文、英文、俄文界面。

## 系统要求

- Android 8.0（API 26）或更高版本。已在 Android 14 上测试。
- arm64-v8a、armeabi-v7a、x86_64 或 x86 处理器（APK 内含四种架构的引擎）。
- 约 10 MB 存储空间。

## 安装

1. 打开发布页 [**zaprett Android 版 0.1.0**](https://github.com/RomanKern89/zaprett-openwrt/releases/tag/android-v0.1.0)，
   下载 `zaprett-0.1.0.apk`。
2. 打开文件。Android 会要求允许来自该来源（浏览器或文件管理器）的安装——允许后返回。
3. 点击「安装」。

可以用同一发布页中的 `SHA256SUMS` 校验文件。所有 zaprett Android 版发布都使用同一证书签名，SHA-256 指纹：

```
1c:2c:07:bf:61:92:1c:b9:68:ca:1a:fe:e4:d2:1e:10:fa:e5:ab:1a:ad:44:8c:83:27:5e:9b:6f:e3:ee:61:25
```

可用 Android SDK 中的 `apksigner verify --print-certs zaprett-0.1.0.apk` 核对。

## 首次启动

1. 三个简短页面介绍应用功能，最后一页点击「开始使用」。
2. 点击大按钮。Android 会显示「连接请求」——点 **确定**。这是本地 VPN 的权限，只询问一次。
3. Android 13 及以上会询问通知权限——请允许：绕过运行时，通知栏显示速度和「关闭」按钮。
4. 打开 YouTube。如果视频加载不出来，进入「策略」→「自动选择」。

## 小部件、磁贴和快捷方式

- **小部件**：长按桌面 →「小部件」→ zaprett。点击小部件任意位置即可开启或关闭绕过。
- **磁贴**：下拉两次通知栏 → 铅笔（编辑）→ 把 zaprett 磁贴拖到上方。
- **快捷方式**：长按 zaprett 图标 →「开 / 关」，也可以把快捷方式放到桌面。

<img src="docs/img/widget.png" width="400" alt="小部件：关闭与开启">

## 更新

zaprett 每天检查一次 GitHub（可在「设置」→「更新」中关闭或手动检查）。有新版本时，首页会出现「新版本 … 可用」卡片。
安装前应用会检查：文件大小和 SHA-256、APK 确实是 zaprett、签名证书与已安装版本相同、版本确实更新。任一检查失败，
文件即被删除，不会安装。设置和所选网站会保留；如果更新前绕过是开启的，更新后会自动重新开启。
如果 github.com 无法访问，应用会从 GitHub Pages 镜像读取发布信息。

## 工作原理

```
应用 ─► VPN（tun，就在手机上）─► hev-socks5-tunnel ─► tpws（SOCKS5）─► 互联网
                                                      └─ 仅对所选网站绕过
```

zaprett 自身被排除在 VPN 之外；[hev-socks5-tunnel](https://github.com/heiher/hev-socks5-tunnel) 把数据包转换为连接
并通过 SOCKS5 交给 `tpws`；`tpws` 修改与所选网站的 TLS/HTTP 连接开头，使运营商的 DPI 无法识别，其他网站的连接
不做改动。UDP 经由内置中继（`tpws` 的 UDP ASSOCIATE 补丁）转发。未选择任何网站时，不对任何流量做绕过。
引擎进程退出后会自动重启。

## 限制

- **只有 TCP 绕过**：没有 root，Android 无法像 `nfqws` 那样拦截数据包，因此这里使用 `tpws` 策略。对大多数运营商，
  这足以让 YouTube 和 Discord 恢复；Discord 语音（UDP）不受绕过影响。
- **同一时间只能有一个 VPN**：开启其他 VPN 会关闭 zaprett。
- **电池优化**：部分系统（MIUI、EMUI、ColorOS）会杀掉后台服务。如果绕过自动关闭，请在电池设置中允许 zaprett
  不受限制地运行。
- **Android 16** 尚未测试。

## 隐私

zaprett 不收集、不发送任何数据。应用自身的网络请求只有：检查更新和下载 APK（`api.github.com`、`github.com`、
GitHub Pages 镜像），以及网站检测和自动选择时访问所选服务的测试地址。Android 备份对 zaprett 数据关闭。

权限说明、常见问题和从源码构建，见[英文版说明](README.en.md#privacy-and-permissions)。

## 致谢与许可

[zapret](https://github.com/bol-van/zapret)（bol-van，`tpws` v72.13，MIT）；
[hev-socks5-tunnel](https://github.com/heiher/hev-socks5-tunnel)（hev，2.21.0，MIT 及其组件许可）；
想法和服务目录来自 Android 应用 [zaprett](https://github.com/CherretGit/zaprett-app)；AndroidX 与 Jetpack Compose（Apache 2.0）。
应用代码与整个项目一样采用 MIT 许可。
