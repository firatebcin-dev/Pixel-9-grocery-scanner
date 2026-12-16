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
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import com.firat.groceryscanner.data.SupabaseSync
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
 * Stock is not view-only.
 * - Tap any item to edit it: quantity, expiry date, location, mark
 *   used up, or delete. Edits save on-device immediately and the
 *   list refreshes straight away.
 * - After a scan session, the session summary is shown at the top.
 * - Items with a barcode offer "Correct the name / brand" from the
 *   edit dialog; the correction is remembered per barcode.
 *
 * Voice input was removed on 2026-12-15; spoken prompts stay, and
 * "Start scanning" is a tap.
 */
@Composable
fun StockScreen(
    grouped: Map<String, List<StockItem>>,
    viewModel: StockViewModel,
    rules: List<LocationRule>,
    modifier: Modifier = Modifier,
    onStartScanning: (() -> Unit)? = null,
    sync: SupabaseSync? = null,
) {
    // Locations start collapsed (Firat, 2026-12-16): show the total
    // per location, tap a location to see its individual items.
    var expandedLocations by rememberSaveable {
        mutableStateOf<Set<String>>(emptySet())
    }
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
            // No Receipts button here: the bottom navigation
            // (Stock / Scan / Receipts) already covers it.
            if (sync != null) {
                SyncSection(sync)
            }
            viewModel.statusMessage?.let { message ->
                Text(
                    message,
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.padding(top = 8.dp),
                )
            }
            // Session summary, after "Done scanning".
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
            val expanded = location in expandedLocations
            item(key = "location-$location") {
                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 12.dp, bottom = 4.dp)
                        .clickable {
                            expandedLocations = if (expanded) {
                                expandedLocations - location
                            } else {
                                expandedLocations + location
                            }
                        },
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.primaryContainer,
                    ),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(16.dp),
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                location,
                                style = MaterialTheme.typography.titleLarge,
                            )
                            Text(
                                "${items.size} items  •  " +
                                    "${formatQuantity(items.sumOf { it.quantity })} total",
                                style = MaterialTheme.typography.bodyMedium,
                            )
                        }
                        Text(
                            if (expanded) "▲" else "▼",
                            style = MaterialTheme.typography.titleLarge,
                        )
                    }
                }
            }
            if (expanded) {
                items(items, key = { it.id }) { item ->
                    StockCard(item, onClick = { viewModel.openEdit(item) })
                }
            }
        }
    }

    // Edit / correct dialogs.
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
