package com.misura.phone.screen

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.text.input.InputTransformation
import androidx.compose.foundation.text.input.OutputTransformation
import androidx.compose.foundation.text.input.TextFieldBuffer
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import com.misura.phone.brain.LineKind
import com.misura.phone.brain.Mark
import com.misura.phone.brain.MarkRange
import com.misura.phone.brain.NoteDoc
import com.misura.phone.brain.glyphLength
import com.misura.phone.brain.lineKind
import com.misura.phone.cards.M

private val BOLD = SpanStyle(fontWeight = FontWeight.Bold)
private val ITALIC = SpanStyle(fontStyle = FontStyle.Italic)
private val Mark.style get() = if (this == Mark.BOLD) BOLD else ITALIC
private fun markOf(s: SpanStyle) = when (s) { BOLD -> Mark.BOLD; ITALIC -> Mark.ITALIC; else -> null }

/** Undo keeps this many steps. */
private const val UNDO_MAX = 50
/** A pause this long (ms) starts a new undo step while typing. */
private const val TYPING_RUN_MS = 1_000L

/** Where each line starts in [t]. */
private fun lineStarts(t: CharSequence) = listOf(0) + t.indices.filter { t[it] == '\n' }.map { it + 1 }
private fun lineEnd(t: CharSequence, start: Int) = t.indexOf('\n', start).let { if (it < 0) t.length else it }
private fun lineStartOf(t: CharSequence, i: Int) = if (i <= 0) 0 else t.lastIndexOf('\n', i - 1) + 1

/**
 * The note being edited, formatted (PR B): the words with their list glyphs in a [TextFieldState], bold / italic as its tracked styles (they move with
 * typing, deletion and paste), and one undo history of whole snapshots (words + styles + selection), so an undo never restores words without their styles.
 * The field's own undo is never reached: the editor sends Ctrl+Z / Ctrl+Shift+Z / Ctrl+Y here. The Markdown is not here: see [com.misura.phone.brain.toMarkdown].
 */
@OptIn(ExperimentalFoundationApi::class) // the change list (what was typed) and tracked styles: Foundation 1.12.1, noted in SYSTEM.md
class NoteText(start: NoteDoc, private val clock: () -> Long = System::currentTimeMillis) {
    private class Snap(val doc: NoteDoc, val selection: TextRange)

    val state = TextFieldState(start.text, TextRange(start.text.length))
    private val undos = ArrayDeque<Snap>()
    private val redos = ArrayDeque<Snap>()
    private var lastEdit = 0L
    private var inRun = false
    /** Where the last typed change left the cursor: typing continues the run only from there. */
    private var runEnd = -1
    /** The marks for the next typed letters, set by B / I with no selection; they hold while the cursor stays where typing left it ([pendingAt]). */
    private var pending by mutableStateOf<Set<Mark>?>(null)
    private var pendingAt by mutableIntStateOf(-1)

    init { state.edit { setDoc(start, TextRange(start.text.length)) } }

    /** The words and their bold / italic ranges, as they are now. */
    fun doc(): NoteDoc {
        val t = state.text.toString()
        return NoteDoc(t, state.textStyles.getSpanStyles(TextRange(0, t.length)).mapNotNull { r -> markOf(r.item)?.takeIf { r.start < r.end }?.let { MarkRange(it, r.start, r.end) } })
    }

    private fun snap() = Snap(doc(), state.selection)
    private fun marksBefore(d: NoteDoc, at: Int) = d.marks.filter { it.start < at && at <= it.end }.map { it.mark }.toSet()
    private fun typingMarks(d: NoteDoc, at: Int) = pending?.takeIf { pendingAt == at } ?: marksBefore(d, at)
    private fun covered(d: NoteDoc, m: Mark, s: Int, e: Int) = (s until e).all { i -> d.text[i].isWhitespace() || d.marks.any { it.mark == m && it.start <= i && i < it.end } }

