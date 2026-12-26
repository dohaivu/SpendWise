package com.spendwise.ui

import com.spendwise.domain.ActiveTagToken
import com.spendwise.domain.Category
import com.spendwise.domain.CategoryDraft
import com.spendwise.domain.DailyExpenseTotal
import com.spendwise.domain.Expense
import com.spendwise.domain.ExpenseDraft
import com.spendwise.domain.ExpenseReminder
import com.spendwise.domain.ReportSummary
import com.spendwise.domain.TagUsage
import com.spendwise.domain.TransactionFilters
import com.spendwise.ui.components.CurrencyDisplayFormat
import com.spendwise.ui.components.ReportPeriod
import com.spendwise.ui.components.currencyDisplayFormat
import kotlin.time.Clock

data class ExpenseUiState(
    val categories: List<Category> = emptyList(),
    /** All known tag names ordered by most recently used, used for chips and suggestions. */
    val knownTags: List<String> = emptyList(),
    val draft: ExpenseDraft = ExpenseDraft(spentAtMillis = Clock.System.now().toEpochMilliseconds()),
    val baseCurrency: CurrencyDisplayFormat = CurrencyDisplayFormat.default(),
    val activeTagToken: ActiveTagToken? = null,
    val tagSuggestions: List<String> = emptyList(),
    val message: String? = null
)

data class CalendarUiState(
    val categories: List<Category> = emptyList(),
    val tags: List<String> = emptyList(),
    val baseCurrency: CurrencyDisplayFormat = CurrencyDisplayFormat.default(),
    val selectedPeriod: ReportPeriod = ReportPeriod.Month,
    val selectedMonth: kotlinx.datetime.LocalDate = today().firstDayOfMonth(),
    val selectedDate: kotlinx.datetime.LocalDate = today(),
    val transactionFilters: TransactionFilters = TransactionFilters(),
    val calendarData: CalendarData = CalendarData(),
    val isLoading: Boolean = false
)

data class AllTransactionsUiState(
    val expenses: List<Expense> = emptyList(),
    val categories: List<Category> = emptyList(),
    val tags: List<String> = emptyList(),
    val baseCurrency: CurrencyDisplayFormat = CurrencyDisplayFormat.default(),
    val transactionFilters: TransactionFilters = TransactionFilters(),
    val transactionData: CalendarData = CalendarData()
)

data class CalendarData(
    val monthTransactionCount: Int = 0,
    val transactionItems: List<DateTransactionListItem> = emptyList(),
    val totalsByDate: Map<kotlinx.datetime.LocalDate, DailyExpenseTotal> = emptyMap(),
    val headerIndexes: Map<kotlinx.datetime.LocalDate, Int> = emptyMap(),
    val filteredMonthTotal: Long = 0L
)

data class DateTransactionListItem(
    val date: kotlinx.datetime.LocalDate,
    val total: Long,
    val expenses: List<Expense>
)

data class ReportUiState(
    val categories: List<Category> = emptyList(),
    val tags: List<String> = emptyList(),
    val baseCurrency: CurrencyDisplayFormat = CurrencyDisplayFormat.default(),
    val selectedMonth: kotlinx.datetime.LocalDate = today().firstDayOfMonth(),
    val selectedReportCategoryId: Long? = null,
    val overviewPeriod: ReportPeriod = ReportPeriod.Month,
    val transactionFilters: TransactionFilters = TransactionFilters(),
    val report: ReportSummary = ReportSummary(),
    val isLoading: Boolean = false
)

data class SettingsUiState(
    val expenseCount: Int = 0,
    val categories: List<Category> = emptyList(),
    val tags: List<String> = emptyList(),
    /** Aggregated tag statistics, loaded only while the tag usage screen is visible. */
    val tagUsageStats: List<TagUsage> = emptyList(),
    val categoryDraft: CategoryDraft = CategoryDraft(),
    val baseCurrency: CurrencyDisplayFormat = CurrencyDisplayFormat.default(),
    val language: AppLanguage = AppLanguage.English,
    val themeMode: AppThemeMode = AppThemeMode.System,
    val colorSchemeMode: AppColorSchemeMode = AppColorSchemeMode.SkyBlue,
    val reminders: List<ExpenseReminder> = emptyList(),
    val tagUsageSort: TagUsageSort = TagUsageSort.MostUsed,
    val backupFolderUri: String? = null,
    val backupFolderName: String? = null,
    val lastBackupAtMillis: Long? = null,
    val message: String? = null
)
