package app.lusk.virga.feature.sync

import androidx.compose.ui.graphics.Color
import app.lusk.virga.core.designsystem.theme.VirgaBlue
import app.lusk.virga.core.designsystem.theme.VirgaBlueDark
import app.lusk.virga.core.designsystem.theme.VirgaDarkColorScheme
import app.lusk.virga.core.designsystem.theme.VirgaDarkSemanticColors
import app.lusk.virga.core.designsystem.theme.VirgaGradients
import app.lusk.virga.core.designsystem.theme.VirgaLightColorScheme
import app.lusk.virga.core.designsystem.theme.VirgaLightSemanticColors
import app.lusk.virga.core.designsystem.theme.VirgaSemanticColors
import com.google.common.truth.Truth.assertWithMessage
import kotlin.math.pow
import org.junit.jupiter.api.Test

/**
 * WCAG 2.1 contrast guard for the light and dark palettes: text needs 4.5:1, icons and large
 * text need 3:1. Fails if a color change drops a pair below its target.
 */
class ColorContrastTest {

    private fun channel(c: Float): Double {
        val v = c.toDouble()
        return if (v <= 0.03928) v / 12.92 else ((v + 0.055) / 1.055).pow(2.4)
    }

    private fun luminance(c: Color): Double =
        0.2126 * channel(c.red) + 0.7152 * channel(c.green) + 0.0722 * channel(c.blue)

    private fun ratio(a: Color, b: Color): Double {
        val (hi, lo) = listOf(luminance(a), luminance(b)).sortedDescending()
        return (hi + 0.05) / (lo + 0.05)
    }

    private fun check(name: String, fg: Color, bg: Color, min: Double) {
        assertWithMessage("$name contrast %.2f:1 (need $min:1)".format(ratio(fg, bg)))
            .that(ratio(fg, bg)).isAtLeast(min)
    }

    private fun checkSemantic(prefix: String, s: VirgaSemanticColors) {
        check("$prefix onSuccess/success", s.onSuccess, s.success, TEXT)
        check("$prefix onWarning/warning", s.onWarning, s.warning, TEXT)
        check("$prefix onRunning/running", s.onRunning, s.running, TEXT)
        check("$prefix onInfo/info", s.onInfo, s.info, TEXT)
        check("$prefix onSuccessContainer", s.onSuccessContainer, s.successContainer, TEXT)
        check("$prefix onWarningContainer", s.onWarningContainer, s.warningContainer, TEXT)
        check("$prefix onRunningContainer", s.onRunningContainer, s.runningContainer, TEXT)
        check("$prefix onInfoContainer", s.onInfoContainer, s.infoContainer, TEXT)
    }

    @Test
    fun lightSemanticPairsMeetAa() = checkSemantic("light", VirgaLightSemanticColors)

    @Test
    fun darkSemanticPairsMeetAa() = checkSemantic("dark", VirgaDarkSemanticColors)

    @Test
    fun lightStatusColorsReadOnCardsAndScreens() {
        val scheme = VirgaLightColorScheme
        val s = VirgaLightSemanticColors
        for ((bgName, bg) in listOf(
            "surface" to scheme.surface,
            "card" to scheme.surfaceContainerLow,
            "white" to Color.White,
        )) {
            check("light running on $bgName", s.running, bg, TEXT)
            check("light warning on $bgName", s.warning, bg, TEXT)
            check("light secondary on $bgName", scheme.secondary, bg, TEXT)
            check("light success icon on $bgName", s.success, bg, GRAPHIC)
        }
    }

    @Test
    fun darkStatusColorsReadOnCardsAndScreens() {
        val scheme = VirgaDarkColorScheme
        val s = VirgaDarkSemanticColors
        for ((bgName, bg) in listOf("surface" to scheme.surface, "card" to scheme.surfaceContainerLow)) {
            check("dark running on $bgName", s.running, bg, TEXT)
            check("dark warning on $bgName", s.warning, bg, TEXT)
            check("dark success on $bgName", s.success, bg, TEXT)
            check("dark secondary on $bgName", scheme.secondary, bg, TEXT)
        }
    }

    @Test
    fun schemeOnColorsMeetAa() {
        for ((name, scheme) in listOf("light" to VirgaLightColorScheme, "dark" to VirgaDarkColorScheme)) {
            check("$name onPrimary", scheme.onPrimary, scheme.primary, TEXT)
            check("$name onSecondary", scheme.onSecondary, scheme.secondary, TEXT)
            check("$name onSurface", scheme.onSurface, scheme.surface, TEXT)
            check("$name onSurfaceVariant", scheme.onSurfaceVariant, scheme.surfaceVariant, TEXT)
        }
    }

    @Test
    fun heroContentIsReadableOnTheBlueEndOfTheGradient() {
        check("hero content on blue", VirgaGradients.onHero, VirgaBlue, TEXT)
        check("hero content on dark navy", VirgaGradients.onHero, VirgaBlueDark, TEXT)
    }

    private companion object {
        const val TEXT = 4.5
        const val GRAPHIC = 3.0
    }
}
