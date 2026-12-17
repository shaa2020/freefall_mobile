package app.freefall.mobile.ui.chat

import androidx.compose.ui.graphics.Color
import org.junit.Assert.assertEquals
import org.junit.Test

class MarkdownTest {
    @Test fun blocks() {
        val md = "# Title\n\nSome **bold** text\nsecond line\n\n- one\n2. two\n\n```\ncode here\n```\nafter"
        assertEquals(
            listOf(
                MdBlock.Heading(1, "Title"),
                MdBlock.Paragraph("Some **bold** text\nsecond line"),
                MdBlock.Bullet("•", "one"),
                MdBlock.Bullet("2.", "two"),
                MdBlock.Code("code here"),
                MdBlock.Paragraph("after"),
            ),
            parseMarkdown(md),
        )
    }

    @Test fun unclosedFenceWhileStreamingIsCode() {
        assertEquals(listOf(MdBlock.Code("partial")), parseMarkdown("```kotlin\npartial"))
    }

    @Test fun hashWithoutSpaceIsNotAHeading() {
        assertEquals(listOf(MdBlock.Paragraph("#hashtag")), parseMarkdown("#hashtag"))
    }

    @Test fun inlineStylesStripMarkers() {
        assertEquals("a bold and code and it", inlineMarkdown("a **bold** and `code` and *it*", Color.Gray).text)
    }
}
