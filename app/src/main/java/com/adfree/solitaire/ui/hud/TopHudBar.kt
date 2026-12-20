package com.adfree.solitaire.ui.hud

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.adfree.solitaire.data.TableTheme
import com.adfree.solitaire.ui.components.SolitaireLogo
import com.adfree.solitaire.ui.theme.SolitaireColors
import com.adfree.solitaire.ui.theme.tablePalette
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

private const val SECONDS_PER_MINUTE = 60L
private const val SCORE_DATE_PATTERN = "MMM d, yyyy"
private const val LEGACY_SCORE_DATE_FALLBACK = "Previous Best"
private val ScoreDateFormatter: DateTimeFormatter = DateTimeFormatter.ofPattern(SCORE_DATE_PATTERN, Locale.US)

private val HudLogoSize = 28.dp
private val IconButtonSize = 36.dp
private val IconButtonGlyphSize = 19.dp
private val BorderWidth = 1.dp

/** Formats elapsed seconds as `m:ss`. */
fun formatTime(sec: Long): String =
    String.format(Locale.US, "%d:%02d", sec / SECONDS_PER_MINUTE, sec % SECONDS_PER_MINUTE)

/** Formats a leaderboard timestamp in milliseconds, falling back for legacy migrated records. */
fun formatScoreDate(millis: Long, zoneId: ZoneId = ZoneId.systemDefault()): String {
    if (millis <= 0L) return LEGACY_SCORE_DATE_FALLBACK
    return ScoreDateFormatter.format(Instant.ofEpochMilli(millis).atZone(zoneId))
}

/**
 * Top HUD status bar displaying the emblem, live score/moves/time pill, and utility actions.
 */
@Composable
fun TopHudBar(
    score: Int,
    moves: Int,
    elapsed: Long,
    dark: Boolean,
    tableTheme: TableTheme = TableTheme.CLASSIC_GREEN,
    zenMode: Boolean = false,
    isDailyChallenge: Boolean = false,
    onShowScores: () -> Unit,
    onShowHelp: () -> Unit,
    onShowSettings: () -> Unit,
) {
    val palette = tablePalette(tableTheme)
    val pillBg = if (dark) palette.hudPillDark else palette.hudPillLight
    val pillBorder = SolitaireColors.HudPillBorder

    Row(
        Modifier
            .fillMaxWidth()
            .statusBarsPadding()
            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))
            .padding(horizontal = 8.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(
            Modifier
                .weight(1f, fill = false)
                .padding(end = 6.dp)
                .clip(CircleShape)
                .background(pillBg)
                .border(BorderWidth, pillBorder, CircleShape)
                .clickable(onClick = onShowScores)
                .padding(start = 8.dp, end = if (zenMode && !isDailyChallenge) 8.dp else 12.dp, top = 5.dp, bottom = 5.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            SolitaireLogo(size = HudLogoSize)
            if (isDailyChallenge) {
                Text(
                    text = "DAILY",
                    color = SolitaireColors.HighlightGold,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.ExtraBold,
                    maxLines = 1,
                    softWrap = false,
                )
            }
            if (!zenMode) {
                HudMetric("SCORE", score.toString())
                HudMetric("MOVES", moves.toString())
                HudMetric("TIME", formatTime(elapsed))
            }
        }

        Row(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            TopCustomIconButton(
                contentDescription = "Leaderboard & Stats",
                bg = pillBg,
                border = pillBorder,
                onClick = onShowScores,
            ) {
                LeaderboardPodiumIcon(
                    tint = SolitaireColors.HighlightGold,
                    modifier = Modifier.size(IconButtonGlyphSize),
                )
            }
            TopIconButton(
                icon = Icons.Default.Info,
                contentDescription = "How to Play",
                tint = SolitaireColors.HudHelpIconTint,
                bg = pillBg,
                border = pillBorder,
                onClick = onShowHelp,
            )
            TopIconButton(
                icon = Icons.Default.Settings,
                contentDescription = "Settings",
                tint = Color.White,
                bg = pillBg,
                border = pillBorder,
                onClick = onShowSettings,
            )
        }
    }
}

/** Compact label/value pair inside the top HUD pill. */
@Composable
fun HudMetric(label: String, value: String) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Text(
            text = label,
            color = SolitaireColors.HudLabelText,
            fontSize = 9.sp,
            fontWeight = FontWeight.Bold,
            lineHeight = 10.sp,
            maxLines = 1,
            softWrap = false,
        )
        Text(
            text = value,
            color = Color.White,
            fontSize = 13.sp,
            fontWeight = FontWeight.Bold,
            lineHeight = 15.sp,
            maxLines = 1,
            softWrap = false,
        )
    }
}

/** Circular icon button matching the top HUD pill chrome. */
@Composable
fun TopIconButton(
    icon: ImageVector,
    contentDescription: String,
    tint: Color,
    bg: Color,
    border: Color,
    onClick: () -> Unit,
) {
    TopCustomIconButton(
        contentDescription = contentDescription,
        bg = bg,
        border = border,
        onClick = onClick,
    ) {
        Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(IconButtonGlyphSize))
    }
}

/** Circular HUD button hosting a custom vector/canvas glyph. */
@Composable
private fun TopCustomIconButton(
    contentDescription: String,
    bg: Color,
    border: Color,
    onClick: () -> Unit,
    content: @Composable () -> Unit,
) {
    Box(
        Modifier
            .size(IconButtonSize)
            .clip(CircleShape)
            .background(bg)
            .border(BorderWidth, border, CircleShape)
            .semantics { this.contentDescription = contentDescription }
            .clickable(role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        content()
    }
}

/** Three-step podium icon representing the Leaderboard. */
@Composable
private fun LeaderboardPodiumIcon(tint: Color, modifier: Modifier = Modifier) {
    Canvas(modifier) {
        val w = size.width
        val h = size.height
        val gap = w * 0.08f
        val barW = (w - gap * 2f) / 3f
        val corner = CornerRadius(w * 0.07f, w * 0.07f)
        val bottom = h * 0.90f

        // 2nd place (left)
        val h2 = h * 0.48f
        drawRoundRect(
            color = tint,
            topLeft = Offset(0f, bottom - h2),
            size = Size(barW, h2),
            cornerRadius = corner,
        )
        // 1st place (center)
        val h1 = h * 0.78f
        drawRoundRect(
            color = tint,
            topLeft = Offset(barW + gap, bottom - h1),
            size = Size(barW, h1),
            cornerRadius = corner,
        )
        // 3rd place (right)
        val h3 = h * 0.34f
        drawRoundRect(
            color = tint,
            topLeft = Offset((barW + gap) * 2f, bottom - h3),
            size = Size(barW, h3),
            cornerRadius = corner,
        )
    }
}
