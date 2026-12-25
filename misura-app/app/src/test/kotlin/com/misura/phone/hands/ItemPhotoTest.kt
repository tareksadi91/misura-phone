package com.misura.phone.hands

import com.misura.phone.hidden.UiNode
import io.kotest.matchers.shouldBe
import org.junit.Test

class ItemPhotoTest {
    private val w = 1080; private val h = 2400
    private fun b(l: Int, t: Int, r: Int, bt: Int) = intArrayOf(l, t, r, bt)
    private fun n(bounds: IntArray, text: String? = null, clickable: Boolean = false, desc: String? = null, cls: String? = null, vararg kids: UiNode) =
        UiNode(text, desc, null, bounds, clickable, false, kids.toList(), cls)
    private fun root(vararg kids: UiNode) = n(b(0, 0, w, h), kids = kids)
    private fun IntArray?.list() = this?.toList()

    /** The measured grid: photo leaf (a TextView) over a clickable block of title, rating and price; badge and video button sit on the photo. */
    private fun tile(l: Int, name: String, price: String) = n(b(l, 400, l + 480, 1100), kids = arrayOf(
        n(b(l + 20, 420, l + 460, 860), cls = "android.widget.TextView"),
        n(b(l + 20, 420, l + 120, 480), "-20%"),
        n(b(l + 380, 780, l + 460, 860), clickable = true),
        n(b(l, 880, l + 480, 1100), clickable = true, kids = arrayOf(n(b(l + 20, 890, l + 460, 950), name), n(b(l + 20, 960, l + 300, 1000), "4,5 stars"), n(b(l + 20, 1010, l + 300, 1060), price))),
    ))

    @Test fun gridTileAndItsPhotoNotTheNeighbour() {
        val left = tile(40, "Blue jacket", "12,99 €"); val right = tile(560, "Red boots", "40 €")
        val r = root(n(b(0, 380, w, 1120), kids = arrayOf(left, right)))
        val (t, p) = photoOf(r, b(60, 890, 500, 950), w, h)!!
        t.list() shouldBe left.bounds.list()
        p.list() shouldBe b(60, 420, 500, 860).list()
        photoOf(r, b(580, 890, 1020, 950), w, h)!!.second.list() shouldBe b(580, 420, 1020, 860).list()
    }

    /** Measured on a real web shopping list: an empty full-screen overlay comes first, a 3 px wrapper sits over the whole list, a tile is several clickable blocks. */
    @Test fun webListTileWithOverlayTinyWrapperAndManyClickableBlocks() {
        fun tile(top: Int, name: String, price: String) = n(b(24, top, 1056, top + 936), kids = arrayOf(
            n(b(15, top + 3, 456, top + 933), clickable = true, desc = "ref=sr_1_1?x", kids = arrayOf(n(b(27, top + 3, 444, top + 933), kids = arrayOf(n(b(51, top + 276, 420, top + 660), cls = "android.widget.TextView"))))),
            n(b(465, top + 27, 1035, top + 90), clickable = true, desc = name),
            n(b(465, top + 280, 1035, top + 360), clickable = true, desc = "4.1 out of 5 stars 10,049 ratings"),
            n(b(465, top + 380, 1035, top + 460), clickable = true, kids = arrayOf(n(b(465, top + 383, 678, top + 458), price))),
            n(b(468, top + 800, 1032, top + 900), clickable = true, desc = "Add to basket"),
        ))
        val list = n(b(12, 180, 1068, 2256), kids = arrayOf(tile(288, "Blue lamp, wireless", "12,99 €"), tile(1245, "Red lamp, wired", "40 €")))
        val r = root(n(b(0, 0, w, h)), n(b(0, 180, w, 183), kids = arrayOf(list)))
        val (t, p) = photoOf(r, b(465, 671, 678, 746), w, h)!!
        t.list() shouldBe b(24, 288, 1056, 1224).list()
        p.list() shouldBe b(51, 564, 420, 948).list()
        photoOf(r, b(465, 1272, 1035, 1335), w, h)!!.second.list() shouldBe b(51, 1521, 420, 1905).list()
    }

    /** Two things in a row, only the first has a picture node: the second must not borrow it. */
    @Test fun aNeighboursPictureIsNotBorrowed() {
        val a = n(b(20, 400, 520, 700), kids = arrayOf(n(b(40, 420, 300, 680), cls = "android.widget.TextView"), n(b(320, 430, 520, 500), clickable = true, desc = "Blue lamp")))
        val bb = n(b(600, 430, 1040, 500), kids = arrayOf(n(b(600, 430, 1040, 500), clickable = true, desc = "Red lamp")))
        val r = root(n(b(0, 380, w, 720), kids = arrayOf(a, bb)))
        photoOf(r, b(600, 430, 1040, 500), w, h)!!.second shouldBe null
        photoOf(r, b(320, 430, 520, 500), w, h)!!.second.list() shouldBe b(40, 420, 300, 680).list()
    }

