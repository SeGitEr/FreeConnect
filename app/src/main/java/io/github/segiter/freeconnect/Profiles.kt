package io.github.segiter.freeconnect

import android.content.Context

enum class NetworkKind(val title: String) {
    WIFI("Wi-Fi"), CELLULAR("Мобильная сеть"), OTHER("Другая сеть"), OFFLINE("Нет сети")
}

enum class AndroidPreset(val title: String, val nativeMode: Int) {
    BYEDPI_YOUTUBE("ByeDPI · Профиль YouTube", 0),
    BYEDPI_CUSTOM("ByeDPI · Своя команда", 0),
    TPWS("TPWS · оригинальный Zapret (TCP)", 0),
    ALT12("ALT12 · Android-адаптация", 5),
    ALT11("ALT11 · Android-адаптация", 4),
    ALT13("ALT13 · Android-адаптация", 6),
    EXP("EXP · Android-эксперимент", 7),
    ALT_TCP("ALT · Разбиение TCP", 0),
    ALT_TLS("ALT · Разбиение TLS", 1),
    FAKE_TLS("FAKE · TLS", 2),
    IMPORTED("Импортированный ALT", 3)
}

data class Strategy(val preset: AndroidPreset, val position: Int = 1, val command: String? = null) {
    val title get() = preset.title
    internal val arguments get() = when (preset) {
        AndroidPreset.BYEDPI_YOUTUBE -> ByeDpiArguments.youtube
        AndroidPreset.BYEDPI_CUSTOM -> requireNotNull(command)
        else -> null
    }
    val engine get() = when (preset) {
        AndroidPreset.TPWS -> "Zapret TPWS"
        else -> "ByeDPI"
    }
}

object StrategyOrder {
    fun candidates(
        last: Strategy?,
        imported: Strategy?,
        partial: Strategy? = null,
        custom: Strategy? = null,
        youtube: Strategy? = null
    ): List<Strategy> {
        fun current(strategy: Strategy?) = strategy?.takeIf {
            when (it.preset) {
                AndroidPreset.IMPORTED -> it == imported
                AndroidPreset.BYEDPI_CUSTOM -> it == custom
                else -> true
            }
        }
        return listOfNotNull(
            current(last),
            current(youtube),
            custom,
            Strategy(AndroidPreset.ALT11),
            Strategy(AndroidPreset.ALT13),
            Strategy(AndroidPreset.BYEDPI_YOUTUBE),
            Strategy(AndroidPreset.TPWS),
            current(partial),
            Strategy(AndroidPreset.ALT12),
            Strategy(AndroidPreset.EXP),
            Strategy(AndroidPreset.ALT_TCP),
            Strategy(AndroidPreset.ALT_TLS),
            Strategy(AndroidPreset.FAKE_TLS),
            imported
        ).distinct()
    }

    fun retryCandidate(attempts: Map<Strategy, Map<ServiceTarget, ProbeResult>>): Strategy? =
        attempts.entries
            .filter { (_, checks) -> checks.values.any { it is ProbeResult.Failure && it.timeout } }
            .maxByOrNull { (_, checks) ->
                checks.values.count {
                    it is ProbeResult.HttpError || it is ProbeResult.Failure && it.stage >= ProbeStage.TLS
                }
            }?.key
}

class Profiles(context: Context) {
    private val preferences = context.getSharedPreferences("network_profiles", Context.MODE_PRIVATE)

    var wireGuardSelected: Boolean
        get() = preferences.getBoolean("wireguard_selected", false)
        set(value) { preferences.edit().putBoolean("wireguard_selected", value).apply() }

    var importedPosition: Int?
        get() = preferences.getInt("imported_position", 0).takeIf { it in 1..512 }
        set(value) {
            preferences.edit().apply {
                if (value == null) remove("imported_position") else putInt("imported_position", value)
            }.apply()
        }

    fun imported(): Strategy? = importedPosition?.let { Strategy(AndroidPreset.IMPORTED, it) }

    fun custom(): Strategy? = preferences.getString("byedpi_command", null)
        ?.let { Strategy(AndroidPreset.BYEDPI_CUSTOM, command = it) }

    fun saveCustom(command: String) {
        if (custom()?.command == command) return
        preferences.edit().apply {
            putString("byedpi_command", command)
            for ((key, value) in preferences.all) {
                if ((key.startsWith("last_") || key.startsWith("partial_") || key.startsWith("youtube_")) &&
                    value == AndroidPreset.BYEDPI_CUSTOM.name
                ) {
                    remove(key)
                    remove("${key}_position")
                }
            }
        }.apply()
    }

    fun strategy(preset: AndroidPreset): Strategy? = when (preset) {
        AndroidPreset.BYEDPI_CUSTOM -> custom()
        AndroidPreset.IMPORTED -> imported()
        else -> Strategy(preset)
    }

    fun selected(network: NetworkKind): AndroidPreset? = readPreset("mode_${network.name}")

    fun rememberMode(network: NetworkKind, preset: AndroidPreset?) {
        if (network == NetworkKind.OFFLINE) return
        preferences.edit().putString("mode_${network.name}", preset?.name).apply()
    }

    fun lastSuccessful(network: NetworkKind, identity: String? = null): Strategy? =
        remembered("last", network, identity)

    fun lastPartiallySuccessful(network: NetworkKind, identity: String? = null): Strategy? =
        remembered("partial", network, identity)

    fun lastYoutubeSuccessful(network: NetworkKind, identity: String? = null): Strategy? =
        remembered("youtube", network, identity)

    fun rememberResult(
        network: NetworkKind, identity: String?, strategy: Strategy, reachable: Int,
        verified: Boolean, youtubeVerified: Boolean
    ) {
        if (network == NetworkKind.OFFLINE || reachable == 0) return
        if (strategy.preset == AndroidPreset.BYEDPI_CUSTOM && strategy != custom()) return
        val prefix = if (verified) "last" else "partial"
        val key = key(prefix, network, identity)
        val editor = preferences.edit().putString(key, strategy.preset.name)
            .putInt("${key}_position", strategy.position)
        if (youtubeVerified) {
            val youtubeKey = key("youtube", network, identity)
            editor.putString(youtubeKey, strategy.preset.name).putInt("${youtubeKey}_position", strategy.position)
        }
        editor.apply()
    }

    private fun remembered(prefix: String, network: NetworkKind, identity: String?): Strategy? =
        readStrategy(key(prefix, network, identity)) ?: readStrategy(key(prefix, network, null))

    private fun key(prefix: String, network: NetworkKind, identity: String?) =
        "${prefix}_${network.name}" + (identity?.let { "_$it" } ?: "")

    private fun readStrategy(key: String): Strategy? {
        val preset = readPreset(key) ?: return null
        if (preset == AndroidPreset.BYEDPI_CUSTOM) return custom()
        val strategy = Strategy(preset, preferences.getInt("${key}_position", 1))
        return strategy.takeIf { preset != AndroidPreset.IMPORTED || it == imported() }
    }

    private fun readPreset(key: String) =
        AndroidPreset.entries.firstOrNull { it.name == preferences.getString(key, null) }
}
