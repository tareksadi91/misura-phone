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

/** What shows: widgets in urgency order with their size, how many shortcut lines, and the height left over (the facts line reads it). */
data class Surface(val widgets: List<Placed>, val shortcuts: Int, val spare: Float)

/** Measured heights are floats: a sum that equals the room to rounding still fits. */
private const val NOISE = 1e-3f

/**
 * The one order for Home's space (spec §3), replacing the old tile-beside-shortcuts trade:
 * 1. reserve the tasks, the first [HomeRoom.floor] shortcuts (which include a noted or renamed one) and a widget being edited (as its
 *    line): every placement reservation lives here;
 * 2. unfinished widgets by urgency, first each at its smallest size that fits (both jobs before one bigger), then each grown to the
 *    largest that still fits, then any skipped for want of room refit into what growing left; at most one habit tile;
 * 3. shortcuts after the floor while lines and height last; 4. done widgets the same way. Lines count against the six-line budget,
 *    tiles only against the height. With only next-up this is exactly the old trade (pinned in tests).
 */
fun homeSurface(room: HomeRoom, candidates: List<Candidate>): Surface {
    var lines = room.tasks + minOf(room.floor, room.shortcuts)
    var shortcuts = minOf(room.floor, room.shortcuts)
    var tilesH = 0f
    var tiles = 0
    val placed = LinkedHashMap<Candidate, Size>()

    fun fits(dLines: Int, dTilesH: Float, dTiles: Int): Boolean {
        val l = lines + dLines; val t = tiles + dTiles
        if (dLines > 0 && l > Shortcut.LINE_BUDGET) return false
        return l * room.row + tilesH + dTilesH + (if (t > 0) room.margin else 0f) <= room.space + NOISE
    }
    fun habitTile() = placed.any { (c, s) -> c.kind == CandidateKind.HABIT && s != Size.SMALL }
    fun sizes(c: Candidate) = (if (c.line) listOf(Size.SMALL) else emptyList()) + c.tiles.keys.sorted()
    fun allowed(c: Candidate, s: Size) = s == Size.SMALL || c.kind != CandidateKind.HABIT || !habitTile()
    fun cost(c: Candidate, s: Size) = if (s == Size.SMALL) Triple(1, 0f, 0) else Triple(0, c.tiles.getValue(s), 1)
    fun take(c: Candidate, s: Size) {
        placed[c]?.let { old -> val (l, h, t) = cost(c, old); lines -= l; tilesH -= h; tiles -= t }
        val (l, h, t) = cost(c, s); lines += l; tilesH += h; tiles += t
        placed[c] = s
    }
    fun place(group: List<Candidate>) {
        val ordered = group.sortedWith(compareBy({ it.urgency }, { it.id }))
        fun fit() { for (c in ordered) if (c !in placed) sizes(c).firstOrNull { s -> allowed(c, s) && cost(c, s).let { (l, h, t) -> fits(l, h, t) } }?.let { take(c, it) } }
        fit()
        for (c in ordered) {
            val now = placed[c] ?: continue
            val (l0, h0, t0) = cost(c, now)
            sizes(c).filter { it > now }.reversed().firstOrNull { s ->
                (now != Size.SMALL || allowed(c, s)) && cost(c, s).let { (l, h, t) -> fits(l - l0, h - h0, t - t0) }
            }?.let { take(c, it) }
        }
        fit() // a line freed by growing goes to a widget skipped before, never to shortcuts 4–6 first (review round 1)
    }

    candidates.filter { it.editing && it.line }.forEach { take(it, Size.SMALL) }
    place(candidates.filter { !it.done && it !in placed })
    while (shortcuts < room.shortcuts && fits(1, 0f, 0)) { shortcuts++; lines++ }
    place(candidates.filter { it.done && it !in placed })
    val spare = room.space - lines * room.row - tilesH - (if (tiles > 0) room.margin else 0f)
    val order = candidates.sortedWith(compareBy({ it.done }, { it.urgency }, { it.id }))
    return Surface(order.mapNotNull { c -> placed[c]?.let { Placed(c.id, it) } }, shortcuts, spare)
}
