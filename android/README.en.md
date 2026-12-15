# zaprett for Android

[Русский](README.md) · **English** · [中文](README.zh-CN.md)

zaprett for Android gets YouTube, Discord and other blocked sites working right on your phone. No root needed: the app
runs a local VPN on the device itself, and traffic goes straight to the internet, not through someone else's server.
Inside is `tpws` from [zapret](https://github.com/bol-van/zapret); the service catalog and site lists are the same as
in the router version.

<p>
<img src="docs/img/home-en.png" width="240" alt="Home screen: bypass is on">
<img src="docs/img/strategies-en.png" width="240" alt="Strategies and auto-pick">
<img src="docs/img/home-dark-ru.png" width="240" alt="Dark theme">
</p>

## Contents

- [Features](#features)
- [Requirements](#requirements)
- [Install](#install)
- [First start](#first-start)
- [Screens](#screens)
- [Widget, tile and shortcut](#widget-tile-and-shortcut)
- [Updates](#updates)
- [How it works](#how-it-works)
- [Limitations](#limitations)
- [Privacy and permissions](#privacy-and-permissions)
- [Troubleshooting](#troubleshooting)
- [Building from source](#building-from-source)
- [Credits and licenses](#credits-and-licenses)

## Features

- **One button.** A big switch on the home screen with status, running time and traffic speed.
- **10 `tpws` strategies** chosen for the non-root mode, from the most commonly working to the most aggressive, each
  with a plain-language description.
- **Auto-pick.** The app checks the selected services without the bypass and then with every strategy, and suggests
  the best one. If nothing is blocked it says so instead of picking a strategy at random.
- **Sites.** 13 ready-made services from the router catalog (YouTube, Discord, Telegram, RuTracker and more), your own
  domains and exclusions. The bypass applies only to the selected sites; all other traffic goes as usual.
- **Telegram.** The Telegram app works through Telegram's own web entrances (WebSocket), without a proxy or
  third-party servers. On by default; no strategy is needed.
- **Secure DNS.** Site addresses are looked up over HTTPS, so the provider cannot replace them.
- **Apps.** "All except" mode (for example, a banking app around zaprett) or "Only selected".
- **Site check.** Shows what opens through the bypass and what your provider blocks without it.
- **QUIC.** UDP 443 is blocked by default, so browsers and YouTube switch to TCP, where the bypass works. Other UDP
  (DNS, games, calls) passes.
- **Home-screen widget** (small and large), **Quick Settings tile** and an **"On / off" shortcut** on the app icon.
- **Start with the phone** after a reboot, and support for the system "Always-on VPN" mode.
- **In-app update** from GitHub: download, signature check and install in a minute.
- **Engine log** you can share when reporting a problem.
- Light and dark theme, Material 3, English, Russian and Chinese.

## Requirements

- Android 8.0 (API 26) or newer. Tested on Android 14.
- An arm64-v8a, armeabi-v7a, x86_64 or x86 CPU (the APK carries the engine for all four).
- About 10 MB of storage.

## Install

1. Open the [**zaprett for Android 0.2.1**](https://github.com/RomanKern89/zaprett-openwrt/releases/tag/android-v0.2.1)
   release and download `zaprett-0.2.1.apk`.
2. Open the file. Android asks to allow installs from this source (your browser or file manager) — allow it and go back.
3. Tap "Install".

You can check the file against `SHA256SUMS` from the same release. All zaprett for Android releases are signed with
one certificate; its SHA-256 fingerprint is:

```
1c:2c:07:bf:61:92:1c:b9:68:ca:1a:fe:e4:d2:1e:10:fa:e5:ab:1a:ad:44:8c:83:27:5e:9b:6f:e3:ee:61:25
```

Check it with `apksigner verify --print-certs zaprett-0.2.1.apk` from the Android SDK.

## First start

1. Three short screens explain what the app does. The last one has "Get started".
2. Tap the big button. Android shows a "Connection request" — tap **OK**. This is the permission for the local VPN; it is
   asked once.
3. Android 13 and newer asks about notifications — allow them: while the bypass runs, a notification shows the speed
   and a "Turn off" button.
4. Open YouTube. If videos do not load, go to Strategies → "Pick automatically".

## Screens

**Home.** The switch, status ("Bypass is on"), running time, speed and traffic, the current strategy, the selected
services and the site check.

**Strategies.** The strategy list with descriptions, and auto-pick. Auto-pick takes about 20 seconds: a check without
the bypass first, then every strategy. The best one opens the most sites; on a tie the fastest wins, and the current
strategy stays if it is no worse.

**Sites.** Services from the catalog, your own domains (one per line, subdomains are included) and exclusions.

**Settings.** Apps, Block QUIC, Telegram through WebSocket, Secure DNS, Start with the phone, Always-on VPN, Update, Log, About.

<p>
<img src="docs/img/sites-dark-ru.png" width="240" alt="Sites">
<img src="docs/img/settings-dark-ru.png" width="240" alt="Settings">
</p>

## Widget, tile and shortcut

- **Widget.** Long-press the home screen → Widgets → zaprett. A tap anywhere on the widget turns the bypass on or off.
  Off is grey; on is the brand gradient with a green ring.
- **Tile.** Pull the shade down twice → the pencil (Edit) → drag the zaprett tile up.
- **Shortcut.** Long-press the zaprett icon → "On / off"; you can drop the shortcut on the home screen.

<img src="docs/img/widget.png" width="400" alt="Widget: off and on">

## Updates

zaprett checks GitHub once a day (you can turn this off in Settings → Update, or check by hand). When a new version is
out, a "Version … is available" card appears on the home screen.

Before installing, the app checks:

1. the file size and SHA-256 against the release data;
2. that the APK is zaprett and not another app;
3. that it is signed with the same certificate as the installed version;
4. that the version really is newer.

If any check fails, the file is deleted and nothing is installed. On the first update Android asks to let zaprett
install apps — a normal system prompt. Settings and selected sites are kept, and the bypass turns itself back on if it
was on.

If github.com does not open, the app reads the release information from a mirror on GitHub Pages.

## How it works

```
apps ─► VPN (tun, on the phone itself) ─► hev-socks5-tunnel ─► tpws (SOCKS5) ─► internet
                                                               └─ bypass only for the selected sites
```

- `VpnService` creates a virtual interface; zaprett itself is excluded from the VPN, so its own connections go out
  directly.
- [hev-socks5-tunnel](https://github.com/heiher/hev-socks5-tunnel) turns packets into connections and hands them to
  `tpws` over SOCKS5.
- `tpws` changes the start of TLS and HTTP connections to the selected sites so the provider's DPI does not recognise
  them. Connections to all other sites pass unchanged.
- **Telegram** is throttled by the IP addresses of its servers, so strategies do not help it. zaprett carries connections
  to those addresses through `kws1…kws5.web.telegram.org`, the entrances used by the web version of Telegram. Messages
  stay encrypted between the Telegram app and Telegram. If no entrance answers, the connection goes directly.
- **Telegram photos and videos** partly come from a separate server (DC203, `91.105.192.100`) that has no web entrance.
  zaprett connects to it itself, over WebSocket on port 80 or directly, and checks by its keys that this very server
  answered. If the provider blocks the address completely, you need [your own Cloudflare Worker](#telegram-worker).
- **Secure DNS** asks Google and Cloudflare over HTTPS. The address is tried through the engine with the strategy; if it
  does not open the site, another one is used, including the one from the phone's own DNS.
- UDP goes through a built-in relay (a `tpws` patch for UDP ASSOCIATE). QUIC can be blocked.
- If no sites are selected, the bypass applies to nothing — the app does not alter traffic "just in case".
- The engine restarts by itself if its process dies.

## Limitations

- **TCP bypass only.** Without root, Android cannot intercept packets the way `nfqws` does, so the strategies here are
  `tpws` strategies. With most providers that is enough for YouTube and Discord; Discord voice (UDP) is not affected
  by the bypass.
- **Telegram calls** use UDP and do not go through the bridge: if the provider cuts them, zaprett does not help.
- **Services blocked by IP address** (Instagram, Facebook) cannot be opened without a server abroad — use a VPN.
- **One VPN at a time.** Android keeps only one VPN app on. Turning on another VPN turns zaprett off.
- **Battery.** Some vendor skins (MIUI, EMUI, ColorOS) kill background services. If the bypass turns itself off, let
  zaprett run without restrictions in the battery settings.
- **Android 16** has not been tested yet.

## Privacy and permissions

zaprett collects and sends no data. The app's own network requests are:

- update checks and APK download — `api.github.com`, `github.com` and the GitHub Pages mirror;
- site check and auto-pick — the test addresses of the selected services (listed in the service catalog) and Telegram's
  servers;
- Secure DNS — the names of the sites you open go to Google (`8.8.8.8`) or Cloudflare (`1.1.1.1`) over HTTPS; turn it off
  in Settings if you do not want that;
- checking a found address — one short connection to the site you are opening.

| Permission | Why |
|---|---|
| VPN (`BIND_VPN_SERVICE`) | the local VPN the traffic goes through |
| Internet, network state | the bypass and the checks |
| Notifications, foreground service | the "bypass is running" notification; without it Android stops the service |
| Run at startup | Start with the phone, when enabled |
| Install apps | in-app update |
| App list (`QUERY_ALL_PACKAGES`) | the Apps screen: choosing which apps go around zaprett |

Android backup is disabled for zaprett data.

## Troubleshooting

**It turns on and immediately off.** Most likely another VPN is on, or "Always-on VPN" is assigned to another app.
Open Settings → Always-on VPN.

**YouTube still does not work.** Run auto-pick. If it says no blocking was found but videos do not load, the problem is
not DPI — check DNS. If no strategy helps, attach the log (Settings → Log → Share) to a report in
[Issues](https://github.com/RomanKern89/zaprett-openwrt/issues).

**Telegram says "Connecting…".** Make sure "Telegram through WebSocket" is on in Settings and the proxy is off in
Telegram itself (Data and Storage → Proxy Settings). The Check button on the home screen shows whether Telegram's servers
answer: "Telegram app: 8/8" (five servers for messages and three for photos and videos).

<a id="telegram-worker"></a>
**Telegram messages arrive, but photos and videos do not load.** Press Check on the home screen. If the text under
"Telegram app" says that the provider blocks the server with photos and videos, create your own Cloudflare Worker. It is
free and needs no card:

1. Sign up at [dash.cloudflare.com](https://dash.cloudflare.com/sign-up) and confirm your email.
2. Open "Workers & Pages", create a Worker from the "Hello World" example, name it `telegram`, for example, and press
   "Deploy".
3. Press "Edit code", delete the example, paste the whole text of
   [`telegram-worker.js`](worker/telegram-worker.js) and press "Deploy" again.
4. Open the Worker's address (like `telegram.name.workers.dev`) in a browser: it should answer `zaprett worker is running`.
5. In zaprett: Settings → "Own server for photos and videos", paste the address and save.

The Worker connects only to Telegram's addresses and sees only encrypted data. Do not share the address: the free plan
limits the number of requests per day.

**A service I did not select does not open.** The bypass covers only the selected services, YouTube and Discord by
default. Select the one you need on the Sites tab or add its domain.

**A site or app stopped working.** Add it to the exclusions on the Sites tab, or to "All except" on the Apps screen.

**No update arrives.** Settings → Update → "Check for updates". The error message is shown there.

## Building from source

You need JDK 17+, the Android SDK (platform 36, build-tools), NDK 27.2.12479018 and Python 3.

```sh
cd android
./gradlew assembleDebug          # debug build: app/build/outputs/apk/debug
./gradlew testDebugUnitTest lint # tests and lint
```

`tpws` is built from `third_party/zapret` with the `native/patch_tpws.py` patch (Gradle task `buildTpws`); the `tpws`
strategies live in `app/src/main/java/.../engine/Strategies.kt`; lists and services come from the router package
`packages/zaprett/files/usr/share/zaprett`. The version is set in `gradle.properties` (`zaprett.versionName`), and
`versionCode` is derived from it.

Signed build: `ZAPRETT_SIGNING_PROPERTIES=<file> ./gradlew assembleRelease`, where the file has `storeFile`,
`storePassword`, `keyAlias`, `keyPassword` (or the variables `ZAPRETT_KEYSTORE`, `ZAPRETT_KEYSTORE_PASS`,
`ZAPRETT_KEY_ALIAS`, `ZAPRETT_KEY_PASS`). Keys are never committed.

## Credits and licenses

- [zapret](https://github.com/bol-van/zapret) (bol-van), `tpws` v72.13 — MIT;
- [hev-socks5-tunnel](https://github.com/heiher/hev-socks5-tunnel) (hev) 2.21.0 with lwIP, hev-task-system and yaml —
  MIT and the component licenses in `third_party/hev-socks5-tunnel`;
- [tg-ws-proxy](https://github.com/Flowseal/tg-ws-proxy) (Flowseal) and
  [tg-ws-proxy-rs](https://github.com/valnesfjord/tg-ws-proxy-rs) (valnesfjord) — the table of Telegram servers and the
  way to connect over WebSocket, MIT;
- the idea and the service catalog — the Android app [zaprett](https://github.com/CherretGit/zaprett-app);
- AndroidX and Jetpack Compose — Apache 2.0.

The app code is MIT, like the rest of the project.
