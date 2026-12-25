package com.misura.phone.hands

import com.misura.phone.hidden.UiNode

private fun UiNode.words() = listOfNotNull(text?.takeIf { it.isNotBlank() }, desc?.takeIf { it.isNotBlank() && it != text })
private fun IntArray.area() = maxOf(0, this[2] - this[0]) * maxOf(0, this[3] - this[1])
private fun IntArray.holds(o: IntArray) = this[0] <= o[0] && this[1] <= o[1] && this[2] >= o[2] && this[3] >= o[3]
private fun IntArray.overlap(o: IntArray) = intArrayOf(maxOf(this[0], o[0]), maxOf(this[1], o[1]), minOf(this[2], o[2]), minOf(this[3], o[3])).area()
// A no-break space is a space (Vinted's listing page writes "55,00\u00A0€", 12 Dec).
private fun norm(s: String) = s.lowercase().replace(Regex("[\\s\\u00A0\\u202F]+"), " ").trim()

/** The title blocks of a thing: clickable nodes with words under them (wide enough to be more than an icon button), else each word node. */
private fun blocks(n: UiNode, minWidth: Int): List<UiNode> {
    fun texts(x: UiNode): List<UiNode> = (if (x.words().isNotEmpty()) listOf(x) else emptyList()) + x.children.flatMap(::texts)
    return clicks(n, minWidth).ifEmpty { texts(n) }
}
/** The clickable blocks under [x]: [x] itself when it is one (wide enough, with words), else the ones under it. */
private fun clicks(x: UiNode, minWidth: Int): List<UiNode> = if (x.clickable && x.bounds[2] - x.bounds[0] >= minWidth && x.wordCount() > 0) listOf(x) else x.children.flatMap { clicks(it, minWidth) }
private fun UiNode.wordCount(): Int = words().size + children.sumOf { it.wordCount() }

/** Union rectangle of the words under [n]: the title block's real extent, even when the clickable box also wraps the photo. */
private fun wordsRect(n: UiNode): IntArray? {
    val all = mutableListOf<IntArray>()
    fun walk(x: UiNode) { if (x.words().isNotEmpty()) all += x.bounds; x.children.forEach(::walk) }
    walk(n)
    return all.takeIf { it.isNotEmpty() }?.let { r -> intArrayOf(r.minOf { it[0] }, r.minOf { it[1] }, r.maxOf { it[2] }, r.maxOf { it[3] }) }
}

/** Same test the photo search uses: a childless node with no words, at least 10% of the screen width on each side (a 48 dp cover on a
 *  phone: a new-episodes feed, 24 Dec; was 15% wide, which dropped it). Labelled buttons never count: they have words. */
/** A picture node that photoLike misses: a wordless box whose children are only small buttons on it (a heart), no text under it, so a
 *  card's own background or a strip of labelled products never counts (Kleinanzeigen, 12 Dec; Codex). */
private fun UiNode.pictureLike(w: Int): Boolean {
    fun texty(n: UiNode): Boolean = !n.text.isNullOrBlank() || n.children.any(::texty)
    return words().isEmpty() && !texty(this) && !editable && bounds[2] - bounds[0] >= w * 10 / 100 && bounds[3] - bounds[1] >= w * 10 / 100 &&
        children.all { it.clickable && it.bounds.area() * 100 < bounds.area() * 15 } // only buttons on it, never small labelled products (Codex)
}

private fun UiNode.photoLike(w: Int) = children.isEmpty() && words().isEmpty() && !editable && bounds[2] - bounds[0] >= w * 10 / 100 && bounds[3] - bounds[1] >= w * 10 / 100

/**
 * The photo rectangle sits under the app's top bar or touches the bottom edge, or touches a side edge while another photo on the screen
 * is clearly wider (10%+): then this one is probably clipped. A photo that fills the width, or a grid that runs to the edge, is whole (Codex P2).
 */
private fun cut(root: UiNode, p: IntArray, w: Int, h: Int, clip: IntArray? = null, tile: IntArray? = null): Boolean {
    if (p[1] < h * 8 / 100 || p[3] >= h - 2) return true
    if (tile != null && coverOf(root, p, tile) != null) return true
    // A list or web page clips what scrolls inside it above and below: a photo that touches or crosses that edge is cut there (live: a tile under a bottom tab bar).
    if (clip != null && (p[1] <= clip[1] + 2 || p[3] >= clip[3] - 2)) return true
    if (p[0] > 2 && p[2] < w - 2) return false
    fun others(n: UiNode): List<UiNode> = (if (n.photoLike(w) && n.bounds !== p && !n.bounds.contentEquals(p)) listOf(n) else emptyList()) + n.children.flatMap(::others)
    val mine = p[2] - p[0]
    return others(root).any { (it.bounds[2] - it.bounds[0]) * 10 >= mine * 11 }
}