    /** Picture above, title and price as separate clickable blocks: pointing at the price still finds the photo; a neighbour beside doesn't lend its own. */
    @Test fun pictureAboveSeparateTitleAndPrice() {
        val a = n(b(20, 400, 540, 860), kids = arrayOf(n(b(40, 420, 520, 700), cls = "android.widget.TextView"), n(b(40, 710, 520, 770), clickable = true, desc = "Blue lamp"), n(b(40, 780, 300, 840), clickable = true, desc = "12 €")))
        val bb = n(b(600, 710, 1040, 770), kids = arrayOf(n(b(600, 710, 1040, 770), clickable = true, desc = "Red lamp")))
        val r = root(n(b(0, 380, w, 880), kids = arrayOf(a, bb)))
        photoOf(r, b(40, 780, 300, 840), w, h)!!.second.list() shouldBe b(40, 420, 520, 700).list()
        photoOf(r, b(40, 710, 520, 770), w, h)!!.second.list() shouldBe b(40, 420, 520, 700).list()
        photoOf(r, b(600, 710, 1040, 770), w, h)!!.second shouldBe null
    }

    @Test fun aCardBelowWithoutAPictureDoesNotBorrowTheFirstCardsPhoto() {
        val first = n(b(20, 400, 540, 860), kids = arrayOf(n(b(40, 420, 520, 700), cls = "android.widget.TextView"), n(b(40, 710, 520, 770), clickable = true, desc = "Blue lamp"), n(b(40, 780, 300, 840), clickable = true, desc = "12 €")))
        val second = n(b(20, 1000, 540, 1200), kids = arrayOf(n(b(40, 1010, 520, 1070), clickable = true, desc = "Red lamp"), n(b(40, 1080, 300, 1140), clickable = true, desc = "30 €")))
        val r = root(n(b(0, 380, w, 1220), kids = arrayOf(first, second)))
        photoOf(r, b(40, 780, 300, 840), w, h)!!.second.list() shouldBe b(40, 420, 520, 700).list()
        photoOf(r, b(40, 710, 520, 770), w, h)!!.second.list() shouldBe b(40, 420, 520, 700).list()
        photoOf(r, b(40, 1010, 520, 1070), w, h)?.second shouldBe null
    }

    @Test fun aPhotoTouchingTheEdgeOfItsScrollingListIsCutOff() {
        fun tile(top: Int, name: String) = n(b(24, top, 1056, top + 700), kids = arrayOf(n(b(51, top + 20, 420, top + 404), cls = "android.widget.TextView"), n(b(465, top + 30, 1035, top + 110), clickable = true, desc = name)))
        val inside = n(b(12, 180, 1068, 2256), cls = "android.widget.ListView", kids = arrayOf(tile(300, "Blue lamp, wireless"), tile(1800, "Red lamp, wired")))
        val r = root(n(b(0, 180, w, 2256), kids = arrayOf(inside)))
        photoOf(r, b(465, 330, 1035, 410), w, h)!!.second.list() shouldBe b(51, 320, 420, 704).list()
        // The second photo runs on to the list's bottom edge: the list shows only part of it.
        val clipped = n(b(12, 180, 1068, 2256), cls = "android.widget.ListView", kids = arrayOf(tile(300, "Blue lamp, wireless"), n(b(24, 1800, 1056, 2256), kids = arrayOf(n(b(51, 1820, 420, 2256), cls = "android.widget.TextView"), n(b(465, 1830, 1035, 1910), clickable = true, desc = "Red lamp, wired")))))
        photoOf(root(n(b(0, 180, w, 2256), kids = arrayOf(clipped))), b(465, 1830, 1035, 1910), w, h)!!.second shouldBe null
    }

    @Test fun noPhotoNodeFallsBackToTheRectAboveTheWords() {
        val t = n(b(40, 400, 520, 1100), kids = arrayOf(n(b(40, 880, 520, 1100), clickable = true, kids = arrayOf(n(b(60, 890, 500, 950), "Boots")))))
        val other = n(b(560, 400, 1040, 1100), kids = arrayOf(n(b(560, 880, 1040, 1100), clickable = true, kids = arrayOf(n(b(580, 890, 1020, 950), "Hat")))))
        photoOf(root(n(b(0, 380, w, 1120), kids = arrayOf(t, other))), b(60, 890, 500, 950), w, h)!!.second.list() shouldBe b(40, 400, 520, 890).list()
    }

    @Test fun aPhotoClippedByTheSideEdgeAndNarrowerThanItsNeighbourIsCutOff() {
        // A horizontal row: full-size photos, the last one runs off the right edge and shows only part.
        fun thing(l: Int, r: Int, name: String) = n(b(l, 400, r, 1100), kids = arrayOf(n(b(l, 420, r, 860)), n(b(l, 880, r, 1100), clickable = true, kids = arrayOf(n(b(l + 20, 890, r - 20, 950), name)))))
        val r = root(n(b(0, 380, w, 1120), kids = arrayOf(thing(0, 600, "Cap"), thing(620, 1080, "Hat"))))
        photoOf(r, b(640, 890, 1060, 950), w, h)!!.second shouldBe null
        photoCutOff(r, b(640, 890, 1060, 950), w, h) shouldBe true
        photoCutOff(r, b(20, 890, 580, 950), w, h) shouldBe false   // the wide one touches the left edge but nothing is wider
    }

