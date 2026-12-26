package com.spendwise.ui.calendar

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.spendwise.data.ExpenseRepository
import com.spendwise.data.ExpenseWindow
import com.spendwise.domain.ExpenseEntry
import com.spendwise.domain.SpendWiseSnapshot
import com.spendwise.domain.TagParser
import com.spendwise.domain.TransactionFilters
import com.spendwise.domain.prepareExpenseEntries
import com.spendwise.ui.CalendarData
import com.spendwise.ui.CalendarUiState
import com.spendwise.ui.components.ReportPeriod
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
import kotlinx.coroutines.flow.map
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
class CalendarViewModel(
    private val repository: ExpenseRepository
) : ViewModel() {
    private val timeZone: TimeZone = TimeZone.currentSystemDefault()

    private val _uiState = MutableStateFlow(CalendarUiState())
    val uiState: StateFlow<CalendarUiState> = _uiState.asStateFlow()

    /** The period currently displayed. Changing it re-subscribes to a narrower database query. */
    private val requestedWindow = MutableStateFlow(windowFor(_uiState.value))
    private val selectedTagsFlow = MutableStateFlow(_uiState.value.transactionFilters.selectedTags)

    /** Expenses for [requestedWindow], prepared once per emission so filtering is allocation-free. */
    private var entries: List<ExpenseEntry> = emptyList()
    private var matchingTagExpenseIds: Set<Long>? = null
    private var lastSnapshot: SpendWiseSnapshot? = null

    private var queryRefreshJob: Job? = null
    private var collectionJob: Job? = null
    private var hasLoaded = false

    /** Recently visited windows so navigating back and forth is instant. */
    private val entryCache = CalendarWindowCache()

    /**
     * Starts/stops database observation based on screen visibility. The view model is
     * activity-scoped, so without this it would keep querying and rebuilding after leaving
     * the Calendar tab.
     */
    fun setActive(active: Boolean) {
        if (active) {
            if (!hasLoaded) {
                _uiState.update { it.copy(isLoading = true) }
            }
            if (collectionJob == null) {
                collectionJob = viewModelScope.launch { collectWindowSnapshots() }
            }
        } else {
            collectionJob?.cancel()
            collectionJob = null
            entryCache.clear()
            lastSnapshot = null
            matchingTagExpenseIds = null
            _uiState.update { it.copy(isLoading = false) }
        }
    }

    private suspend fun collectWindowSnapshots() {
        requestedWindow
            .flatMapLatest { window ->
                var isFirstSnapshotEmission = true
                val snapshots = repository.observeSnapshot(window).map { snapshot ->
                    val first = isFirstSnapshotEmission
                    isFirstSnapshotEmission = false
                    SnapshotEmission(snapshot, first)
                }
                val matchingIds = selectedTagsFlow.flatMapLatest { tags ->
                    if (tags.isEmpty()) {
                        flowOf<Set<Long>?>(null)
                    } else {
                        repository.observeExpenseIdsForTags(tags, window)
                    }
                }
                combine(snapshots, matchingIds) { snapshotEmission, ids ->
                    WindowEmission(
                        window = window,
                        snapshot = snapshotEmission.snapshot,
                        isFirstSnapshotEmission = snapshotEmission.isFirstEmission,
                        matchingTagExpenseIds = ids
                    )
                }
            }
            .collect { emission ->
                val window = emission.window
                if (requestedWindow.value != window) return@collect
                val snapshot = emission.snapshot
                val snapshotChanged = snapshot !== lastSnapshot
                if (snapshotChanged) {
                    val prepared = withContext(Dispatchers.Default) {
                        prepareExpenseEntries(snapshot.expenses, timeZone)
                    }
                    // A newer period superseded this one while the data was being prepared.
                    if (requestedWindow.value != window) return@collect
                    hasLoaded = true
                    entries = prepared
                    lastSnapshot = snapshot
                    // A fresh database emission means other cached windows may be stale too.
                    entryCache.put(window, prepared, clearOthers = !emission.isFirstSnapshotEmission)
                }
                queryRefreshJob?.cancel()
                matchingTagExpenseIds = emission.matchingTagExpenseIds
                val baseCurrency = currencyDisplayFormat(snapshot.settings.baseCurrencyCode)
                _uiState.update { state ->
                    state.copy(
                        categories = snapshot.categories,
                        tags = snapshot.tags,
                        baseCurrency = baseCurrency,
                        calendarData = CalendarDataBuilder.build(
                            entries = entries,
                            period = state.selectedPeriod,
                            month = state.selectedMonth,
                            filters = state.transactionFilters,
                            matchingTagExpenseIds = matchingTagExpenseIds
                        ),
                        isLoading = false
                    )
                }
            }
    }

    private data class SnapshotEmission(
        val snapshot: SpendWiseSnapshot,
        val isFirstEmission: Boolean
    )

    private data class WindowEmission(
        val window: ExpenseWindow,
        val snapshot: SpendWiseSnapshot,
        val isFirstSnapshotEmission: Boolean,
        val matchingTagExpenseIds: Set<Long>?
    )

    fun selectMonth(month: LocalDate) = changePeriod(selectedMonth = month.firstDayOfMonth())

    fun previousMonth() = changePeriod(selectedMonth = _uiState.value.selectedMonth.minus(1, DateTimeUnit.MONTH))

    fun nextMonth() = changePeriod(selectedMonth = _uiState.value.selectedMonth.plus(1, DateTimeUnit.MONTH))

    fun previousYear() = changePeriod(selectedMonth = _uiState.value.selectedMonth.minus(1, DateTimeUnit.YEAR))

    fun nextYear() = changePeriod(selectedMonth = _uiState.value.selectedMonth.plus(1, DateTimeUnit.YEAR))

    fun selectPeriod(period: ReportPeriod) = changePeriod(selectedPeriod = period)

    fun resetToToday() {
        val today = today()
        changePeriod(selectedMonth = today.firstDayOfMonth(), selectedDate = today)
    }

    fun selectDate(date: LocalDate) {
        _uiState.update { it.copy(selectedDate = date) }
    }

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

    fun updateTransactionCategory(categoryId: Long?) {
        updateFilters { it.copy(categoryId = categoryId) }
    }

    fun updateTransactionQuery(value: String) {
        updateFilters(debounce = true) { it.copy(query = value) }
    }

    fun updateTransactionMinAmount(minAmountCents: Long) {
        updateFilters { it.copy(minAmountCents = minAmountCents) }
    }

    private fun changePeriod(
        selectedMonth: LocalDate = _uiState.value.selectedMonth,
        selectedDate: LocalDate = _uiState.value.selectedDate,
        selectedPeriod: ReportPeriod = _uiState.value.selectedPeriod
    ) {
        queryRefreshJob?.cancel()
        val newWindow = windowFor(selectedPeriod, selectedMonth)
        val windowChanged = newWindow != requestedWindow.value
        val cachedEntries = if (windowChanged) entryCache[newWindow] else null

        if (windowChanged) {
            entries = cachedEntries ?: emptyList()
            matchingTagExpenseIds = null
        }
        _uiState.update { current ->
            val next = current.copy(
                selectedMonth = selectedMonth,
                selectedDate = selectedDate,
                selectedPeriod = selectedPeriod
            )
            when {
                !windowChanged -> next
                cachedEntries != null -> next.copy(
                    calendarData = CalendarDataBuilder.build(
                        entries = cachedEntries,
                        period = selectedPeriod,
                        month = selectedMonth,
                        filters = current.transactionFilters,
                        matchingTagExpenseIds = matchingTagExpenseIds
                    ),
                    isLoading = false
                )
                else -> next.copy(calendarData = CalendarData(), isLoading = true)
            }
        }
        if (windowChanged) {
            requestedWindow.value = newWindow
        }
    }

    private fun updateFilters(
        debounce: Boolean = false,
        transform: (TransactionFilters) -> TransactionFilters
    ) {
        _uiState.update { state ->
            val filters = transform(state.transactionFilters)
            val next = state.copy(transactionFilters = filters)
            if (debounce) {
                next
            } else {
                next.copy(
                    calendarData = CalendarDataBuilder.build(
                        entries = entries,
                        period = next.selectedPeriod,
                        month = next.selectedMonth,
                        filters = filters,
                        matchingTagExpenseIds = matchingTagExpenseIds
                    )
                )
            }
        }
        queryRefreshJob?.cancel()
        if (!debounce) return

        queryRefreshJob = viewModelScope.launch {
            delay(QUERY_DEBOUNCE_MILLIS)
            val state = _uiState.value
            val snapshotEntries = entries
            val snapshotTagIds = matchingTagExpenseIds
            val data = withContext(Dispatchers.Default) {
                CalendarDataBuilder.build(
                    entries = snapshotEntries,
                    period = state.selectedPeriod,
                    month = state.selectedMonth,
                    filters = state.transactionFilters,
                    matchingTagExpenseIds = snapshotTagIds
                )
            }
            _uiState.update { current ->
                val isStillCurrent = entries === snapshotEntries &&
                    matchingTagExpenseIds == snapshotTagIds &&
                    current.transactionFilters == state.transactionFilters &&
                    current.selectedMonth == state.selectedMonth &&
                    current.selectedPeriod == state.selectedPeriod
                if (isStillCurrent) current.copy(calendarData = data) else current
            }
        }
    }

    private fun windowFor(state: CalendarUiState): ExpenseWindow =
        windowFor(state.selectedPeriod, state.selectedMonth)

    private fun windowFor(period: ReportPeriod, month: LocalDate): ExpenseWindow {
        val start = when (period) {
            ReportPeriod.Month -> month.firstDayOfMonth()
            ReportPeriod.Annual -> LocalDate(month.year, 1, 1)
        }
        val end = when (period) {
            ReportPeriod.Month -> start.plus(1, DateTimeUnit.MONTH)
            ReportPeriod.Annual -> start.plus(1, DateTimeUnit.YEAR)
        }
        return ExpenseWindow(
            startMillis = start.atStartOfDayIn(timeZone).toEpochMilliseconds(),
            endMillis = end.atStartOfDayIn(timeZone).toEpochMilliseconds()
        )
    }

    private companion object {
        const val QUERY_DEBOUNCE_MILLIS = 120L
    }
}
