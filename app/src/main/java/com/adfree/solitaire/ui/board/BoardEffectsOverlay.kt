package com.adfree.solitaire.ui.board

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.adfree.solitaire.game.Hint
import com.adfree.solitaire.game.Pile
import com.adfree.solitaire.ui.theme.SolitaireColors
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

private const val SCORE_POPUP_DURATION_MS = 650
private const val SCORE_POPUP_RISE_PX = 44f
private const val HINT_PULSE_DURATION_MS = 750
private const val HINT_ARC_LIFT_PX = 56f
private const val HINT_ARROW_SIZE_PX = 16f
private const val HINT_ARROW_ANGLE_RAD = 0.55

/** Transient floating score popup payload anchored to a destination pile. */
data class ScorePopup(
    val id: Int,
    val delta: Int,
    val anchor: Offset,
)

/** Draws an animated glowing directional arc connecting [hint.from] to [hint.to]. */
@Composable
fun HintArcOverlay(
    hint: Hint?,
    gestureState: BoardGestureState,
    cardWpx: Float,
    cardHpx: Float,
) {
    if (hint == null || cardWpx <= 0f || cardHpx <= 0f) return
    val startOrigin = gestureState.cardBoardOrigin(hint.from, hint.index)
        ?: gestureState.pileBounds[hint.from]?.let { it.topLeft - gestureState.boardPos }
        ?: return
    val destBounds = gestureState.pileBounds[hint.to] ?: return
    val destTopOffset = gestureState.cardOffsets[hint.to]?.lastOrNull() ?: Offset.Zero
    val endOrigin = destBounds.topLeft + destTopOffset - gestureState.boardPos

    val start = startOrigin + Offset(cardWpx * 0.5f, cardHpx * 0.35f)
    val end = endOrigin + Offset(cardWpx * 0.5f, cardHpx * 0.35f)
    if ((end - start).getDistance() < 8f) return

    val transition = rememberInfiniteTransition(label = "hintArc")
    val pulse by transition.animateFloat(
        initialValue = 0.55f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = HINT_PULSE_DURATION_MS, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "hintPulse",
    )

    Canvas(Modifier.fillMaxSize()) {
        val mid = Offset((start.x + end.x) * 0.5f, minOf(start.y, end.y) - HINT_ARC_LIFT_PX)
        val path = Path().apply {
            moveTo(start.x, start.y)
            quadraticTo(mid.x, mid.y, end.x, end.y)
        }
        drawPath(
            path = path,
            color = SolitaireColors.HighlightGold.copy(alpha = 0.30f * pulse),
            style = Stroke(width = 10f, cap = StrokeCap.Round),
        )
        drawPath(
            path = path,
            color = SolitaireColors.HighlightGold.copy(alpha = 0.92f * pulse),
            style = Stroke(
                width = 4.5f,
                cap = StrokeCap.Round,
                pathEffect = PathEffect.dashPathEffect(floatArrayOf(16f, 10f), 0f),
            ),
        )

        // Arrowhead tangent at the end of the quadratic curve (direction from control point to end).
        val angle = atan2((end.y - mid.y).toDouble(), (end.x - mid.x).toDouble())
        val leftX = end.x - HINT_ARROW_SIZE_PX * cos(angle - HINT_ARROW_ANGLE_RAD).toFloat()
        val leftY = end.y - HINT_ARROW_SIZE_PX * sin(angle - HINT_ARROW_ANGLE_RAD).toFloat()
        val rightX = end.x - HINT_ARROW_SIZE_PX * cos(angle + HINT_ARROW_ANGLE_RAD).toFloat()
        val rightY = end.y - HINT_ARROW_SIZE_PX * sin(angle + HINT_ARROW_ANGLE_RAD).toFloat()
        val arrowPath = Path().apply {
            moveTo(leftX, leftY)
            lineTo(end.x, end.y)
            lineTo(rightX, rightY)
        }
        drawPath(
            path = arrowPath,
            color = SolitaireColors.HighlightGold.copy(alpha = 0.95f * pulse),
            style = Stroke(width = 5f, cap = StrokeCap.Round),
        )
    }
}

/** Renders a floating rising/fading `+10` / `+5` score popup above the destination pile. */
@Composable
fun ScorePopupOverlay(
    popup: ScorePopup?,
    onFinished: (Int) -> Unit,
) {
    if (popup == null) return
    val progress = remember(popup.id) { Animatable(0f) }
    LaunchedEffect(popup.id) {
        progress.snapTo(0f)
        progress.animateTo(
            targetValue = 1f,
            animationSpec = tween(durationMillis = SCORE_POPUP_DURATION_MS, easing = FastOutSlowInEasing),
        )
        onFinished(popup.id)
    }

    val p = progress.value
    val yOffset = popup.anchor.y - p * SCORE_POPUP_RISE_PX
    val alpha = (1f - (p * p)).coerceIn(0f, 1f)
    val label = if (popup.delta > 0) "+${popup.delta}" else popup.delta.toString()
    val textColor = if (popup.delta > 0) SolitaireColors.HighlightGold else Color(0xFFFF8A80)

    Box(
        Modifier
            .offset { IntOffset(popup.anchor.x.roundToInt(), yOffset.roundToInt()) }
            .alpha(alpha)
            .clip(CircleShape)
            .background(SolitaireColors.BannerBg)
            .padding(horizontal = 8.dp, vertical = 2.dp),
    ) {
        Text(
            text = label,
            color = textColor,
            fontSize = 12.sp,
            fontWeight = FontWeight.ExtraBold,
            maxLines = 1,
            softWrap = false,
        )
    }
}

/** Resolves a board-local anchor near the top-center of [pile] for floating score popups. */
fun BoardGestureState.popupAnchorFor(pile: Pile): Offset? {
    val bounds = pileBounds[pile] ?: return null
    val topOff = cardOffsets[pile]?.lastOrNull() ?: Offset.Zero
    return bounds.topLeft + topOff - boardPos + Offset(cardWpx * 0.25f, 0f)
}
