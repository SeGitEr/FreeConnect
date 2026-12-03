package io.github.segiter.freeconnect

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class ProfilesTest {
    @Test
    fun lastSuccessfulPrecedesBuiltInsWithoutRepeating() {
        val known = Strategy(AndroidPreset.FAKE_TLS)
        assertEquals(
            listOf(known, Strategy(AndroidPreset.ALT_TCP), Strategy(AndroidPreset.ALT_TLS)),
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
}
