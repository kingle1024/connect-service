package com.connect.service.common.db

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset

class DbWatchdogTest {

    private class FakeClock(var now: Instant = Instant.parse("2026-12-17T00:00:00Z")) : Clock() {
        override fun instant(): Instant = now
        override fun getZone() = ZoneOffset.UTC
        override fun withZone(zone: java.time.ZoneId?) = this
        fun advance(seconds: Long) { now = now.plusSeconds(seconds) }
    }

    private val clock = FakeClock()
    private var healthy = true
    private var gaveUp = 0

    private fun dog(check: () -> Boolean = { healthy }, timeout: Duration = Duration.ofSeconds(1)) =
        DbWatchdog(check, timeout, Duration.ofSeconds(180), clock) { gaveUp++ }

    @Test
    fun `계속 성공하면 재시작하지 않는다`() {
        val dog = dog()
        repeat(20) { assertFalse(dog.tick()); clock.advance(30) }
        assertEquals(0, gaveUp)
    }

    @Test
    fun `180초 연속 실패하면 한 번만 포기한다`() {
        healthy = false
        val dog = dog()
        repeat(6) { assertFalse(dog.tick()); clock.advance(30) } // 0~150초
        assertTrue(dog.tick()) // 180초
        assertTrue(dog.tick())
        assertEquals(1, gaveUp)
    }

    @Test
    fun `중간에 한 번 성공하면 다시 센다`() {
        healthy = false
        val dog = dog()
        repeat(5) { dog.tick(); clock.advance(30) } // 0~120초 실패
        healthy = true
        dog.tick() // 150초 성공
        healthy = false
        clock.advance(30)
        repeat(6) { assertFalse(dog.tick()); clock.advance(30) } // 다시 0~150초
        assertEquals(0, gaveUp)
        assertTrue(dog.tick())
        assertEquals(1, gaveUp)
    }

    @Test
    fun `예외와 제한 시간 초과도 실패로 센다`() {
        val throwing = dog(check = { throw IllegalStateException("Connect timed out") })
        assertFalse(throwing.tick())
        clock.advance(180)
        assertTrue(throwing.tick())

        gaveUp = 0
        val hanging = dog(check = { Thread.sleep(5_000); true }, timeout = Duration.ofMillis(100))
        assertFalse(hanging.tick())
        clock.advance(180)
        assertTrue(hanging.tick())
        assertEquals(1, gaveUp)
    }
}
