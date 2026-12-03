package com.tealamore.kthd.integration

import com.tealamore.kthd.network.RewardPayload
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RewardPayloadIntegrationTest {

    @Test
    fun testRewardPayloadCreation() {
        val payload = RewardPayload(
            deviceId = "test_device_id",
            contextId = "ctx-10",
            taskId = 5L,
            screenLocked = true,
            appClosed = true,
            timeToClose = 45,
            notificationShown = true,
            windowStartedAt = 1_700_000_000_000L,
            windowRecovered = false
        )

        assertEquals("test_device_id", payload.deviceId)
        assertEquals("ctx-10", payload.contextId)
        assertEquals(5L, payload.taskId)
        assertTrue(payload.screenLocked)
        assertTrue(payload.appClosed)
        assertEquals(45, payload.timeToClose)
    }

    @Test
    fun testRewardPayloadDefaultsWhenNotClosed() {
        val payload = RewardPayload(
            deviceId = "test_device_id",
            contextId = "ctx-11",
            taskId = 6L,
            screenLocked = false,
            appClosed = false,
            timeToClose = 300,
            notificationShown = false,
            windowStartedAt = 1_700_000_000_000L,
            windowRecovered = true
        )

        assertFalse(payload.screenLocked)
        assertFalse(payload.appClosed)
        assertEquals(300, payload.timeToClose)
    }
}
