# zaprett для Windows 0.1.5

zaprett — обход DPI-блокировок и замедлений (YouTube, Discord и другие сервисы) на компьютере с Windows 10/11 движком
[zapret](https://github.com/bol-van/zapret). Это **не VPN и не прокси**: ваш IP-адрес не меняется, трафик никуда не
перенаправляется — программа меняет только то, как компьютер отправляет первые пакеты соединений с выбранными сайтами,
чтобы оборудование провайдера их не распознало.

В 0.1.5 zaprett **сам узнаёт о новых версиях и ставит их** по вашей команде — скачивать установщик вручную больше не нужно.

Подробное руководство со снимками экрана — [windows/README.md](https://github.com/RomanKern89/zaprett-openwrt/blob/main/windows/README.md),
раздел [«Обновление программы»](https://github.com/RomanKern89/zaprett-openwrt/blob/main/windows/README.md#обновление-программы).

## Что нового в 0.1.5

- **Обновление программы.** Служба через 3 минуты после запуска и дальше раз в сутки проверяет, вышла ли новая версия,
  и сообщает о ней уведомлением у значка (один раз на версию). Установить — «Настройки» → «Обновления» →
  **«Установить обновление»** или командой `zaprett.exe update install`; проверить вручную — **«Проверить сейчас»** или
  `zaprett.exe update check`. Обход останавливается на несколько секунд, окно zaprett перезапускается само; настройки,
  свои списки и стратегии сохраняются.
- **Проверка обновления.** Описание версии подписано ключом проекта (ed25519), подпись проверяется до чтения файла;
  установщик сверяется по размеру и SHA-256 с подписанным описанием, при несовпадении удаляется и не запускается. Более
  старую или ту же версию zaprett обновлением не считает.
- **Кто может обновлять:** администраторы и участники группы «zaprett Operators» — те же, кто может менять настройки.
- Ежедневную проверку можно выключить: «Настройки» → «Обновления» → «Проверять обновления».

**Важно:** 0.1.4 и более ранние версии обновляться сами не умеют — 0.1.5 нужно один раз поставить вручную (см. «Установка»).
Следующие версии придут уже через обновление внутри программы.

## Возможности

- **Мастер первой настройки**: выбор сервисов (YouTube, Discord и др.), проверка конфликтующих программ, проверка сайтов
  и автоматический подбор работающей стратегии.
- **Автоподбор стратегии без остановки обхода**: кандидаты проверяются изолированно, основной обход не перезапускается.
- **Монитор доступности**: проверяет сайты по расписанию, предупреждает, когда они перестали открываться, и может сам
  восстановить работу быстрым автоподбором.
- **Главная страница** с состоянием обхода и кнопкой включения; **значок в области уведомлений** с цветом по состоянию и
  меню: включить/выключить, проверить сайты, открыть, закрыть интерфейс, закрыть zaprett полностью.
- **Обновление программы**: служба раз в сутки проверяет новую версию и ставит её по вашей команде (подпись ed25519,
  SHA-256 установщика).
- **Свои списки и подписки**, каталог стратегий и списков с ежедневным обновлением (отключается в настройках).
- **Диагностика** одной кнопкой; движки zapret и zapret2, драйвер WinDivert — внутри установщика.
- **Права**: менять настройки могут администраторы и группа «zaprett Operators», остальные — в режиме «Только просмотр».
- **Интерфейс на русском, английском и китайском**, светлая и тёмная темы; командная строка `zaprett.exe` с выводом в JSON.
- **Для администраторов**: тихая установка с параметрами (сервисы, автозапуск, язык, значок, ярлык, папка).

## Какой файл скачать

| Файл | Кому |
|---|---|
| **`zaprett-0.1.5-x64-setup.exe`** | **рекомендуется.** Внутри тот же MSI; разрешение администратора Windows спрашивает сразу после двойного щелчка |
| `zaprett-0.1.5-x64.msi` | для администраторов: тихая установка, групповые политики |
| `SHA256SUMS` | контрольные суммы обоих файлов |

## Установка

1. Скачайте `zaprett-0.1.5-x64-setup.exe` и `SHA256SUMS` из раздела **Assets** ниже.
2. Проверьте файл: `Get-FileHash .\zaprett-0.1.5-x64-setup.exe -Algorithm SHA256` — значение должно совпасть с
   `SHA256SUMS` и строкой ниже.
3. Запустите файл. **Установщик не подписан сертификатом разработчика кода**: если появится окно «Система Windows
   защитила ваш компьютер», нажмите **«Подробнее»** → **«Выполнить в любом случае»**.
4. В окне «Разрешить этому приложению вносить изменения?» нажмите **«Да»** (издатель — «неизвестный», это следствие
   отсутствия подписи).
5. Пройдите страницы установщика (флажки «Показывать значок при входе» и «Создать ярлык на рабочем столе» включены).
   После «Готово» откроется мастер настройки.

**Обновление с 0.1.0–0.1.4:** запустите `setup.exe` поверх — настройки, свои списки и стратегии, выбор значка и ярлыка
сохранятся, перезагрузка не нужна.

**Тихая установка:**

```
zaprett-0.1.5-x64-setup.exe /qn SERVICES=youtube,discord AUTOSTART=1 LANG=ru /l*v install.log
msiexec /i zaprett-0.1.5-x64.msi /qn DESKTOPSHORTCUT=0 TRAYAUTOSTART=0
```

**Удаление:** «Параметры» → «Приложения» → zaprett → «Удалить»; вместе с настройками —
`msiexec /x zaprett-0.1.5-x64.msi REMOVEDATA=1`.

## Требования

Windows 10 версии 2004 (сборка 19041) и новее, включая LTSC 2021, или Windows 11; только x64; права администратора для
установки. Больше ничего ставить не нужно: .NET 10, Windows App SDK, движки и WinDivert — внутри.

**SHA256:**

```
cbe63583d3ecf108a3cbb4ecd990a82294ad9ccf942b5674bec830ea15c42ebb  zaprett-0.1.5-x64-setup.exe
fc49636bb5a468af29577491a0f61382fdd1b29e3d7e01a47c3a204b551b6127  zaprett-0.1.5-x64.msi
```

## Что проверено

- На **Windows 11 24H2**: обновление 0.1.4 → 0.1.5 через `setup.exe /qn` — служба и обход работают, версия 0.1.5.
- Обновление изнутри программы: 0.1.5 → тестовая 0.1.6 с тестового сервера обновлений — скачивание, проверка подписи и
  SHA-256, установка без окон, служба снова работает. Отказы: подделанное описание и подменённый установщик —
  ничего не ставится.
- Права: обычный пользователь получает отказ, участник «zaprett Operators» запускает установку обновления (проверено
  через службу от имени временной учётной записи).
- Автотесты: 1317, провалов нет.

## Известные ограничения

- `setup.exe` и MSI не подписаны сертификатом разработчика кода — предупреждение SmartScreen, «неизвестный издатель».
- Возврат значка в области уведомлений после обновления изнутри программы проверен автотестами, вживую на рабочем
  столе — нет.
- Шифрованный DNS из zaprett — только в Windows 11. Только x64; трафик, раздаваемый другим устройствам, не
  обрабатывается; совместная работа с разными VPN и антивирусами проверена не полностью.

---

# zaprett for Windows 0.1.5 — English

zaprett bypasses DPI blocking and throttling (YouTube, Discord and more) on a Windows 10/11 PC with the
[zapret](https://github.com/bol-van/zapret) engine. It is **not a VPN or proxy**. Full guide:
[windows/README.en.md](https://github.com/RomanKern89/zaprett-openwrt/blob/main/windows/README.en.md).

**What's new in 0.1.5 — the app updates itself.** The service checks for a new version 3 minutes after start and then
once a day, and tells you with a tray notification. Install it in Settings → Updates → **Install update** or with
`zaprett.exe update install`; check by hand with **Check now** or `zaprett.exe update check`. The version description is
signed with the project's ed25519 key and the installer is checked by size and SHA-256 before it runs. Administrators
and members of "zaprett Operators" can install updates. Settings, own lists and strategies are kept.

**Important:** 0.1.4 and older cannot update themselves — install 0.1.5 by hand once; later versions arrive in-app.

**Download:** `zaprett-0.1.5-x64-setup.exe` (recommended) or `zaprett-0.1.5-x64.msi` (administrators). Not code-signed:
SmartScreen → More info → Run anyway; answer Yes in the permission prompt. Run it over 0.1.0–0.1.4; settings are kept.

SHA256: `cbe63583d3ecf108a3cbb4ecd990a82294ad9ccf942b5674bec830ea15c42ebb` (setup.exe), `fc49636bb5a468af29577491a0f61382fdd1b29e3d7e01a47c3a204b551b6127` (msi).

**Verified:** Windows 11 24H2 — upgrade 0.1.4 → 0.1.5; in-app update 0.1.5 → test 0.1.6 from a test update server
(tampered description and swapped installer are refused); operator vs. standard user rights through the service.
1317 automated tests, no failures.

**Requirements:** Windows 10 2004 (19041)+ incl. LTSC 2021, or Windows 11; x64; admin rights to install.

---

# zaprett Windows 版 0.1.5 — 简体中文

zaprett 使用 [zapret](https://github.com/bol-van/zapret) 引擎在 Windows 10/11 上绕过 DPI 封锁和限速（YouTube、Discord 等）。
**它不是 VPN 或代理。** 完整说明：[windows/README.zh-CN.md](https://github.com/RomanKern89/zaprett-openwrt/blob/main/windows/README.zh-CN.md)。

- 0.1.5 新增：**程序自动检查更新**（启动 3 分钟后及每天一次），在“设置”→“更新”中点击“安装更新”或运行 `zaprett.exe update install` 即可安装。更新说明使用 ed25519 签名，安装程序按大小和 SHA-256 校验。管理员和 “zaprett Operators” 成员可以安装更新。
- 0.1.4 及更早版本无法自动更新，请手动安装一次 0.1.5。
- 推荐下载 `zaprett-0.1.5-x64-setup.exe`；`.msi` 供管理员使用。未签名：SmartScreen 出现时点击“更多信息”→“仍要运行”。
- SHA256：`cbe63583d3ecf108a3cbb4ecd990a82294ad9ccf942b5674bec830ea15c42ebb`（setup.exe），`fc49636bb5a468af29577491a0f61382fdd1b29e3d7e01a47c3a204b551b6127`（msi）。
