package com.adfree.solitaire.ui.dialogs

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.adfree.solitaire.SolverDialogState
import com.adfree.solitaire.game.Engine
import com.adfree.solitaire.game.LastSolvablePoint

private const val CARD_SURFACE_ALPHA = 0.5f
private val ProgressIndicatorSize = 26.dp
private val ProgressStrokeWidth = 3.dp
private val InfoCardCornerRadius = 10.dp
private val SolverDialogMaxBodyHeight = 320.dp

/**
 * Dialog presenting live solver progress, solvability outcome, and actions to watch the
 * solution (for solvable boards), return to the last solvable point, or restart/redeal.
 */
@Composable
fun SolverDialog(
    dialogState: SolverDialogState,
    canRestartDeal: Boolean,
    activeStreak: Int,
    onWatchSolution: () -> Unit,
    onShowOneMove: () -> Unit = {},
    onReturnToSolvable: () -> Unit = {},
    onRestartDeal: () -> Unit,
    onNewDeal: () -> Unit,
    onDismiss: () -> Unit,
) {
    when (dialogState) {
        SolverDialogState.Checking -> SolverCheckingDialog(onCancel = onDismiss)
        is SolverDialogState.Solvable -> SolverSolvableDialog(
            moveCount = dialogState.winningMoves.size,
            activeStreak = activeStreak,
            onShowOneMove = onShowOneMove,
            onWatchSolution = onWatchSolution,
            onKeepPlaying = onDismiss,
        )
        is SolverDialogState.Unsolvable -> SolverUnsolvableDialog(
            lastSolvablePoint = dialogState.lastSolvablePoint,
            canRestartDeal = canRestartDeal,
            activeStreak = activeStreak,
            onReturnToSolvable = onReturnToSolvable,
            onRestartDeal = onRestartDeal,
            onNewDeal = onNewDeal,
            onDismiss = onDismiss,
        )
    }
}

@Composable
private fun SolverCheckingDialog(onCancel: () -> Unit) {
    AlertDialog(
        onDismissRequest = onCancel,
        title = { DialogHeaderTitle(title = "Running Solver…") },
        text = {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                CircularProgressIndicator(
                    modifier = Modifier.size(ProgressIndicatorSize),
                    strokeWidth = ProgressStrokeWidth,
                )
                Text(
                    text = "Analyzing the current board configuration to see if a winning solution exists…",
                    fontSize = 14.sp,
                )
            }
        },
        confirmButton = {
            TextButton(onClick = onCancel) {
                Text("Cancel")
            }
        },
    )
}

@Composable
private fun SolverSolvableDialog(
    moveCount: Int,
    activeStreak: Int,
    onShowOneMove: () -> Unit,
    onWatchSolution: () -> Unit,
    onKeepPlaying: () -> Unit,
) {
    val lossWarning = if (activeStreak > 0) {
        "Watching the full solution counts as a loss and ends your $activeStreak-game streak. Showing 1 move keeps your game & streak intact."
    } else {
        "Watching the full solution counts as a loss. Showing 1 move highlights the next winning move without forfeiting."
    }

    AlertDialog(
        onDismissRequest = onKeepPlaying,
        title = { DialogHeaderTitle(title = "Board is Solvable! ✨") },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = SolverDialogMaxBodyHeight)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(
                    text = "Good news! This board can still be won in $moveCount move${if (moveCount == 1) "" else "s"}.",
                    fontSize = 14.sp,
                )
                Text(
                    text = "Highlight just the next winning move, keep playing on your own, or watch the full solution.",
                    fontSize = 14.sp,
                )
                SolverWarningCard(text = lossWarning)
            }
        },
        confirmButton = {
            TextButton(onClick = onShowOneMove) {
                Text("Show 1 Move", fontWeight = FontWeight.Bold)
            }
        },
        dismissButton = {
            Row {
                TextButton(onClick = onWatchSolution) {
                    Text("Watch All")
                }
                TextButton(onClick = onKeepPlaying) {
                    Text("Keep Playing")
                }
            }
        },
    )
}

@Composable
private fun SolverUnsolvableDialog(
    lastSolvablePoint: LastSolvablePoint?,
    canRestartDeal: Boolean,
    activeStreak: Int,
    onReturnToSolvable: () -> Unit,
    onRestartDeal: () -> Unit,
    onNewDeal: () -> Unit,
    onDismiss: () -> Unit,
) {
    val prompt = when {
        lastSolvablePoint != null -> {
            val movesAgo = lastSolvablePoint.movesToUndo
            val moveLabel = Engine.formatMoveLabel(lastSolvablePoint.solvableState, lastSolvablePoint.fatalMove)
            "This board configuration is no longer solvable. It was still solvable $movesAgo move${if (movesAgo == 1) "" else "s"} ago before \"$moveLabel\". Return there and watch the move that broke solvability?"
        }
        canRestartDeal ->
            "This board configuration is no longer solvable. Would you like to restart this deal from the beginning (which is solvable) or deal a new game?"
        else ->
            "No winning solution was found for this board configuration. Would you like to start a fresh deal?"
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { DialogHeaderTitle(title = "No Solution Found") },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = SolverDialogMaxBodyHeight)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(text = prompt, fontSize = 14.sp)
                if (activeStreak > 0) {
                    val streakWarning = if (lastSolvablePoint != null) {
                        "Returning to the last solvable point keeps your $activeStreak-game win streak intact. Restarting or dealing a new game will end it."
                    } else {
                        "Restarting or dealing a new game will end your $activeStreak-game win streak."
                    }
                    SolverWarningCard(text = streakWarning)
                }
            }
        },
        confirmButton = {
            when {
                lastSolvablePoint != null -> {
                    TextButton(onClick = onReturnToSolvable) {
                        Text("Return to Solvable Point", fontWeight = FontWeight.Bold)
                    }
                }
                canRestartDeal -> {
                    TextButton(onClick = onRestartDeal) {
                        Text("Restart Deal", fontWeight = FontWeight.Bold)
                    }
                }
                else -> {
                    TextButton(onClick = onNewDeal) {
                        Text("New Deal", fontWeight = FontWeight.Bold)
                    }
                }
            }
        },
        dismissButton = {
            Row {
                if (lastSolvablePoint != null && canRestartDeal) {
                    TextButton(onClick = onRestartDeal) {
                        Text("Restart")
                    }
                }
                if (lastSolvablePoint != null || canRestartDeal) {
                    TextButton(onClick = onNewDeal) {
                        Text("New Deal")
                    }
                }
                TextButton(onClick = onDismiss) {
                    Text("Close")
                }
            }
        },
    )
}

@Composable
private fun SolverWarningCard(text: String) {
    Surface(
        shape = RoundedCornerShape(InfoCardCornerRadius),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = CARD_SURFACE_ALPHA),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Text(
            text = text,
            fontSize = 12.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(10.dp),
        )
    }
}