/**
 * Something drawn after the thing [tile] (later in the tree, so on top), outside it, lies on its photo [p]: a player bar floating over a
 * list that runs on under it (phone, 24 Dec: an episode cropped the playing song's art). Only a part with words or a tap counts; a box
 * over the whole thing is an empty overlay, not a cover.
 * ponytail: tree order stands in for drawing order (Codex: not guaranteed); read AccessibilityNodeInfo.getDrawingOrder if a later, lower card drops a visible photo.
 */
private fun coverOf(root: UiNode, p: IntArray, tile: IntArray): IntArray? {
    var after = false
    fun walk(n: UiNode): IntArray? {
        if (after && !n.bounds.holds(tile) && n.bounds.overlap(p) > 0 && (n.clickable || n.words().isNotEmpty())) return n.bounds
        if (!after && n.bounds.contentEquals(tile)) { after = true; return null } // its own parts are not on top of it
        for (c in n.children) walk(c)?.let { return it }
        return null
    }
    return walk(root)
}

/**
 * The path from [root] down to the node that is the element at [at]: the node with exactly its bounds (topmost, i.e. last child, first),
 * else the smallest node that holds it. Boxes are not trusted to hold their children: a web page's wrapper can be 3 px tall over a whole
 * list. A full-screen empty overlay drawn before the page must not win either.
 */
private fun pathTo(root: UiNode, at: IntArray): List<UiNode> {
    var exact: List<UiNode>? = null; var hold: List<UiNode> = listOf(root); var holdArea = Int.MAX_VALUE
    val chain = ArrayList<UiNode>()
    fun walk(n: UiNode) {
        chain += n
        if (n.bounds.contentEquals(at)) exact = chain.toList()
        else if (n.bounds.holds(at) && n.bounds.area() in 1 until holdArea) { hold = chain.toList(); holdArea = n.bounds.area() }
        for (c in n.children.asReversed()) { if (exact != null) break; walk(c) }
        chain.removeAt(chain.size - 1)
    }
    walk(root)
    return exact ?: hold
}

private val CLIPPERS = listOf("WebView", "ListView", "RecyclerView", "ScrollView", "ViewPager", "AbsListView")

private fun clipOf(path: List<UiNode>) = path.lastOrNull { n -> n.cls?.let { c -> CLIPPERS.any { c.contains(it) } } == true }?.bounds

private fun IntArray.centre() = intArrayOf((this[0] + this[2]) / 2, (this[1] + this[3]) / 2)
private fun dist(a: IntArray, b: IntArray) = a.centre().let { p -> b.centre().let { q -> (p[0] - q[0]).toLong() * (p[0] - q[0]) + (p[1] - q[1]).toLong() * (p[1] - q[1]) } }
private fun xOver(a: IntArray, b: IntArray) = minOf(a[2], b[2]) > maxOf(a[0], b[0])
private fun yOver(a: IntArray, b: IntArray) = minOf(a[3], b[3]) > maxOf(a[1], b[1])

/**
 * Is the lone picture [p] of a group of [blocks] the picture of the element at [at], and not a neighbour's? It must share a band with the
 * words (above or below them: same x-range; beside them: same y-range), and no other block of the group may sit closer to it.
 * The blocks stacked in the same band as [at] (beside: its column; above or below: on its side of the picture) are part of the same
 * thing: title, rating and price are separate blocks, and the one the model points at may not be the one nearest the picture.
 * ponytail: a second thing stacked right under a picture-and-title thing looks like one more line of the first; geometry can't tell.
 */
