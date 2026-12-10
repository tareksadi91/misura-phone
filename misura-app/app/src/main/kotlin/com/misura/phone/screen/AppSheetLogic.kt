package com.misura.phone.screen

/** A launcher app, its shortcut, or a future Misura-made entry. No Android types. */
data class SheetEntry(
    val pkg: String,
    val name: String,
    val shortcutId: String? = null,
    val shortcutLabel: String? = null,
    val made: Boolean = false,
) {
    val key: String get() = "$pkg/${shortcutId.orEmpty()}"
    val description: String get() = name + (shortcutLabel?.let { " · $it" } ?: "")
}

data class SheetRows(val pinned: List<SheetEntry>, val allApps: List<SheetEntry>, val filtered: List<SheetEntry>? = null) {
    val entries: List<SheetEntry> get() = filtered ?: (pinned + allApps)
}

/**
 * How well [name] matches a lowercase [query]: 0 = the name starts with it, 1 = a word does, 2 = it is inside the name
 * ("mail" finds Gmail; owner, 10 Dec), from three letters so two letters don't light up half the list; null = no match.
 */
internal fun matchRank(name: String, query: String): Int? = name.lowercase().let { n ->
    when {
        n.startsWith(query) -> 0
        n.split(' ').any { it.startsWith(query) } -> 1
        query.length >= 3 && query in n -> 2
        else -> null
    }
}

/** For entries outside the app list (Misura settings): the same rule, from two letters. */
fun sheetMatches(name: String, typed: String): Boolean = typed.trim().lowercase().let { q -> q.length >= 2 && matchRank(name, q) != null }

/** Index zero is nearest the field in the reverse list. Filtering begins at two letters. */
fun sheetRows(apps: List<Pair<String, String>>, pins: List<SheetEntry>, launchCounts: Map<String, Int>, typed: String): SheetRows {
    val names = apps.associate { (name, pkg) -> pkg to name }
    val pinned = pins.distinctBy { it.key }.filter { it.made || it.pkg in names }
        .map { it.copy(name = names[it.pkg] ?: it.name) }
    val pinnedApps = pinned.filter { it.shortcutId == null }.map { it.pkg }.toSet()
    val all = apps.distinctBy { it.second }.filter { it.second !in pinnedApps }
        .sortedWith(compareByDescending<Pair<String, String>> { launchCounts[it.second] ?: 0 }
            .thenBy { it.first.lowercase() }.thenBy { it.second })
        .map { (name, pkg) -> SheetEntry(pkg, name) }
    val query = typed.trim().lowercase()
    val filtered = if (query.length < 2) null else (pinned + all)
        .mapNotNull { e -> listOfNotNull(matchRank(e.name, query), e.shortcutLabel?.let { matchRank(it, query) }).minOrNull()?.let { e to it } }
        .sortedBy { it.second }.map { it.first }
    return SheetRows(pinned, all, filtered)
}

/** Keep finger travel linear between endpoints, with quarter-speed stretch beyond either end. */
internal fun sheetDragProgress(value: Float): Float = when {
    value < 0f -> value * .25f
    value > 1f -> 1f + (value - 1f) * .25f
    else -> value
}
