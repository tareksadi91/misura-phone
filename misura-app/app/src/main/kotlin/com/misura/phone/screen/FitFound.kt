package com.misura.phone.screen

/** How a found screen (places, items) splits its height, in dp: the map's and the photos' share, and how visible each still is. */
data class Fit(val map: Float, val mapAlpha: Float, val photo: Float, val photoAlpha: Float)

/**
 * Space is given back in one order, whatever made the screen smaller (a card docked under it, the keyboard, a small phone,
 * large text): first the map narrows, fading out between [mapMin] and half of it; then every card's photo shrinks together,
 * fading out between [photoMin] and half of it. Heights shrink continuously (no jump at a threshold) and nothing leaves
 * composition. Cards never change size otherwise (owner, 11 Dec). [cards] = the carousel's height with full photos.
 */
fun fitFound(available: Float, cards: Float, photoFull: Float, hasMap: Boolean, gap: Float = 9f, mapMin: Float = 120f, photoMin: Float = 60f): Fit {
    fun fade(h: Float, min: Float) = ((h - min / 2) / (min / 2)).coerceIn(0f, 1f)
    val map = if (hasMap) (available - cards - gap).coerceAtLeast(0f) else 0f
    val photo = (photoFull - (cards - available).coerceAtLeast(0f)).coerceIn(0f, photoFull)
    return Fit(map, if (hasMap) fade(map, mapMin) else 0f, photo, fade(photo, photoMin))
}
