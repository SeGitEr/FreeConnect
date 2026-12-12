package io.github.segiter.freeconnect

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.VpnService
import android.os.Build
import android.os.Handler
import android.os.Looper
import java.io.IOException
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

class FreeConnectService : VpnService() {
    private val main = Handler(Looper.getMainLooper())
    private val generation = AtomicInteger()
    private val profiles by lazy { Profiles(this) }
    private val wireGuardProfile by lazy { WireGuardProfile(this) }
    private val connectivity by lazy { getSystemService(ConnectivityManager::class.java) }
    private var wanted = false
    private var listening = false
    private var observedNetwork: NetworkChoice? = null

    // Accessed only by the command executor.
    private var session: Session? = null
    private var wireGuardSession: WireGuardConnection? = null

    private enum class RecoveryStep(val title: String) {
        SAME_PROFILE("повторный запуск того же профиля"),
        OTHER_PROFILES("подбор других профилей")
    }

    private data class Recovery(val strategy: Strategy, val step: RecoveryStep)

    private data class Session(
        val network: NetworkKind,
        val connection: Network,
        val profileIdentity: String?,
        val strategy: Strategy,
        val automatic: Boolean,
        val recovery: RecoveryStep?,
        val relay: Relay,
        val tunnel: Tunnel
    )

    private data class Checks(
        val https: Map<ServiceTarget, ProbeResult> = emptyMap(),
        val video: VideoSample? = null
    ) {
        val reachable = https.values.count { it is ProbeResult.Reachable }
        val youtubeReachable = https[ServiceTarget.YOUTUBE] is ProbeResult.Reachable
        val youtubeVerified = youtubeReachable && video?.complete == true
        val verified = youtubeVerified && reachable == ServiceTarget.entries.size
        val score = reachable + when {
            youtubeVerified -> 2 * ServiceTarget.entries.size
            youtubeReachable -> ServiceTarget.entries.size
            else -> 0
        }
        fun summary() = NetworkProbes.summary(https) + (video?.let { " · Тестовое видео ${it.detail}" } ?: "")
    }