    @Test fun fullWidthPhotosTouchingBothEdgesAreNotCutOff() {
        fun thing(top: Int, name: String) = n(b(0, top, w, top + 700), kids = arrayOf(n(b(0, top, w, top + 440)), n(b(0, top + 460, w, top + 700), clickable = true, kids = arrayOf(n(b(20, top + 470, w - 20, top + 530), name)))))
        val r = root(n(b(0, 300, w, 1500), kids = arrayOf(thing(300, "Lamp"), thing(1000, "Chair"))))
        photoCutOff(r, b(20, 770, 1060, 830), w, h) shouldBe false
        photoOf(r, b(20, 770, 1060, 830), w, h)!!.second.list() shouldBe b(0, 300, w, 740).list()
        photoCutOff(r, b(20, 1470, 1060, 1530), w, h) shouldBe false
    }

    @Test fun aGridThatReachesTheEdgeIsNotCutOff() {
        val left = tile(0, "Cap", "9 €"); val right = tile(600, "Hat", "12 €")   // same widths, the right one ends exactly at the screen edge
        val r = root(n(b(0, 380, w, 1120), kids = arrayOf(left, right)))
        photoCutOff(r, b(620, 890, 1060, 950), w, h) shouldBe false
    }

    @Test fun aPhotoUnderTheTopBarIsCutOff() {
        val t = n(b(40, 100, 520, 700), kids = arrayOf(n(b(60, 120, 500, 460)), n(b(40, 480, 520, 700), clickable = true, kids = arrayOf(n(b(60, 490, 500, 550), "Hat")))))
        val r = root(n(b(0, 90, w, 710), kids = arrayOf(t, n(b(560, 100, 1040, 700), kids = arrayOf(n(b(560, 480, 1040, 700), clickable = true, kids = arrayOf(n(b(580, 490, 1020, 550), "Cap"))))))))
        photoCutOff(r, b(60, 490, 500, 550), w, h) shouldBe true
    }

    @Test fun listRowWithThePhotoBesideTheText() {
        fun row(top: Int, name: String) = n(b(0, top, w, top + 260), kids = arrayOf(n(b(24, top + 20, 264, top + 240)),
            n(b(288, top + 20, 1056, top + 240), clickable = true, kids = arrayOf(n(b(288, top + 30, 1000, top + 90), name), n(b(288, top + 100, 600, top + 150), "9 €")))))
        val r = root(n(b(0, 300, w, 900), kids = arrayOf(row(300, "Lamp"), row(580, "Chair"))))
        val (t, p) = photoOf(r, b(288, 330, 1000, 390), w, h)!!
        t.list() shouldBe b(0, 300, w, 560).list()
        p.list() shouldBe b(24, 320, 264, 540).list()
    }

    /** An episode list (phone, 24 Dec): cover beside title and host, words and buttons under both, and an empty button laid over the
     *  whole row (its touch layer). That layer is no second picture: the cards came out without covers. */
    @Test fun anEmptyLayerOverTheWholeRowIsNoPicture() {
        fun row(top: Int, name: String) = n(b(0, top, w, top + 633), kids = arrayOf(n(b(12, top, 1068, top + 630), clickable = true, kids = arrayOf(
            n(b(48, top + 24, 389, top + 216)),
            n(b(425, top + 24, 1032, top + 216), kids = arrayOf(n(b(425, top + 24, 1032, top + 156), name), n(b(425, top + 162, 800, top + 216), "A host"))),
            n(b(48, top + 240, 1032, top + 438), kids = arrayOf(n(b(48, top + 240, 1032, top + 348), "What the episode is about"), n(b(214, top + 360, 335, top + 414), "1h 22m"))),
            n(b(312, top + 462, 456, top + 606), clickable = true, desc = "More options, $name"),
            n(b(12, top, 1068, top + 630), cls = "android.widget.Button"),
        ))))
        val r = root(n(b(0, 700, w, 2000), kids = arrayOf(row(714, "Episode one"), row(1347, "Episode two"))))
        photoOf(r, b(425, 738, 1032, 870), w, h)!!.second.list() shouldBe b(48, 738, 389, 930).list()
        // Pointed at the whole row: its words lie beside and under the cover, not on it.
        photoOf(r, b(12, 714, 1068, 1344), w, h)!!.second.list() shouldBe b(48, 738, 389, 930).list()
        // Short words cover little of the layer; it still never wins over the cover by size (Codex).
        fun short(top: Int) = n(b(0, top, w, top + 633), kids = arrayOf(n(b(12, top, 1068, top + 630), clickable = true, kids = arrayOf(
            n(b(48, top + 24, 389, top + 216)), n(b(425, top + 24, 560, top + 80), "Ep"), n(b(48, top + 360, 150, top + 414), "9m"),
            n(b(12, top, 1068, top + 630), cls = "android.widget.Button")))))
        val s = root(n(b(0, 700, w, 2000), kids = arrayOf(short(714), short(1347))))
        photoOf(s, b(12, 714, 1068, 1344), w, h)!!.second.list() shouldBe b(48, 738, 389, 930).list()
    }

