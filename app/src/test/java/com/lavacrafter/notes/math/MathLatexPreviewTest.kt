package com.lavacrafter.notes.math

import org.junit.Assert.assertEquals
import org.junit.Test

class MathLatexPreviewTest {
    @Test
    fun stripPreviewDelimiters_removesSupportedOuterDelimitersOnly() {
        assertEquals("x^2", stripPreviewDelimiters(" \$x^2\$ "))
        assertEquals("\\frac{1}{2}", stripPreviewDelimiters("\\( \\frac{1}{2} \\)"))
        assertEquals("x+y", stripPreviewDelimiters("\\[x+y\\]"))
        assertEquals("\$x", stripPreviewDelimiters("\$x"))
    }
}
