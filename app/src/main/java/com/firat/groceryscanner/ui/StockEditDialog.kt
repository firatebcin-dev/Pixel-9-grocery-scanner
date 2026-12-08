package com.firat.groceryscanner.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.firat.groceryscanner.data.ExpiryDateParser
import com.firat.groceryscanner.data.ExpiryEstimator
import com.firat.groceryscanner.model.LocationRule
import com.firat.groceryscanner.model.StockItem
import java.time.LocalDate

/**
 * M4 — edit a stock item, and correct a scanned product's name.
 *
 * Editing is the part M1–M3 never had: the Stock screen was
 * view-only, so a wrong quantity, a wrong date, or a wrong location
 * could only be fixed by rescanning. Tapping any stock card now
 * opens this dialog. Nothing here needs typing in the *scan* flow
 * — typing only ever happens here, in Stock, when Firat chooses
 * to edit. The date field accepts what the voice fallback accepts
 * ("15 December", "15/12/2026", "fifteenth of December"), parsed
 * by the same [ExpiryDateParser], so dates are never silently
 * wrong: an unparsable date blocks Save and says so.
 *
 * ESTIMATED honesty (v9 rule, unchanged): a real date entered
 * here clears expiryEstimated; "Estimate it" re-runs the v9
 * estimate and keeps the flag, with the amber badge.
 */

private val LOCATIONS = listOf("Fridge", "Freezer", "Pantry", "Counter")

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun StockEditDialog(
    item: StockItem,
    rules: List<LocationRule>,
    onSave: (StockItem) -> Unit,
    onDelete: (StockItem) -> Unit,
    onMarkUsedUp: (StockItem) -> Unit,
    onCorrectName: (StockItem) -> Unit,
    onDismiss: () -> Unit,
) {
    var quantityText by remember { mutableStateOf(formatEditQuantity(item.quantity)) }
    var dateText by remember { mutableStateOf(item.expiryDate ?: "") }
    var location by remember { mutableStateOf(item.location) }
    var locationExpanded by remember { mutableStateOf(false) }
    var dateError by remember { mutableStateOf<String?>(null) }
    var quantityError by remember { mutableStateOf<String?>(null) }
    // Set by "Estimate it": the new date is an estimate, not a real one.
    var estimatedDate by remember { mutableStateOf<String?>(null) }
    var estimatedFlag by remember { mutableStateOf(item.expiryEstimated) }

    fun trySave() {
        val quantity = quantityText.toDoubleOrNull()
        if (quantity == null || quantity < 0) {
            quantityError = "Quantity needs to be a number, e.g. 1 or 0.5."
            return
        }
        quantityError = null
        val dateInput = estimatedDate ?: dateText.trim()
        val realDate: LocalDate? = if (dateInput.isBlank()) {
            null
        } else {
            ExpiryDateParser.parseSpoken(dateInput)
                ?: ExpiryDateParser.parseOcr(dateInput)
        }
        if (dateInput.isNotBlank() && realDate == null && estimatedDate == null) {
            dateError = "I couldn't read that date — try “15 December” or “15/12/2026”."
            return
        }
        dateError = null
        onSave(
            item.copy(
                quantity = quantity,
                expiryDate = realDate?.toString() ?: dateInput.ifBlank { null },
                // A real date clears the flag; an estimate keeps it.
                expiryEstimated = if (estimatedDate != null) true else (realDate == null && estimatedFlag),
                location = location,
            ),
        )
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Edit ${item.name}") },
        text = {
            Column {
                OutlinedTextField(
                    value = quantityText,
                    onValueChange = { quantityText = it },
                    label = { Text("Quantity") },
                    supportingText = quantityError?.let { { Text(it) } },
                    isError = quantityError != null,
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(modifier = Modifier.height(8.dp))
                OutlinedTextField(
                    value = dateText,
                    onValueChange = { dateText = it; estimatedDate = null },
                    label = { Text("Expiry date") },
                    placeholder = { Text("15 December, or 15/12/2026") },
                    supportingText = dateError?.let { { Text(it) } },
                    isError = dateError != null,
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(modifier = Modifier.padding(top = 4.dp)) {
                    TextButton(onClick = {
                        val estimated = ExpiryEstimator.estimate(item.category, item.name, rules)
                        if (estimated != null) {
                            estimatedDate = estimated.first.toString()
                            dateText = estimated.first.toString()
                            estimatedFlag = true
                            dateError = null
                        }
                    }) {
                        Text("Estimate it instead")
                    }
                }
                if (estimatedDate != null) {
                    Text(
                        "Estimated date — will show the ESTIMATED badge.",
                        modifier = Modifier.padding(top = 4.dp),
                    )
                }
                Spacer(modifier = Modifier.height(8.dp))
                ExposedDropdownMenuBox(
                    expanded = locationExpanded,
                    onExpandedChange = { locationExpanded = !locationExpanded },
                ) {
                    OutlinedTextField(
                        value = location,
                        onValueChange = {},
                        readOnly = true,
                        label = { Text("Location") },
                        trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = locationExpanded) },
                        modifier = Modifier.menuAnchor().fillMaxWidth(),
                    )
                    ExposedDropdownMenu(
                        expanded = locationExpanded,
                        onDismissRequest = { locationExpanded = false },
                    ) {
                        LOCATIONS.forEach { option ->
                            DropdownMenuItem(
                                text = { Text(option) },
                                onClick = { location = option; locationExpanded = false },
                            )
                        }
                    }
                }
                if (item.barcode != null) {
                    Spacer(modifier = Modifier.height(8.dp))
                    TextButton(onClick = { onCorrectName(item) }) {
                        Text("Correct the name / brand for this barcode")
                    }
                }
            }
        },
        confirmButton = {
            Button(onClick = { trySave() }) { Text("Save") }
        },
        dismissButton = {
            Row {
                TextButton(onClick = { onMarkUsedUp(item) }) { Text("Used up") }
                TextButton(onClick = { onDelete(item) }) { Text("Delete") }
                TextButton(onClick = onDismiss) { Text("Cancel") }
            }
        },
    )
}

