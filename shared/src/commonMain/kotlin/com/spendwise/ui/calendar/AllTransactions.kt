package com.spendwise.ui.calendar

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.paging.compose.collectAsLazyPagingItems
import com.spendwise.domain.Expense
import com.spendwise.ui.AllTransactionsUiState
import com.spendwise.ui.components.PagedTransactionsByDateList
import com.spendwise.ui.components.TinyTopAppBar
import com.spendwise.ui.components.TransactionFiltersPanel
import org.jetbrains.compose.resources.stringResource
import spendwise.shared.generated.resources.Res
import spendwise.shared.generated.resources.all_transactions
import spendwise.shared.generated.resources.back

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun AllTransactions(
    state: AllTransactionsUiState,
    viewModel: AllTransactionsViewModel,
    onBack: () -> Unit,
    onExpenseClick: (Expense) -> Unit,
    modifier: Modifier = Modifier
) {
    val categoryById = remember(state.categories) {
        state.categories.associateBy { it.id }
    }
    val transactionListState = rememberLazyListState()
    val transactionItems = viewModel.transactions.collectAsLazyPagingItems()

    DisposableEffect(viewModel) {
        viewModel.setActive(true)
        onDispose { viewModel.setActive(false) }
    }

    Scaffold(
        modifier = modifier.fillMaxSize(),
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            TinyTopAppBar(
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(Res.string.back))
                    }
                },
                title = {
                    Text(
                        stringResource(Res.string.all_transactions),
                        style = MaterialTheme.typography.headlineMedium,
                        fontWeight = FontWeight.SemiBold
                    )
                }
            )
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(top = padding.calculateTopPadding(), start = 12.dp, end = 12.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            TransactionFiltersPanel(
                categories = state.categories,
                tags = state.tags,
                filters = state.transactionFilters,
                isCollapsed = false,
                currencyFormat = state.baseCurrency,
                onTagClick = viewModel::toggleTagFilter,
                onQueryChange = viewModel::updateTransactionQuery,
                onCategoryChange = viewModel::updateTransactionCategory,
                onMinAmountChange = viewModel::updateTransactionMinAmount,
                singleLineCategories = true
            )
            Spacer(modifier = Modifier.height(8.dp))
            TotalRow(
                total = state.filteredTotalBaseAmountCents,
                transactionCount = state.filteredTransactionCount,
                currencyFormat = state.baseCurrency
            )
            PagedTransactionsByDateList(
                transactionItems = transactionItems,
                categoryById = categoryById,
                currencyFormat = state.baseCurrency,
                onExpenseClick = onExpenseClick,
                listState = transactionListState,
                modifier = Modifier.weight(1f)
            )
        }
    }
}
