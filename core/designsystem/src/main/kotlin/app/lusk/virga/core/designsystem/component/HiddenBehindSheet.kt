package app.lusk.virga.core.designsystem.component

import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.semantics.semantics

/**
 * Hides the content behind an open [VirgaBottomSheet] from TalkBack so swipe navigation stays
 * inside the sheet. [VirgaBottomSheet] draws in the same window, so without this the screen
 * under the scrim is still reachable. Apply it to the screen content (not to the sheet) and
 * pass whether a sheet is currently shown.
 */
@OptIn(ExperimentalComposeUiApi::class)
fun Modifier.hiddenBehindSheet(sheetOpen: Boolean): Modifier =
    if (sheetOpen) semantics { hideFromAccessibility() } else this