    /** A new-episodes feed (phone, 24 Dec): a 48 dp square cover (12% of the width) beside title and show. Still a picture; a labelled
     *  button the same size is not. */
    @Test fun aSmallSquareCoverIsAPicture() {
        fun row(top: Int, name: String) = n(b(0, top, w, top + 560), clickable = true, kids = arrayOf(
            n(b(42, top + 20, 168, top + 146)),
            n(b(201, top + 20, 1020, top + 80), name), n(b(201, top + 90, 600, top + 130), "A show"),
            n(b(42, top + 300, 320, top + 340), "Yesterday • 54min"),
            n(b(410, top + 380, 536, top + 506), clickable = true, desc = "More options for $name"),
        ))
        val r = root(n(b(0, 400, w, 2000), kids = arrayOf(row(500, "Episode one"), row(1060, "Episode two"))))
        photoOf(r, b(201, 520, 1020, 580), w, h)!!.second.list() shouldBe b(42, 520, 168, 646).list()
    }

    /**
     * A player bar floats over the list's bottom and the list runs on under it (phone, 24 Dec: an episode got the playing song's art).
     * A cover partly under something drawn after it, outside its own thing, is cut, so it is nudged into view, never cropped as is.
     */
    @Test fun aCoverUnderAFloatingBarIsCut() {
        fun row(top: Int, name: String) = n(b(0, top, w, top + 400), clickable = true, kids = arrayOf(
            n(b(42, top + 20, 168, top + 146)),
            n(b(201, top + 20, 1020, top + 80), name), n(b(201, top + 90, 600, top + 130), "A show"),
        ))
        val list = n(b(0, 200, w, 2300), cls = "androidx.recyclerview.widget.RecyclerView", kids = arrayOf(row(500, "Episode one"), row(1840, "Episode two")))
        val bar = n(b(20, 1900, 1060, 2080), clickable = true, kids = arrayOf(n(b(40, 1910, 170, 2060)), n(b(200, 1930, 800, 1980), "A song")))
        val r = root(list, bar)
        photoOf(r, b(201, 520, 1020, 580), w, h)!!.second.list() shouldBe b(42, 520, 168, 646).list()
        photoOf(r, b(201, 1860, 1020, 1920), w, h)!!.second shouldBe null
        photoCutOff(r, b(201, 1860, 1020, 1920), w, h) shouldBe true
        // The nudge moves it up clear of the bar's top (1900) with the margin, not only inside the list.
        val nudge = nudgeFor(r, b(201, 1860, 1020, 1920), w, h)!!
        (1986 + nudge.dy <= 1900 - h * 2 / 100) shouldBe true
    }

    /**
     * Phone, 25 Dec (bounds from the log): the last episode's cover runs off the screen's bottom, and the app's bottom tab bar lies on it,
     * reaching higher than the cover's top. Compared by centres (the cover's off-screen part pulls its centre down) the bar read as above
     * the cover, the band went negative and no nudge came: the model scrolled itself and recorded an old one again (3 of 4 runs).
     * A bar that reaches the screen's or list's bottom edge sits at the bottom.
     */
    @Test fun aBottomBarOverACoverRunningOffTheScreenStillMovesItUp() {
        val row = n(b(42, 2311, 1038, h), clickable = true, kids = arrayOf(
            n(b(42, 2311, 168, 2437)), n(b(201, 2320, 1020, 2370), "Episode three"),
        ))
        val list = n(b(0, 147, w, h), cls = "androidx.recyclerview.widget.RecyclerView", kids = arrayOf(row))
        val tab = n(b(0, 2272, 270, h), "Home", clickable = true)
        val r = root(list, tab)
        val at = b(201, 2320, 1020, 2370)
        photoCutOff(r, at, w, h) shouldBe true
        val nudge = nudgeFor(r, at, w, h)!!
        (2437 + nudge.dy <= 2272 - h * 2 / 100) shouldBe true
    }

    /** A "Play <title>" button inside an episode row: here it climbs to the row and its cover, the same tile as the title, so the scroll
     *  repair sees one thing. Where a button is a tile of its own, it has no picture and the repair leaves it out (`hasPicture`, Codex). */
    @Test fun aButtonInsideARowIsTheSameThingAsItsTitle() {
        val row = n(b(42, 1900, 1038, 2300), clickable = true, kids = arrayOf(
            n(b(42, 1900, 168, 2026)), n(b(201, 1910, 1020, 1960), "Episode three"),
            n(b(900, 2200, 1000, 2290), desc = "Play Episode three", clickable = true),
        ))
        val r = root(n(b(0, 147, w, h), cls = "androidx.recyclerview.widget.RecyclerView", kids = arrayOf(row)))
        hasPicture(r, b(201, 1910, 1020, 1960), w, h) shouldBe true
        oneThing(listOf(photoOf(r, b(201, 1910, 1020, 1960), w, h)!!.first, photoOf(r, b(900, 2200, 1000, 2290), w, h)!!.first))!!.toList() shouldBe b(42, 1900, 1038, 2300).toList()
    }