private fun ownsPicture(blocks: List<IntArray>, at: IntArray, p: IntArray): Boolean {
    val beside = !xOver(p, at)
    val below = at.centre()[1] > p.centre()[1]
    val band = blocks.filter { xOver(it, at) && it.overlap(p) == 0 && (beside || (it.centre()[1] > p.centre()[1]) == below) }
    // Above or below the picture the stack must be contiguous: walk outward from the block nearest the picture and stop at the first gap
    // taller than the taller of the two blocks around it. A card further down with no picture of its own is not part of this one.
    // ponytail: beside the picture the whole column counts, no gap rule; two cards side by side with one picture node can still share it.
    val stack = if (beside) band else {
        val out = ArrayList<IntArray>()
        for (x in if (below) band.sortedBy { it[1] } else band.sortedByDescending { it[3] }) {
            val last = out.lastOrNull()
            if (last != null && (if (below) x[1] - last[3] else last[1] - x[3]) > maxOf(x[3] - x[1], last[3] - last[1])) break
            out += x
        }
        out
    }
    if (!beside && band.any { it.holds(at) } && stack.none { it.holds(at) }) return false
    val mine = (stack + listOf(at)).let { r -> intArrayOf(r.minOf { it[0] }, r.minOf { it[1] }, r.maxOf { it[2] }, r.maxOf { it[3] }) }
    if (!xOver(p, mine) && !yOver(p, mine)) return false
    val d = dist(p, mine)
    return blocks.none { b -> !b.holds(at) && b.overlap(p) == 0 && stack.none { it === b } && dist(p, b) < d }
}

/** tile, photo (before the cut-off check), cut off? Null when no tile can be told from its neighbours. */
private fun look(root: UiNode, at: IntArray, w: Int, h: Int): Triple<IntArray, IntArray?, Boolean>? {
    if (!root.bounds.holds(at)) return null
    val path = pathTo(root, at)
    val clip = clipOf(path)
    // The tile: the biggest ancestor that still holds one title block and is not most of the screen.
    val min = w * 15 / 100
    val walked = path.asReversed().takeWhile { blocks(it, min).size <= 1 && it.bounds.area() <= w * h * 60 / 100 }.lastOrNull() ?: return null
    val first = lookIn(root, at, w, h, path, clip, min, walked, promoted = false)
    if (first.second != null) return first
    // Only when that finds no picture: title and subtitle in a plain text group read as two blocks and stop the walk at the title line.
    // Going on up through boxes with nothing clickable, the first one with a clickable block is the thing's own touch target when that
    // block is the box itself; a box holding clickable neighbours stops it (an episode playlist, phone 25 Dec; Astra). Lists that found a
    // picture before are untouched (the followed-shows feed's small covers). ponytail: a clickable wrapper around several plain cards takes
    // the biggest picture in it; accepted until seen.
    val row = path.asReversed().dropWhile { it !== walked }.takeWhile { it.bounds.area() <= w * h * 60 / 100 }
        .firstOrNull { clicks(it, min).isNotEmpty() }?.takeIf { clicks(it, min).singleOrNull() === it && it !== walked } ?: return first
    return lookIn(root, at, w, h, path, clip, min, row, promoted = true)
}

