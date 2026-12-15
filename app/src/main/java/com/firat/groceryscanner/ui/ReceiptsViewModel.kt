package com.firat.groceryscanner.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import com.firat.groceryscanner.data.ReceiptStore
import com.firat.groceryscanner.model.Receipt

/**
 * Receipts screen state. Receipt reading v1 (2026-12-15) is
 * read-and-store only — no matching to stock, no spend analytics.
 * Spoken prompts confirm saves/deletes; there is no voice input
 * anywhere in the app (removed 2026-12-15).
 */
class ReceiptsViewModel(
    private val store: ReceiptStore,
    private val voice: VoicePrompter,
) : ViewModel() {

    /** 0.7.0 sync hook, wired in MainActivity. */
    var onLocalChange: (() -> Unit)? = null

    var receipts by mutableStateOf<List<Receipt>>(emptyList())
        private set
    var statusMessage by mutableStateOf<String?>(null)
        private set

    init {
        reload()
    }

    fun reload() {
        receipts = store.load()
    }

    fun saveReceipt(receipt: Receipt) {
        store.add(receipt)
        reload()
        statusMessage = "Receipt saved."
        voice.speak("Receipt saved.")
        onLocalChange?.invoke()
    }

    fun deleteReceipt(receipt: Receipt) {
        store.remove(receipt.id)
        reload()
        statusMessage = "Receipt deleted."
        voice.speak("Receipt deleted.")
        onLocalChange?.invoke()
    }
}

class ReceiptsViewModelFactory(
    private val store: ReceiptStore,
    private val voice: VoicePrompter,
) : ViewModelProvider.Factory {
    @Suppress("UNCHECKED_CAST")
    override fun <T : ViewModel> create(modelClass: Class<T>): T {
        if (modelClass.isAssignableFrom(ReceiptsViewModel::class.java)) {
            return ReceiptsViewModel(store, voice) as T
        }
        throw IllegalArgumentException("Unknown ViewModel class: ${modelClass.name}")
    }
}
