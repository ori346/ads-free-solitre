package com.adfree.solitaire.ui.dialogs

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.util.Locale

private const val MAX_DEAL_CODE_LEN = 6

/** Dialog for starting a fresh deal, replaying the current deal, playing Daily Challenge, or entering a Deal Code. */
@Composable
fun ConfirmDealDialog(
    canUndo: Boolean,
    activeStreak: Int,
    currentDealCode: String? = null,
    isDailyChallenge: Boolean = false,
    onNewDeal: () -> Unit,
    onRestartDeal: () -> Unit,
    onDailyChallenge: () -> Unit = {},
    onPlaySeedCode: (String) -> Boolean = { false },
    onDismiss: () -> Unit,
) {
    var seedInput by remember { mutableStateOf("") }
    var invalidCode by remember { mutableStateOf(false) }

    val message = when {
        !canUndo -> "Choose a new deal, today's offline Daily Challenge, or enter a 6-character deal code."
        activeStreak > 0 ->
            "Starting or restarting a deal will end your $activeStreak-game win streak."
        else -> "Start a fresh deal, replay this deal, or try today's offline Daily Challenge."
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            DialogHeaderTitle(
                title = "Game Options",
                subtitle = currentDealCode?.let {
                    if (isDailyChallenge) "Daily Deal · Code #$it" else "Current Deal · Code #$it"
                },
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(message, fontSize = 13.sp)

                OutlinedButton(
                    onClick = onDailyChallenge,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text("Play Today's Daily Deal (Offline)", fontWeight = FontWeight.SemiBold)
                }

                OutlinedTextField(
                    value = seedInput,
                    onValueChange = { raw ->
                        val filtered = raw.uppercase(Locale.US)
                            .filter { it in '0'..'9' || it in 'A'..'Z' }
                            .take(MAX_DEAL_CODE_LEN)
                        seedInput = filtered
                        invalidCode = false
                    },
                    label = { Text("Enter Deal Code (e.g. A1B2C3)") },
                    singleLine = true,
                    isError = invalidCode,
                    supportingText = if (invalidCode) {
                        { Text("Enter 1–6 letters or digits") }
                    } else {
                        null
                    },
                    trailingIcon = if (seedInput.isNotEmpty()) {
                        {
                            TextButton(
                                onClick = {
                                    if (!onPlaySeedCode(seedInput)) {
                                        invalidCode = true
                                    }
                                },
                            ) {
                                Text("Play", fontWeight = FontWeight.Bold)
                            }
                        }
                    } else {
                        null
                    },
                    modifier = Modifier.fillMaxWidth().padding(top = 2.dp),
                )
            }
        },
        confirmButton = {
            TextButton(onNewDeal) { Text("New Deal", fontWeight = FontWeight.Bold) }
        },
        dismissButton = {
            Row {
                if (canUndo) {
                    TextButton(onRestartDeal) { Text("Restart") }
                }
                TextButton(onDismiss) { Text("Cancel") }
            }
        },
    )
}
