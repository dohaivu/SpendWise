package com.spendwise.ui.reports

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.spendwise.data.ExpenseRepository
import com.spendwise.data.ExpenseWindow
import com.spendwise.domain.Expense
import com.spendwise.domain.ExpenseEntry
import com.spendwise.domain.ExpenseMatcher
import com.spendwise.domain.ReportAggregator
import com.spendwise.domain.ReportSummary
import com.spendwise.domain.SpendWiseSnapshot
import com.spendwise.domain.TagParser
import com.spendwise.domain.TransactionFilters
import com.spendwise.domain.monthKey
import com.spendwise.domain.prepareExpenseEntries
import com.spendwise.ui.DateTransactionListItem
import com.spendwise.ui.ReportUiState
import com.spendwise.ui.components.currencyDisplayFormat
import com.spendwise.ui.firstDayOfMonth
import com.spendwise.ui.today
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.atStartOfDayIn
import kotlinx.datetime.minus
import kotlinx.datetime.plus

@OptIn(ExperimentalCoroutinesApi::class)
class ReportViewModel(
    private val repository: ExpenseRepository
) : ViewModel() {
    private val timeZone: TimeZone = TimeZone.currentSystemDefault()

    private val _uiState = MutableStateFlow(ReportUiState())
    val uiState: StateFlow<ReportUiState> = _uiState.asStateFlow()

    /**
     * The selected year plus the previous year: the annual report needs the current year and the
     * category detail chart needs up to twelve trailing months.
     */
    private val requestedWindow = MutableStateFlow(windowFor(_uiState.value.selectedMonth))
    private val selectedTagsFlow = MutableStateFlow(_uiState.value.transactionFilters.selectedTags)

    /** Expenses for [requestedWindow], prepared once per emission. */
    private var entries: List<ExpenseEntry> = emptyList()

    /** Entries indexed by `year * 100 + month` so category detail lookups don't scan history. */
    private var entriesByMonth: Map<Int, List<ExpenseEntry>> = emptyMap()
    private var matchingTagExpenseIds: Set<Long>? = null
    private var lastSnapshot: SpendWiseSnapshot? = null

    private var reportBuildJob: Job? = null
    private var collectionJob: Job? = null
    private var stopJob: Job? = null
    private var activeCount = 0
    private var hasLoaded = false

    /**
     * Keeps expensive reporting queries active only while a report screen is visible.
     * Counts overlapping report routes and delays stopping so navigating between Report,
     * Annual Report and Category Report does not trigger a reload.
     */
    fun setActive(active: Boolean) {
        if (active) {
            activeCount++
            stopJob?.cancel()
            stopJob = null
            if (collectionJob == null) {
                if (!hasLoaded) {
                    _uiState.update { it.copy(isLoading = true) }
                }
                collectionJob = viewModelScope.launch { collectReportSnapshots() }
            }
        } else {
            activeCount = (activeCount - 1).coerceAtLeast(0)
            if (activeCount == 0) {
                stopJob?.cancel()
                stopJob = viewModelScope.launch {
                    delay(STOP_TIMEOUT_MILLIS)
                    if (activeCount == 0) stopCollection()
                }
            }
        }
    }

    private fun stopCollection() {
        collectionJob?.cancel()
        collectionJob = null
        reportBuildJob?.cancel()
        reportBuildJob = null
        lastSnapshot = null
        matchingTagExpenseIds = null
        _uiState.update { it.copy(isLoading = false) }
    }

    private suspend fun collectReportSnapshots() {
        requestedWindow
            .flatMapLatest { window ->
                val snapshots = repository.observeSnapshot(window)
                val matchingIds = selectedTagsFlow.flatMapLatest { tags ->
                    if (tags.isEmpty()) {
                        flowOf<Set<Long>?>(null)
                    } else {
                        repository.observeExpenseIdsForTags(tags, window)
                    }
                }
                combine(snapshots, matchingIds) { snapshot, ids ->
                    ReportEmission(window, snapshot, ids)
                }
            }
            .collect { emission ->
                val window = emission.window
                if (requestedWindow.value != window) return@collect
                val snapshot = emission.snapshot
                val snapshotChanged = snapshot !== lastSnapshot
                if (snapshotChanged) {
                    val (prepared, byMonth) = withContext(Dispatchers.Default) {
                        val preparedEntries = prepareExpenseEntries(snapshot.expenses, timeZone)
                        preparedEntries to groupEntriesByMonth(preparedEntries)
                    }
                    // A newer year superseded this one while the data was being prepared.
                    if (requestedWindow.value != window) return@collect
                    entries = prepared
                    entriesByMonth = byMonth
                    lastSnapshot = snapshot
                    hasLoaded = true
                    val baseCurrency = currencyDisplayFormat(snapshot.settings.baseCurrencyCode)
                    _uiState.update { state ->
                        state.copy(
                            categories = snapshot.categories,
                            tags = snapshot.tags,
                            baseCurrency = baseCurrency
                        )
                    }
                }
                matchingTagExpenseIds = emission.matchingTagExpenseIds
                refreshReport()
            }
    }

    private data class ReportEmission(
        val window: ExpenseWindow,
        val snapshot: SpendWiseSnapshot,
        val matchingTagExpenseIds: Set<Long>?
    )

    fun previousMonth() = changePeriod(_uiState.value.selectedMonth.minus(1, DateTimeUnit.MONTH))

    fun nextMonth() = changePeriod(_uiState.value.selectedMonth.plus(1, DateTimeUnit.MONTH))

    fun previousYear() = changePeriod(_uiState.value.selectedMonth.minus(1, DateTimeUnit.YEAR))

    fun nextYear() = changePeriod(_uiState.value.selectedMonth.plus(1, DateTimeUnit.YEAR))

    fun resetToCurrentPeriod() = changePeriod(today().firstDayOfMonth())

    fun selectMonth(month: LocalDate) = changePeriod(month.firstDayOfMonth())

    fun toggleTagFilter(tag: String) {
        val normalized = TagParser.normalize(tag)
        val currentTags = _uiState.value.transactionFilters.selectedTags
        val nextTags = if (normalized in currentTags) {
            currentTags - normalized
        } else {
            currentTags + normalized
        }
        matchingTagExpenseIds = null
        selectedTagsFlow.value = nextTags
        updateFilters { it.copy(selectedTags = nextTags) }
    }

    fun updateTransactionQuery(value: String) {
        updateFilters(debounce = true) { it.copy(query = value) }
    }

    fun updateTransactionCategory(categoryId: Long?) {
        updateFilters { it.copy(categoryId = categoryId) }
    }

    fun updateTransactionMinAmount(minAmountCents: Long) {
        updateFilters { it.copy(minAmountCents = minAmountCents) }
    }

    fun openReportCategory(categoryId: Long) {
        _uiState.update { it.copy(selectedReportCategoryId = categoryId) }
    }

    fun closeReportCategory() {
        _uiState.update { it.copy(selectedReportCategoryId = null) }
    }

    /**
     * Transactions of one category for one month, backed by the month-indexed entries.
     * Callers should memoize this against [ReportUiState.report], filters and the selected month.
     */
    fun getCategoryTransactions(categoryId: Long, month: LocalDate): List<DateTransactionListItem> {
        val monthEntries = entriesByMonth[month.monthKey()] ?: return emptyList()
        val matcher = ExpenseMatcher.of(
            _uiState.value.transactionFilters.copy(categoryId = null),
            matchingTagExpenseIds
        )
        val items = ArrayList<DateTransactionListItem>()

        var bucketDate: LocalDate? = null
        var bucketExpenses = ArrayList<Expense>()
        var bucketTotal = 0L

        fun flushBucket() {
            val date = bucketDate ?: return
            items += DateTransactionListItem(date, bucketTotal, bucketExpenses)
            bucketExpenses = ArrayList()
            bucketTotal = 0L
        }

        for (entry in monthEntries) {
            if (entry.expense.categoryId != categoryId) continue
            if (!matcher.matches(entry)) continue

            if (entry.date != bucketDate) {
                flushBucket()
                bucketDate = entry.date
            }
            bucketExpenses += entry.expense
            bucketTotal += entry.expense.baseAmountCents
        }
        flushBucket()

        return items
    }

    private fun changePeriod(selectedMonth: LocalDate) {
        val newWindow = windowFor(selectedMonth)
        val windowChanged = newWindow != requestedWindow.value
        if (windowChanged) {
            reportBuildJob?.cancel()
            matchingTagExpenseIds = null
            _uiState.update {
                it.copy(
                    selectedMonth = selectedMonth,
                    report = ReportSummary(),
                    isLoading = true
                )
            }
            requestedWindow.value = newWindow
        } else {
            _uiState.update { it.copy(selectedMonth = selectedMonth) }
            refreshReport()
        }
    }

    private fun updateFilters(
        debounce: Boolean = false,
        transform: (TransactionFilters) -> TransactionFilters
    ) {
        _uiState.update { state ->
            state.copy(transactionFilters = transform(state.transactionFilters))
        }
        refreshReport(debounce = debounce)
    }

    private fun refreshReport(debounce: Boolean = false) {
        reportBuildJob?.cancel()
        reportBuildJob = viewModelScope.launch {
            if (debounce) delay(QUERY_DEBOUNCE_MILLIS)
            val state = _uiState.value
            val snapshotEntries = entries
            val snapshotTagIds = matchingTagExpenseIds
            val report = withContext(Dispatchers.Default) {
                summarize(state, snapshotEntries, snapshotTagIds)
            }
            _uiState.update { current ->
                val isStillCurrent = entries === snapshotEntries &&
                    matchingTagExpenseIds == snapshotTagIds &&
                    current.transactionFilters == state.transactionFilters &&
                    current.selectedMonth == state.selectedMonth
                if (isStillCurrent) {
                    current.copy(report = report, isLoading = false)
                } else {
                    current
                }
            }
        }
    }

    private fun summarize(
        state: ReportUiState,
        entries: List<ExpenseEntry>,
        matchingTagIds: Set<Long>? = matchingTagExpenseIds
    ): ReportSummary =
        ReportAggregator.summarize(
            entries = entries,
            categories = state.categories,
            selectedMonth = state.selectedMonth,
            filters = state.transactionFilters,
            matchingTagExpenseIds = matchingTagIds
        )

    private fun windowFor(month: LocalDate): ExpenseWindow {
        val year = month.year
        val start = LocalDate(year - 1, 1, 1)
        val end = LocalDate(year + 1, 1, 1)
        return ExpenseWindow(
            startMillis = start.atStartOfDayIn(timeZone).toEpochMilliseconds(),
            endMillis = end.atStartOfDayIn(timeZone).toEpochMilliseconds()
        )
    }

    private companion object {
        const val QUERY_DEBOUNCE_MILLIS = 120L
        const val STOP_TIMEOUT_MILLIS = 5_000L
    }
}

internal fun groupEntriesByMonth(entries: List<ExpenseEntry>): Map<Int, List<ExpenseEntry>> {
    if (entries.isEmpty()) return emptyMap()
    val grouped = HashMap<Int, ArrayList<ExpenseEntry>>()
    for (entry in entries) {
        grouped.getOrPut(entry.date.monthKey()) { ArrayList() }.add(entry)
    }
    return grouped
}
