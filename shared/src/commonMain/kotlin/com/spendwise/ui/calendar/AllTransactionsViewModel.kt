package com.spendwise.ui.calendar

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.paging.Pager
import androidx.paging.PagingConfig
import androidx.paging.PagingData
import androidx.paging.cachedIn
import com.spendwise.data.ExpenseRepository
import com.spendwise.domain.TagParser
import com.spendwise.domain.TransactionDay
import com.spendwise.domain.TransactionFilters
import com.spendwise.ui.AllTransactionsUiState
import com.spendwise.ui.components.currencyDisplayFormat
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

@OptIn(ExperimentalCoroutinesApi::class)
class AllTransactionsViewModel(
    private val repository: ExpenseRepository
) : ViewModel() {
    private val _uiState = MutableStateFlow(AllTransactionsUiState())
    val uiState: StateFlow<AllTransactionsUiState> = _uiState.asStateFlow()

    private val activeFlow = MutableStateFlow(false)
    private val activeFilters = MutableStateFlow(TransactionFilters())
    private var queryDebounceJob: Job? = null

    private data class TransactionRequest(
        val filters: TransactionFilters,
        val version: String
    )

    private val filtersRequest: Flow<TransactionFilters?> =
        combine(activeFlow, activeFilters) { active, filters ->
            if (active) filters else null
        }.distinctUntilChanged()

    private val pagingRequest: Flow<TransactionRequest?> =
        combine(activeFlow, activeFilters) { active, filters ->
            if (active) filters else null
        }
            .distinctUntilChanged()
            .flatMapLatest { filters ->
                if (filters == null) {
                    flowOf(null)
                } else {
                    repository.observeTransactionChangeVersion().map { version ->
                        TransactionRequest(filters, version)
                    }
                }
            }

    val transactions: Flow<PagingData<TransactionDay>> = pagingRequest
        .flatMapLatest { request ->
            if (request == null) {
                flowOf(PagingData.empty<TransactionDay>())
            } else {
                Pager(
                    config = PagingConfig(
                        pageSize = TRANSACTIONS_PAGE_SIZE,
                        prefetchDistance = TRANSACTIONS_PREFETCH_DISTANCE,
                        initialLoadSize = TRANSACTIONS_INITIAL_LOAD_SIZE,
                        enablePlaceholders = false
                    ),
                    pagingSourceFactory = { repository.transactionsPagingSource(request.filters) }
                ).flow
            }
        }
        .cachedIn(viewModelScope)

    init {
        viewModelScope.launch {
            activeFlow
                .filter { it }
                .flatMapLatest { repository.observeEditorSnapshot() }
                .collect { editor ->
                    _uiState.update { state ->
                        state.copy(
                            categories = editor.categories,
                            tags = editor.tags,
                            baseCurrency = currencyDisplayFormat(editor.baseCurrencyCode)
                        )
                    }
                }
        }
        viewModelScope.launch {
            filtersRequest
                .flatMapLatest { filters ->
                    if (filters == null) {
                        emptyFlow()
                    } else {
                        repository.observeTransactionTotals(filters)
                    }
                }
                .collect { totals ->
                    _uiState.update { state ->
                        state.copy(
                            filteredTransactionCount = totals.expenseCount,
                            filteredTotalBaseAmountCents = totals.totalBaseAmountCents
                        )
                    }
                }
        }
    }

    fun setActive(active: Boolean) {
        activeFlow.value = active
    }

    fun toggleTagFilter(tag: String) {
        val normalized = TagParser.normalize(tag)
        val currentTags = _uiState.value.transactionFilters.selectedTags
        val nextTags = if (normalized in currentTags) {
            currentTags - normalized
        } else {
            currentTags + normalized
        }
        applyFiltersImmediate { it.copy(selectedTags = nextTags) }
    }

    fun showOnlyTag(tag: String) {
        val normalized = TagParser.normalize(tag)
        val nextTags = if (normalized.isBlank()) emptySet() else setOf(normalized)
        applyFiltersImmediate { TransactionFilters(selectedTags = nextTags) }
    }

    fun updateTransactionQuery(value: String) {
        _uiState.update { state ->
            state.copy(transactionFilters = state.transactionFilters.copy(query = value))
        }
        queryDebounceJob?.cancel()
        queryDebounceJob = viewModelScope.launch {
            delay(QUERY_DEBOUNCE_MILLIS)
            activeFilters.update { filters ->
                filters.copy(query = _uiState.value.transactionFilters.query)
            }
        }
    }

    fun updateTransactionCategory(categoryId: Long?) {
        applyFiltersImmediate { it.copy(categoryId = categoryId) }
    }

    fun updateTransactionMinAmount(minAmountCents: Long) {
        applyFiltersImmediate { it.copy(minAmountCents = minAmountCents) }
    }

    private fun applyFiltersImmediate(transform: (TransactionFilters) -> TransactionFilters) {
        queryDebounceJob?.cancel()
        val nextFilters = transform(_uiState.value.transactionFilters)
        _uiState.update { it.copy(transactionFilters = nextFilters) }
        activeFilters.value = nextFilters
    }

    private companion object {
        const val QUERY_DEBOUNCE_MILLIS = 120L
        const val TRANSACTIONS_PAGE_SIZE = 40
        const val TRANSACTIONS_PREFETCH_DISTANCE = 15
        const val TRANSACTIONS_INITIAL_LOAD_SIZE = 60
    }
}