/** [look] for one candidate [tile]. [promoted]: the tile is the row found above its title's text group (see [look]). */
private fun lookIn(root: UiNode, at: IntArray, w: Int, h: Int, path: List<UiNode>, clip: IntArray?, min: Int, tile: UiNode, promoted: Boolean): Triple<IntArray, IntArray?, Boolean> {
    val title = blocks(tile, min).firstOrNull()?.let(::wordsRect) ?: at
    val t = tile.bounds
    fun leaves(n: UiNode): List<UiNode> = if (n.children.isEmpty()) listOf(n) else n.children.flatMap(::leaves)
    fun all(n: UiNode): List<UiNode> = listOf(n) + n.children.flatMap(::all)
    // A label as big as the tile is the row's screen-reader text laid over everything, not words drawn over the photo (Kleinanzeigen).
    // One label node that big, not several labels added up (a carousel's product names: Codex).
    val overlay = all(tile).any { it.words().isNotEmpty() && it.bounds.area() * 10 >= t.area() * 9 }
    // An empty box holding the thing's words is its touch layer, not a picture; covered = the words themselves lie on it, not the box
    // around them, so a cover beside the title with lines under both is uncovered (an episode list, phone 24 Dec; Codex).
    val words = all(tile).filter { it.words().isNotEmpty() }
    // In a promoted row a picture is at least [min] on its short side: an icon button (127 px) or a toolbar of them is not one, even when the
    // real cover is scrolled half away; and the row is the answer even with no picture, so the climb below never brings a button back
    // (Codex P2, six layouts; Astra). ponytail: a genuine thumbnail under 15% of the screen width in such a row gets no photo; accepted.
    val photo = all(tile).filter { p -> p !== tile && p.pictureLike(w) && !p.bounds.holds(title) && (overlay || words.sumOf { it.bounds.overlap(p.bounds) } * 10 <= p.bounds.area()) &&
        (!promoted || minOf(p.bounds[2] - p.bounds[0], p.bounds[3] - p.bounds[1]) >= min) }
        .maxByOrNull { it.bounds.area() }?.bounds
    if (photo != null) return Triple(t, photo, cut(root, photo, w, h, clip, t))
    if (promoted) return Triple(t, null, false)
    // A tile whose parts are several clickable blocks (title, rating, price, basket) reads as many things above. Then it is the smallest
    // ancestor that holds exactly one picture: the next one up holds the neighbours' pictures too (checked against a real shopping list).
    for (a in path.asReversed().dropWhile { it !== tile }.drop(1)) {
        if (a.bounds.area() > w * h * 60 / 100) break
        // An empty box holding the thing's words is its touch layer, not a picture (as above).
        val pics = leaves(a).filter { it.photoLike(w) && !it.bounds.holds(title) }
        if (pics.size >= 2) break
        if (pics.size == 1) {
            // Two things side by side where only one has a picture node would otherwise both climb to this row and borrow it.
            if (!ownsPicture(blocks(a, min).map { it.bounds }, at, pics[0].bounds)) break
            return Triple(a.bounds, pics[0].bounds, cut(root, pics[0].bounds, w, h, clip, a.bounds))
        }
    }
    // No picture node in the tree (some apps draw them without one): the part of the tile above its words.
    // One tall node with no parts, maybe in same-size wrappers (Vinted's results tile, 12 Dec): the app draws photo and words inside it and names it all in one label.
    // The photo is on top: its top square is this thing's own picture, never a neighbour's. ponytail: a tall card with words on top would
    // crop words; add a pixel check if one turns up.
    if (all(tile).all { it.bounds.contentEquals(t) } && all(tile).any { it.words().isNotEmpty() } && t[3] - t[1] >= (t[2] - t[0]) * 14 / 10 && t[2] - t[0] >= min) {
        val top = intArrayOf(t[0], t[1], t[2], t[1] + (t[2] - t[0]))
        return Triple(t, top, cut(root, top, w, h, clip, t))
    }
    val above = intArrayOf(t[0], t[1], t[2], title[1]).takeIf { it[2] - it[0] >= min && it[3] - it[1] >= min }
    // ponytail: a thing's own page (Vinted: one gallery image above the title, its own subtree) finds no photo here: no price can't be a
    // wrong price, no photo can't be another thing's. A screen-wide "only big image" guess lent banners to listings (Codex, three rounds), so none.
    return Triple(t, above, above != null && cut(root, above, w, h, clip, t))
}

/**
 * The tile of the thing that holds the element at [at] (bounds on a [w]x[h] screen), and its photo. Nothing about any app: only
 * where boxes sit. A photo that may be cut off by the screen counts as none (see [photoCutOff]); null: no tile.
 * ponytail: a tile with two clickable blocks (title + "add to cart") reads as two things and finds no tile; widen blocks() if one turns up.
 */
fun photoOf(root: UiNode, at: IntArray, w: Int, h: Int): Pair<IntArray, IntArray?>? =
    look(root, at, w, h)?.let { (tile, photo, cut) -> tile to photo.takeIf { !cut } }

/** A vertical swipe that moves the content by [dy] px (positive = down): from ([y1]) to ([y2]), both inside the list's visible band, at column [x] (the middle of the list's own width, so a list in a side pane is hit, not the screen centre). */
class Nudge(val dy: Int, val y1: Int, val y2: Int, val x: Int)

/**
 * How to move the list so the cut-off photo of the thing at [at] and its tile sit fully inside the visible part of the list (the same
 * top bar and list edges [cut] uses, plus a margin). If tile and photo together don't fit, the photo alone must. Null: the photo is not
 * cut by a vertical edge, or no vertical move can fix it.
 * ponytail: boxes are cut at the screen, so a photo running off the edge shows only its visible part and the first move is a guess; the caller looks again and nudges once more (two tries, ~1.5 s each).
 * ponytail: a swipe under 150 px could be read as a tap, so it is stretched to 150 and may overshoot a little; the caller looks again and may nudge once more.
 */
