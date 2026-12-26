package com.spendwise.ui.calendar

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.spendwise.data.ExpenseRepository
import com.spendwise.domain.Expense
import com.spendwise.domain.ExpenseEntry
import com.spendwise.domain.ExpenseMatcher
import com.spendwise.domain.SpendWiseSnapshot
import com.spendwise.domain.TagParser
import com.spendwise.domain.TransactionFilters
import com.spendwise.domain.prepareExpenseEntries
import com.spendwise.ui.AllTransactionsUiState
import com.spendwise.ui.CalendarData
import com.spendwise.ui.DateTransactionListItem
import com.spendwise.ui.components.currencyDisplayFormat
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
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone

@OptIn(ExperimentalCoroutinesApi::class)
class AllTransactionsViewModel(
    private val repository: ExpenseRepository
) : ViewModel() {
    private val timeZone: TimeZone = TimeZone.currentSystemDefault()

    private val _uiState = MutableStateFlow(AllTransactionsUiState())
    val uiState: StateFlow<AllTransactionsUiState> = _uiState.asStateFlow()
    private val selectedTagsFlow = MutableStateFlow(_uiState.value.transactionFilters.selectedTags)

    private var entries: List<ExpenseEntry> = emptyList()
    private var matchingTagExpenseIds: Set<Long>? = null
    private var lastSnapshot: SpendWiseSnapshot? = null
    private var dataBuildJob: Job? = null

    init {
        viewModelScope.launch {
            combine(
                repository.observeSnapshot(),
                selectedTagsFlow.flatMapLatest { tags ->
                    if (tags.isEmpty()) {
                        flowOf<Set<Long>?>(null)
                    } else {
                        repository.observeExpenseIdsForTags(tags, window = null)
                    }
                }
            ) { snapshot, ids -> snapshot to ids }
                .collect { (snapshot, ids) ->
                    if (snapshot !== lastSnapshot) {
                        val prepared = withContext(Dispatchers.Default) {
                            prepareExpenseEntries(snapshot.expenses, timeZone)
                        }
                        entries = prepared
                        lastSnapshot = snapshot
                        _uiState.update { state ->
                            state.copy(
                                expenses = snapshot.expenses,
                                categories = snapshot.categories,
                                tags = snapshot.tags,
                                baseCurrency = currencyDisplayFormat(snapshot.settings.baseCurrencyCode)
                            )
                        }
                    }
                    matchingTagExpenseIds = ids
                    refreshData()
                }
        }
    }

    fun toggleTagFilter(tag: String) {
        val normalized = TagParser.normalize(tag)
        val currentTags = _uiState.value.transactionFilters.selectedTags
        val nextTags = if (normalized in currentTags) {
            currentTags - normalized
        } else {
            currentTags + normalized
        }
        applyTagFilter(nextTags)
    }

    fun showOnlyTag(tag: String) {
        val normalized = TagParser.normalize(tag)
        val nextTags = if (normalized.isBlank()) emptySet() else setOf(normalized)
        val tagsChanged = nextTags != selectedTagsFlow.value
        if (tagsChanged) {
            matchingTagExpenseIds = null
            selectedTagsFlow.value = nextTags
        }
        _uiState.update {
            it.copy(
                transactionFilters = TransactionFilters(selectedTags = nextTags)
            )
        }
        if (!tagsChanged) refreshData()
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

    private fun applyTagFilter(nextTags: Set<String>) {
        matchingTagExpenseIds = null
        selectedTagsFlow.value = nextTags
        _uiState.update { state ->
            state.copy(
                transactionFilters = state.transactionFilters.copy(selectedTags = nextTags)
            )
        }
    }

    private fun updateFilters(
        debounce: Boolean = false,
        transform: (TransactionFilters) -> TransactionFilters
    ) {
        _uiState.update { state ->
            state.copy(transactionFilters = transform(state.transactionFilters))
        }
        refreshData(debounce = debounce)
    }

    private fun refreshData(debounce: Boolean = false) {
        dataBuildJob?.cancel()
        dataBuildJob = viewModelScope.launch {
            if (debounce) delay(QUERY_DEBOUNCE_MILLIS)
            val state = _uiState.value
            val snapshotEntries = entries
            val snapshotTagIds = matchingTagExpenseIds
            val data = withContext(Dispatchers.Default) {
                buildAllTransactionsData(
                    entries = snapshotEntries,
                    filters = state.transactionFilters,
                    matchingTagExpenseIds = snapshotTagIds
                )
            }
            _uiState.update { current ->
                val isStillCurrent = entries === snapshotEntries &&
                    matchingTagExpenseIds == snapshotTagIds &&
                    current.transactionFilters == state.transactionFilters
                if (isStillCurrent) current.copy(transactionData = data) else current
            }
        }
    }

    private fun buildAllTransactionsData(
        entries: List<ExpenseEntry>,
        filters: TransactionFilters,
        matchingTagExpenseIds: Set<Long>?
    ): CalendarData {
        val matcher = ExpenseMatcher.of(filters, matchingTagExpenseIds)
        val items = ArrayList<DateTransactionListItem>()
        var transactionCount = 0
        var filteredTotal = 0L

        var bucketDate: LocalDate? = null
        var bucketExpenses = ArrayList<Expense>()
        var bucketTotal = 0L

        fun flushBucket() {
            val date = bucketDate ?: return
            items += DateTransactionListItem(date, bucketTotal, bucketExpenses)
            bucketExpenses = ArrayList()
            bucketTotal = 0L
        }

        for (entry in entries) {
            if (!matcher.matches(entry)) continue
            if (entry.date != bucketDate) {
                flushBucket()
                bucketDate = entry.date
            }
            bucketExpenses += entry.expense
            bucketTotal += entry.expense.baseAmountCents
            transactionCount++
            filteredTotal += entry.expense.baseAmountCents
        }
        flushBucket()

        return CalendarData(
            monthTransactionCount = transactionCount,
            transactionItems = items,
            filteredMonthTotal = filteredTotal
        )
    }

    private companion object {
        const val QUERY_DEBOUNCE_MILLIS = 120L
    }
}
