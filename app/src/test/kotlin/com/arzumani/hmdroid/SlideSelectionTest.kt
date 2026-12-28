package com.arzumani.hmdroid

import org.junit.Assert.assertEquals
import org.junit.Test

class SlideSelectionTest {
    private val order = listOf("a", "b", "c", "d", "e")

    @Test fun theRunFollowsTheFingerBothWays() {
        assertEquals(setOf("b", "c", "d"), slideRun(order, emptySet(), "b", "d"))
        assertEquals(setOf("a", "b"), slideRun(order, emptySet(), "b", "a"))
    }
    @Test fun goingBackRestoresWhatWasThereBefore() =
        assertEquals(setOf("b", "d"), slideRun(order, setOf("d"), "b", "b"))
    @Test fun startingOnAPickedItemUnpicks() =
        assertEquals(setOf("e"), slideRun(order, setOf("b", "c", "e"), "b", "d"))
    @Test fun anItemThatLeftTheListChangesNothing() =
        assertEquals(setOf("c"), slideRun(order, setOf("c"), "gone", "d"))
}
