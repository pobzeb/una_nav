package com.relevantidea.watchnav

import org.junit.Assert.assertEquals
import org.junit.Test

class SpeedTestTest {
    @Test
    fun kilobytesPerSecond() {
        assertEquals(10.0, SpeedTest.kbPerSecond(20 * 1024, 2_000), 1e-9)
        assertEquals(0.0, SpeedTest.kbPerSecond(1024, 0), 0.0)
    }

    @Test
    fun resultLine() {
        val r = SpeedTest.Result("windowed", true, 10_000, true, "(2 rewinds)")
        assertEquals("windowed  high       20.0 KB/s   10.0 s  OK (2 rewinds)", r.toString())
    }
}
