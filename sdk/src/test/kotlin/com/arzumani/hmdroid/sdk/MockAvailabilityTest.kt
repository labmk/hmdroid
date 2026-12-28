package com.arzumani.hmdroid.sdk

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class MockAvailabilityTest {

    @Test fun interruptedCaseStillReapsItsMock() {
        val mock = MockHmc(testControl = true)
        try {
            Thread.currentThread().interrupt()
            mock.close()
            assertFalse(mock.running)
            assertTrue(Thread.currentThread().isInterrupted)
        } finally {
            Thread.interrupted()
            mock.close()
        }
    }
}
