package com.firat.groceryscanner.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import com.firat.groceryscanner.data.StockRepository
import com.firat.groceryscanner.model.StockItem

/**
 * The Stock screen's ViewModel.
 *
 * Stock is not view-only. This class owns:
 * - the edit / correct dialogs' state, and writing edits back
 *   through [StockRepository] so the list updates immediately,
 * - marking items used up and deleting them (tap-to-edit),
 * - the session summary handed back after a scan session.
 *
 * Voice input was removed on 2026-12-15 (Firat's decision: voice
 * control was too ambitious). Spoken prompts stay — confirmations
 * are still said out loud — but starting a scan, using things up
 * and correcting names are all taps now.
 */
class StockViewModel(
    private val repository: StockRepository,
    private val voice: VoicePrompter,
) : ViewModel() {

    var items by mutableStateOf<List<StockItem>>(emptyList())
        private set
    /**
     * True once the list has been loaded from a snapshot.
     * MainActivity groups the list from [items] only after this is
     * true; before that it groups from the snapshot, so the first
     * frame still shows stock instead of flashing empty. This is
     * what makes stock edits refresh immediately.
     */
    var itemsLoaded by mutableStateOf(false)
        private set
    /** One-line status shown on screen after an edit / use-up / correction. */
    var statusMessage by mutableStateOf<String?>(null)
        private set
    /** Item open in the edit dialog, if any. */
    var editingItem by mutableStateOf<StockItem?>(null)
        private set
    /** Item open in the correct-name dialog, if any. */
    var correctingItem by mutableStateOf<StockItem?>(null)
        private set
    /** Summary of the last scan session, shown after "Done scanning". */
    var sessionSummary by mutableStateOf<String?>(null)
        private set

    fun loadItems(newItems: List<StockItem>) {
        items = newItems
        itemsLoaded = true
    }

    fun showSessionSummary(summary: String?) {
        sessionSummary = summary
    }

    fun dismissSummary() {
        sessionSummary = null
    }

    // ---- Edit / correct / delete -------------------------------------------

    fun openEdit(item: StockItem) {
        editingItem = item
    }

    fun closeEdit() {
        editingItem = null
    }

    fun saveEdit(updated: StockItem) {
        repository.updateItem(updated)
        items = items.map { if (it.id == updated.id) updated else it }
        editingItem = null
        statusMessage = "${updated.name} updated."
        voice.speak("${updated.name} updated.")
    }

    fun deleteItem(item: StockItem) {
        repository.deleteItem(item)
        items = items.filterNot { it.id == item.id }
        editingItem = null
        statusMessage = "${item.name} removed from stock."
        voice.speak("${item.name} removed from stock.")
    }

    /** "Mark used up" from the edit dialog. */
    fun markUsedUp(item: StockItem) {
        repository.useUpItem(item, 0.0, "marked used up in Stock")
        items = items.filterNot { it.id == item.id }
        editingItem = null
        statusMessage = "All the ${item.name} is used up."
        voice.speak("All the ${item.name} is used up.")
    }

    fun openCorrect(item: StockItem) {
        correctingItem = item
    }

    fun closeCorrect() {
        correctingItem = null
    }

    /**
     * Save a name / brand correction. The barcode memory is updated
     * in the repository, so the next scan of this barcode comes back
     * with the corrected name — the M&S bread lesson, fixed once.
     */
    fun saveCorrection(item: StockItem, name: String, brand: String?) {
        val updated = repository.correctProduct(item, name, brand)
        items = items.map { if (it.id == item.id) updated else it }
        correctingItem = null
        statusMessage = "Corrected to $name — I'll remember that for next time."
        voice.speak("Corrected to $name. I'll remember that for next time.")
    }
}

class StockViewModelFactory(
    private val repository: StockRepository,
    private val voice: VoicePrompter,
) : ViewModelProvider.Factory {
    @Suppress("UNCHECKED_CAST")
    override fun <T : ViewModel> create(modelClass: Class<T>): T {
        if (modelClass.isAssignableFrom(StockViewModel::class.java)) {
            return StockViewModel(repository, voice) as T
        }
        throw IllegalArgumentException("Unknown ViewModel class: ${modelClass.name}")
    }
}
