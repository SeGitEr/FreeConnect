## FreeConnect 1.5.3

Кнопка **Проверить** добавляет в журнал строку «Видеосерверы YouTube» с двумя адресами Google Video. Для каждого показан HTTP-код или этап ошибки, а рядом указаны тип сети и используемый профиль. Сравнить результаты можно на одной сети с выключенным VPN и с выбранным профилем. В журнале сохраняются только имена проверяемых серверов и результаты. Проверка тестового MP4 отдельно показывает ошибки HTTP и передачи данных. Доступность видеосерверов и воспроизведение конкретного ролика проверяются отдельно.

## FreeConnect 1.5.2

При автоподборе на новой сети FreeConnect проверяет ALT11 и ALT13 среди первых кандидатов. При повторном подключении сначала проверяется сохранённый результат. Ответ YouTube и передача тестового видео влияют на выбор профиля. Результат YouTube хранится отдельно от частичных ответов других сервисов. Для Wi-Fi используется отпечаток маршрутов и DNS, для мобильной сети — код оператора, когда Android его сообщает.

## FreeConnect 1.5.0

Локальный VPN на Android 8 и новее. Использует оригинальный [ByeDPI](https://github.com/hufrea/byedpi) и Zapret TPWS из закреплённых ревизий. Для этих режимов достаточно разрешения Android на VPN.

- **Стратегия → ByeDPI · Профиль YouTube** загружает команду со скриншота пользовательской проверки. **Стратегия → Своя команда** принимает строку аргументов ciadpi и проверяет её штатным движком перед сохранением. FreeConnect назначает локальный адрес и порт прокси.
- **Автоматически** сравнивает доступность YouTube, Discord и Telegram. При ответе YouTube проверяет два диапазона публичного тестового видео. Профиль с передачей данных получает приоритет. Приложение хранит результаты отдельно по Wi-Fi и мобильной сети. Для Wi-Fi использует характеристики маршрута, когда Android их предоставляет.
- **Запуск на телефоне**. Отключи другой VPN, выбери профиль YouTube и нажми **Включить**. В YouTube проверь запуск, перемотку и несколько минут воспроизведения сначала через Wi-Fi, затем через мобильную сеть. Запиши разрешение и задержки. **Проверить** и **Журнал диагностики** показывают веб-доступ и результат передачи тестового файла. Воспроизведение YouTube оценивается в самом YouTube.
- **APK** доступен в разделе **Artifacts** успешной сборки. Обновление поверх 1.4.0 зависит от совпадения сертификата. Сборка GitHub использует debug-подпись. [GitHub Actions](https://github.com/SeGitEr/FreeConnect/actions/workflows/android.yml)

## FreeConnect 1.4.0 (experimental upstream tpws backend)

New selectable mode TPWS starts the original bol-van/zapret v72.13 tpws executable compiled for Android from pinned upstream commit 87e058624c72863db53bdaf7fb6f16576dddb6ab. A loopback SOCKS5 bridge routes TCP CONNECT to tpws and UDP ASSOCIATE to the previous native relay. No root, no remote VPN relay, no Windows executable or kernel driver. This is the original TCP component, not a full winws/nfqws packet-level port. The mode uses one initial TCP split configuration and does not promise UDP/QUIC/voice bypass. Auto checks a direct baseline and at most four candidate profiles with shorter timeouts; manual profiles remain available. On Linux CI or local Linux, run `bash tools/build_tpws.sh` after installing the specified NDK before assembling the APK. The new mode must pass real-device testing; emulator fixture traffic cannot demonstrate bypass of provider restrictions.

## FreeConnect 1.3.0 — Zapret 1.10.4

Новые экспериментальные Android-профили ALT13 и EXP; обновлены ALT11/ALT12. Использованы шаблоны ACTIVE_DISCORD_UDP, TLS Sferum и Sochi Park из архива пользователя. Сохранены старые стратегии. Все 22 Windows-конфигурации перечислены в [каталоге](docs/zapret-1.10.4.md). Это не полный перенос 22 стратегий. Проверки CI не доказывают обход DPI на реальной сети.

# FreeConnect 1.2.0

FreeConnect запускает локальный сетевой сервис на Android 8 и новее. Локальный режим работает без root и удалённого сервера. Для режима WireGuard нужен доступный сервер и клиентский файл `.conf`. Android запрашивает системное разрешение VPN и показывает значок подключения.

## APK

В [GitHub Actions](https://github.com/SeGitEr/FreeConnect/actions/workflows/android.yml) открой успешную сборку нужного коммита и скачай артефакт FreeConnect. В архиве находятся `FreeConnect-1.2.0-debug.apk` и контрольная сумма SHA-256. Это тестовая сборка с debug-подписью.

На телефоне распакуй артефакт, открой APK и разреши установку из того приложения, которым открываешь файл. При первом запуске FreeConnect нажми «Включить» и подтверди запрос Android на VPN. Для установки с компьютера можно использовать `adb install -r FreeConnect-1.2.0-debug.apk`.

## WireGuard

В FreeConnect выбери «Импорт профиля» → «WireGuard (.conf)» и открой клиентский файл, выданный твоим сервером. Затем выбери «WireGuard» в списке стратегий и нажми «Включить». Состояние «WireGuard · сервер ответил» показывает, что приложение получило свежий ответ от узла. HTTPS-проверки используют маршруты выбранного профиля.

Конфигурация хранится в закрытом каталоге приложения. Сохраняй клиентский файл как секрет, так как он содержит закрытый ключ.

## Проверка на телефоне

1. На Wi-Fi нажми «Проверить» до включения. После включения повтори проверку через локальный прокси. Запиши результат для каждого сервиса.
2. Запусти ролик в YouTube. В Discord проверь загрузку сообщений и вход в голосовой канал. В Telegram отправь тестовое сообщение и открой медиа. Эти проверки выполняются непосредственно в приложениях.
3. Выбери стратегии ALT и FAKE вручную и повтори проверку. Перейди на мобильную сеть, проверь её профиль и вернись к Wi-Fi. FreeConnect отдельно запоминает полный и частичный результат HTTPS для Wi-Fi и мобильной сети.
4. Нажми «Отключить» и проверь исчезновение системного значка VPN. При ошибке открой журнал через FreeConnect.

Проверки внутри FreeConnect измеряют HTTPS-доступность. Журнал показывает этап ошибки для каждого сервиса. Если ни один профиль AUTO не прошёл первую проверку, FreeConnect повторяет один профиль с тайм-аутом. При итоговом результате 0/3 в журнал записывается также результат проверки без VPN. Работа видео, голоса, QUIC и приложений требует проверки на устройстве и у конкретного провайдера.

## ALT11 и ALT12 (Android-адаптации)

В версии 1.2.0 добавлены отдельные профили ALT12 и ALT11. Автоматический режим пробует их первыми после сохранённого успешного профиля.

Профили используют оригинальные TLS/QUIC/STUN шаблоны из предоставленного архива Zapret и соответствующие доменные/портовые группы, насколько это поддерживает локальный ByeDPI-движок. ALT11 и ALT12 различаются порядком/смещением TCP-десинхронизации и профилем UDP-подмены Discord.

**Это не побитовый перенос Windows BAT.** В исходных конфигурациях WinDivert управляет TCP timestamps/sequence overlap, повторяет пакеты и определяет Discord/STUN на уровне L7. Android-движок работает через VpnService и локальный SOCKS-поток; он не воспроизводит WinDivert timestamps/sequence manipulation и точную L7-классификацию. UDP-подмена и правила по портам — приближение, а не гарантия совпадения с Windows.

Проверка HTTPS в приложении измеряет только доступность трёх веб-точек. Для оценки результата отдельно проверь в самих приложениях воспроизведение YouTube, сообщения и голос Discord, сообщения и медиа Telegram. Реальная эффективность зависит от оператора, сети и актуальных правил DPI.

## Сборка

Нужны JDK 17, Android SDK 35, Build Tools 35.0.0 и NDK 28.2.13676358.

```sh
git submodule update --init --recursive
bash tools/build_ciadpi.sh
bash tools/build_tpws.sh
./gradlew testDebugUnitTest lintDebug assembleDebug
```

Локальный APK находится в `app/build/outputs/apk/debug/app-debug.apk`. Нативные зависимости закреплены на конкретных коммитах. Их лицензии включены в APK в `assets/licenses`. Сборка для Android использует [WireGuard Android](https://github.com/WireGuard/wireguard-android) и [wireguard-go](https://github.com/WireGuard/wireguard-go).

[Архитектура и совместимость импорта](docs/architecture.md)
