package com.misura.core.widget

import com.misura.core.nextup.NextUp
import com.misura.core.shortcut.Shortcut

enum class CandidateKind { NEXT_UP, HABIT }

/**
 * What Home shares between next-up and habits for space and presentation (spec §1; no widget framework): [urgency] is a time (sooner =
 * more urgent), [tiles] the tile sizes it may take with their measured heights (the tile's top gap included), [line] whether it can
 * shrink to a Home line.
 */
data class Candidate(val id: String, val kind: CandidateKind, val urgency: Long, val done: Boolean, val tiles: Map<Size, Float>, val line: Boolean,
    /** Being edited (renamed) right now: reserved as its line whatever the room, so nothing (the keyboard taking room) moves or recreates its field. */
    val editing: Boolean = false)

/** Next-up's urgency: its estimated start, or its estimated end once under way. */
fun NextUp.urgency(now: Long): Long = if (now < estimatedBegin) estimatedBegin else estimatedEnd

/**
 * Home's room below the header, in one unit (dp): [space] is what is left for tiles and lines once Earlier, an inline note and the
 * headline are taken; a line is [row] high; tiles keep [margin] clear below them. [tasks] are the task lines already fitted, [shortcuts]
 * the shortcut lines the line fit gives (in kept order), of which the first [floor] never give way (the first three, plus a noted or
 * renamed line).
 */
data class HomeRoom(val space: Float, val row: Float, val margin: Float, val tasks: Int, val shortcuts: Int, val floor: Int)

data class Placed(val id: String, val size: Size)

/**
 * What shows, in Home's order: the slot's tile first when it holds one (the only tile, directly under the clock), then every other
 * widget as a line directly under it (unfinished by urgency, then done), then [shortcuts] shortcut lines; [spare] is the height left
 * over (the facts line reads it).
 */
data class Surface(val widgets: List<Placed>, val shortcuts: Int, val spare: Float)

/** Measured heights are floats: a sum that equals the room to rounding still fits. */
private const val NOISE = 1e-3f

/**
 * Which widget holds Home's one slot (owner, 18 Dec): next-up whenever it has something; else the most urgent unfinished widget that
 * has a tile size; else the most urgent done one that has. Nobody else ever takes a tile, so when the holder doesn't fit as a tile the
 * slot stays empty (no carousel, nothing moves up).
 */
fun slotHolder(candidates: List<Candidate>): Candidate? {
    val byUrgency = candidates.filter { it.tiles.isNotEmpty() }.sortedWith(compareBy({ it.urgency }, { it.id }))
    return candidates.firstOrNull { it.kind == CandidateKind.NEXT_UP } ?: byUrgency.firstOrNull { !it.done } ?: byUrgency.firstOrNull()
}

/**
 * The one order for Home's space (spec §3): one slot at the top, everything else a line.
 * 1. reserve the tasks, the first [HomeRoom.floor] shortcuts (which include a noted or renamed one) and a widget being edited (as its
 *    line): every placement reservation lives here;
 * 2. unfinished widgets by urgency, first each at its smallest size that fits (a line before the slot's tile: both jobs before one
 *    bigger), then the slot's holder grown to the largest tile that still fits, then any skipped for want of room refit into what
 *    growing left;
 * 3. shortcuts after the floor while lines and height last; 4. done widgets the same way. Lines count against the six-line budget,
 *    tiles only against the height. With only next-up this is exactly the old trade (pinned in tests).
 */
fun homeSurface(room: HomeRoom, candidates: List<Candidate>): Surface {
    var lines = room.tasks + minOf(room.floor, room.shortcuts)
    var shortcuts = minOf(room.floor, room.shortcuts)
    var tilesH = 0f
    var tiles = 0
    val placed = LinkedHashMap<Candidate, Size>()
    val slot = slotHolder(candidates)

    fun fits(dLines: Int, dTilesH: Float, dTiles: Int): Boolean {
        val l = lines + dLines; val t = tiles + dTiles
        if (dLines > 0 && l > Shortcut.LINE_BUDGET) return false
        return l * room.row + tilesH + dTilesH + (if (t > 0) room.margin else 0f) <= room.space + NOISE
    }
    fun sizes(c: Candidate) = (if (c.line) listOf(Size.SMALL) else emptyList()) + (if (c == slot) c.tiles.keys.sorted() else emptyList())
    fun cost(c: Candidate, s: Size) = if (s == Size.SMALL) Triple(1, 0f, 0) else Triple(0, c.tiles.getValue(s), 1)
    fun take(c: Candidate, s: Size) {
        placed[c]?.let { old -> val (l, h, t) = cost(c, old); lines -= l; tilesH -= h; tiles -= t }
        val (l, h, t) = cost(c, s); lines += l; tilesH += h; tiles += t
        placed[c] = s
    }
    fun place(group: List<Candidate>) {
        val ordered = group.sortedWith(compareBy({ it.urgency }, { it.id }))
        fun fit() { for (c in ordered) if (c !in placed) sizes(c).firstOrNull { s -> cost(c, s).let { (l, h, t) -> fits(l, h, t) } }?.let { take(c, it) } }
        fit()
        if (slot in group) placed[slot]?.let { now ->
            val (l0, h0, t0) = cost(slot!!, now)
            sizes(slot).filter { it > now }.reversed().firstOrNull { s -> cost(slot, s).let { (l, h, t) -> fits(l - l0, h - h0, t - t0) } }?.let { take(slot, it) }
        }
        fit() // a line freed by growing goes to a widget skipped before, never to shortcuts 4–6 first (review round 1)
    }

    candidates.filter { it.editing && it.line }.forEach { take(it, Size.SMALL) }
    place(candidates.filter { !it.done && it !in placed })
    while (shortcuts < room.shortcuts && fits(1, 0f, 0)) { shortcuts++; lines++ }
    place(candidates.filter { it.done && it !in placed })
    val spare = room.space - lines * room.row - tilesH - (if (tiles > 0) room.margin else 0f)
    val order = candidates.sortedWith(compareBy({ placed[it] == Size.SMALL }, { it.done }, { it.urgency }, { it.id }))
    return Surface(order.mapNotNull { c -> placed[c]?.let { Placed(c.id, it) } }, shortcuts, spare)
}
