package com.dark.tool_neuron.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ModelConfigDefaultsTest {

    @Test
    fun emptyOrMalformedJsonUsesBalancedDefaultsAndFlashAttentionOn() {
        for (raw in listOf("", "{}", "not-json")) {
            val opts = GgufLoadOptions.fromJsonString(raw)
            assertEquals(4096, opts.contextSize)
            assertEquals(1, opts.threadMode)
            assertEquals(0, opts.threads)
            assertEquals(512, opts.batchSize)
            assertTrue(opts.flashAttn)
            assertTrue(opts.useMmap)
            assertFalse(opts.useMlock)
            assertTrue(opts.opOffload)
            assertEquals("q8_0", opts.cacheTypeK)
            assertEquals("q8_0", opts.cacheTypeV)
            assertFalse(opts.autoThermalMode)
        }
    }

    @Test
    fun parsesExplicitOverrides() {
        val raw = """
            {
              "contextSize": 8192,
              "threadMode": 2,
              "threads": 6,
              "batchSize": 256,
              "flashAttn": false,
              "useMmap": false,
              "useMlock": true,
              "opOffload": false,
              "cacheTypeK": "f16",
              "cacheTypeV": "q4_0",
              "autoThermalMode": true
            }
        """.trimIndent()
        val opts = GgufLoadOptions.fromJsonString(raw)
        assertEquals(8192, opts.contextSize)
        assertEquals(2, opts.threadMode)
        assertEquals(6, opts.threads)
        assertEquals(256, opts.batchSize)
        assertFalse(opts.flashAttn)
        assertFalse(opts.useMmap)
        assertTrue(opts.useMlock)
        assertFalse(opts.opOffload)
        assertEquals("f16", opts.cacheTypeK)
        assertEquals("q4_0", opts.cacheTypeV)
        assertTrue(opts.autoThermalMode)
    }

    @Test
    fun clampsOutOfRangeValuesAndRejectsInvalidCacheTypes() {
        val raw = """
            {
              "contextSize": 10,
              "threadMode": 99,
              "threads": -5,
              "batchSize": 99999,
              "cacheTypeK": "invalid_quant",
              "cacheTypeV": ""
            }
        """.trimIndent()
        val opts = GgufLoadOptions.fromJsonString(raw)
        assertEquals(256, opts.contextSize)
        assertEquals(2, opts.threadMode)
        assertEquals(0, opts.threads)
        assertEquals(4096, opts.batchSize)
        assertEquals("q8_0", opts.cacheTypeK)
        assertEquals("q8_0", opts.cacheTypeV)
    }
}
