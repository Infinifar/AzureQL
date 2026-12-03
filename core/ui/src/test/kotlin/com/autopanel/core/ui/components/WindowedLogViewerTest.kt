package com.autopanel.core.ui.components

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class WindowedLogViewerTest {
    @Test
    fun `single line at system log limit retains all text in bounded blocks`() {
        val log = "a".repeat(1_048_576)
        val blocks = log.toLogDisplayBlocks()

        assertEquals(256, blocks.size)
        assertTrue(blocks.all { it.text.length == 4096 })
        assertEquals((0 until log.length step 4096).toList(), blocks.map { it.start })
        assertEquals(log, blocks.joinToString("") { it.text })
    }

    @Test
    fun `only a newline within the lookahead extends the block`() {
        val prefix = "a".repeat(4096)
        val atLimit = "$prefix${"b".repeat(512)}\r\n"
        val justWithinLimit = "$prefix${"b".repeat(511)}\r\n"

        assertEquals(prefix, atLimit.toLogDisplayBlocks().first().text)
        assertEquals(justWithinLimit, (justWithinLimit + "next").toLogDisplayBlocks().first().text)
    }

    @Test
    fun `block boundary keeps both halves of a supplementary character together`() {
        val firstBlock = "a".repeat(4095) + "😀"
        val blocks = (firstBlock + "tail").toLogDisplayBlocks()

        assertEquals(listOf(firstBlock, "tail"), blocks.map { it.text })
        assertEquals(firstBlock.length, blocks.last().start)
    }
}
