package com.dark.tool_neuron.service.inference

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ActiveGenerationRegistryTest {

    @Test
    fun failAllDeliversErrorAndClosesEveryActiveStream() {
        val registry = ActiveGenerationRegistry()
        val errors = mutableListOf<String>()
        var closedCount = 0

        registry.register(
            emitError = { errors.add("stream1:$it") },
            closeStream = { closedCount++ },
        )
        registry.register(
            emitError = { errors.add("stream2:$it") },
            closeStream = { closedCount++ },
        )
        assertEquals(2, registry.activeCount())

        registry.failAll("Service crashed")

        assertEquals(0, registry.activeCount())
        assertEquals(listOf("stream1:Service crashed", "stream2:Service crashed"), errors)
        assertEquals(2, closedCount)
    }

    @Test
    fun unregisteredStreamIsNotFailedOnDisconnect() {
        val registry = ActiveGenerationRegistry()
        var errorReceived = false
        var closed = false

        val handle = registry.register(
            emitError = { errorReceived = true },
            closeStream = { closed = true },
        )
        assertTrue(registry.unregister(handle))
        assertFalse(registry.unregister(handle))

        registry.failAll("Service crashed")

        assertFalse(errorReceived)
        assertFalse(closed)
    }
}
