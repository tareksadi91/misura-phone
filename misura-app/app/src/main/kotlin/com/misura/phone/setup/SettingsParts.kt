package com.misura.phone.setup

import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import com.misura.phone.cards.*

/*
 * Settings pages (design-system §6 "Grouped list", 10 Dec): rows in rounded groups, 2 dp between rows, group names small and
 * quiet, one line per row with a value on the right only where it says something. Settings only; task screens stay plain text.
 * Built on the look tokens (M, ST, Sans, Title, Label); the Nothing look's branches are listed in design-system §13.
 */

/** Page title: Jost in Misura's look, Nothing's NType82 serif in Nothing's (a short fixed word, as Nothing OS's own Settings). */
internal val pageTitle: TextStyle get() = if (Looks.nothing) TextStyle(fontFamily = Looks.ntype, fontSize = 26.s, lineHeight = 1.1.em, color = M.text)
    else TextStyle(fontFamily = Title, fontSize = 23.s, fontWeight = FontWeight(400), lineHeight = 1.1.em, color = M.text)
/** Group name: small and quiet; Nothing's dot capitals in its look. */
internal val groupName: TextStyle get() = if (Looks.nothing) TextStyle(fontFamily = Looks.ndot55, fontSize = 11.s, letterSpacing = 0.04.em, color = M.text2)
    else TextStyle(fontFamily = Sans, fontSize = 11.s, fontWeight = FontWeight.Medium, color = M.text2)
private val rowText: TextStyle get() = ST.step
private val rowValue: TextStyle get() = TextStyle(fontFamily = Sans, fontSize = 11.5.s, fontWeight = FontWeight(400), color = M.text2)
/** Groups: the card corner, at least 20 u in the Nothing look (its widgets, §13). */
private val groupShape @Composable get() = RoundedCornerShape(if (Looks.nothing) maxOf(LocalRadii.current.card, 20.u) else LocalRadii.current.card)
private val inset = 6.u
private val rowPad = 12.u

/** One settings page: back line, title, then the content in a scrolling column. [onBack] null on the first page. */
@Composable
internal fun SettingsPage(title: String, back: String?, onBack: (() -> Unit)?, content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.fillMaxSize().systemBarsPadding().imePadding().verticalScroll(rememberScrollState()).padding(horizontal = M.m)) {
        if (back != null && onBack != null) Row(Modifier.heightIn(min = 48.dp).clickable(role = Role.Button, onClickLabel = "Back to $back", onClick = onBack)
            .padding(horizontal = inset), verticalAlignment = Alignment.CenterVertically) {
            Text("‹ $back", style = ST.nav.copy(color = M.text))
        } else Spacer(Modifier.height(16.u))
        Text(title, style = pageTitle, modifier = Modifier.padding(horizontal = inset).padding(top = 4.u, bottom = 10.u).semantics { heading() })
        content()
        Spacer(Modifier.height(24.u))
    }
}

/** A group name as drawn: Nothing's look sets it in capitals (one place for every group name). */
internal fun groupLabel(name: String) = if (Looks.nothing) name.uppercase() else name

/** A titled group of rows; [name] null for a group without a heading (the needs-you rows at the top). */
@Composable
internal fun Group(name: String?, note: String? = null, content: @Composable ColumnScope.() -> Unit) {
    if (name != null) Text(groupLabel(name), style = groupName,
        modifier = Modifier.padding(horizontal = inset).padding(top = 14.u, bottom = 5.u).semantics { heading() })
    else Spacer(Modifier.height(4.u))
    Column(Modifier.fillMaxWidth().clip(groupShape), verticalArrangement = Arrangement.spacedBy(2.dp)) { content() }
    if (note != null) Text(note, style = ST.nav.copy(fontWeight = FontWeight(400)), modifier = Modifier.padding(horizontal = inset).padding(top = 5.u))
}

/**
 * One row: [text] left, then an optional [value], an optional [trailing] control, and a › when it opens a page ([chevron]).
 * [sub] is a second, quieter line, kept for the few rows that need one. [needsYou] puts the accent ring in front (§3: needs you).
 */
@Composable
internal fun SRow(text: String, value: String? = null, sub: String? = null, needsYou: Boolean = false, chevron: Boolean = false,
    minHeight: Dp = 37.u, onClick: (() -> Unit)? = null, modifier: Modifier = Modifier, valueMark: (@Composable () -> Unit)? = null,
    trailing: (@Composable () -> Unit)? = null) {
    Row(modifier.fillMaxWidth().heightIn(min = maxOf(minHeight, 48.dp)).background(M.surface)
        .then(if (onClick != null) Modifier.clickable(role = Role.Button, onClick = onClick) else Modifier)
        .padding(horizontal = rowPad, vertical = 6.u), verticalAlignment = Alignment.CenterVertically) {
        if (needsYou) Box(Modifier.padding(end = 8.u).size(10.u).border(1.5.dp, M.orange, CircleShape))
        Column(Modifier.weight(1f)) {
            Text(text, style = rowText)
            if (sub != null) Text(sub, style = rowValue, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 1.u))
        }
        if (valueMark != null) Box(Modifier.padding(start = 8.u)) { valueMark() } // the value's app mark (a shortcut), as on Home
        if (value != null) Text(value, style = rowValue, maxLines = 1, modifier = Modifier.padding(start = if (valueMark != null) 5.u else 8.u))
        if (trailing != null) Box(Modifier.padding(start = 8.u)) { trailing() }
        if (chevron) Text("›", style = rowText.copy(color = M.text2), modifier = Modifier.padding(start = 6.u))
    }
}

/** Hold talks (shown, fixed); Double press picks one kept Home shortcut from the same menu Look uses, or Off. A removed one reads as Off. */
@Composable
internal fun SideKeyGroup(kept: List<com.misura.core.shortcut.Shortcut>, chosen: String?, onPick: (String?) -> Unit) =
    Group("Side key", note = "Double press runs one of your Home shortcuts.") {
        SRow("Hold", value = "Talk to Misura")
        val pick = kept.firstOrNull { it.id == chosen }
        var open by remember { mutableStateOf(false) }
        Box {
            SRow("Double press", value = pick?.title ?: "Off", chevron = true, onClick = { open = true },
                valueMark = pick?.let { { com.misura.phone.ShortcutSign(it.app) } })
            androidx.compose.material3.DropdownMenu(open, onDismissRequest = { open = false }) {
                (listOf(null) + kept).forEach { sc -> androidx.compose.material3.DropdownMenuItem(text = { Text(sc?.title ?: "Off") },
                    leadingIcon = sc?.let { { com.misura.phone.ShortcutSign(it.app) } }, onClick = { open = false; onPick(sc?.id) }) }
            }
        }
    }
