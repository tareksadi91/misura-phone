package com.misura.phone.screen

import android.graphics.BitmapFactory
import com.misura.phone.store.StorageCipher
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.foundation.layout.heightIn
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import com.misura.core.agent.ItemFact
import com.misura.core.agent.PlaceFact
import com.misura.core.agent.directionsUrl
import com.misura.phone.cards.Kind
import com.misura.phone.cards.MButton
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.platform.LocalContext
import com.misura.phone.cards.LocalRadii
import com.misura.phone.cards.M
import com.misura.phone.cards.T
import androidx.compose.ui.unit.dp
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import com.misura.phone.cards.ST
import com.misura.phone.setup.groupLabel
import com.misura.phone.setup.groupName
import com.misura.phone.cards.u
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Items screen: [line] (Misura's words) as plain text above the cards, which sit at the bottom like the place cards.
 * A near-me app find ([ItemFact.near], owner list item 7) is the decision screen instead: a map on top when some venue has a certain pin
 * (never an empty map), text-only cards with Open and, with a pin, Directions; Misura's line goes on the pick's card. [stale] = the
 * session is older than PLACES_MAX_AGE_MS: no pins (Places terms, like place cards). [onDirections] opens a Maps link. [you] = where the run
 * that found them was ([com.misura.phone.hands.NearYou]): a blue dot on that map, framed with the pins; never a map by itself.
 */
@Composable
fun ItemScreen(items: List<ItemFact>, pick: String?, line: String?, index: Int, onIndex: (Int) -> Unit, onOpen: (ItemFact) -> Unit, modifier: Modifier = Modifier,
    stale: Boolean = false, onDirections: ((String) -> Unit)? = null, you: Pair<Double, Double>? = null, cantOpen: Map<String, String> = emptyMap()) {
    if (items.any { it.near }) return NearItems(items, pick, line, index, onIndex, onOpen, modifier, stale, onDirections, you, cantOpen)
    if (contentRows(items)) return ContentRows(items, pick, line, onOpen, modifier, cantOpen)
    // The cards are never squeezed by a long answer above them (14 Dec): the column is at least the screen high with everything at the
    // bottom, and when answer + cards are taller than the screen it scrolls instead.
    BoxWithConstraints(modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
            Column(Modifier.heightIn(min = this@BoxWithConstraints.maxHeight), verticalArrangement = Arrangement.spacedBy(M.p, Alignment.Bottom)) {
                if (line != null) AnswerText(line, Modifier.padding(horizontal = M.gutter - M.m), aboveCards = true)
                // All or nothing per set (owner, 25 Nov): one card without a photo means no card shows one, so the set stays even.
                val photos = items.all { it.photo != null }
                // One height for the whole set (owner: cards in a carousel never jump at scroll): every card is laid out at once and grows to the
                // tallest, which a wrapped price (a web range) can make one line taller.
                var tallest by remember(items) { mutableStateOf(0) }
                val density = LocalDensity.current
                CardPager(items.size, index, onIndex, "item", composeAll = true) { i ->
                    ItemCard(items[i], items[i].id == pick, photos, cantOpen[items[i].id],
                        Modifier.onSizeChanged { if (it.height > tallest) tallest = it.height }.heightIn(min = with(density) { tallest.toDp() })) { onOpen(items[i]) }
                }
            }
        }
    }
}

const val ITEM_PHOTO_TAG = "item-photo"
const val CONTENT_ROW_TAG = "content-row"

/**
 * Content rather than products (owner, 24 Dec: episodes): found in one app and none has a price. Those show as rows ([ContentRows]); anything
 * with a price, or from the web or several apps, keeps its cards. ponytail: price = product; a reviewed per-kind flag if a priceless product list reads badly as rows.
 */
internal fun contentRows(items: List<ItemFact>): Boolean =
    items.isNotEmpty() && items.all { it.price == null && it.pkg != null && it.url == null && !it.near } && items.map { it.pkg }.distinct().size == 1

/**
 * Content rows (design-system §6, owner-approved mockup 24 Dec, option A): no card. Misura's line, the app's name as a group name, then
 * one plain screen line per find, like Home's and Notes' lines: the cover at about its own size (Spotify's covers are 48 dp; a big card
 * blew them up 3.5×), the title and its detail beside it. The pick says PICK after Misura's accent dot. A line opens its find.
 * Photos are all or nothing per set, as on cards.
 */
@Composable
private fun ContentRows(items: List<ItemFact>, pick: String?, line: String?, onOpen: (ItemFact) -> Unit, modifier: Modifier, cantOpen: Map<String, String>) {
    BoxWithConstraints(modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
            Column(Modifier.heightIn(min = this@BoxWithConstraints.maxHeight).padding(bottom = M.p), verticalArrangement = Arrangement.Bottom) {
                if (line != null) AnswerText(line, Modifier.padding(horizontal = M.gutter - M.m), aboveCards = true)
                val photos = items.all { it.photo != null }
                Column(Modifier.padding(horizontal = M.gutter).padding(top = 14.u)) {
                    items.first().app?.let { Text(groupLabel(it), style = groupName, modifier = Modifier.padding(bottom = 4.u).semantics { heading() }) }
                    items.forEach { i -> ContentRow(i, i.id == pick, photos, cantOpen[i.id]) { onOpen(i) } }
                }
            }
        }
    }
}