    /** Whether [m] shows as on: the whole selection has it, or (no selection) the next typed letters get it. */
    fun on(m: Mark): Boolean {
        val sel = state.selection
        val d = doc()
        return if (sel.collapsed) m in typingMarks(d, sel.start) else covered(d, m, sel.min, sel.max)
    }

    /** Every typed change: one undo step per word, pending B / I applied to what was typed, Enter continuing or ending a list. */
    val input = InputTransformation {
        if (changes.changeCount == 0) return@InputTransformation
        val before = snap()
        val typed = (0 until changes.changeCount).map { changes.getRange(it) }
        val inserted = typed.joinToString("") { asCharSequence().substring(it.start, it.end) }
        val now = clock()
        // One undo step is at most one word: a run of single letters typed at the cursor, ended by a space, newline or punctuation (it stays with its word)
        // or a pause, or the cursor moving away from where the last edit ended. Anything else (a replacement, a suggestion, autocorrect, a deletion, a paste) is a step of its own.
        val letter = inserted.length == 1 && (0 until changes.changeCount).all { changes.getOriginalRange(it).collapsed }
        if (!inRun || now - lastEdit >= TYPING_RUN_MS || !letter || originalSelection.start != runEnd) push(before)
        inRun = letter && inserted[0].isLetterOrDigit(); lastEdit = now
        // A replaced stretch (autocorrect, a suggestion, typing over a selection) keeps the marks that covered all of it.
        (0 until changes.changeCount).forEach { i ->
            val o = changes.getOriginalRange(i); val r = changes.getRange(i)
            if (!o.collapsed && !r.collapsed) before.doc.marks.filter { it.start <= o.min && o.max <= it.end }.forEach { setMark(it.mark, r.min, r.max, true) }
        }
        val was = originalSelection
        val marks = pending?.takeIf { was.collapsed && pendingAt == was.start }
        if (marks != null) {
            typed.forEach { r -> val s = maxOf(r.start, was.start); Mark.entries.forEach { m -> setMark(m, s, r.end, m in marks) } }
        }
        if (inserted == "\n" && typed.size == 1 && changes.getOriginalRange(0).collapsed) continueList(typed[0].start)
        if (marks != null) pendingAt = selection.start
        runEnd = selection.start
    }

    /**
     * Enter in a list item starts the next one with the item's glyph (a new item after a ticked one is an open box; an item split in its words keeps its
     * state on both halves); Enter on an item with no words at all ends the list.
     */
    private fun TextFieldBuffer.continueList(newline: Int) {
        val t = asCharSequence()
        val ls = lineStartOf(t, newline)
        val line = t.subSequence(ls, newline)
        val kind = lineKind(line) ?: return
        val rest = t.subSequence(newline + 1, lineEnd(t, newline + 1))
        if (line.substring(glyphLength(line)).isBlank() && rest.isBlank()) { replace(ls, newline + 1, ""); selection = TextRange(ls); return }
        val glyph = (if (kind == LineKind.TICKED && rest.isBlank()) LineKind.BOX else kind).glyph
        replace(newline + 1, newline + 1, glyph)
        selection = TextRange(newline + 1 + glyph.length)
    }

    /** Draws a ticked line: text-2, its words struck through. Display only: never stored. */
    val output = OutputTransformation {
        val t = asCharSequence().toString()
        lineStarts(t).forEach { ls ->
            val le = lineEnd(t, ls)
            val line = t.substring(ls, le)
            if (lineKind(line) == LineKind.TICKED) {
                addStyle(SpanStyle(color = M.text2), ls, le)
                val words = ls + glyphLength(line)
                if (words < le) addStyle(SpanStyle(textDecoration = TextDecoration.LineThrough), words, le)
            }
        }
    }

    /** B / I: with a selection, on for all of it unless all of it has it already (then off); with none, for the next typed letters. */
    fun toggle(m: Mark) {
        val sel = state.selection
        val d = doc()
        if (sel.collapsed) { pending = typingMarks(d, sel.start).let { if (m in it) it - m else it + m }; pendingAt = sel.start; return }
        val on = !covered(d, m, sel.min, sel.max)
        act { setMark(m, sel.min, sel.max, on) }
    }

