package com.spendwise.data

import androidx.paging.PagingSource
import androidx.paging.PagingState
import com.spendwise.domain.Expense
import com.spendwise.domain.TransactionDay
import kotlinx.coroutines.CancellationException
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import kotlin.time.Instant

/**
 * Offset paging source that always returns complete local-date groups so the UI can show one
 * section per day with an exact daily total, even when a day spans a page boundary.
 */
internal class DayGroupedTransactionPagingSource(
    private val loadExpenses: suspend (offset: Int, limit: Int) -> List<Expense>,
    private val timeZone: TimeZone
) : PagingSource<Int, TransactionDay>() {

    override suspend fun load(params: LoadParams<Int>): LoadResult<Int, TransactionDay> {
        return try {
            val startOffset = params.key ?: 0
            val pageSize = params.loadSize
            val firstBatch = loadExpenses(startOffset, pageSize)
            if (firstBatch.isEmpty()) {
                return LoadResult.Page(data = emptyList(), prevKey = null, nextKey = null)
            }

            val collected = ArrayList<Expense>(firstBatch.size + pageSize)
            collected += firstBatch
            var readOffset = startOffset + firstBatch.size
            var nextKey: Int? = null

            if (firstBatch.size >= pageSize) {
                val boundaryDate = firstBatch.last().localDate(timeZone)
                var boundaryConfirmed = false
                var exhausted = false
                while (!boundaryConfirmed && !exhausted) {
                    val extra = loadExpenses(readOffset, pageSize)
                    if (extra.isEmpty()) {
                        exhausted = true
                        break
                    }
                    var consumed = 0
                    for (expense in extra) {
                        if (expense.localDate(timeZone) == boundaryDate) {
                            collected += expense
                            consumed++
                        } else {
                            boundaryConfirmed = true
                            break
                        }
                    }
                    readOffset += consumed
                    if (!boundaryConfirmed && extra.size < pageSize) {
                        exhausted = true
                    }
                }
                nextKey = if (exhausted) null else readOffset
            }

            LoadResult.Page(
                data = groupExpensesIntoDays(collected, timeZone),
                prevKey = null,
                nextKey = nextKey
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            LoadResult.Error(e)
        }
    }

    override fun getRefreshKey(state: PagingState<Int, TransactionDay>): Int? = null
}

internal fun groupExpensesIntoDays(
    expenses: List<Expense>,
    timeZone: TimeZone
): List<TransactionDay> {
    if (expenses.isEmpty()) return emptyList()
    val days = ArrayList<TransactionDay>()
    var bucketDate: LocalDate? = null
    var bucketExpenses = ArrayList<Expense>()
    var bucketTotal = 0L

    fun flushBucket() {
        val date = bucketDate ?: return
        days += TransactionDay(
            date = date,
            totalBaseAmountCents = bucketTotal,
            expenses = bucketExpenses
        )
        bucketExpenses = ArrayList()
        bucketTotal = 0L
    }

    for (expense in expenses) {
        val date = expense.localDate(timeZone)
        if (date != bucketDate) {
            flushBucket()
            bucketDate = date
        }
        bucketExpenses += expense
        bucketTotal += expense.baseAmountCents
    }
    flushBucket()
    return days
}

private fun Expense.localDate(timeZone: TimeZone): LocalDate =
    Instant.fromEpochMilliseconds(spentAtMillis).toLocalDateTime(timeZone).date
