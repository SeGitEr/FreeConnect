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

    private data class Session(
        val network: NetworkKind,
        val connection: Network,
        val strategy: Strategy,
        val relay: Relay,
        val tunnel: Tunnel
    )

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
            RECONFIGURE -> if (wanted) {
                observedNetwork = null
                updateNetwork()
            }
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

    private fun updateNetwork() {
        if (!wanted) return
        val network = readNetwork(this)
        val wireGuard = profiles.wireGuardSelected
        // WireGuard's protected sockets follow changes to the underlying network.
        if (wireGuard && observedNetwork?.connection != null) return
        if (network == observedNetwork) return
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
                    else startSession(token, network, starting)
                }
            }
        }
    }

    private fun startSession(token: Int, network: NetworkChoice, starting: ConnectionState) {
        val connection = network.connection ?: return
        Runtime.record("Подключение · ${network.kind.title}")
        val selected = profiles.selected(network.kind)
        val options = if (selected == null) {
            StrategyOrder.candidates(
                profiles.lastSuccessful(network.kind),
                profiles.imported(),
                profiles.lastPartiallySuccessful(network.kind)
            )
        } else {
            listOfNotNull(if (selected == AndroidPreset.IMPORTED) profiles.imported() else Strategy(selected))
        }

        var best: Strategy? = null
        var results = emptyMap<ServiceTarget, ProbeResult>()
        var score = 0
        var relay: Relay? = null
        var tunnel: Tunnel? = null
        val attempts = linkedMapOf<Strategy, Map<ServiceTarget, ProbeResult>>()

        try {
            for (index in 0..options.size) {
                if (token != generation.get()) return
                val repeated = index == options.size
                val strategy = if (repeated) {
                    if (best != null || selected != null) break
                    StrategyOrder.retryCandidate(attempts) ?: break
                } else {
                    options[index]
                }
                publish(token, starting.copy(strategy = strategy, checking = selected == null))
                try {
                    relay = newRelay(token, strategy)
                } catch (_: IOException) {
                    Runtime.record("${strategy.title} · движок недоступен")
                    continue
                }
                if (selected != null) {
                    best = strategy
                    break
                }
                val measured = NetworkProbes.all(connection, relay.port)
                if (token != generation.get()) return
                val count = measured.values.count { it is ProbeResult.Reachable }
                val label = if (repeated) "Повтор · ${strategy.title}" else strategy.title
                Runtime.record("$label · ${NetworkProbes.summary(measured)}")
                if (!repeated) attempts[strategy] = measured
                if (count > score || results.isEmpty() || repeated) results = measured
                if (count > score) {
                    best = strategy
                    score = count
                }
                if (count == ServiceTarget.entries.size || repeated && count > 0) break
                relay.close()
                relay = null
            }
            if (token != generation.get()) return
            val strategy = best ?: run {
                val reason = if (options.isEmpty()) {
                    "Профиль недоступен для этой сети"
                } else {
                    val direct = NetworkProbes.all(connection, null)
                    if (token != generation.get()) return
                    Runtime.record("Без VPN · ${NetworkProbes.summary(direct)}")
                    if (direct.values.any { it is ProbeResult.Reachable }) {
                        "Проверки через прокси завершились ошибкой"
                    } else {
                        "HTTPS недоступен напрямую и через прокси"
                    }
                }
                fail(token, starting.copy(probes = results), reason)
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

            session = Session(network.kind, connection, strategy, chosenRelay, tunnel)
            relay = null
            tunnel = null
            val active = ConnectionState(Phase.ACTIVE, network.kind, strategy,
                checking = selected != null, probes = results)
            publish(token, active)
            Runtime.record("VPN активен · ${strategy.title}")
            if (selected == null) {
                profiles.rememberResult(network.kind, strategy, score)
            } else {
                checkSession(token, active, session!!)
            }
        } catch (_: SecurityException) {
            fail(token, starting, "Разреши системное VPN-подключение")
        } catch (_: Exception) {
            fail(token, starting, "Не удалось запустить локальное подключение")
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

    private fun checkWireGuard(token: Int, current: ConnectionState, active: WireGuardConnection) {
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
        val results = if (connection != null && routes.isNotEmpty()) {
            NetworkProbes.all(connection, null) { address -> routes.any { it.matches(address) } }
        } else {
            emptyMap()
        }
        if (token != generation.get()) return
        val handshake = active.hasRecentHandshake()
        val status = if (handshake) "Сервер WireGuard ответил" else "Ожидаем ответ сервера WireGuard"
        Runtime.record(status)
        if (results.isNotEmpty()) Runtime.record("Через WireGuard · ${NetworkProbes.summary(results)}")
        val error = if (results.isEmpty()) "Профиль WireGuard не направляет FreeConnect через туннель" else null
        publish(token, current.copy(
            checking = false, probes = results, wireGuardHandshake = handshake, error = error
        ))
    }

    private fun newRelay(token: Int, strategy: Strategy) = Relay(strategy) { ended ->
        commands.execute {
            if (session?.relay === ended) fail(token, Runtime.state, "Локальный прокси остановился")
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
                    checkWireGuard(token, current, remote)
                } catch (_: Exception) {
                    publish(token, current.copy(checking = false, error = "Проверка WireGuard прервана"))
                }
            } else {
                session?.let { checkSession(token, current, it) }
            }
        }
    }

    private fun checkSession(token: Int, current: ConnectionState, active: Session) {
        val results = NetworkProbes.all(active.connection, active.relay.port)
        if (token != generation.get()) return
        val successful = results.values.count { it is ProbeResult.Reachable }
        profiles.rememberResult(active.network, active.strategy, successful)
        Runtime.record("Через прокси · ${NetworkProbes.summary(results)}")
        publish(token, current.copy(checking = false, probes = results))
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
