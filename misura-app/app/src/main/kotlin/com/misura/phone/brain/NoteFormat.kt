package com.misura.phone.brain

/**
 * Italic on or off, the one switch (owner, 14 Dec): both note fonts are variable with only a weight axis, so italic is a synthesized slant. If it looks
 * cheap on the phone, set this to false: the editor drops its I button and a stored `*x*` shows (and saves back) as plain x. Nothing else changes.
 */
const val NOTE_ITALIC = true

/** [Note.fmt] of a note whose text is Markdown (written by the editor). Without it the text is plain and shown exactly as stored. */
const val NOTE_MD = "md"

enum class Mark { BOLD, ITALIC }

/** [mark] over [start, end) of a [NoteDoc]'s text. */
data class MarkRange(val mark: Mark, val start: Int, val end: Int)

/**
 * A note as the editor shows it: the words with each list line's visible glyph ("• ", "☐ ", "☑ ") and the bold / italic ranges.
 * No Markdown symbol is ever in it; Markdown exists only at the store ([fromMarkdown], [toMarkdown]).
 */
data class NoteDoc(val text: String, val marks: List<MarkRange> = emptyList())

/** A list line: its glyph in the editor and its Markdown at the store. */
enum class LineKind(val glyph: String, val md: String) { BULLET("• ", "- "), BOX("☐ ", "- [ ] "), TICKED("☑ ", "- [x] ") }

/** What a line of the editor's text is: a list glyph at its start (alone at the end of a line counts too), else null. */
fun lineKind(line: CharSequence): LineKind? = LineKind.entries.firstOrNull { line.startsWith(it.glyph) || line == it.glyph.trimEnd() }

/** How many characters of [line] are its list glyph (0 = not a list line). */
fun glyphLength(line: CharSequence) = lineKind(line)?.let { minOf(it.glyph.length, line.length) } ?: 0

/** The words without glyphs and outer space: what the 400-character limit counts and what "empty" means. */
fun NoteDoc.plainLength(): Int = text.trim().split('\n').let { lines -> lines.sumOf { it.length - glyphLength(it) } + lines.size - 1 }.let { if (text.isBlank()) 0 else it }

/** The editor's view of a stored note: Markdown read for a formatted note, the plain text as it is for any other. */
val Note.doc: NoteDoc get() = if (fmt == NOTE_MD) fromMarkdown(text) else NoteDoc(text)

/** The list, search and preview text: styles dropped, glyphs kept. */
val Note.shown: String get() = doc.text

/** What the agent reads (recall, find, read aloud): plain words, a checkbox line said as "to do:" or "done:", a bullet as its words. */
val Note.spoken: String get() = shown.split('\n').joinToString("\n") { line ->
    when (lineKind(line)) { LineKind.BOX -> "to do: "; LineKind.TICKED -> "done: "; else -> "" } + line.substring(glyphLength(line))
}

private val MD_KINDS = listOf(LineKind.BOX to listOf("- [ ]"), LineKind.TICKED to listOf("- [x]", "- [X]"), LineKind.BULLET to listOf("-"))

/** Markdown (only the subset [toMarkdown] writes) → the editor's doc. Unclosed marks end with their line. */
fun fromMarkdown(md: String): NoteDoc {
    val out = StringBuilder()
    val marks = mutableListOf<MarkRange>()
    md.split('\n').forEachIndexed { n, line ->
        if (n > 0) out.append('\n')
        var i = 0
        MD_KINDS.firstNotNullOfOrNull { (kind, heads) -> heads.firstOrNull { h -> line == h || line.startsWith("$h ") }?.let { kind to it } }?.let { (kind, head) ->
            out.append(kind.glyph); i = minOf(head.length + 1, line.length)
        }
        val open = mutableMapOf<Mark, Int>()
        fun toggle(m: Mark) { open.remove(m)?.let { s -> if (s < out.length) marks += MarkRange(m, s, out.length) } ?: run { open[m] = out.length } }
        while (i < line.length) {
            val c = line[i]
            when {
                c == '\\' && i + 1 < line.length -> { out.append(line[i + 1]); i += 2 }
                c == '*' && line.getOrNull(i + 1) == '*' -> { toggle(Mark.BOLD); i += 2 }
                c == '*' -> { toggle(Mark.ITALIC); i++ }
                else -> { out.append(c); i++ }
            }
        }
        open.forEach { (m, s) -> if (s < out.length) marks += MarkRange(m, s, out.length) }
    }
    return NoteDoc(out.toString(), marks.filter { NOTE_ITALIC || it.mark != Mark.ITALIC }.sortedWith(compareBy({ it.start }, { it.mark })))
}

/** The editor's doc → Markdown: `**bold**`, `*italic*`, `- `, `- [ ] `, `- [x] `; a literal `*` or `\` and a line that would read as a list are escaped. Trimmed. */
fun toMarkdown(note: NoteDoc): String {
    val doc = note.trimmed()
    val out = StringBuilder()
    var lineStart = 0
    doc.text.split('\n').forEachIndexed { n, line ->
        if (n > 0) out.append('\n')
        val kind = lineKind(line)
        val from = lineStart + glyphLength(line)
        kind?.let { out.append(it.md) }
        val words = doc.text.substring(from, lineStart + line.length)
        // Which marks each character carries; a mark never starts or ends on a space (Markdown readers need it hugging the words).
        val on = Array(words.length) { mutableSetOf<Mark>() }
        doc.marks.forEach { r ->
            var s = maxOf(r.start, from) - from; var e = minOf(r.end, from + words.length) - from
            while (s < e && words[s].isWhitespace()) s++
            while (e > s && words[e - 1].isWhitespace()) e--
            for (k in s until e) on[k] += r.mark
        }
        var cur = emptySet<Mark>()
        fun switchTo(next: Set<Mark>) {
            // Each mark switches at most once at a boundary, so a run of stars is unambiguous: three = both, two = bold, one = italic.
            if ((Mark.BOLD in cur) != (Mark.BOLD in next)) out.append("**")
            if ((Mark.ITALIC in cur) != (Mark.ITALIC in next)) out.append('*')
            cur = next
        }
        words.forEachIndexed { k, c ->
            switchTo(on[k])
            val escapeHead = k == 0 && when (kind) {
                null -> c == '-' && (words.length == 1 || words[1] == ' ')
                LineKind.BULLET -> c == '['
                else -> false
            }
            if (c == '*' || c == '\\' || escapeHead) out.append('\\')
            out.append(c)
        }
        switchTo(emptySet())
        lineStart += line.length + 1
    }
    return out.toString().trimEnd()
}

/** Outer white space dropped, marks moved with the words. */
private fun NoteDoc.trimmed(): NoteDoc {
    val a = text.length - text.trimStart().length
    val z = maxOf(a, text.trimEnd().length)
    return NoteDoc(text.substring(a, z), marks.mapNotNull { r -> MarkRange(r.mark, (r.start - a).coerceIn(0, z - a), (r.end - a).coerceIn(0, z - a)).takeIf { it.start < it.end } })
}
