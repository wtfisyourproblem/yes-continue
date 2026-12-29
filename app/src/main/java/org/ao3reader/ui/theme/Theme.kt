package org.ao3reader.ui.theme

import androidx.compose.foundation.IndicationNodeFactory
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LocalRippleConfiguration
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.node.DelegatableNode
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.ao3reader.core.model.ReaderBackground
import org.ao3reader.ui.common.color

val Wine = Color(0xFF7A1734)
val Paper = Color(0xFFFFFFFF)
val Ink = Color(0xFF121212)

private val LightColors = lightColorScheme(
    primary = Wine,
    onPrimary = Color.White,
    primaryContainer = Color(0xFFF6EBEE),
    onPrimaryContainer = Color(0xFF4A0F20),
    secondary = Color(0xFF414141),
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFF2F2F2),
    onSecondaryContainer = Color(0xFF1A1A1A),
    tertiary = Color(0xFF5C4A4F),
    background = Paper,
    onBackground = Ink,
    surface = Paper,
    onSurface = Ink,
    surfaceVariant = Color(0xFFF5F5F5),
    onSurfaceVariant = Color(0xFF6A6A6A),
    outline = Color(0xFFD6D6D6),
    outlineVariant = Color(0xFFECECEC),
    error = Color(0xFFA11B33),
    onError = Color.White,
    errorContainer = Color(0xFFF7E9EC),
    onErrorContainer = Color(0xFF5A0E1C),
)

private val AppFontFamily = FontFamily.Serif

private val AppTypography = Typography(
    headlineLarge = TextStyle(fontFamily = AppFontFamily, fontWeight = FontWeight.SemiBold, fontSize = 26.sp, lineHeight = 34.sp),
    headlineMedium = TextStyle(fontFamily = AppFontFamily, fontWeight = FontWeight.SemiBold, fontSize = 22.sp, lineHeight = 30.sp),
    headlineSmall = TextStyle(fontFamily = AppFontFamily, fontWeight = FontWeight.SemiBold, fontSize = 19.sp, lineHeight = 26.sp),
    titleLarge = TextStyle(fontFamily = AppFontFamily, fontWeight = FontWeight.Medium, fontSize = 19.sp, lineHeight = 26.sp),
    titleMedium = TextStyle(fontFamily = AppFontFamily, fontWeight = FontWeight.Medium, fontSize = 16.sp, lineHeight = 23.sp),
    titleSmall = TextStyle(fontFamily = AppFontFamily, fontWeight = FontWeight.SemiBold, fontSize = 14.sp, lineHeight = 20.sp),
    bodyLarge = TextStyle(fontFamily = AppFontFamily, fontSize = 16.sp, lineHeight = 26.sp),
    bodyMedium = TextStyle(fontFamily = AppFontFamily, fontSize = 14.sp, lineHeight = 22.sp),
    bodySmall = TextStyle(fontFamily = AppFontFamily, fontSize = 12.5.sp, lineHeight = 19.sp),
    labelLarge = TextStyle(fontFamily = AppFontFamily, fontWeight = FontWeight.Medium, fontSize = 14.sp, lineHeight = 20.sp),
    labelMedium = TextStyle(fontFamily = AppFontFamily, fontWeight = FontWeight.Medium, fontSize = 12.sp, lineHeight = 17.sp),
    labelSmall = TextStyle(fontFamily = AppFontFamily, fontWeight = FontWeight.Medium, fontSize = 11.sp, lineHeight = 16.sp),
)

private val AppShapes = Shapes(
    extraSmall = RoundedCornerShape(4.dp),
    small = RoundedCornerShape(6.dp),
    medium = RoundedCornerShape(8.dp),
    large = RoundedCornerShape(10.dp),
    extraLarge = RoundedCornerShape(14.dp),
)

private object NoIndication : IndicationNodeFactory {
    override fun create(interactionSource: InteractionSource): DelegatableNode =
        object : Modifier.Node() {}

    override fun equals(other: Any?): Boolean = other === this

    override fun hashCode(): Int = System.identityHashCode(this)
}

@Composable
private fun StaticMaterialTheme(
    colorScheme: ColorScheme,
    content: @Composable () -> Unit,
) {
    MaterialTheme(
        colorScheme = colorScheme,
        typography = AppTypography,
        shapes = AppShapes,
    ) {
        CompositionLocalProvider(
            LocalRippleConfiguration provides null,
            LocalIndication provides NoIndication,
            content = content,
        )
    }
}

@Composable
fun Ao3ReaderTheme(
    background: ReaderBackground = ReaderBackground.IVORY,
    content: @Composable () -> Unit,
) {
    val tone = background.color()
    val colors = remember(background) {
        LightColors.copy(
            background = tone,
            surface = tone,
            outlineVariant = mix(tone, Ink, 0.10f),
            outline = mix(tone, Ink, 0.20f),
        )
    }
    StaticMaterialTheme(colors, content)
}

/** 把纸面朝墨色压暗一档，得到同一色相、对比更稳的分隔色。 */
private fun mix(tone: Color, target: Color, amount: Float): Color = Color(
    red = tone.red * (1 - amount) + target.red * amount,
    green = tone.green * (1 - amount) + target.green * amount,
    blue = tone.blue * (1 - amount) + target.blue * amount,
)
