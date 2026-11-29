package com.dark.tool_neuron.viewmodel

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class WebSearchInputParserTest {

    @Test
    fun stripsLowercaseUppercaseAndMixedCaseSearchPrefix() {
        assertEquals("latest llama.cpp", parseWebSearchCommand("/search latest llama.cpp", false))
        assertEquals("latest llama.cpp", parseWebSearchCommand("/SEARCH latest llama.cpp", false))
        assertEquals("latest llama.cpp", parseWebSearchCommand("/Search latest llama.cpp", false))
        assertEquals("weather berlin", parseWebSearchCommand("  /SeArCh   weather berlin  ", false))
    }

    @Test
    fun returnsNullWhenSearchCommandHasNoQuery() {
        assertNull(parseWebSearchCommand("/search", false))
        assertNull(parseWebSearchCommand("/Search   ", false))
        assertNull(parseWebSearchCommand("/search", true))
    }

    @Test
    fun doesNotHijackWordsStartingWithSearch() {
        assertNull(parseWebSearchCommand("/searching for answers", false))
        assertEquals("/searching for answers", parseWebSearchCommand("/searching for answers", true))
    }

    @Test
    fun fallsBackToToggleStateForPlainInput() {
        assertNull(parseWebSearchCommand("normal chat message", false))
        assertEquals("normal chat message", parseWebSearchCommand("normal chat message", true))
    }
}