/**
 * M4 correction dialog: the M&S bread / Trader Joe's fix. Firat
 * types (or the screen shows) the right name and brand once; the
 * correction is remembered per barcode, so the next scan of the
 * same barcode comes back right without asking again.
 */
@Composable
fun CorrectNameDialog(
    item: StockItem,
    onSave: (name: String, brand: String?) -> Unit,
    onDismiss: () -> Unit,
) {
    var nameText by remember { mutableStateOf(item.name) }
    var brandText by remember { mutableStateOf(item.brand ?: "") }
    var nameError by remember { mutableStateOf<String?>(null) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Correct this product") },
        text = {
            Column {
                Text(
                    "The lookup got this one wrong. Fix it once and " +
                        "I'll remember it for the next scan of this barcode.",
                )
                Spacer(modifier = Modifier.height(12.dp))
                OutlinedTextField(
                    value = nameText,
                    onValueChange = { nameText = it },
                    label = { Text("Correct name") },
                    supportingText = nameError?.let { { Text(it) } },
                    isError = nameError != null,
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(modifier = Modifier.height(8.dp))
                OutlinedTextField(
                    value = brandText,
                    onValueChange = { brandText = it },
                    label = { Text("Brand (optional)") },
                    modifier = Modifier.fillMaxWidth(),
                )
                item.barcode?.let { barcode ->
                    Spacer(modifier = Modifier.height(8.dp))
                    Text("Barcode: $barcode")
                }
            }
        },
        confirmButton = {
            Button(onClick = {
                if (nameText.isBlank()) {
                    nameError = "The name can't be empty."
                    return@Button
                }
                onSave(nameText.trim(), brandText.trim().ifBlank { null })
            }) { Text("Save correction") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        },
    )
}

private fun formatEditQuantity(q: Double): String =
    if (q == q.toLong().toDouble()) q.toLong().toString() else q.toString()
