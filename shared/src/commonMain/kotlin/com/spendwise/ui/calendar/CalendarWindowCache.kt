package com.spendwise.ui.calendar

import com.spendwise.data.ExpenseWindow
import com.spendwise.domain.ExpenseEntry

/** Small LRU cache of prepared entries per displayed calendar window. */
internal class CalendarWindowCache(private val maxSize: Int = 4) {
    private val entries = mutableMapOf<ExpenseWindow, List<ExpenseEntry>>()
    private val order = mutableListOf<ExpenseWindow>()

    operator fun get(window: ExpenseWindow): List<ExpenseEntry>? = entries[window]

    fun put(
        window: ExpenseWindow,
        prepared: List<ExpenseEntry>,
        clearOthers: Boolean = false
    ) {
        if (clearOthers) clear(keep = window)
        entries[window] = prepared
        order.remove(window)
        order.add(window)
        while (order.size > maxSize) {
            entries.remove(order.removeAt(0))
        }
    }

    fun clear(keep: ExpenseWindow? = null) {
        if (keep == null) {
            entries.clear()
            order.clear()
            return
        }
        val iterator = order.iterator()
        while (iterator.hasNext()) {
            val window = iterator.next()
            if (window != keep) {
                iterator.remove()
                entries.remove(window)
            }
        }
    }
}