fun nudgeFor(root: UiNode, at: IntArray, w: Int, h: Int): Nudge? {
    val (tile, photo, cut) = look(root, at, w, h) ?: return null
    if (!cut || photo == null) return null
    // A web page's wrapper can be a few px tall; a band under a quarter of the screen is not a list.
    val clip = clipOf(pathTo(root, at))?.takeIf { it[3] - it[1] >= h / 4 }
    var top = maxOf(h * 8 / 100, clip?.get(1) ?: 0); var bottom = minOf(h - 2, clip?.get(3) ?: h)
    // Something floating on the photo (a player bar) is an edge too: the photo moves clear of it, away from the side it sits on.
    val m = h * 2 / 100
    // A bar that reaches the bottom (or top) edge sits there, whatever the centres say: a cover running off the screen pulls its centre
    // below a bottom tab bar that lies on it (phone 25 Dec: read as above it, no nudge).
    coverOf(root, photo, tile)?.let { c ->
        val below = when { c[3] >= bottom - m && c[1] > top + m -> true; c[1] <= top + m && c[3] < bottom - m -> false; else -> c.centre()[1] > photo.centre()[1] }
        if (below) bottom = minOf(bottom, c[1]) else top = maxOf(top, c[3])
    }
    fun need(a: Int, b: Int) = when { a < top + m -> top + m - a; b > bottom - m -> bottom - m - b; else -> 0 }
    val both = need(minOf(tile[1], photo[1]), maxOf(tile[3], photo[3]))
    val fits = maxOf(tile[3], photo[3]) - minOf(tile[1], photo[1]) <= bottom - top - 2 * m
    val dy = if (fits) both else need(photo[1], photo[3])
    if (dy == 0 || photo[3] - photo[1] > bottom - top - 2 * m) return null
    val mag = kotlin.math.abs(dy).coerceIn(150, (bottom - top) * 8 / 10)
    val d = if (dy > 0) mag else -mag
    val y1 = (top + bottom) / 2 - d / 2
    val x = clip?.let { (maxOf(0, it[0]) + minOf(w, it[2])) / 2 } ?: (w / 2)
    return Nudge(d, y1, y1 + d, x)
}

/** The thing at [at] has a picture, whole or cut off: a button inside a row is a tile of its own with none (Codex). */
fun hasPicture(root: UiNode, at: IntArray, w: Int, h: Int) = look(root, at, w, h)?.second != null

/** The innermost of [tiles] when they all hold one another (one thing seen through its parts), else null (none, or two things). */
fun oneThing(tiles: List<IntArray>): IntArray? {
    val inner = tiles.minByOrNull { it.area() } ?: return null
    return inner.takeIf { tiles.all { t -> t.holds(inner) } }
}

/** Bounds only (never words), for the log when [nudgeFor] finds no move: what it measured. */
fun nudgeGeometry(root: UiNode, at: IntArray, w: Int, h: Int): String {
    val (tile, photo, cut) = look(root, at, w, h) ?: return "no_look"
    fun b(a: IntArray?) = a?.joinToString(",") ?: "-"
    val clip = clipOf(pathTo(root, at))
    return "screen=$w,$h tile=${b(tile)} photo=${b(photo)} cut=$cut clip=${b(clip)} cover=${b(photo?.let { coverOf(root, it, tile) })}"
}

/** True when the thing has a photo but the screen cuts it off: the model is told to scroll it fully into view. */
fun photoCutOff(root: UiNode, at: IntArray, w: Int, h: Int) = look(root, at, w, h)?.third == true

/** The words shown on one thing's tile, in screen order, for a refused save to copy from (at most [max] characters). */
fun tileText(root: UiNode, tile: IntArray, also: String = "", max: Int = 300): String = (tileWords(root, tile) + also).filter { it.isNotBlank() }.distinct().joinToString(" · ").take(max)

private fun tileWords(root: UiNode, tile: IntArray): List<String> {
    val shown = mutableListOf<String>()
    fun walk(n: UiNode) { if (tile.holds(n.bounds)) shown += n.words(); n.children.forEach(::walk) }
    walk(root)
    return shown
}

/** The fresh screen still has a node at [bounds] showing exactly [words] (the pointed element as the model saw it). If the list moved while
 *  the model thought, its old words must not vouch for whatever sits there now (Codex review, 11 Dec). */
