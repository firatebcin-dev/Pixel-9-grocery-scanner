package com.firat.groceryscanner.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import com.firat.groceryscanner.model.LocationRule
import com.firat.groceryscanner.model.StockItem

/**
 * M1 main screen: real stock grouped by location, with expiry date and
 * an amber ESTIMATED badge where expiryEstimated is true (v9 behaviour).
 * This is the M1 proof — "the app opens to your real stock".
 *
 * M2: a Start scanning button opens the live hands-free camera. The
 * stock list itself is unchanged — same items, same grouping, same
 * ESTIMATED badge — plus anything scanned in M2, which joins the list
 * as soon as it is saved.
 *
 * M4: Stock is no longer view-only.
 * - Tap any item to edit it: quantity, expiry date, location, mark
 *   used up, or delete. Edits save on-device immediately.
 * - The voice bar listens for "Start scanning" and for use-up by
 *   voice ("I've used all the milk", "there's only half left").
 *   What the phone heard, and what it did about it, is shown on
 *   screen — a use-up that matches two items asks which one
 *   instead of guessing.
 * - After a scan session, the session summary is shown at the top.
 * - Items with a barcode offer "Correct the name / brand" from the
 *   edit dialog; the correction is remembered per barcode.
 */
@Composable
fun StockScreen(
    grouped: Map<String, List<StockItem>>,
    viewModel: StockViewModel,
    rules: List<LocationRule>,
    modifier: Modifier = Modifier,
    micGranted: Boolean = true,
    onRequestMic: (() -> Unit)? = null,
    onStartScanning: (() -> Unit)? = null,
) {
    LazyColumn(modifier = modifier.padding(16.dp)) {
        item {
            Text(
                "Pixel 9 Grocery Scanner",
                style = MaterialTheme.typography.headlineMedium,
                modifier = Modifier.padding(bottom = 4.dp),
            )
            Text(
                "Stock — tap Start scanning and hold up a barcode; " +
                    "the phone does the rest, no taps. Tap any item to edit it.",
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.padding(bottom = 16.dp),
            )
            if (onStartScanning != null) {
                Button(
                    onClick = onStartScanning,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(56.dp),
                ) {
                    Text("Start scanning", style = MaterialTheme.typography.titleLarge)
                }
            }
            // M4 — voice commands on the Stock screen.
            Row(modifier = Modifier.padding(top = 8.dp)) {
                OutlinedButton(
                    onClick = {
                        when {
                            viewModel.listening -> viewModel.stopListening()
                            !micGranted -> onRequestMic?.invoke()
                            else -> viewModel.startListening { onStartScanning?.invoke() }
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        when {
                            viewModel.listening -> "Listening… tap to stop"
                            !micGranted -> "Allow microphone to speak"
                            else -> "Speak — “Start scanning”"
                        },
                    )
                }
            }
            viewModel.voiceMessage?.let { message ->
                Text(
                    message,
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.padding(top = 8.dp),
                )
            }
            viewModel.lastHeard?.let { heard ->
                Text(
                    "Heard: “$heard”",
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(top = 4.dp),
                )
            }
            // M4 — ambiguous use-up: ask, don't guess.
            viewModel.disambiguation?.let { pending ->
                Column(modifier = Modifier.padding(top = 8.dp)) {
                    Text(
                        "Did you mean:",
                        style = MaterialTheme.typography.titleMedium,
                    )
                    pending.candidates.forEach { candidate ->
                        TextButton(onClick = { viewModel.chooseDisambiguation(candidate) }) {
                            Text(candidate.name)
                        }
                    }
                    TextButton(onClick = { viewModel.dismissDisambiguation() }) {
                        Text("Neither — cancel")
                    }
                }
            }
            // M4 — session summary, after "Done scanning".
            viewModel.sessionSummary?.let { summary ->
                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 12.dp),
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.primaryContainer,
                    ),
                ) {
                    Column(modifier = Modifier.padding(12.dp)) {
                        Text(summary, style = MaterialTheme.typography.bodyMedium)
                        TextButton(onClick = { viewModel.dismissSummary() }) {
                            Text("Dismiss")
                        }
                    }
                }
            }
        }
        grouped.forEach { (location, items) ->
            item {
                Text(
                    "$location (${items.size})",
                    style = MaterialTheme.typography.titleLarge,
                    modifier = Modifier.padding(top = 12.dp, bottom = 8.dp),
                )
            }
            items(items) { item ->
                StockCard(item, onClick = { viewModel.openEdit(item) })
            }
        }
    }

    // M4 — edit / correct dialogs.
    viewModel.editingItem?.let { item ->
        StockEditDialog(
            item = item,
            rules = rules,
            onSave = { viewModel.saveEdit(it) },
            onDelete = { viewModel.deleteItem(it) },
            onMarkUsedUp = { viewModel.markUsedUp(it) },
            onCorrectName = {
                viewModel.closeEdit()
                viewModel.openCorrect(it)
            },
            onDismiss = { viewModel.closeEdit() },
        )
    }
    viewModel.correctingItem?.let { item ->
        CorrectNameDialog(
            item = item,
            onSave = { name, brand -> viewModel.saveCorrection(item, name, brand) },
            onDismiss = { viewModel.closeCorrect() },
        )
    }
}

@Composable
fun StockCard(item: StockItem, onClick: (() -> Unit)? = null) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp)
            .let { if (onClick != null) it.clickable(onClick = onClick) else it },
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
    ) {
        Column(modifier = Modifier.padding(12.dp)) {
            Text(item.name, style = MaterialTheme.typography.titleMedium)
            item.brand?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
            Row {
                Text(
                    "Qty ${formatQuantity(item.quantity)}  •  ",
                    style = MaterialTheme.typography.bodyMedium,
                )
                Text(
                    item.expiryDate?.let { "Expires $it" } ?: "No expiry date",
                    style = MaterialTheme.typography.bodyMedium,
                )
                if (item.expiryEstimated) {
                    Text(
                        "  ESTIMATED",
                        style = MaterialTheme.typography.bodyMedium,
                        color = Color(0xFFB45309), // amber, matching the v9 badge
                    )
                }
            }
            item.category?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
        }
    }
}

private fun formatQuantity(q: Double): String =
    if (q == q.toLong().toDouble()) q.toLong().toString() else q.toString()
