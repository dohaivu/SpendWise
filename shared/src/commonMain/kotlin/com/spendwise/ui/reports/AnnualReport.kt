package com.spendwise.ui.reports

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.spendwise.domain.MonthlyExpenseTotal
import com.spendwise.ui.ReportUiState
import com.spendwise.ui.components.AppHorizontalDivider
import com.spendwise.ui.components.CurrencyDisplayFormat
import com.spendwise.ui.components.MoneyText
import com.spendwise.ui.monthColor
import com.spendwise.ui.components.TinyTopAppBar
import com.spendwise.ui.components.TransactionFiltersMenu
import com.spendwise.ui.components.YearHeader
import com.spendwise.ui.components.currencyDisplayFormat
import com.spendwise.ui.localizedMonthName
import kotlinx.datetime.LocalDate
import org.jetbrains.compose.resources.stringResource
import spendwise.shared.generated.resources.Res
import spendwise.shared.generated.resources.*

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun AnnualReport(
    state: ReportUiState,
    reportViewModel: ReportViewModel,
    modifier: Modifier = Modifier,
    onBack: () -> Unit,
    onMonthClick: (LocalDate) -> Unit
) {
    val year = state.selectedMonth.year
    val monthlyTotals = state.report.annualMonthlyTotals
    val total = remember(monthlyTotals) { monthlyTotals.sumOf { it.totalBaseAmountCents } }
    val averageAmount = remember(monthlyTotals) { activeMonthlyAverage(monthlyTotals) }

    DisposableEffect(reportViewModel) {
        reportViewModel.setActive(ReportRouteKind.AnnualReport, true)
        onDispose { reportViewModel.setActive(ReportRouteKind.AnnualReport, false) }
    }

    Scaffold(
        modifier = modifier.fillMaxSize(),
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            TinyTopAppBar(
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.Default.ArrowBack, contentDescription = stringResource(Res.string.back))
                    }
                },
                title = {
                    Text(
                        stringResource(Res.string.annual_report),
                        style = MaterialTheme.typography.headlineMedium,
                        fontWeight = FontWeight.SemiBold
                    )
                },
                actions = {
                    TransactionFiltersMenu(
                        categories = state.categories,
                        tags = state.tags,
                        filters = state.transactionFilters,
                        currencyFormat = state.baseCurrency,
                        onTagClick = reportViewModel::toggleTagFilter,
                        onQueryChange = reportViewModel::updateTransactionQuery,
                        onCategoryChange = reportViewModel::updateTransactionCategory,
                        onMinAmountChange = reportViewModel::updateTransactionMinAmount
                    )
                }
            )
        }
    ) { padding ->
        Column(modifier = Modifier.fillMaxSize().padding(top = padding.calculateTopPadding())) {
            if (state.isLoading) {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth().height(2.dp))
            }
            Column(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp),
                verticalArrangement = Arrangement.spacedBy(20.dp)
            ) {
                YearHeader(
                    year = year,
                    onPreviousYear = reportViewModel::previousYear,
                    onNextYear = reportViewModel::nextYear,
                    onCurrentYear = reportViewModel::resetToCurrentPeriod
                )
                AnnualColumnChart(
                    rows = monthlyTotals,
                    averageAmount = averageAmount,
                    currencyFormat = state.baseCurrency,
                    modifier = Modifier.fillMaxWidth().height(230.dp)
                )
            }
            AnnualTotalRow(total = total, averageAmount = averageAmount, currencyFormat = state.baseCurrency)
            SectionDivider()
            LazyColumn(modifier = Modifier.weight(1f).fillMaxWidth()) {
                items(monthlyTotals, key = { it.monthNumber }) { row ->
                    AnnualMonthRow(
                        row = row,
                        currencyFormat = state.baseCurrency,
                        onClick = { onMonthClick(LocalDate(year, row.monthNumber, 1)) }
                    )
                    AppHorizontalDivider()
                }
            }
        }
    }
}