@Composable
private fun ContentRow(i: ItemFact, isPick: Boolean, photo: Boolean, cantOpen: String?, onOpen: () -> Unit) = Row(
    Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable(role = Role.Button, onClickLabel = "Open ${i.title}", onClick = onOpen)
        .padding(vertical = 6.u).testTag(CONTENT_ROW_TAG),
    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.u),
) {
    if (photo) Box(Modifier.size(40.u).clip(RoundedCornerShape(8.dp)).background(M.sunk)) {
        itemPhoto(i.photo, 240)?.let { Image(it, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop) }
    }
    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.u)) {
        Text(i.title, style = ST.step.copy(fontWeight = FontWeight.Medium), maxLines = 2, overflow = TextOverflow.Ellipsis)
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (isPick) {
                Box(Modifier.size(5.u).background(M.orange, CircleShape))
                Text("PICK", style = T.src.copy(color = M.text), maxLines = 1, modifier = Modifier.padding(start = 4.u, end = 6.u))
            }
            Text(cantOpen?.let(::cantOpenLine) ?: i.detail.orEmpty(), style = ST.date, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
private fun NearItems(items: List<ItemFact>, pick: String?, line: String?, index: Int, onIndex: (Int) -> Unit, onOpen: (ItemFact) -> Unit, modifier: Modifier,
    stale: Boolean, onDirections: ((String) -> Unit)?, you: Pair<Double, Double>?, cantOpen: Map<String, String>) {
    val ctx = LocalContext.current
    val open = onDirections ?: { url: String -> runCatching { com.misura.phone.MisuraGraph.openDirections(ctx.applicationContext, url) }; Unit }
    // Past the places age limit a card keeps its words only: no map, no Directions, no reason about the map.
    val shown = if (stale) items.map { it.copy(lat = null, lng = null, noPin = null) } else items
    val pinned = shown.filter { it.lat != null && it.lng != null }
    val onPick = line != null && shown.any { it.id == pick }
    Column(modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(M.p)) {
        if (pinned.isNotEmpty())
            PlaceMap(pinned.map { PlaceFact(it.id, it.title, lat = it.lat, lng = it.lng) }, shown.getOrNull(index)?.id, onTap = {},
                onSelect = { id -> shown.indexOfFirst { it.id == id }.takeIf { it >= 0 }?.let(onIndex) },
                modifier = Modifier.fillMaxWidth().weight(1f).clip(RoundedCornerShape(LocalRadii.current.card)), you = you)
        else Spacer(Modifier.weight(1f))
        if (line != null && !onPick) AnswerText(line, Modifier.padding(horizontal = M.gutter - M.m), aboveCards = true)
        CardPager(shown.size, index, onIndex, "item") { i ->
            val f = shown[i]
            NearItemCard(f, f.id == pick, if (f.id == pick) line else null, { onOpen(items[i]) }, f.directionsUrl()?.let { url -> { open(url) } }, cantOpen[f.id])
        }
    }
}

/** What a web card whose page would not open says, in either layout, until a tap opens it. */
fun cantOpenLine(why: String) = "Can't open it: $why. Tap to try again."

/** What a looked-up card without a pin says on its spare line. */
fun noPinLine(why: String?): String? = when (why) {
    com.misura.core.agent.NO_PIN_SHARED -> "Not on the map: more than one place has this name nearby."
    com.misura.core.agent.NO_PIN_NONE -> "Not found on the map."
    else -> null
}

/**
 * A near-me app find's card (owner list item 7), text only and always the same height: title + PICK; "detail · distance · app" on one line;
 * a spare line (Misura's [line] on the pick, else why the venue has no pin, else empty); Open, and Directions only with a pin.
 * The buttons are the tap targets, not the card.
 */
@Composable
fun NearItemCard(i: ItemFact, isPick: Boolean, line: String?, onOpen: () -> Unit, onDirections: (() -> Unit)?, cantOpen: String? = null) = Column(
    Modifier.fillMaxWidth().background(M.surface, RoundedCornerShape(LocalRadii.current.card)).padding(M.p),
    verticalArrangement = Arrangement.spacedBy(M.p),
) {
    Column(Modifier.padding(horizontal = 6.u), verticalArrangement = Arrangement.spacedBy(3.u)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.u)) {
            Text(i.title, style = T.who, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
            // Same height with or without the tag (the title line sets it).
            if (isPick) PickTag()
        }
        // The distance is said once: a detail that already shows it keeps it.
        val meta = listOfNotNull(i.detail, i.distance?.takeIf { d -> i.detail?.contains(d) != true }, i.app).joinToString(" · ")
        Text(meta, style = T.src, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Row(horizontalArrangement = Arrangement.spacedBy(6.u)) {
            if (line != null) Box(Modifier.padding(top = 6.u).size(6.u).background(M.orange, CircleShape))
            Text(cantOpen?.let(::cantOpenLine) ?: line ?: noPinLine(i.noPin).orEmpty(), style = T.line, minLines = 2, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
    }
    // "Open →" + "Directions", each on one line (owner 26 Nov: "Open in app →" and "Directions" need ~313 dp, a card has ~260 at 1.0 font
    // scale, so one wrapped and doubled the row). Directions takes its own width and keeps its slot when there is no pin (an invisible,
    // untappable stand-in), so the cards stay the same height; Open takes the rest.
    Row(Modifier.height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(M.gap)) {
        MButton("Open", Kind.Forward, Modifier.weight(1f).fillMaxHeight(), onClick = onOpen)
        if (onDirections != null) MButton("Directions", Kind.Secondary, Modifier.fillMaxHeight(), onClick = onDirections)
        else Box(Modifier.alpha(0f).clearAndSetSemantics {}) { MButton("Directions", Kind.Secondary, enabled = false) {} }
    }
}

/**
 * Item card: photo slot ([photo]: the whole set has one), title, PICK + price, detail, the app it came from. The card is the tap target.
 * Every text slot keeps its height when empty, so cards in a set are the same height; a photo that doesn't load leaves its square empty.
 */
@Composable
fun ItemCard(i: ItemFact, isPick: Boolean, photo: Boolean = i.photo != null, cantOpen: String? = null, modifier: Modifier = Modifier, onOpen: () -> Unit) = Column(
    modifier.fillMaxWidth().background(M.surface, RoundedCornerShape(LocalRadii.current.card))
        .clickable(role = Role.Button, onClickLabel = "Open ${i.title}", onClick = onOpen).padding(M.p),
    verticalArrangement = Arrangement.spacedBy(M.p),
) {
    if (photo) Box(Modifier.fillMaxWidth().aspectRatio(1f).clip(RoundedCornerShape(LocalRadii.current.tile)).background(M.sunk).testTag(ITEM_PHOTO_TAG)) {
        itemPhoto(i.photo, 800)?.let { Image(it, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop) }
    }
    Column(Modifier.padding(horizontal = 6.u).padding(bottom = 6.u), verticalArrangement = Arrangement.spacedBy(3.u)) {
        Text(i.title, style = T.who, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Row(verticalAlignment = Alignment.Top, horizontalArrangement = Arrangement.spacedBy(6.u)) {
            if (isPick) PickTag()
            // Same vertical padding as PickTag, so the row is as tall with or without it. A long price (a web range) wraps beside PICK, never cut (Codex re-check, 14 Dec).
            Text(i.price ?: if (i.url != null && i.pkg == null) "No price shown" else "", style = T.src.copy(color = M.text),
                modifier = Modifier.weight(1f).padding(vertical = 1.u))
        }
        // A web page that would not open says so here; the card stays the tap target, and the next tap tries the page again.
        Text(cantOpen?.let(::cantOpenLine) ?: i.detail.orEmpty(), style = T.msg, minLines = 2, maxLines = 2, overflow = TextOverflow.Ellipsis)
        Text(itemSourceLine(i), style = T.src, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/** The card's last line: an app find names its app; a web find (page, no app) says its source and, when it was read fresh, "checked HH:mm". */
fun itemSourceLine(i: ItemFact, zone: java.time.ZoneId = java.time.ZoneId.systemDefault()): String =
    if (i.url == null || i.pkg != null) i.app.orEmpty()
    else listOfNotNull(i.source, i.checked?.let { "checked " + java.time.format.DateTimeFormatter.ofPattern("HH:mm").format(java.time.Instant.ofEpochMilli(it).atZone(zone)) }).joinToString(" · ")

/**
 * The item's JPEG off its file, read off the main thread and sampled down to about [px] wide; null while loading or when it can't be read.
 * ponytail: decoded per composition, no cache; fine for the few cards on screen, add a small LRU if swiping ever stutters.
 */
@Composable
fun itemPhoto(path: String?, px: Int): ImageBitmap? = produceState<ImageBitmap?>(null, path, px) {
    value = path?.let { p -> withContext(Dispatchers.IO) { runCatching { decodeSampled(File(p), px) }.getOrNull() } }
}.value

private fun decodeSampled(f: File, px: Int): ImageBitmap? {
    val bytes = StorageCipher.shared.decrypt(f.readBytes()) ?: return null
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }.also { BitmapFactory.decodeByteArray(bytes, 0, bytes.size, it) }
    var s = 1
    while (bounds.outWidth / (s * 2) >= px) s *= 2
    return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = s })?.asImageBitmap()
}
