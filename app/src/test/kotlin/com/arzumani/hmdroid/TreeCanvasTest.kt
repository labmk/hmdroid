package com.arzumani.hmdroid

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import org.junit.Assert.assertEquals
import org.junit.Test

class TreeCanvasTest {
    private val card = Size(100f, 60f)
    private val view = Size(400f, 800f)
    private val people = listOf(Offset(0f, 0f), Offset(2000f, 0f))
    private fun kept(x: Float, y: Float, scale: Float = 1f) = keepInSight(Offset(x, y), scale, people, card, view)

    @Test fun aTreeInSightStaysWhereItWasPut() = assertEquals(Offset(-20f, 300f), kept(-20f, 300f))
    @Test fun halfACardStaysAtEveryEdge() {
        assertEquals(Offset(0f, -30f), kept(0f, -9000f))
        assertEquals(Offset(0f, 770f), kept(0f, 9000f))
        assertEquals(Offset(350f, 0f), kept(9000f, 0f))
        assertEquals(Offset(-2050f, 0f), kept(-9000f, 0f))
    }
    @Test fun theGapBetweenTwoBranchesIsNotAPlaceToStop() {
        assertEquals(Offset(-50f, 0f), kept(-600f, 0f))
        assertEquals(Offset(-1650f, 0f), kept(-1300f, 0f))
    }
    @Test fun aCardLargerThanTheScreenCanStillBeMoved() = assertEquals(Offset(-400f, 0f), kept(-400f, 0f, scale = 6f))
    @Test fun nothingToKeepChangesNothing() {
        assertEquals(Offset(5f, 5f), keepInSight(Offset(5f, 5f), 1f, emptyList(), card, view))
        assertEquals(Offset(5f, -900f), keepInSight(Offset(5f, -900f), 1f, people, card, Size.Zero))
    }
}