@Composable
private fun AnnualColumnChart(
    rows: List<MonthlyExpenseTotal>,
    averageAmount: Long,
    currencyFormat: CurrencyDisplayFormat,
    modifier: Modifier = Modifier
) {
    val maxAmount = remember(rows) { rows.maxOfOrNull { it.totalBaseAmountCents } ?: 0L }
    val axisMax = maxAmount.coerceAtLeast(1L)
    val gridValues = remember(axisMax) {
        listOf(axisMax, axisMax * 3 / 4, axisMax / 2, axisMax / 4, 0L)
    }
    val gridColor = MaterialTheme.colorScheme.outline.copy(alpha = 0.38f)
    val averageLineColor = MaterialTheme.colorScheme.error.copy(alpha = 0.85f)
    val labelColor = MaterialTheme.colorScheme.onSurfaceVariant

    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(modifier = Modifier.weight(1f)) {
            Column(
                modifier = Modifier.width(36.dp).fillMaxSize(),
                verticalArrangement = Arrangement.SpaceBetween,
                horizontalAlignment = Alignment.End
            ) {
                gridValues.forEach { value ->
                    Text(
                        text = currencyFormat.formatCompact(value),
                        color = labelColor,
                        style = MaterialTheme.typography.labelMedium,
                        maxLines = 1
                    )
                }
            }
            Spacer(Modifier.width(4.dp))
            Canvas(modifier = Modifier.weight(1f).fillMaxSize()) {
                val gridCount = 4
                val chartHeight = size.height
                val chartWidth = size.width
                for (index in 0..gridCount) {
                    val y = chartHeight * index / gridCount
                    drawLine(
                        color = gridColor,
                        start = Offset(0f, y),
                        end = Offset(chartWidth, y),
                        strokeWidth = 1f
                    )
                }
                val slotWidth = chartWidth / rows.size.coerceAtLeast(1)
                val barWidth = slotWidth * 0.58f
                rows.forEachIndexed { index, row ->
                    if (row.totalBaseAmountCents > 0L) {
                        val mColor = monthColor(index + 1)
                        val fraction = row.totalBaseAmountCents.toFloat() / axisMax
                        val barHeight = chartHeight * fraction
                        val left = slotWidth * index + (slotWidth - barWidth) / 2f
                        drawRoundRect(
                            color = mColor.copy(alpha = 0.6f),
                            topLeft = Offset(left, chartHeight - barHeight),
                            size = Size(barWidth, barHeight),
                            cornerRadius = CornerRadius(2.dp.toPx(), 2.dp.toPx())
                        )
                    }
                }
                if (averageAmount > 0f) {
                    val averageY = chartHeight -
                        (chartHeight * (averageAmount.toFloat() / axisMax.toFloat()).coerceIn(0f, 1f))
                    drawLine(
                        color = averageLineColor,
                        start = Offset(0f, averageY),
                        end = Offset(chartWidth, averageY),
                        strokeWidth = 2.dp.toPx(),
                        cap = StrokeCap.Round
                    )
                }
            }
        }
        Row(modifier = Modifier.padding(start = 36.dp)) {
            (1..12).forEach { monthNumber ->
                Text(
                    text = monthNumber.toString(),
                    modifier = Modifier.weight(1f),
                    textAlign = TextAlign.Center,
                    color = monthColor(monthNumber),
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.Bold
                )
            }
        }
    }
}

@Composable
private fun AnnualTotalRow(total: Long, averageAmount: Long, currencyFormat: CurrencyDisplayFormat) {
    Column(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                stringResource(Res.string.total),
                modifier = Modifier.weight(1f),
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.Bold
            )
            MoneyText(
                amountCents = total,
                currencyFormat = currencyFormat,
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.Bold
            )
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                stringResource(Res.string.average),
                modifier = Modifier.weight(1f),
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            MoneyText(
                amountCents = averageAmount,
                currencyFormat = currencyFormat,
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

private fun activeMonthlyAverage(rows: List<MonthlyExpenseTotal>): Long {
    val activeRows = rows.filter { it.totalBaseAmountCents > 0L }
    return activeRows.sumOf { it.totalBaseAmountCents } / activeRows.size.coerceAtLeast(1)
}

@Composable
private fun AnnualMonthRow(
    row: MonthlyExpenseTotal,
    currencyFormat: CurrencyDisplayFormat,
    onClick: () -> Unit
) {
    val mColor = monthColor(row.monthNumber)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            localizedMonthName(row.monthNumber),
            modifier = Modifier.weight(1f),
            style = MaterialTheme.typography.titleLarge,
            fontWeight = FontWeight.Bold,
            color = mColor
        )
        MoneyText(
            amountCents = row.totalBaseAmountCents,
            currencyFormat = currencyFormat,
            style = MaterialTheme.typography.titleLarge,
            fontWeight = FontWeight.Bold,
            color = mColor
        )
    }
}

@Composable
private fun SectionDivider() {
    Box(Modifier.fillMaxWidth().height(8.dp).background(MaterialTheme.colorScheme.surfaceVariant))
}
