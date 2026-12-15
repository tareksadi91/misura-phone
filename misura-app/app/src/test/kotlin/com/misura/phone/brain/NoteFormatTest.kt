package com.misura.phone.brain

import org.junit.Assert.assertEquals
import org.junit.Test

/** Markdown at the store, glyphs and style ranges in the editor: one pure mapper, round-tripped both ways. */
class NoteFormatTest {
    private fun b(s: Int, e: Int) = MarkRange(Mark.BOLD, s, e)
    private fun i(s: Int, e: Int) = MarkRange(Mark.ITALIC, s, e)
    private fun both(md: String, doc: NoteDoc) {
        assertEquals(doc, fromMarkdown(md))
        assertEquals(md, toMarkdown(doc))
    }

    @Test fun boldAndItalic() {
        both("buy **milk**", NoteDoc("buy milk", listOf(b(4, 8))))
        both("an *idea* here", NoteDoc("an idea here", listOf(i(3, 7))))
    }

    @Test fun nestedAndAdjacent() {
        // Bold over the whole word, italic inside it: toggles commute, so the Markdown is whatever the boundaries say.
        val nested = NoteDoc("one two three", listOf(b(0, 13), i(4, 7)))
        assertEquals(nested, fromMarkdown(toMarkdown(nested)))
        assertEquals("**one *two* three**", toMarkdown(nested))
        // Bold then italic, touching: one run of three stars switches both.
        val adjacent = NoteDoc("ab", listOf(b(0, 1), i(1, 2)))
        assertEquals("**a***b*", toMarkdown(adjacent))
        assertEquals(adjacent, fromMarkdown("**a***b*"))
        // Both on the same word.
        both("***x***", NoteDoc("x", listOf(b(0, 1), i(0, 1))))
    }

    @Test fun styleNeverStartsOrEndsOnASpace() {
        // Bold that the owner put over "milk " (with the space) is stored hugging the word, as Markdown readers need.
        assertEquals("buy **milk** now", toMarkdown(NoteDoc("buy milk now", listOf(b(3, 9)))))
        assertEquals("plain", toMarkdown(NoteDoc("plain", listOf(b(0, 0)))))
    }

    @Test fun bulletsAndCheckboxes() {
        both("- eggs\n- [ ] call back\n- [x] **paid** rent", NoteDoc("• eggs\n☐ call back\n☑ paid rent", listOf(b(21, 25))))
        // A style never covers a line's glyph: it is not part of the words.
        assertEquals("- **eggs**", toMarkdown(NoteDoc("• eggs", listOf(b(0, 6)))))
    }

    @Test fun anEmptyListLineKeepsItsGlyph() {
        assertEquals(NoteDoc("☐ "), fromMarkdown("- [ ]"))
        assertEquals(NoteDoc("• "), fromMarkdown("-"))
        assertEquals("- [ ]", toMarkdown(NoteDoc("☐ ")))
    }

    @Test fun literalsAreEscapedAndComeBack() {
        both("5 \\* 3 \\\\ done", NoteDoc("5 * 3 \\ done"))
        both("\\- not a list\n- \\[ ] not a box", NoteDoc("- not a list\n• [ ] not a box"))
        both("\\-", NoteDoc("-"))
    }

    @Test fun markdownIsTrimmed() {
        assertEquals("hello", toMarkdown(NoteDoc("  hello\n\n")))
    }

    @Test fun legacyPlainNotesAreShownUntouched() {
        val legacy = Note("a", 1, 1, "2 * 3 and - dash\n- milk", "voice")
        assertEquals("2 * 3 and - dash\n- milk", legacy.shown)
        assertEquals(NoteDoc("2 * 3 and - dash\n- milk"), legacy.doc)
        // Opened in the editor and saved back as Markdown, the literals survive.
        assertEquals(legacy.text, fromMarkdown(toMarkdown(legacy.doc)).text)
    }

    @Test fun shownAndSpokenDropTheMarks() {
        val n = Note("a", 1, 1, "- [ ] call **Ana**\n- [x] buy milk\n- eggs\nend", "typed", fmt = NOTE_MD)
        assertEquals("☐ call Ana\n☑ buy milk\n• eggs\nend", n.shown)
        assertEquals("to do: call Ana\ndone: buy milk\neggs\nend", n.spoken)
    }

    @Test fun plainLengthCountsWordsNotGlyphs() {
        assertEquals("milkeggs".length + 1, NoteDoc("• milk\n☐ eggs").plainLength())
        assertEquals(0, NoteDoc("☐ ").plainLength())
        assertEquals(5, NoteDoc("  hello  ").plainLength())
    }
}
