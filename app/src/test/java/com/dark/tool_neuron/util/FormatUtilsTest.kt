package com.dark.tool_neuron.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class FormatUtilsTest {

    @Test
    fun extractsParameterCountFromModernModelNames() {
        assertEquals("8B", extractParameterCount("Qwen3-8B-Q4_K_M.gguf"))
        assertEquals("1.5B", extractParameterCount("DeepSeek-R1-Distill-1.5b-Q8_0.gguf"))
        assertEquals("27B", extractParameterCount("gemma-3-27 b-it-IQ4_XS.gguf"))
        assertNull(extractParameterCount("custom-model-no-size.gguf"))
    }

    @Test
    fun extractsQuantizationTagsFromGgufFilenames() {
        assertEquals("Q4_K_M", extractQuantization("Qwen3-8B-Q4_K_M.gguf"))
        assertEquals("IQ4_XS", extractQuantization("models/gemma-4-e2b-iq4_xs.gguf"))
        assertEquals("Q8_0", extractQuantization("lfm2.5-1.2b.Q8_0.gguf"))
        assertEquals("BF16", extractQuantization("smollm3-3b-bf16.gguf"))
        assertEquals("F16", extractQuantization("mmproj-model-f16.gguf"))
        assertNull(extractQuantization("plain-weights.gguf"))
    }
}
