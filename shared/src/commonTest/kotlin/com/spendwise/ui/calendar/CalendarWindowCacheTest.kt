package com.spendwise.ui.calendar

import com.spendwise.data.ExpenseWindow
import com.spendwise.domain.Expense
import com.spendwise.domain.ExpenseEntry
import kotlinx.datetime.LocalDate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class CalendarWindowCacheTest {
    private val january = expenseWindow(1)
    private val february = expenseWindow(2)
    private val march = expenseWindow(3)

    @Test
    fun keepsRecentlyVisitedWindows() {
        val cache = CalendarWindowCache(maxSize = 2)
        cache.put(january, listOf(entry(1)))
        cache.put(february, listOf(entry(2)))

        assertEquals(listOf(1L), cache[january]?.map { it.expense.id })
        assertEquals(listOf(2L), cache[february]?.map { it.expense.id })
    }

    @Test
    fun evictsLeastRecentlyUsedWindow() {
        val cache = CalendarWindowCache(maxSize = 2)
        cache.put(january, listOf(entry(1)))
        cache.put(february, listOf(entry(2)))
        cache.put(march, listOf(entry(3)))

        assertNull(cache[january])
        assertEquals(listOf(2L), cache[february]?.map { it.expense.id })
        assertEquals(listOf(3L), cache[march]?.map { it.expense.id })
    }

    @Test
    fun clearOthersKeepsOnlyFreshWindow() {
        val cache = CalendarWindowCache()
        cache.put(january, listOf(entry(1)))
        cache.put(february, listOf(entry(2)))

        cache.put(february, listOf(entry(20)), clearOthers = true)

        assertNull(cache[january])
        assertEquals(listOf(20L), cache[february]?.map { it.expense.id })
    }

    @Test
    fun clearRemovesAllWindows() {
        val cache = CalendarWindowCache()
        cache.put(january, listOf(entry(1)))
        cache.clear()

        assertNull(cache[january])
    }

    private fun expenseWindow(month: Int): ExpenseWindow {
        val start = month * 1_000_000L
        return ExpenseWindow(
            startMillis = start,
            endMillis = start + 1_000_000L
        )
    }

    private fun entry(id: Long): ExpenseEntry = ExpenseEntry(
        expense = Expense(
            id = id,
            originalAmountCents = 1_000,
            originalCurrencyCode = "VND",
            baseAmountCents = 1_000,
            baseCurrencyCode = "VND",
            exchangeRate = 1.0,
            categoryId = 1,
            note = "",
            tags = emptyList(),
            spentAtMillis = 0L,
            createdAtMillis = 0L,
            updatedAtMillis = 0L
        ),
        date = LocalDate(2026, 1, 1),
        searchText = "",
        normalizedTags = emptyList()
    )
}
