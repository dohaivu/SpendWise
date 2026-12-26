package com.spendwise.ui.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.spendwise.data.CsvExpenseRow
import com.spendwise.data.ExpenseRepository
import com.spendwise.data.SettingsRepository
import com.spendwise.data.csvDuplicateKey
import com.spendwise.data.parseSpendWiseCsv
import com.spendwise.data.spentAtMillis
import com.spendwise.domain.AddExpenseInput
import com.spendwise.domain.AppConfig
import com.spendwise.domain.Category
import com.spendwise.domain.CategoryDraft
import com.spendwise.domain.ExpenseReminder
import com.spendwise.domain.TagUsage
import com.spendwise.domain.UserSettings
import com.spendwise.domain.usecase.SpendWiseUseCases
import com.spendwise.ui.AppLanguage
import com.spendwise.ui.AppColorSchemeMode
import com.spendwise.ui.AppThemeMode
import com.spendwise.ui.SettingsUiState
import com.spendwise.ui.TagUsageSort
import com.spendwise.ui.components.currencyDisplayFormat
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.datetime.TimeZone

class SettingsViewModel(
    private val repository: ExpenseRepository,
    private val settingsRepository: SettingsRepository,
    private val useCases: SpendWiseUseCases,
    private val appConfig: AppConfig,
) : ViewModel() {
    private val _uiState = MutableStateFlow(SettingsUiState())
    val uiState: StateFlow<SettingsUiState> = _uiState.asStateFlow()
    val versionName: String = appConfig.versionName
    private var tagUsageStatsJob: Job? = null

    init {
        viewModelScope.launch {
            combine(
                repository.observeEditorSnapshot(),
                repository.observeReminders(),
                settingsRepository.settings,
                repository.observeExpenseCount()
            ) { editor, reminders, settings, expenseCount ->
                SettingsUpdate(editor, reminders, settings, expenseCount)
            }.collect { update ->
                _uiState.update {
                    it.copy(
                        expenseCount = update.expenseCount,
                        categories = update.editor.categories,
                        tags = update.editor.tags,
                        baseCurrency = currencyDisplayFormat(update.editor.baseCurrencyCode),
                        language = AppLanguage.Companion.fromCode(update.settings.languageCode),
                        themeMode = AppThemeMode.Companion.fromCode(update.settings.themeModeCode),
                        colorSchemeMode = AppColorSchemeMode.Companion.fromCode(update.settings.colorSchemeModeCode),
                        reminders = update.reminders.sortedBy { reminder -> reminder.minutesSinceMidnight },
                        backupFolderUri = update.settings.backupFolderUri,
                        backupFolderName = update.settings.backupFolderName,
                        lastBackupAtMillis = update.settings.lastBackupAtMillis
                    )
                }
            }
        }
    }

    private data class SettingsUpdate(
        val editor: com.spendwise.data.ExpenseEditorSnapshot,
        val reminders: List<ExpenseReminder>,
        val settings: UserSettings,
        val expenseCount: Int
    )

    fun setTagUsageSort(sort: TagUsageSort) {
        _uiState.update { it.copy(tagUsageSort = sort) }
    }

    /** Starts/stops the aggregated tag query only while the tag usage screen is visible. */
    fun setTagUsageScreenActive(active: Boolean) {
        if (active) {
            if (tagUsageStatsJob == null) {
                tagUsageStatsJob = viewModelScope.launch {
                    repository.observeTagUsageStats().collect { stats ->
                        _uiState.update { it.copy(tagUsageStats = stats) }
                    }
                }
            }
        } else {
            tagUsageStatsJob?.cancel()
            tagUsageStatsJob = null
            _uiState.update { it.copy(tagUsageStats = emptyList()) }
        }
    }

    fun setLanguage(language: AppLanguage) {
        _uiState.update { it.copy(language = language) }
        persistSettings()
    }

    fun setThemeMode(themeMode: AppThemeMode) {
        _uiState.update { it.copy(themeMode = themeMode) }
        persistSettings()
    }

    fun setColorSchemeMode(colorSchemeMode: AppColorSchemeMode) {
        _uiState.update { it.copy(colorSchemeMode = colorSchemeMode) }
        persistSettings()
    }

    fun setBaseCurrency(currency: String) {
        _uiState.update {
            it.copy(
                baseCurrency = currencyDisplayFormat(currency)
            )
        }
        viewModelScope.launch { useCases.updateBaseCurrency(currency) }
    }

    fun editCategory(category: Category) {
        _uiState.update {
            it.copy(
                categoryDraft = CategoryDraft(
                    editingCategoryId = category.id,
                    name = category.name,
                    icon = category.icon,
                    color = category.color
                )
            )
        }
    }

    fun updateCategoryName(value: String) {
        _uiState.update { it.copy(categoryDraft = it.categoryDraft.copy(name = value)) }
    }

    fun updateCategoryIcon(value: String) {
        _uiState.update { it.copy(categoryDraft = it.categoryDraft.copy(icon = value)) }
    }

    fun updateCategoryColor(value: Long) {
        _uiState.update { it.copy(categoryDraft = it.categoryDraft.copy(color = value)) }
    }

    fun saveCategory() {
        val draft = _uiState.value.categoryDraft
        if (draft.name.isBlank()) {
            _uiState.update { it.copy(message = "Category name is required") }
            return
        }
        viewModelScope.launch {
            useCases.saveCategory(draft)
            _uiState.update { it.copy(categoryDraft = CategoryDraft(), message = "Category saved") }
        }
    }

    fun cancelCategoryEdit() {
        _uiState.update { it.copy(categoryDraft = CategoryDraft()) }
    }

    fun deleteCategory(id: Long) {
        _uiState.update { state ->
            state.copy(categories = state.categories.filterNot { it.id == id })
        }
        viewModelScope.launch {
            useCases.deleteCategory(id)
            _uiState.update { it.copy(message = "Category deleted") }
        }
    }

    fun addReminder(hour: Int, minute: Int) {
        val state = _uiState.value
        if (state.reminders.any { it.hour == hour && it.minute == minute }) {
            _uiState.update { it.copy(message = "Reminder already exists") }
            return
        }
        viewModelScope.launch {
            repository.saveReminder(ExpenseReminder(id = 0L, hour = hour, minute = minute, enabled = true))
            _uiState.update { it.copy(message = "Reminder added") }
        }
    }

    fun setReminderEnabled(id: Long, enabled: Boolean) {
        _uiState.update { state ->
            state.copy(reminders = state.reminders.map { if (it.id == id) it.copy(enabled = enabled) else it })
        }
        viewModelScope.launch { repository.setReminderEnabled(id, enabled) }
    }

    fun deleteReminder(id: Long) {
        _uiState.update { state ->
            state.copy(reminders = state.reminders.filterNot { it.id == id })
        }
        viewModelScope.launch {
            repository.deleteReminder(id)
            _uiState.update { it.copy(message = "Reminder deleted") }
        }
    }

    fun exportCsv(onReady: (String) -> Unit) {
        viewModelScope.launch {
            val csv = runCatching { repository.getBackupCsv() }.getOrElse {
                _uiState.update { it.copy(message = "CSV export failed") }
                return@launch
            }
            onReady(csv)
        }
    }

    fun importCsv(csvText: String) {
        val result = parseSpendWiseCsv(csvText)
        if (result.rows.isEmpty()) {
            val errorSummary = result.errors.firstOrNull()?.message ?: "No valid rows found"
            _uiState.update { it.copy(message = "CSV import failed: $errorSummary") }
            return
        }

        viewModelScope.launch {
            val initialState = _uiState.value
            val timeZone = TimeZone.currentSystemDefault()
            val categoryByName = initialState.categories.associateBy { it.name.trim().lowercase() }.toMutableMap()
            val duplicateKeys = repository.getAllExpensesOnce()
                .map { expense -> expense.csvDuplicateKey(initialState.categories, timeZone) }
                .toMutableSet()
            var imported = 0
            var skippedDuplicates = 0

            result.rows.forEach { row ->
                val key = row.csvDuplicateKey()
                if (!duplicateKeys.add(key)) {
                    skippedDuplicates++
                    return@forEach
                }

                val category = categoryByName.getOrPut(row.categoryName.trim().lowercase()) {
                    val id = useCases.saveCategory(
                        CategoryDraft(
                            name = row.categoryName,
                            icon = "other",
                            color = 0xFF457B9D
                        )
                    )
                    Category(
                        id = id,
                        name = row.categoryName,
                        icon = "other",
                        color = 0xFF457B9D,
                        sortOrder = categoryByName.size
                    )
                }

                useCases.addExpense(
                    AddExpenseInput(
                        originalAmountCents = row.amountCents,
                        originalCurrencyCode = row.currencyCode,
                        baseAmountCents = row.amountCents,
                        baseCurrencyCode = row.currencyCode,
                        exchangeRate = 1.0,
                        categoryId = category.id,
                        note = row.note,
                        tags = useCases.parseTagsFromNote(row.note),
                        spentAtMillis = row.spentAtMillis(timeZone)
                    )
                )
                imported++
            }

            result.rows.map { it.currencyCode }.distinct().singleOrNull()?.let { currency ->
                useCases.updateBaseCurrency(currency)
            }

            _uiState.update {
                it.copy(message = importSummary(imported, skippedDuplicates, result.errors.size))
            }
        }
    }

    fun showMessage(message: String) {
        _uiState.update { it.copy(message = message) }
    }

    fun moveCategoryUp(id: Long) {
        moveCategory(id, -1)
    }

    fun moveCategoryDown(id: Long) {
        moveCategory(id, 1)
    }

    fun getSortedTagUsage(): List<TagUsage> {
        val state = _uiState.value
        return when (state.tagUsageSort) {
            TagUsageSort.MostUsed -> state.tagUsageStats.sortedWith(compareByDescending<TagUsage> { it.expenseCount }.thenBy { it.name })
            TagUsageSort.HighestSpending -> state.tagUsageStats.sortedByDescending { it.totalBaseAmountCents }
            TagUsageSort.RecentlyUsed -> state.tagUsageStats.sortedByDescending { it.lastUsedAtMillis }
            TagUsageSort.Alphabetical -> state.tagUsageStats.sortedBy { it.name }
        }
    }

    fun renameTag(oldTag: String, newTag: String) {
        if (newTag.isBlank()) {
            _uiState.update { it.copy(message = "Tag name is required") }
            return
        }
        viewModelScope.launch {
            useCases.renameTag(oldTag, newTag)
            _uiState.update { it.copy(message = "Tag renamed") }
        }
    }

    fun deleteTag(tag: String) {
        viewModelScope.launch {
            useCases.deleteTag(tag)
            _uiState.update { it.copy(message = "Tag deleted") }
        }
    }

    fun setBackupFolderUri(uri: String?, name: String?) {
        _uiState.update { it.copy(backupFolderUri = uri, backupFolderName = name) }
        persistSettings()
    }

    fun restoreFromBackup(jsonContent: String, folderUri: String, folderName: String?) {
        viewModelScope.launch {
            try {
                repository.restoreFromJson(jsonContent)
                // update backup settings as well
                setBackupFolderUri(folderUri, folderName)
                _uiState.update { it.copy(message = "Restore successful") }
            } catch (e: Exception) {
                _uiState.update { it.copy(message = "Restore failed: ${e.message}") }
            }
        }
    }

    fun consumeMessage() {
        _uiState.update { it.copy(message = null) }
    }

    private fun persistSettings() {
        val state = _uiState.value
        viewModelScope.launch {
            settingsRepository.saveSettings(
                UserSettings(
                    baseCurrencyCode = state.baseCurrency.code,
                    languageCode = state.language.code,
                    themeModeCode = state.themeMode.code,
                    colorSchemeModeCode = state.colorSchemeMode.code,
                    backupFolderUri = state.backupFolderUri,
                    backupFolderName = state.backupFolderName,
                    lastBackupAtMillis = state.lastBackupAtMillis
                )
            )
        }
    }

    private fun moveCategory(id: Long, direction: Int) {
        _uiState.update { state ->
            state.copy(categories = state.categories.moveCategory(id, direction))
        }
        viewModelScope.launch { useCases.moveCategory(id, direction) }
    }

    private fun List<Category>.moveCategory(id: Long, direction: Int): List<Category> {
        val index = indexOfFirst { it.id == id }
        if (index < 0) return this
        val swapIndex = (index + direction).coerceIn(indices)
        if (index == swapIndex) return this

        val reordered = toMutableList().apply {
            val moved = removeAt(index)
            add(swapIndex, moved)
        }
        val updatedById = reordered
            .mapIndexed { sortOrder, category -> category.copy(sortOrder = sortOrder) }
            .associateBy { it.id }

        return map { category -> updatedById[category.id] ?: category }
            .sortedWith(compareBy<Category> { it.sortOrder }.thenBy { it.name })
    }

    private fun CsvExpenseRow.csvDuplicateKey(): String =
        csvDuplicateKey(date, amountCents, currencyCode, categoryName, note)

    private fun importSummary(imported: Int, skippedDuplicates: Int, invalidRows: Int): String {
        val parts = mutableListOf<String>()
        parts += "Imported $imported ${if (imported == 1) "expense" else "expenses"}"
        if (skippedDuplicates > 0) {
            parts += "skipped $skippedDuplicates duplicates"
        }
        if (invalidRows > 0) {
            parts += "ignored $invalidRows invalid rows"
        }
        return parts.joinToString(", ")
    }
}
