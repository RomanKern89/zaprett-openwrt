# zaprett для Android 0.1.0

**Русский** · [English](#english)

zaprett для Android обходит блокировки YouTube, Discord и других сайтов прямо на телефоне — **без root**. Приложение
поднимает локальный VPN на самом устройстве: трафик идёт в интернет напрямую, без чужих серверов, а обход применяется
только к выбранным сайтам. Внутри — `tpws` из [zapret](https://github.com/bol-van/zapret); каталог сервисов и списки
сайтов те же, что в версии для роутера.

Руководство: [android/README.md](https://github.com/RomanKern89/zaprett-openwrt/blob/main/android/README.md)
([English](https://github.com/RomanKern89/zaprett-openwrt/blob/main/android/README.en.md),
[中文](https://github.com/RomanKern89/zaprett-openwrt/blob/main/android/README.zh-CN.md)).

![Главная](https://raw.githubusercontent.com/RomanKern89/zaprett-openwrt/main/android/docs/img/home-en.png)

## Возможности

- Одна кнопка: статус, время работы, скорость и объём трафика.
- 10 стратегий `tpws` с описаниями и **автоподбор**, который честно скажет, если блокировок нет.
- 13 сервисов (YouTube, Discord, Telegram, RuTracker и другие), свои домены и исключения.
- Выбор приложений: все, кроме отмеченных, или только отмеченные.
- Блокировка QUIC (UDP 443), проверка сайтов, журнал движка.
- **Виджет** на рабочий стол, **плитка** в быстрых настройках, ярлык «Вкл / выкл», автозапуск, «Постоянный VPN».
- **Обновление внутри приложения**: размер, SHA-256, пакет, сертификат подписи и номер версии проверяются до установки.
- Material 3, светлая и тёмная тема; русский, английский, китайский.

## Установка

1. Скачайте `zaprett-0.1.0.apk` ниже и откройте его.
2. Разрешите установку из этого источника, когда Android спросит.
3. Запустите zaprett, нажмите большую кнопку и подтвердите запрос на подключение VPN.

Требуется Android 8.0 или новее; один APK для arm64-v8a, armeabi-v7a, x86_64 и x86.

**Проверка файла:** `SHA256SUMS` рядом. Сертификат подписи (SHA-256):
`1c:2c:07:bf:61:92:1c:b9:68:ca:1a:fe:e4:d2:1e:10:fa:e5:ab:1a:ad:44:8c:83:27:5e:9b:6f:e3:ee:61:25` —
сверить: `apksigner verify --print-certs zaprett-0.1.0.apk`.

## Ограничения

Без root доступен только TCP-обход (`tpws`), голос Discord (UDP) он не затрагивает. Одновременно может работать только
одно VPN-приложение. Проверено на Android 14; Android 16 пока не проверялся.

---

## English

zaprett for Android gets YouTube, Discord and other blocked sites working right on the phone — **no root**. The app
runs a local VPN on the device itself: traffic goes straight out, through nobody's server, and the bypass applies only
to the selected sites. Inside is `tpws` from [zapret](https://github.com/bol-van/zapret); the service catalog and site
lists are the same as in the router version.

- One button with status, running time, speed and traffic.
- 10 `tpws` strategies with descriptions and **auto-pick**, which tells you plainly when nothing is blocked.
- 13 services, your own domains and exclusions; per-app choice (all except / only selected).
- QUIC blocking, site check, engine log.
- **Home-screen widget**, **Quick Settings tile**, "On / off" shortcut, start on boot, Always-on VPN.
- **In-app update** with size, SHA-256, package, signing certificate and version checks before install.
- Material 3, light and dark theme; English, Russian, Chinese.

Install: download `zaprett-0.1.0.apk`, open it, allow installs from this source, start zaprett and accept the VPN
connection request. Android 8.0 or newer. Signing certificate SHA-256 as above. Guide:
[android/README.en.md](https://github.com/RomanKern89/zaprett-openwrt/blob/main/android/README.en.md).
