package com.dark.tool_neuron.util

import org.junit.Assert.assertEquals
import org.junit.Test

class MarkdownStripperTest {

    @Test
    fun stripsHeadingsEmphasisLinksAndInlineCode() {
        val md = "## Hello **World**\nVisit [ToolNeuron](https://example.com) and run `gradle test`."
        assertEquals("Hello World\nVisit ToolNeuron and run gradle test.", MarkdownStripper.strip(md))
    }

    @Test
    fun stripsFencedCodeBlocksAndHtmlTags() {
        val md = "```kotlin\nval x = 1\n```\n<b>Done</b>"
        assertEquals("val x = 1\n\nDone", MarkdownStripper.strip(md))
    }

    @Test
    fun collapsesExcessiveBlankLinesAndStripsMathDelimiters() {
        val md = "First\n\n\n\nFormula: \$a + b = c\$"
        assertEquals("First\n\nFormula: a + b = c", MarkdownStripper.strip(md))
    }
}