    /** • / ☐: the selected lines that are not yet [kind] lines become ones (a ticked box stays ticked), or all go plain when all of them already are. */
    fun list(kind: LineKind) = act {
        val t = asCharSequence().toString()
        val sel = selection
        val starts = listOf(lineStartOf(t, sel.min)) + (sel.min until sel.max).filter { t[it] == '\n' && (it + 1 < sel.max || sel.collapsed) }.map { it + 1 }
        fun same(k: LineKind?) = if (kind == LineKind.BULLET) k == LineKind.BULLET else k == LineKind.BOX || k == LineKind.TICKED
        val allOn = starts.all { same(lineKind(t.substring(it, lineEnd(t, it)))) }
        starts.reversed().forEach { ls ->
            val line = t.substring(ls, lineEnd(t, ls))
            if (allOn || !same(lineKind(line))) replace(ls, ls + glyphLength(line), if (allOn) "" else kind.glyph)
        }
    }

    /** The checkbox lines now: where each starts, whether it is ticked, its words (TalkBack names its action by them). */
    fun boxes(): List<Triple<Int, Boolean, String>> {
        val t = state.text.toString()
        return lineStarts(t).mapNotNull { ls -> val line = t.substring(ls, lineEnd(t, ls)); when (lineKind(line)) {
            LineKind.BOX -> Triple(ls, false, line.substring(glyphLength(line)).trim()); LineKind.TICKED -> Triple(ls, true, line.substring(glyphLength(line)).trim()); else -> null } }
    }

    /** Ticks or unticks the checkbox line starting at [lineStart]. */
    fun tick(lineStart: Int) {
        val t = state.text
        val kind = lineKind(t.subSequence(lineStart, lineEnd(t, lineStart)))
        if (kind != LineKind.BOX && kind != LineKind.TICKED) return
        act { replace(lineStart, lineStart + 1, (if (kind == LineKind.BOX) LineKind.TICKED else LineKind.BOX).glyph.trimEnd()) }
    }

    fun undo() { val s = undos.removeLastOrNull() ?: return; redos.addLast(snap()); restore(s) }
    fun redo() { val s = redos.removeLastOrNull() ?: return; undos.addLast(snap()); restore(s) }

    private fun restore(s: Snap) { inRun = false; pending = null; state.edit { setDoc(s.doc, s.selection) } }
    private fun push(s: Snap) { undos.addLast(s); if (undos.size > UNDO_MAX) undos.removeFirst(); redos.clear() }
    /** A toolbar action: one undo step of its own. */
    private fun act(block: TextFieldBuffer.() -> Unit) { push(snap()); inRun = false; state.edit(block) }

    private fun TextFieldBuffer.setDoc(d: NoteDoc, sel: TextRange) {
        getSpanStyles(TextRange(0, length)).forEach { if (markOf(it.spanStyle) != null) removeStyle(it) }
        if (asCharSequence().toString() != d.text) replace(0, length, d.text)
        d.marks.forEach { if (it.start < it.end) addStyle(it.mark.style, it.start, it.end) }
        selection = sel
    }

    /** [m] on or off over [s, e): touching ranges of it merge, so a word typed on in bold is one range. */
    private fun TextFieldBuffer.setMark(m: Mark, s: Int, e: Int, on: Boolean) {
        if (s >= e) return
        var lo = s; var hi = e
        getSpanStyles(TextRange(0, length)).filter { it.spanStyle == m.style }.forEach { r ->
            val rr = r.textRange
            if (on && rr.end >= s && rr.start <= e) { removeStyle(r); lo = minOf(lo, rr.start); hi = maxOf(hi, rr.end) }
            else if (!on && rr.end > s && rr.start < e) {
                removeStyle(r)
                if (rr.start < s) addStyle(m.style, rr.start, s)
                if (rr.end > e) addStyle(m.style, e, rr.end)
            }
        }
        if (on) addStyle(m.style, lo, hi)
    }
}
