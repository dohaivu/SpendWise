package com.spendwise.domain

import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime

/**
 * An expense enriched with the values that are expensive to derive: its display date in the
 * current time zone and its accent-free search text.
 *
 * Preparing these once per snapshot keeps filtering and grouping off the hot path (every
 * keystroke, every recomposition) and avoids repeated time zone conversions.
 */
class ExpenseEntry(
    val expense: Expense,
    val date: LocalDate,
    val searchText: String
)

/**
 * Prepares [expenses] for filtering and grouping. The result is sorted by `spentAtMillis`
 * descending so callers can group consecutive entries by date in a single pass.
 */
fun prepareExpenseEntries(expenses: List<Expense>, timeZone: TimeZone): List<ExpenseEntry> {
    val entries = ArrayList<ExpenseEntry>(expenses.size)
    for (expense in expenses) {
        entries += ExpenseEntry(
            expense = expense,
            date = expense.localDate(timeZone),
            searchText = expense.note.removeAccents().lowercase()
        )
    }
    entries.sortWith(
        compareByDescending<ExpenseEntry> { it.expense.spentAtMillis }
            .thenByDescending { it.expense.id }
    )
    return entries
}

/**
 * Pre-normalized [TransactionFilters] so a filter can be applied to many entries without
 * re-normalizing the query each time. Tag matching is resolved by the database via
 * [matchingTagExpenseIds]; when null while tags are selected, nothing matches until loaded.
 */
internal class ExpenseMatcher private constructor(
    private val query: String,
    private val categoryId: Long?,
    private val matchingTagExpenseIds: Set<Long>?,
    private val minAmountCents: Long
) {
    fun matches(entry: ExpenseEntry): Boolean {
        val expense = entry.expense
        if (categoryId != null && expense.categoryId != categoryId) return false
        if (minAmountCents > 0L && expense.baseAmountCents < minAmountCents) return false
        if (matchingTagExpenseIds != null && expense.id !in matchingTagExpenseIds) return false
        if (query.isNotEmpty() && !entry.searchText.contains(query)) return false
        return true
    }

    companion object {
        fun of(
            filters: TransactionFilters,
            matchingTagExpenseIds: Set<Long>? = null
        ): ExpenseMatcher {
            val query = if (filters.query.isBlank()) "" else filters.query.removeAccents().lowercase()
            val allowedTagExpenseIds = when {
                filters.selectedTags.isEmpty() -> null
                else -> matchingTagExpenseIds ?: emptySet()
            }
            return ExpenseMatcher(
                query = query,
                categoryId = filters.categoryId,
                matchingTagExpenseIds = allowedTagExpenseIds,
                minAmountCents = filters.minAmountCents
            )
        }
    }
}

private fun Expense.localDate(timeZone: TimeZone): LocalDate =
    kotlin.time.Instant.fromEpochMilliseconds(spentAtMillis).toLocalDateTime(timeZone).date