    private val callback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) { main.post { updateNetwork() } }
        override fun onLost(network: Network) { main.post { updateNetwork() } }
        override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) {
            main.post { updateNetwork() }
        }
    }

    override fun onCreate() {
        super.onCreate()
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(channel, "Локальное подключение", NotificationManager.IMPORTANCE_LOW)
        )
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            START -> if (!wanted) {
                wanted = true
                beginForeground()
                runCatching { connectivity.registerDefaultNetworkCallback(callback) }
                    .onSuccess { listening = true }
                observedNetwork = null
                updateNetwork()
            }
            STOP -> stopRequest()
            CHECK -> checkRequest()
            RECONFIGURE -> if (wanted) updateNetwork(force = true)
        }
        return START_NOT_STICKY
    }

    override fun onRevoke() {
        main.post {
            Runtime.record("Разрешение VPN отозвано системой")
            stopRequest()
        }
    }

    override fun onDestroy() {
        wanted = false
        generation.incrementAndGet()
        stopListening()
        commands.execute { closeSession() }
        if (Runtime.state.phase != Phase.ERROR) Runtime.publish(ConnectionState())
        super.onDestroy()
    }

    private fun updateNetwork(recovery: Recovery? = null, force: Boolean = false) {
        if (!wanted) return
        val network = readNetwork(this, observedNetwork?.connection)
        val wireGuard = profiles.wireGuardSelected
        // WireGuard's protected sockets follow changes to the underlying network.
        if (!force && wireGuard && observedNetwork?.connection != null) return
        if (!force && network.connection == observedNetwork?.connection && network.kind == observedNetwork?.kind) return
        val localRecovery = recovery?.takeIf { network.connection == observedNetwork?.connection }
        observedNetwork = network

        val token = generation.incrementAndGet()
        val starting = ConnectionState(
            phase = Phase.STARTING,
            network = network.kind,
            error = if (network.connection == null) "Ожидаем доступную сеть" else null,
            wireGuard = wireGuard
        )
        Runtime.publish(starting)
        commands.execute {
            if (token == generation.get()) {
                closeSession()
                if (network.connection != null) {
                    if (wireGuard) startWireGuard(token, starting)
                    else startSession(token, network, starting, localRecovery)
                }
            }
        }
    }

    private fun startSession(
        token: Int, network: NetworkChoice, starting: ConnectionState, recovery: Recovery?
    ) {
        val connection = network.connection ?: return
        Runtime.record("Подключение · ${network.kind.title}")
        val selected = profiles.selected(network.kind)
        val sameProfile = recovery?.takeIf { it.step == RecoveryStep.SAME_PROFILE }?.strategy
        val selecting = selected == null && sameProfile == null
        val options = when {
            sameProfile != null -> listOf(sameProfile)
            selected != null -> listOfNotNull(profiles.strategy(selected))
            else -> StrategyOrder.candidates(
                profiles.lastSuccessful(network.kind, network.profileIdentity),
                profiles.imported(),
                profiles.lastPartiallySuccessful(network.kind, network.profileIdentity),
                profiles.custom(),
                profiles.lastYoutubeSuccessful(network.kind, network.profileIdentity)
            ).filterNot { it == recovery?.strategy }
        }

        var best: Strategy? = null
        var checks = Checks()
        var relay: Relay? = null
        var tunnel: Tunnel? = null

        try {
            val stopAt = android.os.SystemClock.elapsedRealtime() + 45000L
            val priority = options.filter { it.preset in listOf(AndroidPreset.ALT11, AndroidPreset.ALT13) }.toMutableSet()
            for (strategy in options) {
                if (token != generation.get()) return
                if (android.os.SystemClock.elapsedRealtime() >= stopAt && priority.isEmpty()) break
                priority.remove(strategy)
                publish(token, starting.copy(strategy = strategy, checking = selecting))
                try {
                    relay = newRelay(token, strategy)
                } catch (_: IOException) {
                    Runtime.record("${strategy.title} · движок недоступен (запуск локального прокси)")
                    continue
                }
                if (!selecting) {
                    best = strategy
                    break
                }
                val https = NetworkProbes.all(connection, relay.port, quick = true)
                if (token != generation.get()) return
                val video = if (https[ServiceTarget.YOUTUBE] is ProbeResult.Reachable) {
                    NetworkProbes.videoSample(connection, relay.port)
                } else null
                val measured = Checks(https, video)
                if (token != generation.get()) return
                Runtime.record("${strategy.title} · ${measured.summary()}")
                if (!relay.isRunning()) {
                    Runtime.record("${strategy.title} · прокси остановился во время проверки")
                    relay.close()
                    relay = null
                    continue
                }
                if (measured.score > checks.score) {
                    best = strategy
                }
                if (measured.score > checks.score || checks.https.isEmpty()) checks = measured
                val selectionComplete = checks.verified && priority.isEmpty()
                if (selectionComplete && strategy == best) break
                relay.close()
                relay = null
                if (selectionComplete) break
            }
            if (token != generation.get()) return
            val strategy = best ?: run {
                val reason = if (options.isEmpty()) {
                    "Профиль недоступен для этой сети"
                } else if (!selecting) {
                    "Не удалось запустить ${options.first().engine}. Проверь выбранный профиль."
                } else if (checks.https.isEmpty()) {
                    "Не удалось запустить ни один локальный профиль"
                } else {
                    val direct = NetworkProbes.all(connection, null, quick = true)
                    if (token != generation.get()) return
                    Runtime.record("Без VPN · ${NetworkProbes.summary(direct)}")
                    if (direct.values.any { it is ProbeResult.Reachable }) {
                        "Проверки через прокси завершились ошибкой"
                    } else {
                        "HTTPS недоступен напрямую и через прокси"
                    }
                }
                localStartFailed(token, starting.copy(probes = checks.https, video = checks.video),
                    selected == null, recovery, reason)
                return
            }
            val chosenRelay = relay ?: newRelay(token, strategy).also { relay = it }
            val device = createInterface(connection)
            tunnel = try {
                Tunnel(device, chosenRelay.port) { ended ->
                    commands.execute {
                        if (session?.tunnel === ended) fail(token, starting, "Обработка трафика остановилась")
                    }
                }
            } catch (error: Exception) {
                device.close()
                throw error
            }
            if (!tunnel.awaitReady() || !chosenRelay.isRunning()) {
                throw IOException("Native tunnel did not start")
            }
            if (token != generation.get()) return

            session = Session(
                network.kind, connection, network.profileIdentity, strategy,
                selected == null, recovery?.step, chosenRelay, tunnel
            )
            relay = null
            tunnel = null
            val active = ConnectionState(Phase.ACTIVE, network.kind, strategy,
                checking = !selecting, probes = checks.https, video = checks.video)
            publish(token, active)
            Runtime.record("VPN активен · ${strategy.title}")
            if (selecting) {
                rememberChecks(session!!, checks)
            } else {
                checkSession(token, active, session!!)
            }
        } catch (_: SecurityException) {
            fail(token, starting, "Разреши системное VPN-подключение")
        } catch (_: Exception) {
            localStartFailed(token, starting, selected == null, recovery, "Не удалось запустить локальное подключение")
        } catch (_: LinkageError) {
            fail(token, starting, "Нативный движок недоступен на этом устройстве")
        } finally {
            tunnel?.requestStop()
            relay?.close()
            tunnel?.close()
        }
    }

    private fun startWireGuard(token: Int, starting: ConnectionState) {
        Runtime.record("Подключение WireGuard · ${starting.network.title}")
        try {
            val config = wireGuardProfile.load()
            if (config == null) {
                fail(token, starting, "Импортируй профиль WireGuard (.conf)")
                return
            }
            val connection = WireGuardConnection(this) { ended ->
                commands.execute {
                    if (wireGuardSession === ended) {
                        fail(token, starting, "Система остановила WireGuard")
                    }
                }
            }
            wireGuardSession = connection
            connection.start(config)
            if (token != generation.get()) return
            val active = starting.copy(phase = Phase.ACTIVE, checking = true)
            publish(token, active)
            Runtime.record("Туннель WireGuard запущен")
            checkWireGuard(token, active, connection)
        } catch (_: Exception) {
            fail(token, starting, "Не удалось запустить WireGuard. Проверь профиль и разрешение VPN.")
        } catch (_: LinkageError) {
            fail(token, starting, "Движок WireGuard недоступен на этом устройстве")
        }
    }

    private fun activeVpnNetwork(): Network? = connectivity.activeNetwork?.takeIf { network ->
        connectivity.getNetworkCapabilities(network)?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true
    }

    private fun checkWireGuard(
        token: Int, current: ConnectionState, active: WireGuardConnection, includeVideoServers: Boolean = false
    ) {
        var network = activeVpnNetwork()
        repeat(10) {
            if (token != generation.get()) return
            if (network == null) {
                Thread.sleep(100)
                network = activeVpnNetwork()
            }
        }
        val connection = network
        val routes = connection?.let { connectivity.getLinkProperties(it)?.routes }.orEmpty()
        val diagnostics = if (connection != null && routes.isNotEmpty()) {
            NetworkProbes.diagnostics(connection, null, includeVideoServers = includeVideoServers) { address ->
                routes.any { it.matches(address) }
            }
        } else null
        val results = diagnostics?.services.orEmpty()
        if (token != generation.get()) return
        val handshake = active.hasRecentHandshake()
        val status = if (handshake) "Сервер WireGuard ответил" else "Ожидаем ответ сервера WireGuard"
        Runtime.record(status)
        if (results.isNotEmpty()) Runtime.record("Через WireGuard · ${NetworkProbes.summary(results)}")
        if (diagnostics?.videoServers?.isNotEmpty() == true) {
            Runtime.record("Видеосерверы YouTube · WireGuard · ${current.network.title} · ${diagnostics.videoSummary}")
        }
        val error = if (results.isEmpty()) "Профиль WireGuard не направляет FreeConnect через туннель" else null
        publish(token, current.copy(
            checking = false, probes = results, wireGuardHandshake = handshake, error = error
        ))
    }

    private fun newRelay(token: Int, strategy: Strategy) = Relay.open(this, strategy) { ended, exitCode ->
        commands.execute {
            val active = session
            if (active?.relay === ended && token == generation.get()) {
                val reason = "${active.strategy.title} · прокси остановился" +
                    (exitCode?.let { " · код $it" } ?: "")
                when {
                    active.recovery == null ->
                        recover(token, Recovery(active.strategy, RecoveryStep.SAME_PROFILE), reason)
                    active.automatic && active.recovery == RecoveryStep.SAME_PROFILE ->
                        recover(token, Recovery(active.strategy, RecoveryStep.OTHER_PROFILES), reason)
                    else -> fail(token, Runtime.state, reason)
                }
            }
        }
    }

    private fun localStartFailed(
        token: Int, state: ConnectionState, automatic: Boolean, recovery: Recovery?, reason: String
    ) {
        if (automatic && recovery?.step == RecoveryStep.SAME_PROFILE) {
            recover(token, recovery.copy(step = RecoveryStep.OTHER_PROFILES), reason)
        } else {
            fail(token, state, reason)
        }
    }

    private fun recover(token: Int, recovery: Recovery, reason: String) {
        main.post {
            if (token != generation.get() || !wanted) return@post
            Runtime.record("$reason · ${recovery.step.title}")
            updateNetwork(recovery = recovery, force = true)
        }
    }

    private fun createInterface(network: Network) = Builder()
        .setSession("FreeConnect")
        .setConfigureIntent(openApp())
        .setMtu(1500)
        .addAddress("198.18.0.1", 32)
        .addRoute("0.0.0.0", 0)
        .addAddress("fd00:fc::1", 128)
        .addRoute("::", 0)
        .addDisallowedApplication(packageName)
        .setUnderlyingNetworks(arrayOf(network))
        .apply {
            connectivity.getLinkProperties(network)?.dnsServers
                ?.filterNot { it.isLinkLocalAddress }
                ?.forEach { addDnsServer(it) }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val capabilities = connectivity.getNetworkCapabilities(network)
                setMetered(capabilities?.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED) != true)
            }
        }
        .establish() ?: throw IOException("VPN interface unavailable")

    private fun checkRequest() {
        val current = Runtime.state
        if (!wanted || current.phase != Phase.ACTIVE || current.checking) return
        val token = generation.get()
        Runtime.publish(current.copy(checking = true))
        commands.execute {
            if (token != generation.get()) return@execute
            val remote = wireGuardSession
            if (remote != null) {
                try {
                    checkWireGuard(token, current, remote, includeVideoServers = true)
                } catch (_: Exception) {
                    publish(token, current.copy(checking = false, error = "Проверка WireGuard прервана"))
                }
            } else {
                session?.let { checkSession(token, current, it, includeVideoServers = true) }
            }
        }
    }

    private fun checkSession(
        token: Int, current: ConnectionState, active: Session, includeVideoServers: Boolean = false
    ) {
        val diagnostics = NetworkProbes.diagnostics(
            active.connection, active.relay.port, includeVideoServers = includeVideoServers
        )
        if (token != generation.get()) return
        val checks = Checks(diagnostics.services, NetworkProbes.videoSample(active.connection, active.relay.port))
        if (token != generation.get()) return
        rememberChecks(active, checks)
        Runtime.record("Через прокси · ${checks.summary()}")
        if (diagnostics.videoServers.isNotEmpty()) {
            Runtime.record("Видеосерверы YouTube · ${active.network.title} · ${active.strategy.title} · ${diagnostics.videoSummary}")
        }
        publish(token, current.copy(checking = false, probes = checks.https, video = checks.video))
    }

    private fun rememberChecks(session: Session, checks: Checks) {
        profiles.rememberResult(
            session.network, session.profileIdentity, session.strategy, checks.reachable, checks.verified,
            checks.youtubeVerified
        )
    }

    private fun beginForeground() {
        val stop = PendingIntent.getService(this, 1, Intent(this, javaClass).setAction(STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val notification = Notification.Builder(this, channel)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle("FreeConnect")
            .setContentText("VPN-подключение")
            .setContentIntent(openApp())
            .setOngoing(true)
            .addAction(Notification.Action.Builder(null, "Отключить", stop).build())
            .build()
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(notificationId, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(notificationId, notification)
        }
    }

    private fun openApp() = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)

    private fun publish(token: Int, next: ConnectionState) {
        main.post { if (token == generation.get()) Runtime.publish(next) }
    }

    private fun fail(token: Int, previous: ConnectionState, reason: String) {
        closeSession()
        main.post {
            if (token != generation.get()) return@post
            wanted = false
            stopListening()
            Runtime.record(reason)
            Runtime.publish(previous.copy(phase = Phase.ERROR, checking = false, error = reason))
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
        }
    }

    private fun stopRequest() {
        wanted = false
        stopListening()
        val token = generation.incrementAndGet()
        Runtime.publish(Runtime.state.copy(phase = Phase.STOPPING, checking = false))
        commands.execute {
            closeSession()
            main.post {
                if (token != generation.get()) return@post
                Runtime.record("Подключение отключено")
                Runtime.publish(ConnectionState())
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
            }
        }
    }

    private fun stopListening() {
        if (listening) connectivity.unregisterNetworkCallback(callback)
        listening = false
    }

    private fun closeSession() {
        val remote = wireGuardSession
        wireGuardSession = null
        if (remote != null) {
            runCatching { remote.close() }
                .onFailure { Runtime.record("Ошибка остановки службы WireGuard") }
        }
        val active = session ?: return
        session = null
        active.tunnel.requestStop()
        active.relay.close()
        active.tunnel.close()
    }

    companion object {
        const val START = "io.github.segiter.freeconnect.START"
        const val STOP = "io.github.segiter.freeconnect.STOP"
        const val CHECK = "io.github.segiter.freeconnect.CHECK"
        const val RECONFIGURE = "io.github.segiter.freeconnect.RECONFIGURE"
        private const val channel = "freeconnect_vpn"
        private const val notificationId = 1
        private val commands = Executors.newSingleThreadExecutor { Thread(it, "freeconnect-control") }
    }
}