    @Test fun twoThingsWithNothingToTellThemApartHaveNoTile() {
        photoOf(root(n(b(0, 400, w, 700), kids = arrayOf(n(b(0, 400, w, 500), "a", true), n(b(0, 500, w, 600), "b", true)))), b(0, 400, w, 500), w, h)!!.first.list() shouldBe b(0, 400, w, 500).list()
        photoOf(root(), b(5000, 0, 5001, 1), w, h) shouldBe null
    }

    @Test fun titleAndPriceMustBeOnTheSameTile() {
        val left = tile(40, "Blue   Jacket", "12,99 €"); val right = tile(560, "Red boots", "40 €")
        val r = root(n(b(0, 380, w, 1120), kids = arrayOf(left, right)))
        val t = left.bounds
        onTile(r, t, "blue jacket") shouldBe true
        onTile(r, t, "12,99 €") shouldBe true
        onTile(r, t, "red boots") shouldBe false   // the neighbour's words
        onTile(r, t, "40 €") shouldBe false
        onTile(r, t, "  ") shouldBe false
    }

    @Test fun aPriceMatchesOnlyAsAWholeNumber() {
        val t = n(b(40, 400, 520, 1100), kids = arrayOf(n(b(60, 890, 500, 950), "Blue jacket"), n(b(60, 960, 500, 1010), "120,00 € incl. shipping")))
        val r = root(t)
        onTile(r, t.bounds, "120,00 €") shouldBe true
        onTile(r, t.bounds, "20,00 €") shouldBe false
        onTile(r, t.bounds, "120,0") shouldBe false
        onTile(r, t.bounds, "0,00 €") shouldBe false
    }

    /** Codex re-check, 14 Dec: the whole-amount rule read "3" + "149 €" in separate fields as one grouped number ("3 149 €"); title and price
     *  are separate fields (or lines) on a tile, and a number never groups across them. Within one field "1 299,99 €" is still one amount. */
    @Test fun aTitleEndingInANumberAndAPriceInTheirOwnFieldsBothMatch() {
        for ((title, price) in listOf("Nothing Ear 3" to "149 €", "iPhone 13" to "699 €", "Größe 42" to "149 €")) {
            val t = n(b(40, 400, 520, 1100), kids = arrayOf(n(b(60, 890, 500, 950), title), n(b(60, 960, 500, 1010), price)))
            onTile(root(t), t.bounds, title) shouldBe true
            priceOnTile(root(t), t.bounds, price) shouldBe price
            val lines = n(b(40, 400, 520, 1100), desc = "$title\n$price")   // one field, two lines
            priceOnTile(root(lines), lines.bounds, price) shouldBe price
        }
        val grouped = n(b(40, 400, 520, 1100), kids = arrayOf(n(b(60, 890, 500, 950), "Sofa"), n(b(60, 960, 500, 1010), "1 299,99 €")))
        priceOnTile(root(grouped), grouped.bounds, "299,99 €") shouldBe null
        priceOnTile(root(grouped), grouped.bounds, "1 299,99 €") shouldBe "1 299,99 €"
    }

    @Test fun aPriceWithTheOtherDecimalSeparatorIsTheShownPrice() {
        val t = n(b(40, 400, 520, 1100), kids = arrayOf(n(b(60, 890, 500, 950), "Nothing Ear (3)"), n(b(60, 960, 500, 1010), "153,00 € · 53,00 €")))
        val r = root(t)
        priceOnTile(r, t.bounds, "53.00 €") shouldBe "53,00 €"   // the model wrote a point; the card keeps the screen's comma
        priceOnTile(r, t.bounds, "53,00 €") shouldBe "53,00 €"
        priceOnTile(r, t.bounds, "3.00 €") shouldBe null         // still a whole amount only
        priceOnTile(r, t.bounds, "54.00 €") shouldBe null
    }

    /** Phone, 12 Dec: Vinted's listing page writes its price with a no-break space ("55,00\u00A0€"); the model writes a plain one. */
    @Test fun aNoBreakSpaceIsASpace() {
        val t = n(b(40, 400, 1040, 900), kids = arrayOf(n(b(60, 420, 1000, 480), "Bluetooth Kopfhörer"), n(b(60, 500, 400, 560), "55,00\u00A0€")))
        onTile(root(t), t.bounds, "55,00 €") shouldBe true
    }

    /** Kleinanzeigen results, 12 Dec (real tree): the photo node holds a small heart button, and the row's one label covers the whole row. */
    @Test fun aPhotoWithAButtonOnItUnderARowWideLabel() {
        fun row(top: Int, label: String) = n(b(0, top, w, top + 348), clickable = true, kids = arrayOf(
            n(b(0, top, w, top + 348), desc = label),
            n(b(21, top + 11, 441, top + 337), kids = arrayOf(
                n(b(326, top + 1, 452, top + 127), clickable = true, kids = arrayOf(n(b(336, top + 11, 441, top + 116), desc = "Zur Merkliste hinzufügen"), n(b(336, top + 11, 441, top + 116), cls = "android.widget.Button"))))),
        ))
        val r = root(n(b(0, 400, w, 2200), kids = arrayOf(row(1147, "Nothing Ear (3a).\nPreis 60 € VB."), row(1495, "Nothing Ear 3.\nPreis 94 € VB."))))
        val (t, p) = photoOf(r, b(0, 1495, w, 1843), w, h)!!
        t.list() shouldBe b(0, 1495, w, 1843).list()
        p.list() shouldBe b(21, 1506, 441, 1832).list()
    }

