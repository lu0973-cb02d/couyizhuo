package com.kc.board.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

data class KBoardPalette(
    val background: Color,
    val surface: Color,
    val panel: Color,
    val ink: Color,
    val mutedInk: Color,
    val amber: Color,
    val jade: Color,
    val error: Color,
    val onAccent: Color,
    val divider: Color,
)

/**
 * How a theme shapes things beyond colour: corner radius, whether headings use the serif face, a hairline
 * border on cards, and the "raised" look (a solid drop under cards and buttons) of the playful theme.
 */
data class KBoardLook(
    val radius: Dp,
    val serifHeadings: Boolean,
    val cardBorder: Boolean,
    val raised: Boolean,
    val softShadow: Boolean,
)

enum class BoardTheme(
    val title: String,
    val mood: String,
    val colors: KBoardPalette,
    val dark: Boolean,
    val look: KBoardLook,
) {
    INK(
        "墨玉", "精致",
        KBoardPalette(
            Color(0xFF102824),
            Color(0xFF193730),
            Color(0xFF24443A),
            Color(0xFFF2F0E6),
            Color(0xFFB5C4B6),
            Color(0xFFE7BD75),
            Color(0xFFA2D6B8),
            Color(0xFFFFA493),
            Color(0xFF25291E),
            Color(0xFF38544A),
        ),
        true,
        KBoardLook(18.dp, serifHeadings = true, cardBorder = true, raised = false, softShadow = false),
    ),
    PAPER(
        "宣纸", "雅致",
        KBoardPalette(
            Color(0xFFF3ECDD),
            Color(0xFFFBF7EE),
            Color(0xFFECE1CC),
            Color(0xFF2B261E),
            Color(0xFF655B4B),
            Color(0xFFA8322A),
            Color(0xFF3F5E4A),
            Color(0xFF8E2A20),
            Color(0xFFFFF8EE),
            Color(0xFFD9CDB6),
        ),
        false,
        KBoardLook(12.dp, serifHeadings = true, cardBorder = true, raised = false, softShadow = false),
    ),
    BRIGHT(
        "晴空", "清爽",
        KBoardPalette(
            Color(0xFFF4F7F6),
            Color(0xFFFFFFFF),
            Color(0xFFE6F0EB),
            Color(0xFF15201C),
            Color(0xFF56645E),
            Color(0xFF1F7A5C),
            Color(0xFFB4610F),
            Color(0xFFB3261E),
            Color(0xFFFFFFFF),
            Color(0xFFDCE4E0),
        ),
        false,
        KBoardLook(18.dp, serifHeadings = false, cardBorder = false, raised = false, softShadow = true),
    ),
    GAME(
        "游园", "游戏感",
        KBoardPalette(
            Color(0xFF1C1548),
            Color(0xFF2B2170),
            Color(0xFF3D3192),
            Color(0xFFFFFFFF),
            Color(0xFFD3CCF7),
            Color(0xFFFFC83D),
            Color(0xFFFF7E9C),
            Color(0xFFFF8A80),
            Color(0xFF2A1B00),
            Color(0xFF473C99),
        ),
        true,
        KBoardLook(22.dp, serifHeadings = false, cardBorder = false, raised = true, softShadow = false),
    );

    companion object {
        /** Reads a stored theme name; the retired 雾蓝 and 松绿 map to their nearest successors. */
        fun fromStored(name: String?): BoardTheme = when (name) {
            "MIST" -> BRIGHT
            "PINE" -> INK
            else -> entries.firstOrNull { it.name == name } ?: INK
        }
    }
}

private val LocalPalette = staticCompositionLocalOf { BoardTheme.INK.colors }
private val LocalLook = staticCompositionLocalOf { BoardTheme.INK.look }
internal val LocalMotion = staticCompositionLocalOf { true }
val KBoardColors: KBoardPalette
    @Composable get() = LocalPalette.current
val KBoardShapes: KBoardLook
    @Composable get() = LocalLook.current

@Composable
fun KBoardTheme(theme: BoardTheme = BoardTheme.INK, content: @Composable () -> Unit) {
    val p = theme.colors
    val base = if (theme.dark) darkColorScheme() else lightColorScheme()
    val scheme =
        base.copy(
            primary = p.amber,
            onPrimary = p.onAccent,
            secondary = p.jade,
            onSecondary = p.onAccent,
            background = p.background,
            onBackground = p.ink,
            surface = p.surface,
            onSurface = p.ink,
            surfaceVariant = p.panel,
            onSurfaceVariant = p.mutedInk,
            surfaceContainer = p.surface,
            surfaceContainerHigh = p.panel,
            outline = p.mutedInk,
            outlineVariant = p.divider,
            error = p.error,
            // Material's own defaults for these are purple; every control should speak the theme instead.
            primaryContainer = p.panel,
            onPrimaryContainer = p.ink,
            secondaryContainer = p.panel,
            onSecondaryContainer = p.ink,
            tertiary = p.jade,
            onTertiary = p.onAccent,
            surfaceContainerLowest = p.background,
            surfaceContainerLow = p.surface,
            surfaceContainerHighest = p.panel,
            surfaceTint = p.amber,
        )
    MaterialTheme(colorScheme = scheme) {
        CompositionLocalProvider(LocalPalette provides p, LocalLook provides theme.look, LocalContentColor provides p.ink, content = content)
    }
}
