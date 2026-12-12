package io.github.segiter.freeconnect

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.net.ConnectivityManager
import android.net.Network
import android.net.VpnService
import android.os.Build
import android.os.Bundle
import android.text.InputFilter
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.WindowInsets
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.util.concurrent.Executors

class MainActivity : Activity() {
    private val profiles by lazy { Profiles(this) }
    private val wireGuardProfile by lazy { WireGuardProfile(this) }
    private val connectivity by lazy { getSystemService(ConnectivityManager::class.java) }
    private val directChecks = Executors.newSingleThreadExecutor()
    private var directBusy = false
    private var directResults = emptyMap<ServiceTarget, ProbeResult>()
    private var directVideo: VideoSample? = null
    private var directNetwork: Network? = null
    private val listener: () -> Unit = { render() }
    private var networkListening = false
    private val networkCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) { runOnUiThread { render() } }
        override fun onLost(network: Network) { runOnUiThread { render() } }
    }

    private lateinit var networkLabel: TextView
    private lateinit var stateLabel: TextView
    private lateinit var detailLabel: TextView
    private lateinit var power: Button
    private lateinit var profileButton: Button
    private lateinit var checkButton: Button
    private lateinit var probeCaption: TextView
    private lateinit var videoStatus: TextView
    private val probeLabels = mutableMapOf<ServiceTarget, TextView>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        buildContent()
    }

    override fun onStart() {
        super.onStart()
        Runtime.addListener(listener)
        runCatching { connectivity.registerDefaultNetworkCallback(networkCallback) }
            .onSuccess { networkListening = true }
        render()
    }

    override fun onStop() {
        Runtime.removeListener(listener)
        if (networkListening) connectivity.unregisterNetworkCallback(networkCallback)
        networkListening = false
        super.onStop()
    }

    override fun onDestroy() {
        directChecks.shutdownNow()
        super.onDestroy()
    }

    private fun buildContent() {
        val scroll = ScrollView(this).apply {
            isFillViewport = true
            setBackgroundColor(palette.background)
        }
        val page = column()
        fun pad(left: Int, top: Int, right: Int, bottom: Int) {
            page.setPadding(dp(20) + left, dp(22) + top, dp(20) + right, dp(24) + bottom)
        }
        pad(0, 0, 0, 0)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            window.setDecorFitsSystemWindows(false)
            scroll.setOnApplyWindowInsetsListener { _, insets ->
                val bars = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
                pad(bars.left, bars.top, bars.right, bars.bottom)
                insets
            }
        }
        scroll.addView(page)
        setContentView(scroll)

        val header = row()
        header.addView(title("FreeConnect", 28).apply { letterSpacing = -0.035f },
            LinearLayout.LayoutParams(0, -2, 1f))
        networkLabel = label("", 13, palette.accent).apply {
            setPadding(dp(10), dp(6), dp(10), dp(6))
            background = shape(palette.surface, 12, palette.border)
        }
        header.addView(networkLabel)
        page.addView(header)

        val hero = column().apply {
            gravity = Gravity.CENTER_HORIZONTAL
            background = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(palette.heroTop, palette.surface)).apply {
                cornerRadius = dp(26).toFloat()
                setStroke(dp(1), palette.border)
            }
            setPadding(dp(16), dp(22), dp(16), dp(18))
        }
        page.addView(hero, blockParams(18))
        power = action("Включить", primary = true) { toggle() }.apply {
            minHeight = dp(56)
        }
        stateLabel = title("", 24).apply { gravity = Gravity.CENTER }
        detailLabel = label("", 14, palette.muted).apply { gravity = Gravity.CENTER }
        hero.addView(stateLabel, blockParams())
        hero.addView(detailLabel, blockParams(7))
        hero.addView(power, blockParams(16))

        val profile = card("Стратегия")
        profileButton = action("") { pickProfile() }
        profile.addView(profileButton, blockParams(6))
        profile.addView(action("Импорт профиля") { pickImportFormat() }, blockParams(4))
        page.addView(profile, blockParams(14))

        val services = card("Проверка подключения")
        probeCaption = label("", 13, palette.muted)
        services.addView(probeCaption, blockParams(4))
        ServiceTarget.entries.forEach { target ->
            val service = row().apply {
                minimumHeight = dp(45)
                addView(label(target.label, 16, palette.text), LinearLayout.LayoutParams(0, -2, 1f))
            }
            probeLabels[target] = label("", 14, palette.muted)
            service.addView(probeLabels.getValue(target))
            services.addView(service, blockParams())
        }
        videoStatus = label("", 13, palette.muted)
        services.addView(videoStatus, blockParams(4))
        checkButton = action("Проверить") { startCheck() }
        services.addView(checkButton, blockParams(4))
        page.addView(services, blockParams(14))
        page.addView(action("Журнал диагностики") { openJournal() }, blockParams(14))
    }

    private fun render() {
        if (isDestroyed) return
        val current = Runtime.state
        val reachableCount = current.probes.values.count { it is ProbeResult.Reachable }
        val checkedWithoutAccess = current.phase == Phase.ACTIVE &&
            !current.checking && current.probes.isNotEmpty() && reachableCount == 0
        val currentNetwork = readNetwork(this)
        val network = if (current.phase == Phase.ACTIVE && !current.wireGuard) {
            current.network
        } else {
            currentNetwork.kind
        }
        val activeTitle = current.strategy?.let { strategy ->
            if (strategy.arguments == null && strategy.preset != AndroidPreset.TPWS) {
                "${strategy.engine} · ${strategy.title}"
            } else strategy.title
        } ?: "Локальный профиль"
        networkLabel.text = network.title
        stateLabel.text = when (current.phase) {
            Phase.OFF -> "Отключено"
            Phase.STARTING -> if (current.checking) "Подбираем стратегию" else "Подключаемся"
            Phase.ACTIVE -> "VPN активен"
            Phase.STOPPING -> "Отключаемся"
            Phase.ERROR -> "Ошибка подключения"
        }
        stateLabel.setTextColor(if (current.phase == Phase.ACTIVE && !checkedWithoutAccess) palette.accent
            else if (current.phase == Phase.ERROR || checkedWithoutAccess) palette.warning else palette.text)
        detailLabel.text = current.error ?: when {
            current.wireGuard && current.wireGuardHandshake == true -> "WireGuard · сервер ответил"
            current.wireGuard && current.phase == Phase.ACTIVE -> "WireGuard · ожидаем ответ сервера"
            current.wireGuard || profiles.wireGuardSelected -> "WireGuard"
            current.phase == Phase.ACTIVE && current.checking ->
                "$activeTitle · проверка сервисов"
            current.phase == Phase.ACTIVE && current.probes.isNotEmpty() ->
                "$activeTitle · HTTPS $reachableCount/${ServiceTarget.entries.size}"
            else -> current.strategy?.let { activeTitle } ?: "Локальное подключение"
        }
        power.text = when (current.phase) {
            Phase.ACTIVE, Phase.STARTING -> "Отключить"
            Phase.STOPPING -> "Отключаем…"
            else -> "Включить"
        }
        power.isEnabled = current.phase != Phase.STOPPING

        val preset = profiles.selected(network)
        val saved = profiles.lastSuccessful(network, currentNetwork.profileIdentity)
        profileButton.text = if (profiles.wireGuardSelected) {
            "WireGuard"
        } else {
            preset?.title ?: if (saved == null) "Автоматически" else "Авто · ${saved.title}"
        }
        profileButton.isEnabled = network != NetworkKind.OFFLINE && current.phase != Phase.STOPPING
        val results = if (current.phase == Phase.ACTIVE || current.phase == Phase.ERROR) current.probes
            else if (directNetwork == currentNetwork.connection && current.phase == Phase.OFF) directResults
            else emptyMap()
        probeCaption.text = if (current.phase == Phase.ACTIVE || current.phase == Phase.STARTING) {
            if (current.wireGuard) "Через WireGuard" else "Через локальный прокси"
        } else {
            "Веб-доступность сервисов"
        }

        for ((target, status) in probeLabels) {
            val result = results[target]
            status.text = when (result) {
                is ProbeResult.Reachable -> "Доступен · ${result.code}"
                is ProbeResult.HttpError -> "Ответ · ${result.code}"
                is ProbeResult.Failure -> result.detail
                null -> if (current.checking || directBusy) "Проверяем…" else "Ожидает проверки"
            }
            status.setTextColor(when (result) {
                is ProbeResult.Reachable -> palette.accent
                null -> palette.muted
                else -> palette.warning
            })
        }
        val video = if (current.phase == Phase.ACTIVE || current.phase == Phase.ERROR) current.video
            else if (current.phase == Phase.OFF && directNetwork == currentNetwork.connection) directVideo
            else null
        videoStatus.visibility = if (current.wireGuard && current.phase == Phase.ACTIVE) View.GONE else View.VISIBLE
        videoStatus.text = "Тестовое видео · " + (video?.detail
            ?: if (current.checking || directBusy) "проверяем…" else "ожидает проверки")
        videoStatus.setTextColor(if (video?.complete == true) palette.accent else palette.muted)
        checkButton.isEnabled = !current.checking && !directBusy &&
            (network != NetworkKind.OFFLINE || current.wireGuard && current.phase == Phase.ACTIVE) &&
            current.phase != Phase.STARTING && current.phase != Phase.STOPPING
        checkButton.text = if (current.checking || directBusy) "Проверяем…" else "Проверить"
    }

    private fun toggle() {
        when (Runtime.state.phase) {
            Phase.ACTIVE, Phase.STARTING -> service(FreeConnectService.STOP)
            Phase.STOPPING -> Unit
            else -> try {
                val permission = VpnService.prepare(this)
                if (permission == null) startVpn() else startActivityForResult(permission, vpnRequest)
            } catch (_: IllegalStateException) {
                toast("Системное разрешение VPN недоступно")
            }
        }
    }

    private fun startVpn() {
        try {
            startForegroundService(Intent(this, FreeConnectService::class.java)
                .setAction(FreeConnectService.START))
            if (Build.VERSION.SDK_INT >= 33 && !notificationRequested &&
                checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
            ) {
                notificationRequested = true
                requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), notificationRequest)
            }
        } catch (_: IllegalStateException) {
            toast("Открой FreeConnect и повтори запуск")
        } catch (_: SecurityException) {
            toast("Система не разрешила запуск VPN")
        }
    }

    private fun service(action: String) {
        startService(Intent(this, FreeConnectService::class.java).setAction(action))
    }

    private fun pickProfile() {
        val kind = readNetwork(this).kind
        if (kind == NetworkKind.OFFLINE) return
        val presets = listOf(null) + AndroidPreset.entries.filter {
            profiles.strategy(it) != null
        }
        val labels = presets.map { it?.title ?: "Автоматически" }.toMutableList()
        val remote = if (wireGuardProfile.exists()) labels.size else -1
        if (remote >= 0) labels.add("WireGuard")
        val selected = if (profiles.wireGuardSelected) remote else presets.indexOf(profiles.selected(kind))
        AlertDialog.Builder(this).setTitle("Стратегия · ${kind.title}")
            .setSingleChoiceItems(labels.toTypedArray(), selected) { dialog, index ->
                profiles.wireGuardSelected = index == remote
                if (index != remote) profiles.rememberMode(kind, presets[index])
                dialog.dismiss()
                if (Runtime.state.phase in listOf(Phase.ACTIVE, Phase.STARTING)) {
                    service(FreeConnectService.RECONFIGURE)
                }
                render()
            }
            .setNeutralButton("Своя команда") { _, _ -> editByeDpi() }
            .setNegativeButton("Отмена", null)
            .show()
    }

    private fun editByeDpi() {
        val input = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or
                InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            minLines = 3
            maxLines = 6
            filters = arrayOf(InputFilter.LengthFilter(ByeDpiArguments.maxLength))
            setText(profiles.custom()?.command ?: ByeDpiArguments.youtube)
        }
        val content = column().apply {
            setPadding(dp(20), 0, dp(20), 0)
            addView(input, blockParams())
        }
        val dialog = AlertDialog.Builder(this).setTitle("Команда ByeDPI")
            .setView(content)
            .setNegativeButton("Отмена", null)
            .setPositiveButton("Сохранить и выбрать", null)
            .create()
        dialog.setOnShowListener {
            val save = dialog.getButton(AlertDialog.BUTTON_POSITIVE)
            save.setOnClickListener {
                val command = input.text.toString().trim()
                val args = runCatching { ByeDpiArguments.parse(command) }.getOrNull()
                if (args == null) {
                    input.error = "Проверь параметры. Адрес прокси и порт назначает FreeConnect."
                    return@setOnClickListener
                }
                input.isEnabled = false
                save.isEnabled = false
                directChecks.execute {
                    val valid = runCatching { SocksProcess.byeDpi(this, args).use { it.isRunning() } }
                        .getOrDefault(false)
                    runOnUiThread {
                        if (isDestroyed || !dialog.isShowing) return@runOnUiThread
                        if (!valid) {
                            input.isEnabled = true
                            save.isEnabled = true
                            input.error = "Движок отклонил команду. Проверь значения параметров."
                            return@runOnUiThread
                        }
                        profiles.saveCustom(command)
                        val network = readNetwork(this).kind
                        if (network != NetworkKind.OFFLINE) {
                            profiles.rememberMode(network, AndroidPreset.BYEDPI_CUSTOM)
                            profiles.wireGuardSelected = false
                            if (Runtime.state.phase in listOf(Phase.ACTIVE, Phase.STARTING)) {
                                service(FreeConnectService.RECONFIGURE)
                            }
                        }
                        dialog.dismiss()
                        render()
                    }
                }
            }
        }
        dialog.show()
    }

    private fun startCheck() {
        if (Runtime.state.phase == Phase.ACTIVE) {
            service(FreeConnectService.CHECK)
            return
        }
        val choice = readNetwork(this)
        val network = choice.connection ?: return
        directBusy = true
        directResults = emptyMap()
        directVideo = null
        directNetwork = network
        render()
        directChecks.execute {
            val diagnostics = runCatching {
                NetworkProbes.diagnostics(network, null, includeVideoServers = true)
            }.getOrNull()
            val results = diagnostics?.services.orEmpty()
            val video = runCatching { NetworkProbes.videoSample(network, null) }.getOrNull()
            runOnUiThread {
                if (isDestroyed) return@runOnUiThread
                directResults = results
                directVideo = video
                directBusy = false
                if (Runtime.state.phase == Phase.ERROR) Runtime.publish(ConnectionState())
                if (results.isNotEmpty()) Runtime.record("Без VPN · ${NetworkProbes.summary(results)}")
                if (video != null) Runtime.record("Без VPN · Тестовое видео ${video.detail}")
                if (diagnostics?.videoServers?.isNotEmpty() == true) {
                    Runtime.record("Видеосерверы YouTube · без VPN · ${choice.kind.title} · ${diagnostics.videoSummary}")
                }
                render()
            }
        }
    }

    private fun pickImportFormat() {
        AlertDialog.Builder(this).setTitle("Импорт профиля")
            .setItems(arrayOf("Zapret (.bat или .txt)", "WireGuard (.conf)")) { _, index ->
                openImport(if (index == 0) importRequest else wireGuardImportRequest)
            }
            .setNegativeButton("Отмена", null)
            .show()
    }

    private fun openImport(code: Int) {
        startActivityForResult(
            Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*"),
            code
        )
    }

    @Deprecated("Activity result callback used with the platform file picker and VPN consent.")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == vpnRequest) {
            if (resultCode == RESULT_OK) startVpn() else toast("Подключение отменено")
        }
        if (requestCode == importRequest && resultCode == RESULT_OK) {
            val uri = data?.data ?: return
            directChecks.execute {
                val result = runCatching {
                    contentResolver.openInputStream(uri)?.use(ZapretImport::read)
                }.getOrNull()
                runOnUiThread { if (!isDestroyed) showImportResult(result) }
            }
        }
        if (requestCode == wireGuardImportRequest && resultCode == RESULT_OK) {
            val uri = data?.data ?: return
            directChecks.execute {
                val imported = runCatching {
                    val input = contentResolver.openInputStream(uri) ?: return@runCatching false
                    input.use(wireGuardProfile::import)
                    true
                }.getOrDefault(false)
                runOnUiThread {
                    if (!isDestroyed) {
                        if (imported) Runtime.record("Профиль WireGuard сохранён")
                        val message = if (imported) {
                            "Выбери WireGuard в списке стратегий и нажми «Включить»."
                        } else {
                            "Выбери действительный клиентский файл WireGuard (.conf) размером до 64 КБ."
                        }
                        AlertDialog.Builder(this).setTitle("Импорт WireGuard")
                            .setMessage(message).setPositiveButton("Закрыть", null).show()
                        render()
                    }
                }
            }
        }
    }

    private fun showImportResult(result: ImportResult?) {
        val message = when (result) {
            is ImportResult.Compatible -> {
                profiles.importedPosition = result.position
                Runtime.record("Импортирован совместимый профиль")
                "Профиль «Импортированный ALT» доступен в списке стратегий."
            }
            is ImportResult.Reference -> {
                Runtime.record("Импорт · правил ${result.ruleCount} · требуется перенос на Android")
                val windows = result.options.any { it.startsWith("wf-") }
                val intro = if (windows) {
                    "Прочитано правил — ${result.ruleCount}. В профиле используются параметры WinDivert для Windows."
                } else {
                    "Прочитано правил — ${result.ruleCount}."
                }
                val flags = result.options.filterNot { it.startsWith("wf-") }.joinToString(", ") { "--$it" }
                "$intro Для запуска требуется совместимый профиль Android." +
                    if (flags.isEmpty()) "" else "\n\nПримеры параметров, требующих переноса\n$flags"
            }
            else -> "Выбери текстовый конфиг Zapret размером до 64 КБ."
        }
        AlertDialog.Builder(this).setTitle("Импорт Zapret").setMessage(message)
            .setPositiveButton("Закрыть", null).show()
        render()
    }

    private fun openJournal() {
        val journal = Runtime.journal().joinToString("\n").ifBlank { "Событий пока нет." }
        AlertDialog.Builder(this).setTitle("Журнал диагностики").setMessage(journal)
            .setNeutralButton("Скопировать") { _, _ ->
                getSystemService(ClipboardManager::class.java)
                    .setPrimaryClip(ClipData.newPlainText("FreeConnect", journal))
            }
            .setPositiveButton("Закрыть", null).show()
    }

    private fun toast(text: String) = Toast.makeText(this, text, Toast.LENGTH_SHORT).show()

    private fun dp(value: Int) = (value * resources.displayMetrics.density + 0.5f).toInt()
    private fun column() = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
    private fun row() = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
    private fun blockParams(top: Int = 0) = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(top) }
    private fun label(text: String, size: Int, color: Int) = TextView(this).apply {
        this.text = text
        setTextSize(size.toFloat())
        setTextColor(color)
    }
    private fun title(text: String, size: Int) = label(text, size, palette.text).apply {
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    }

    private fun card(title: String) = column().apply {
        background = shape(palette.surface, 20, palette.border)
        setPadding(dp(14), dp(13), dp(14), dp(12))
        addView(this@MainActivity.title(title, 18))
    }

    private fun action(text: String, primary: Boolean = false, listener: (View) -> Unit) =
        Button(this).apply {
            this.text = text
            isAllCaps = false
            letterSpacing = 0.0f
            minHeight = dp(48)
            setPadding(dp(12), dp(7), dp(12), dp(7))
            setTextColor(if (primary) palette.background else palette.text)
            setTextSize(15f)
            background = RippleDrawable(
                ColorStateList.valueOf(if (primary) 0x300B1019 else 0x3059F3CE),
                shape(if (primary) palette.accent else palette.action, 12), null
            )
            setOnClickListener(listener)
        }

    private fun shape(color: Int, radius: Int, stroke: Int? = null) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = dp(radius).toFloat()
        if (stroke != null) setStroke(dp(1), stroke)
    }

    private object palette {
        val background = Color.rgb(11, 16, 25)
        val surface = Color.rgb(18, 26, 38)
        val heroTop = Color.rgb(17, 47, 51)
        val border = Color.rgb(39, 61, 72)
        val accent = Color.rgb(89, 243, 206)
        val text = Color.rgb(241, 247, 252)
        val muted = Color.rgb(169, 190, 202)
        val action = Color.rgb(36, 51, 65)
        val warning = Color.rgb(255, 190, 152)
    }

    private companion object {
        const val vpnRequest = 100
        const val importRequest = 101
        const val notificationRequest = 102
        const val wireGuardImportRequest = 103
        var notificationRequested = false
    }
}
