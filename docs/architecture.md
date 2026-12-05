# FreeConnect

## Режимы версии 1.5.0

Профили «ByeDPI · Профиль YouTube» и «ByeDPI · Своя команда» запускают отдельный процесс ciadpi из того же закреплённого подмодуля, что и JNI-движок. Аргументы передаются списком в ProcessBuilder. Адрес 127.0.0.1 и порт задаёт приложение. Пользовательские опции со ссылкой на файл поддерживают встроенные значения. Старые ALT-профили используют JNI-движок. Zapret TPWS сохраняет свой TCP/SOCKS5-мост и использует прежний нативный прокси для UDP. Все локальные режимы используют один VPNService и маршруты TUN.

Автоподбор ограничен по времени, пробует сохранённый результат, пользовательский профиль, профиль YouTube и Zapret TPWS. При доступном HTTPS YouTube он проверяет два диапазона по 64 КиБ из публичного MP4. Полный результат требует передачи обоих диапазонов и успешных HTTPS-проверок трёх сервисов. Журнал отдельно показывает веб-ответы и данные тестового файла. APK включает ciadpi и TPWS для arm64-v8a, armeabi-v7a, x86_64 и x86.

Android local DPI circumvention project. Kotlin UI, native engine, Android VpnService. No remote relay by default.

## Strategy requirements
Prioritize ALT12 and ALT11 from Flowseal 1.9.9d based on user-reported Windows results. Preserve separate Wi-Fi and cellular profiles and last successful strategy. Do not label a strategy as supported until its Android implementation is verified. Windows WinDivert cannot be reused directly.

## Acceptance criteria
- One-button start/stop with real service state and safe shutdown.
- Automatic and manual strategy selection, including ALT and FAKE families.
- Independent YouTube, Discord and Telegram connectivity checks; distinguish web reachability from actual app functionality.
- Local diagnostic logs without credentials or traffic contents.
- Parse imported configurations as data, never execute batch files.
- Russian dark neon interface.
- GitHub Actions APK build, versioned artifacts, device tests.

## Реализация Android 1.0

Android-интерфейс написан на Kotlin. VpnService открывает IPv4 и IPv6 TUN. HevSocks5Tunnel принимает TCP и UDP из TUN и передаёт их в ByeDPI через локальный SOCKS5. FreeConnect исключён из собственного VPN, чтобы соединения движка выходили через физическую сеть. DNS берётся из настроек этой сети. Удалённый ретранслятор не используется.

AUTO сначала пробует последний профиль с результатом 3/3, затем последний профиль с частичным успехом для того же типа сети, встроенные ALT TCP, ALT TLS, FAKE TLS и совместимый импорт. HTTPS-проверки YouTube, Discord и Telegram выполняются параллельно для каждого кандидата. При равном результате предпочтение у стратегии, которая проверялась раньше. После общего результата 0/3 повторяется один профиль с тайм-аутом. Приложение отдельно различает согласование SOCKS5, TCP до сервиса и TLS. Ручной режим следует выбору для текущей сети. Журнал ограничен событиями сервиса и результатами проверок, которые хранятся в памяти.

Windows ALT11 и ALT12 из Flowseal 1.9.9d отличаются настройками TCP для списка Google и UDP для Discord/STUN. У них одинаковое правило QUIC. ALT1 в релизе назван `general (ALT).bat`. Эти стратегии остаются ориентирами для отдельного тестирования совместимости. Android-профили ALT и FAKE в меню имеют собственное поведение.

WireGuard доступен как отдельный режим при наличии клиентского файла. Для TCP и UDP используется стандартный зашифрованный туннель WireGuard. FreeConnect сохраняет настройки маршрутов и DNS из файла и показывает отдельно состояние TUN и ответ сервера. По умолчанию выбран локальный режим, а профиль WireGuard включается вручную.

Импорт читает до 64 КБ текста через системный диалог. Поддерживаемый пример создаёт отдельную стратегию Android для TLS на TCP/443.

```text
--filter-tcp=443 --dpi-desync=multisplit --dpi-desync-split-pos=23
```

Для многопрофильных Windows BAT интерфейс показывает количество правил и неподдерживаемые параметры. Импортированные команды и пути к полезным нагрузкам не исполняются.

Тесты проверяют безопасное распознавание конфигов, приоритет последней стратегии и интерпретацию HTTPS-ответов. Проверки через SOCKS подтверждают ответ сервера через локальный прокси. Сквозная маршрутизация через TUN, работа приложений и эффективность у конкретного провайдера проверяются на Android по шагам в README.

CI создаёт временный узел WireGuard на машине запуска и проверяет импорт, рукопожатие, прохождение TCP и UDP и снятие интерфейса при отключении.