    /** Codex, 12 Dec: a wordless strip of small labelled products is no photo, and several labels added up are no tile-wide overlay. */
    @Test fun aStripOfLabelledProductsIsNoPhoto() {
        val strip = n(b(0, 400, w, 950), kids = Array(4) { i -> n(b(20 + i * 260, 500, 220 + i * 260, 700), desc = "Product $i", cls = "android.widget.ImageView") })
        val tile = n(b(0, 400, w, 1100), clickable = true, kids = arrayOf(strip, n(b(40, 1000, 600, 1060), "Blue lamp")))
        photoOf(root(n(b(0, 300, w, 2000), kids = arrayOf(tile))), b(40, 1000, 600, 1060), w, h)!!.second shouldBe null
    }

    /** Vinted results, 12 Dec (real tree): each tile is one node with one label and no parts; the photo is drawn on its top. */
    @Test fun aOneNodeTileGivesItsTopSquare() {
        fun tile(l: Int, t: Int, label: String) = n(b(l, t, l + 508, t + 965), kids = arrayOf(n(b(l, t, l + 508, t + 965), desc = label)))
        val r = root(n(b(0, 400, w, 2200), cls = "androidx.recyclerview.widget.RecyclerView", kids = arrayOf(
            tile(21, 501, "Bluetooth Kopfhörer, marke: Nothing, zustand: Neu, mit Etikett, 55.00 €, 58.45 €."),
            tile(551, 501, "Nothing buds a, marke: Nothing, zustand: Sehr gut, 50.00 €, 53.20 €."))))
        val (t, p) = photoOf(r, b(21, 501, 529, 1466), w, h)!!
        t.list() shouldBe b(21, 501, 529, 1466).list()
        p.list() shouldBe b(21, 501, 529, 1009).list()
        onTile(r, t, "Bluetooth Kopfhörer") shouldBe true
        onTile(r, t, "Nothing buds a") shouldBe false
    }

    /** A web list (clips at 180..2256) with one row: photo left, words right. [top] is the row's top, [ph] the photo's height. */
    private fun webRow(top: Int, ph: Int = 370): Pair<UiNode, IntArray> {
        val row = n(b(24, top, 1056, top + ph), kids = arrayOf(
            n(b(51, top, 420, top + ph), cls = "android.widget.TextView"),
            n(b(465, top + 20, 1035, top + 90), clickable = true, desc = "Blue lamp"),
            n(b(465, top + 110, 1035, top + 180), clickable = true, kids = arrayOf(n(b(465, top + 110, 700, top + 180), "12,99 €")))))
        val list = n(b(12, 180, 1068, 2256), cls = "android.webkit.WebView", kids = arrayOf(row))
        return root(list) to b(465, top + 20, 1035, top + 90)
    }

    @Test fun aPhotoCutAtTheBottomMovesUpIntoTheVisibleBand() {
        val (r, at) = webRow(2000)
        val nudge = nudgeFor(r, at, w, h)!!
        nudge.dy shouldBe -(2370 - (2256 - 48))   // photo bottom ends 48 px above the list's edge
        check(nudge.y1 in 180..2256 && nudge.y2 in 180..2256 && nudge.y2 - nudge.y1 == nudge.dy)
    }

    /** The swipe runs down the middle of the list's own width, not the screen's: a list in a left side pane is hit. */
    @Test fun theSwipeColumnIsTheMiddleOfTheListNotTheScreen() {
        val (r, at) = webRow(2000)
        nudgeFor(r, at, w, h)!!.x shouldBe (12 + 1068) / 2
        val row = n(b(24, 2000, 520, 2370), kids = arrayOf(
            n(b(30, 2000, 200, 2370), cls = "android.widget.TextView"),
            n(b(210, 2020, 510, 2090), clickable = true, desc = "Blue lamp")))
        val pane = n(b(12, 180, 540, 2256), cls = "android.webkit.WebView", kids = arrayOf(row))
        nudgeFor(root(pane), b(210, 2020, 510, 2090), w, h)!!.x shouldBe 276
    }

    @Test fun aPhotoUnderTheTopBarMovesDownAndAShortMoveIsStretchedPastATap() {
        val (r, at) = webRow(150)
        val nudge = nudgeFor(r, at, w, h)!!
        nudge.dy shouldBe 150                      // needs 78, stretched to 150
    }

    @Test fun aWholePhotoNeedsNoMoveAndOneThatCannotFitIsLeftAlone() {
        nudgeFor(webRow(800).first, webRow(800).second, w, h) shouldBe null
        nudgeFor(webRow(2000, 2200).first, webRow(2000, 2200).second, w, h) shouldBe null
    }

