package io.github.segiter.freeconnect

import android.content.Context

enum class NetworkKind(val title: String) {
    WIFI("Wi-Fi"), CELLULAR("Мобильная сеть"), OTHER("Другая сеть"), OFFLINE("Нет сети")
}

enum class AndroidPreset(val title: String, val nativeMode: Int) {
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

data class Strategy(val preset: AndroidPreset, val position: Int = 1) {
    val title get() = preset.title
}

object StrategyOrder {
    fun candidates(last: Strategy?, imported: Strategy?, partial: Strategy? = null): List<Strategy> = listOfNotNull(
        last?.takeIf { it.preset != AndroidPreset.IMPORTED || it == imported },
        Strategy(AndroidPreset.TPWS),
        partial?.takeIf { it.preset != AndroidPreset.IMPORTED || it == imported },
        Strategy(AndroidPreset.ALT12),
        Strategy(AndroidPreset.ALT11),
        Strategy(AndroidPreset.ALT13),
        Strategy(AndroidPreset.EXP),
        Strategy(AndroidPreset.ALT_TCP),
        Strategy(AndroidPreset.ALT_TLS),
        Strategy(AndroidPreset.FAKE_TLS),
        imported
    ).distinct()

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

    fun selected(network: NetworkKind): AndroidPreset? = readPreset("mode_${network.name}")

    fun rememberMode(network: NetworkKind, preset: AndroidPreset?) {
        if (network == NetworkKind.OFFLINE) return
        preferences.edit().putString("mode_${network.name}", preset?.name).apply()
    }

    fun lastSuccessful(network: NetworkKind): Strategy? = readStrategy("last_${network.name}")

    fun lastPartiallySuccessful(network: NetworkKind): Strategy? = readStrategy("partial_${network.name}")

    fun rememberResult(network: NetworkKind, strategy: Strategy, reachable: Int) {
        if (network == NetworkKind.OFFLINE || reachable == 0) return
        val prefix = if (reachable == ServiceTarget.entries.size) "last" else "partial"
        val key = "${prefix}_${network.name}"
        preferences.edit().putString(key, strategy.preset.name)
            .putInt("${key}_position", strategy.position).apply()
    }

    private fun readStrategy(key: String): Strategy? {
        val preset = readPreset(key) ?: return null
        val strategy = Strategy(preset, preferences.getInt("${key}_position", 1))
        return strategy.takeIf { preset != AndroidPreset.IMPORTED || it == imported() }
    }

    private fun readPreset(key: String) =
        AndroidPreset.entries.firstOrNull { it.name == preferences.getString(key, null) }
}
