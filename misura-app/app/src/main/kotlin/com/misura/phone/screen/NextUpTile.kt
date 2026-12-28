package com.misura.phone.screen

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import com.misura.core.nextup.NextUp

/** The same tile every widget uses ([Tile]), filled from the next-up event (spec 8 Dec): its label, the opening app's mark on the right. */
fun NextUp.toTile(mark: (@Composable () -> Unit)?) = TileFace(
    top = TileFace.Top.Event(label, mark), title = title, middle = facts?.let { TileFace.Middle.Facts(it) },
    line = detail, progress = progress, end = TileFace.End.Button(action),
)

/** The next-up tile: the shared [Tile]. Only the button taps; the tile itself is not clickable. */
@Composable
fun NextUpTile(n: NextUp, mark: (@Composable () -> Unit)?, onOpen: () -> Unit, modifier: Modifier = Modifier) = Tile(n.toTile(mark), onOpen, modifier)