    /** Phone, 11 Dec (Kleinanzeigen): a listing's whole text is one label on a node beside, not inside, the photo's tile; every save was refused. The node the model points at is the thing, so its own words count. */
    @Test fun thePointedNodesOwnWordsCount() {
        val label = "Nothing Ear (3a) In-Ear Kopfhörer - Gelb.\nPreis 60 € VB.\nDirekt kaufen."
        val t = b(21, 790, 441, 905)
        val r = root(n(b(0, 779, 1133, 870), desc = label, kids = arrayOf(n(t, cls = "android.widget.ImageView"))))
        onTile(r, t, "Nothing Ear (3a) In-Ear Kopfhörer - Gelb") shouldBe false   // not inside the tile
        onTile(r, t, "Nothing Ear (3a) In-Ear Kopfhörer - Gelb", also = label) shouldBe true
        onTile(r, t, "60 €", also = label) shouldBe true
        onTile(r, t, "6 €", also = label) shouldBe false                       // still whole numbers only
        onTile(r, t, "Red boots", also = label) shouldBe false                 // still only what it shows
    }

    /** Codex review: the pointed element's words come from the screen the model saw. If the list moved meanwhile, they must not vouch for what is there now. */
    @Test fun aPointedNodesWordsCountOnlyIfTheFreshScreenStillShowsThem() {
        val at = b(0, 779, 1133, 870)
        stillShows(root(n(at, desc = "Blue lamp. Preis 12 €")), at, "Blue lamp. Preis 12 €") shouldBe true
        stillShows(root(n(at, desc = "Red lamp. Preis 30 €")), at, "Blue lamp. Preis 12 €") shouldBe false   // the list moved
        stillShows(root(n(b(0, 900, 1133, 990), desc = "Blue lamp. Preis 12 €")), at, "Blue lamp. Preis 12 €") shouldBe false
    }

    /**
     * Measured on the phone (25 Dec, an editorial episode playlist): title and show name sit in a plain text group inside the tappable row,
     * and two unlabelled icon buttons under the description are as big as a small cover. The row is the tile, its thumbnail the photo.
     */
    @Test fun titleInATextGroupInsideATappableRowTakesTheRowsPicture() {
        fun row(top: Int, title: String, coverTop: Int = top + 21) = n(b(11, top, 1069, top + 552), clickable = true, kids = arrayOf(
            n(b(43, coverTop, 342, top + 189)),
            n(b(374, top + 50, 1037, top + 160), kids = arrayOf(n(b(374, top + 50, 826, top + 108), title), n(b(374, top + 113, 644, top + 160), "Show name"))),
            n(b(43, top + 210, 1037, top + 383), kids = arrayOf(n(b(43, top + 210, 1037, top + 304), "What the episode is about"), n(b(43, top + 315, 153, top + 362), "25 Aug"))),
            n(b(43, top + 404, 1037, top + 531), kids = arrayOf(
                n(b(403, top + 404, 530, top + 531), clickable = true, desc = "Share"),
                n(b(530, top + 404, 657, top + 531), kids = arrayOf(n(b(530, top + 404, 657, top + 531), clickable = true))),
                n(b(657, top + 404, 784, top + 531), clickable = true, desc = "Add"),
                n(b(911, top + 404, 1037, top + 530), clickable = true),
            )),
            n(b(11, top, 1069, top + 552), cls = "android.widget.Button"),
        ))
        val first = row(500, "First episode"); val second = row(1055, "Second episode")
        val r = root(n(b(0, 300, w, 2100), kids = arrayOf(first, second)))
        val (t, p) = photoOf(r, b(374, 550, 826, 608), w, h)!!
        t.list() shouldBe first.bounds.list()
        p.list() shouldBe b(43, 521, 342, 689).list()
        photoOf(r, b(374, 1105, 826, 1163), w, h)!!.second.list() shouldBe b(43, 1076, 342, 1244).list()
        // Scrolled so only 100 px of the cover shows (Codex P2): the unlabelled buttons under the text never stand in for it.
        val clipped = row(500, "First episode", coverTop = 589)
        val p2 = photoOf(root(n(b(0, 300, w, 2100), kids = arrayOf(clipped))), b(374, 550, 826, 608), w, h)!!.second
        (p2.list() in listOf(b(530, 904, 657, 1031).list(), b(911, 904, 1037, 1030).list())) shouldBe false
        // Title, show name and description in one box (Codex re-check): same answer.
        val buttons = n(b(43, 904, 1037, 1031), kids = arrayOf(n(b(530, 904, 657, 1031), kids = arrayOf(n(b(530, 904, 657, 1031), clickable = true, kids = arrayOf(n(b(562, 936, 625, 999), desc = "Download"), n(b(530, 904, 657, 1031)))))), n(b(911, 904, 1037, 1030), clickable = true)))
        val grouped = n(b(11, 500, 1069, 1052), clickable = true, kids = arrayOf(
            n(b(43, 589, 342, 689)),
            n(b(43, 550, 1037, 883), kids = arrayOf(n(b(374, 550, 826, 608), "First episode"), n(b(374, 613, 644, 660), "Show name"), n(b(43, 710, 1037, 883), "What the episode is about"))),
            buttons,
        ))
        val p3 = photoOf(root(n(b(0, 300, w, 2100), kids = arrayOf(grouped))), b(374, 550, 826, 608), w, h)!!.second
        (p3.list() in listOf(b(530, 904, 657, 1031).list(), b(911, 904, 1037, 1030).list())) shouldBe false
    }

