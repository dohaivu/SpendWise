package com.spendwise.ui.reports

import com.spendwise.domain.Expense
import com.spendwise.domain.ExpenseEntry
import com.spendwise.domain.monthKey
import kotlinx.datetime.LocalDate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ReportEntriesTest {
    @Test
    fun groupsEntriesByMonthPreservingOrder() {
        val january = entry(id = 1, date = LocalDate(2026, 1, 20))
        val januaryEarlier = entry(id = 2, date = LocalDate(2026, 1, 5))
        val february = entry(id = 3, date = LocalDate(2026, 2, 1))
        val previousDecember = entry(id = 4, date = LocalDate(2025, 12, 31))

        val grouped = groupEntriesByMonth(listOf(january, januaryEarlier, february, previousDecember))

        assertEquals(listOf(1L, 2L), grouped.getValue(LocalDate(2026, 1, 1).monthKey()).map { it.expense.id })
        assertEquals(listOf(3L), grouped.getValue(LocalDate(2026, 2, 1).monthKey()).map { it.expense.id })
        assertEquals(listOf(4L), grouped.getValue(LocalDate(2025, 12, 1).monthKey()).map { it.expense.id })
    }

    @Test
    fun emptyEntriesProduceEmptyIndex() {
        assertTrue(groupEntriesByMonth(emptyList()).isEmpty())
    }

    private fun entry(id: Long, date: LocalDate): ExpenseEntry = ExpenseEntry(
        expense = Expense(
            id = id,
            originalAmountCents = 100,
            originalCurrencyCode = "USD",
            baseAmountCents = 100,
            baseCurrencyCode = "USD",
            exchangeRate = 1.0,
            categoryId = 1,
            note = "",
            tags = emptyList(),
            spentAtMillis = 0L,
            createdAtMillis = 0L,
            updatedAtMillis = 0L
        ),
        date = date,
        searchText = ""
    )
}
