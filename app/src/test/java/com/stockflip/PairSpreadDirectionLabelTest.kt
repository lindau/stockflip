package com.stockflip

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Tester för pairSpreadDirectionLabel – rubriken som visar vilken aktie som ligger över.
 */
class PairSpreadDirectionLabelTest {

    @Test
    fun `missing or non-positive prices give the neutral label`() {
        assertEquals("Spread nu", pairSpreadDirectionLabel(null, 10.0, "A", "B"))
        assertEquals("Spread nu", pairSpreadDirectionLabel(10.0, null, "A", "B"))
        assertEquals("Spread nu", pairSpreadDirectionLabel(0.0, 10.0, "A", "B"))
        assertEquals("Spread nu", pairSpreadDirectionLabel(10.0, -1.0, "A", "B"))
    }

    @Test
    fun `names the higher-priced leg first`() {
        assertEquals("Volvo över Scania", pairSpreadDirectionLabel(120.0, 100.0, "Volvo", "Scania"))
        assertEquals("Scania över Volvo", pairSpreadDirectionLabel(100.0, 120.0, "Volvo", "Scania"))
    }

    @Test
    fun `blank or null labels fall back to A and B`() {
        assertEquals("A över B", pairSpreadDirectionLabel(120.0, 100.0, " ", null))
        assertEquals("B över A", pairSpreadDirectionLabel(100.0, 120.0, null, ""))
    }

    @Test
    fun `equal prices are reported as equal`() {
        assertEquals("Lika pris", pairSpreadDirectionLabel(100.0, 100.0, "Volvo", "Scania"))
    }
}