    /** The other side (Astra): a plain card beside clickable neighbours, all in a clickable outer wrapper. The neighbours stop the climb, so the wrapper and their pictures stay out. */
    @Test fun clickableNeighboursStopTheClimbBeforeAnOuterWrapper() {
        val mine = n(b(40, 500, 1040, 800), kids = arrayOf(
            n(b(60, 520, 360, 780)),
            n(b(400, 540, 1000, 660), kids = arrayOf(n(b(400, 540, 900, 600), "My thing"), n(b(400, 610, 700, 660), "Its maker"))),
        ))
        fun neighbour(top: Int, name: String) = n(b(40, top, 1040, top + 300), clickable = true, kids = arrayOf(n(b(60, top + 20, 700, top + 280)), n(b(720, top + 40, 1000, top + 100), name)))
        val list = n(b(0, 480, w, 1500), kids = arrayOf(mine, neighbour(820, "Neighbour one"), neighbour(1140, "Neighbour two")))
        val r = root(n(b(0, 400, w, 1600), clickable = true, desc = "Whole section", kids = arrayOf(list)))
        val (t, p) = photoOf(r, b(400, 540, 900, 600), w, h)!!
        (t.list() == r.children[0].bounds.list()) shouldBe false
        p.list() shouldBe b(60, 520, 360, 780).list()
    }

    /** A tappable article card: headline and byline in a text group, the lead image right under them (Codex P2): still its photo. */
    @Test fun leadImageUnderAGroupedHeadlineInATappableCard() {
        val card = n(b(20, 400, 1060, 1300), clickable = true, kids = arrayOf(
            n(b(40, 420, 1040, 560), kids = arrayOf(n(b(40, 420, 1000, 500), "A headline"), n(b(40, 510, 400, 560), "By a writer"))),
            n(b(40, 580, 1040, 1160)),
            n(b(40, 1180, 1040, 1280), "Two lines of summary"),
        ))
        val (t, p) = photoOf(root(n(b(0, 300, w, 2100), kids = arrayOf(card))), b(40, 420, 1000, 500), w, h)!!
        t.list() shouldBe card.bounds.list()
        p.list() shouldBe b(40, 580, 1040, 1160).list()
    }

    /** Codex's last two (re-check 3): a toolbar of directly clickable buttons is no cover, and a thumbnail that opens a gallery still is. */
    @Test fun toolbarIsNoCoverAndATappableThumbnailStillIs() {
        val toolbarRow = n(b(11, 500, 1069, 1052), clickable = true, kids = arrayOf(
            n(b(43, 521, 342, 689)),
            n(b(374, 550, 1037, 660), kids = arrayOf(n(b(374, 550, 826, 608), "First episode"), n(b(374, 613, 644, 660), "Show name"))),
            n(b(43, 904, 1037, 1031), kids = arrayOf(n(b(403, 904, 530, 1031), clickable = true), n(b(911, 904, 1037, 1030), clickable = true))),
        ))
        photoOf(root(n(b(0, 300, w, 2100), kids = arrayOf(toolbarRow))), b(374, 550, 826, 608), w, h)!!.second.list() shouldBe b(43, 521, 342, 689).list()
        val shopRow = n(b(11, 500, 1069, 820), clickable = true, kids = arrayOf(
            n(b(30, 520, 288, 800), clickable = true),
            n(b(320, 540, 1037, 700), kids = arrayOf(n(b(320, 540, 900, 600), "Blue jacket"), n(b(320, 620, 500, 680), "12,99 €"))),
        ))
        photoOf(root(n(b(0, 300, w, 2100), kids = arrayOf(shopRow))), b(320, 540, 900, 600), w, h)!!.second.list() shouldBe b(30, 520, 288, 800).list()
    }

    /** The followed-shows feed (phone, 25 Dec): a small cover beside a grouped title in a tappable row was found before; it still is. */
    @Test fun aSmallCoverBesideAGroupedTitleIsStillFound() {
        val row = n(b(11, 500, 1069, 800), clickable = true, kids = arrayOf(
            n(b(43, 520, 187, 664)),
            n(b(220, 530, 1037, 640), kids = arrayOf(n(b(220, 530, 900, 588), "An episode"), n(b(220, 593, 600, 640), "A show"))),
            n(b(911, 680, 1037, 790), clickable = true, desc = "Play"),
        ))
        photoOf(root(n(b(0, 300, w, 2100), kids = arrayOf(row))), b(220, 530, 900, 588), w, h)!!.second.list() shouldBe b(43, 520, 187, 664).list()
    }
}