fun stillShows(root: UiNode, bounds: IntArray, words: String): Boolean {
    fun walk(n: UiNode): Boolean = (n.bounds.contentEquals(bounds) && n.label() == words) || n.children.any(::walk)
    return words.isNotBlank() && walk(root)
}

/** The price as the tile spells it: the model's words, or the same amount with comma and point swapped ("53.00 €" for a shown
 *  "53,00 €": the model rewrites the separator, Vinted 12 Dec). Null = not on the tile. A whole amount only (see [priceIn]). */
fun priceOnTile(root: UiNode, tile: IntArray, price: String, also: String = ""): String? = priceIn(tileAll(root, tile, also), price)

/** True when [what] is in the words shown inside [tile] (see [wordsIn]). [also] = the words of the element the model pointed at: it is the thing even when its label sits outside the tile (Kleinanzeigen, 11 Dec). */
fun onTile(root: UiNode, tile: IntArray, what: String, also: String = ""): Boolean = wordsIn(tileAll(root, tile, also), what)

/** The tile's fields one per line: a line is a boundary a price never crosses (a title's "3" and a price's "149 €" are not "3 149 €"). */
private fun tileAll(root: UiNode, tile: IntArray, also: String) = (tileWords(root, tile) + also).joinToString("\n")

/** [what] in [text], lowercase and spaces (line breaks too) collapsed, not glued to a digit: "Ear 3" is not in "Ear 35", "20,00 €" is not
 *  in "120,00 €" (Codex P2). For titles and words; no amount grouping here (a title may end in a number). Prices go through [priceIn]. */
fun wordsIn(text: String, what: String): Boolean = matches(norm(text), norm(what)) { all, from, end ->
    val before = all.getOrNull(from - 1); val after = all.getOrNull(end)
    // Not glued to a digit on the left (also not "1.20" or "1,20" with its first part cut), nor to a digit on the right.
    (before == null || !(before.isDigit() || (before == '.' || before == ',') && all.getOrNull(from - 2)?.isDigit() == true)) && (after == null || !after.isDigit())
}

/**
 * The price rule on any text (a tile's fields, a web results block): [price] as written or with comma and point swapped, as a whole amount
 * within ONE line of [text] (lines are fields or page lines; nothing groups across them); null = not there. [keep] can still turn down one
 * occurrence by what is right before and after it (normalised).
 */
fun priceIn(text: String, price: String, keep: (before: String, after: String) -> Boolean = { _, _ -> true }): String? {
    val lines = text.lines().map(::norm).filter { it.isNotEmpty() }.joinToString("\n")
    fun has(p: String) = matches(lines, norm(p)) { all, from, end -> wholeAmount(all, from, end) && keep(all.substring(0, from), all.substring(end)) }
    if (has(price)) return price
    val swapped = price.map { when (it) { '.' -> ','; ',' -> '.'; else -> it } }.joinToString("")
    return swapped.takeIf { it != price && has(it) }
}

private val GROUP = Regex(" \\d{3}(?!\\d)")

/** A whole amount (Codex P2, 14 Dec): on neither side a digit, a decimal or grouping separator with a digit beyond it ("19" of "19,99",
 *  "299,99" of "1.299,99"), nor a space-grouped part ("299,99" of "1 299,99"; a space then three digits). Spaces only: a line break is a boundary. */
private fun wholeAmount(all: String, from: Int, end: Int): Boolean {
    val want = all.substring(from, end); val before = all.getOrNull(from - 1); val after = all.getOrNull(end)
    val prevDigit = all.getOrNull(from - 2)?.isDigit() == true
    val leftOk = before == null || !(before.isDigit() || (before == '.' || before == ',') && prevDigit || before == ' ' && prevDigit && GROUP.matchesAt(" $want", 0))
    val rightOk = after == null || !(after.isDigit() || (after == '.' || after == ',') && all.getOrNull(end + 1)?.isDigit() == true ||
        after == ' ' && want.last().isDigit() && GROUP.matchesAt(all, end))
    return leftOk && rightOk
}

private inline fun matches(all: String, want: String, ok: (all: String, from: Int, end: Int) -> Boolean): Boolean {
    if (want.isEmpty()) return false
    var from = all.indexOf(want)
    while (from >= 0) {
        if (ok(all, from, from + want.length)) return true
        from = all.indexOf(want, from + 1)
    }
    return false
}
