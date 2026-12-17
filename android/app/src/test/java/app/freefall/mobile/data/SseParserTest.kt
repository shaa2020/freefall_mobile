package app.freefall.mobile.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SseParserTest {
    private fun parse(text: String): List<SseParser.Event> {
        val p = SseParser()
        val out = text.split("\n").mapNotNull { p.feed(it) }.toMutableList()
        p.finish()?.let { out += it }
        return out
    }

    @Test fun parsesNamedEvents() {
        val events = parse("event: task\ndata: {\"a\":1}\n\nevent: delta\ndata: {\"text\":\"hi\"}\n\n")
        assertEquals(listOf(SseParser.Event("task", "{\"a\":1}"), SseParser.Event("delta", "{\"text\":\"hi\"}")), events)
    }

    @Test fun joinsMultiLineDataAndIgnoresComments() {
        val events = parse(": keep-alive\ndata: one\ndata: two\n\n")
        assertEquals(listOf(SseParser.Event("message", "one\ntwo")), events)
    }

    @Test fun keepsSpacesAfterTheFirstAndHandlesNoSpace() {
        assertEquals("  x", parse("data:   x\n\n").single().data)
        assertEquals("y", parse("data:y\n\n").single().data)
    }

    @Test fun finalEventWithoutBlankLineCounts() {
        assertEquals("done", parse("event: done\ndata: {}").single().name)
    }

    @Test fun blankLinesWithoutDataDispatchNothing() {
        val p = SseParser()
        assertNull(p.feed("event: lonely"))
        assertNull(p.feed(""))
        assertNull(p.finish())
    }
}
