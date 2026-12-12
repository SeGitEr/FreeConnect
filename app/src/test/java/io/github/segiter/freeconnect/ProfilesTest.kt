package io.github.segiter.freeconnect

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

class ProfilesTest {
    @Test
    fun autoTriesBothNetworkDependentProfilesBeforeOtherDefaults() {
        assertEquals(
            listOf(
                Strategy(AndroidPreset.ALT11),
                Strategy(AndroidPreset.ALT13),
                Strategy(AndroidPreset.BYEDPI_YOUTUBE),
                Strategy(AndroidPreset.TPWS),
                Strategy(AndroidPreset.ALT12),
                Strategy(AndroidPreset.EXP),
                Strategy(AndroidPreset.ALT_TCP),
                Strategy(AndroidPreset.ALT_TLS)
            ),
            StrategyOrder.candidates(null, null).take(8)
        )
    }

    @Test
    fun lastSuccessfulPrecedesBuiltInsWithoutRepeating() {
        val known = Strategy(AndroidPreset.FAKE_TLS)
        assertEquals(
            listOf(
                known,
                Strategy(AndroidPreset.ALT11),
                Strategy(AndroidPreset.ALT13),
                Strategy(AndroidPreset.BYEDPI_YOUTUBE),
                Strategy(AndroidPreset.TPWS),
                Strategy(AndroidPreset.ALT12),
                Strategy(AndroidPreset.EXP),
                Strategy(AndroidPreset.ALT_TCP),
                Strategy(AndroidPreset.ALT_TLS)
            ),
            StrategyOrder.candidates(known, null)
        )
    }

    @Test
    fun replacingAnImportDiscardsItsOldSelectionInAuto() {
        val previous = Strategy(AndroidPreset.IMPORTED, 11)
        val current = Strategy(AndroidPreset.IMPORTED, 23)
        val options = StrategyOrder.candidates(previous, current)
        assertFalse(options.contains(previous))
        assertEquals(current, options.last())
    }

    @Test
    fun aGenericPartialResultDoesNotDelayBothNetworkDependentProfiles() {
        val best = Strategy(AndroidPreset.ALT_TLS)
        val partial = Strategy(AndroidPreset.FAKE_TLS)
        assertEquals(
            listOf(
                best,
                Strategy(AndroidPreset.ALT11),
                Strategy(AndroidPreset.ALT13),
                Strategy(AndroidPreset.BYEDPI_YOUTUBE),
                Strategy(AndroidPreset.TPWS),
                partial,
                Strategy(AndroidPreset.ALT12),
                Strategy(AndroidPreset.EXP),
                Strategy(AndroidPreset.ALT_TCP)
            ),
            StrategyOrder.candidates(best, null, partial).take(9)
        )
    }

    @Test
    fun rememberedYoutubeProfileLeadsWithoutRemovingAnotherCandidate() {
        val alt11 = Strategy(AndroidPreset.ALT11)
        val alt13 = Strategy(AndroidPreset.ALT13)
        assertEquals(listOf(alt11, alt13), StrategyOrder.candidates(null, null, youtube = alt11).take(2))
        assertEquals(listOf(alt13, alt11), StrategyOrder.candidates(null, null, youtube = alt13).take(2))
    }

    @Test
    fun editingACustomCommandInvalidatesItsPreviousAutomaticResult() {
        val old = Strategy(AndroidPreset.BYEDPI_CUSTOM, command = "-s1")
        val updated = Strategy(AndroidPreset.BYEDPI_CUSTOM, command = "-s2")
        val options = StrategyOrder.candidates(old, null, old, updated)
        assertEquals(updated, options.first())
        assertFalse(options.contains(old))
    }

    @Test
    fun choosesARetryThatReachedTlsAndSkipsDefiniteFailures() {
        val tcp = Strategy(AndroidPreset.ALT_TCP)
        val tls = Strategy(AndroidPreset.FAKE_TLS)
        val attempts = linkedMapOf(
            tcp to mapOf(ServiceTarget.YOUTUBE to ProbeResult.Failure(ProbeStage.UPSTREAM, timeout = true)),
            tls to mapOf(ServiceTarget.YOUTUBE to ProbeResult.Failure(ProbeStage.TLS, timeout = true))
        )
        assertEquals(tls, StrategyOrder.retryCandidate(attempts))
        assertNull(StrategyOrder.retryCandidate(mapOf(tcp to mapOf(ServiceTarget.YOUTUBE to ProbeResult.HttpError(403)))))
    }
}
