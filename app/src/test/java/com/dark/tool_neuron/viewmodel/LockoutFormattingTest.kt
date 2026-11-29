package com.dark.tool_neuron.viewmodel

import org.junit.Assert.assertEquals
import org.junit.Test

class LockoutFormattingTest {

    @Test
    fun expiredOrZeroRemainingPromptsImmediateRetry() {
        val now = 1_700_000_000_000L
        assertEquals(
            "Too many tries — please try again now",
            formatLockoutRemaining(retryAtMs = now, nowMs = now),
        )
        assertEquals(
            "Too many tries — please try again now",
            formatLockoutRemaining(retryAtMs = now - 5_000L, nowMs = now),
        )
    }

    @Test
    fun formatsSecondsUnderOneMinute() {
        val now = 1_700_000_000_000L
        assertEquals(
            "Too many tries — try again in 45s",
            formatLockoutRemaining(retryAtMs = now + 45_000L, nowMs = now),
        )
    }

    @Test
    fun formatsMinutesAndSeconds() {
        val now = 1_700_000_000_000L
        assertEquals(
            "Too many tries — try again in 4m 30s",
            formatLockoutRemaining(retryAtMs = now + 270_000L, nowMs = now),
        )
        assertEquals(
            "Too many tries — try again in 5m",
            formatLockoutRemaining(retryAtMs = now + 300_000L, nowMs = now),
        )
    }

    @Test
    fun formatsHoursAndMinutes() {
        val now = 1_700_000_000_000L
        assertEquals(
            "Too many tries — try again in 1h 15m",
            formatLockoutRemaining(retryAtMs = now + 4_500_000L, nowMs = now),
        )
        assertEquals(
            "Too many tries — try again in 2h",
            formatLockoutRemaining(retryAtMs = now + 7_200_000L, nowMs = now),
        )
    }
}
