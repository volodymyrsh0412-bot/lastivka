package ua.lastivka.app

import org.junit.Assert.assertEquals
import org.junit.Test

class SpacePartsTest {
    @Test fun groupsAndSortsBiggestFirst() {
        val r = SpaceParts.group(listOf(Triple("Мама", 100L, true), Triple("Брат", 500L, false), Triple("Мама", 50L, false), Triple("Мама", 400L, true)))
        assertEquals(listOf(Triple("Мама", 550L, 500L), Triple("Брат", 500L, 0L)), r)
    }
}
