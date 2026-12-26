package com.spendwise.data

import androidx.paging.PagingSource
import com.spendwise.domain.Expense
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.atStartOfDayIn
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class DayGroupedTransactionPagingSourceTest {
    @Test
    fun pageExtendsToCompleteDayBoundary() = runTest {
        val expenses = listOf(
            expense(id = 1, date = LocalDate(2026, 3, 3)),
            expense(id = 2, date = LocalDate(2026, 3, 3)),
            expense(id = 3, date = LocalDate(2026, 3, 3)),
            expense(id = 4, date = LocalDate(2026, 3, 2))
        )
        val source = sourceFor(expenses)

        val first = source.load(
            PagingSource.LoadParams.Refresh(key = null, loadSize = 2, placeholdersEnabled = false)
        ) as PagingSource.LoadResult.Page

        val firstDay = first.data.single()
        assertEquals(LocalDate(2026, 3, 3), firstDay.date)
        assertEquals(listOf(1L, 2L, 3L), firstDay.expenses.map { it.id })
        assertEquals(300L, firstDay.totalBaseAmountCents)
        assertEquals(3, first.nextKey)

        val second = source.load(
            PagingSource.LoadParams.Append(key = first.nextKey!!, loadSize = 2, placeholdersEnabled = false)
        ) as PagingSource.LoadResult.Page

        val secondDay = second.data.single()
        assertEquals(LocalDate(2026, 3, 2), secondDay.date)
        assertEquals(listOf(4L), secondDay.expenses.map { it.id })
        assertNull(second.nextKey)
    }

    @Test
    fun pageStopsBeforeNextDateAndResumesThere() = runTest {
        val expenses = listOf(
            expense(id = 1, date = LocalDate(2026, 3, 3)),
            expense(id = 2, date = LocalDate(2026, 3, 3)),
            expense(id = 3, date = LocalDate(2026, 3, 2)),
            expense(id = 4, date = LocalDate(2026, 3, 2)),
            expense(id = 5, date = LocalDate(2026, 3, 1))
        )
        val source = sourceFor(expenses)

        val first = source.load(
            PagingSource.LoadParams.Refresh(key = null, loadSize = 2, placeholdersEnabled = false)
        ) as PagingSource.LoadResult.Page
        assertEquals(2, first.nextKey)
        assertEquals(listOf(1L, 2L), first.data.single().expenses.map { it.id })

        val second = source.load(
            PagingSource.LoadParams.Append(key = first.nextKey!!, loadSize = 2, placeholdersEnabled = false)
        ) as PagingSource.LoadResult.Page
        assertEquals(listOf(3L, 4L), second.data.single().expenses.map { it.id })
        assertEquals(4, second.nextKey)

        val third = source.load(
            PagingSource.LoadParams.Append(key = second.nextKey!!, loadSize = 2, placeholdersEnabled = false)
        ) as PagingSource.LoadResult.Page
        assertEquals(listOf(5L), third.data.single().expenses.map { it.id })
        assertNull(third.nextKey)
    }

    @Test
    fun emptyResultHasNoNextKey() = runTest {
        val source = sourceFor(emptyList())

        val page = source.load(
            PagingSource.LoadParams.Refresh(key = null, loadSize = 10, placeholdersEnabled = false)
        ) as PagingSource.LoadResult.Page<Int, com.spendwise.domain.TransactionDay>

        assertEquals(0, page.data.size)
        assertNull(page.nextKey)
    }

    private fun sourceFor(expenses: List<Expense>): DayGroupedTransactionPagingSource =
        DayGroupedTransactionPagingSource(
            loadExpenses = { offset, limit -> expenses.drop(offset).take(limit) },
            timeZone = TimeZone.UTC
        )

    private fun expense(id: Long, date: LocalDate): Expense = Expense(
        id = id,
        originalAmountCents = 100,
        originalCurrencyCode = "USD",
        baseAmountCents = 100,
        baseCurrencyCode = "USD",
        exchangeRate = 1.0,
        categoryId = 1,
        note = "",
        tags = emptyList(),
        spentAtMillis = date.atStartOfDayIn(TimeZone.UTC).toEpochMilliseconds(),
        createdAtMillis = 0L,
        updatedAtMillis = 0L
    )
}
