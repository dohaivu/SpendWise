package com.spendwise.data

import androidx.paging.PagingSource
import com.spendwise.domain.AddExpenseInput
import com.spendwise.domain.Category
import com.spendwise.domain.CategoryDraft
import com.spendwise.domain.Expense
import com.spendwise.domain.ExpenseReminder
import com.spendwise.domain.SpendWiseBackup
import com.spendwise.domain.SpendWiseSnapshot
import com.spendwise.domain.TagParser
import com.spendwise.domain.TagUsage
import com.spendwise.domain.TransactionDay
import com.spendwise.domain.TransactionFilters
import com.spendwise.domain.TransactionTotals
import com.spendwise.domain.removeAccents
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.shareIn
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.Json
import kotlin.time.Clock

/**
 * Epoch-millis window used to scope expense loading to the period a screen actually displays.
 */
data class ExpenseWindow(
    val startMillis: Long,
    val endMillis: Long
) {
    init {
        require(endMillis > startMillis) { "ExpenseWindow must have a positive duration." }
    }
}

/**
 * Reference data needed to create or edit an expense. Unlike [SpendWiseSnapshot] it carries no
 * expense rows, so screens that only need pickers and suggestions never load the history.
 */
data class ExpenseEditorSnapshot(
    val categories: List<Category> = emptyList(),
    val tags: List<String> = emptyList(),
    val baseCurrencyCode: String = "VND"
)

interface ExpenseRepository {
    fun observeSnapshot(): Flow<SpendWiseSnapshot>

    /**
     * Observes a snapshot whose [SpendWiseSnapshot.expenses] only contains rows inside [window].
     * Categories, settings and tag names stay global so filters keep working while browsing.
     */
    fun observeSnapshot(window: ExpenseWindow): Flow<SpendWiseSnapshot>

    /** Observes categories, tag names and settings without loading any expense rows. */
    fun observeEditorSnapshot(): Flow<ExpenseEditorSnapshot>

    /** Observes aggregated tag statistics; only subscribe while the tag usage screen is visible. */
    fun observeTagUsageStats(): Flow<List<TagUsage>>

    /**
     * Observes IDs of expenses matching any of [tags], scoped to [window] when provided.
     * Subscribe only while a tag filter is active; returns an empty set for blank tags.
     */
    fun observeExpenseIdsForTags(tags: Set<String>, window: ExpenseWindow?): Flow<Set<Long>>

    /** Creates a page source of date-grouped transactions for the given filters. */
    fun transactionsPagingSource(filters: TransactionFilters): PagingSource<Int, TransactionDay>

    /** Observes true count and base total for all expenses matching the filters. */
    fun observeTransactionTotals(filters: TransactionFilters): Flow<TransactionTotals>

    /** Emits whenever stored expenses change so paged views can refresh. */
    fun observeTransactionChangeVersion(): Flow<String>

    /** Observes reminders without loading any expense rows. */
    fun observeReminders(): Flow<List<ExpenseReminder>>

    /** Observes the number of stored expenses without loading the rows. */
    fun observeExpenseCount(): Flow<Int>

    /** Returns the latest expense update timestamp, or null when there are no expenses. */
    suspend fun getLatestExpenseUpdatedAtMillis(): Long?

    /** Loads all expenses once for data transfer flows. */
    suspend fun getAllExpensesOnce(): List<Expense>

    suspend fun seedDefaults()
    suspend fun saveExpense(input: AddExpenseInput): Long
    suspend fun deleteExpense(id: Long)
    suspend fun saveCategory(draft: CategoryDraft): Long
    suspend fun deleteCategory(id: Long)
    suspend fun moveCategory(id: Long, direction: Int)
    suspend fun saveReminder(reminder: ExpenseReminder): Long
    suspend fun setReminderEnabled(id: Long, enabled: Boolean)
    suspend fun deleteReminder(id: Long)
    suspend fun renameTag(oldTag: String, newTag: String)
    suspend fun deleteTag(tag: String)
    suspend fun getLatestExchangeRate(fromCurrencyCode: String, toCurrencyCode: String): Double?
    suspend fun getBackupCsv(): String
    suspend fun getBackupJson(): String
    suspend fun restoreFromJson(json: String)
}

class RoomExpenseRepository(
    private val dao: SpendWiseDao,
    private val settingsRepository: SettingsRepository,
    private val exchangeRateClient: FrankfurterExchangeRateClient,
    private val scope: CoroutineScope
) : ExpenseRepository {

    // Shared lightweight reference flows: one subscription per source for the whole app.
    private val categories: Flow<List<Category>> = dao.observeCategories()
        .map { entities -> entities.map { it.toDomain() } }
        .shareIn(scope, SharingStarted.WhileSubscribed(SNAPSHOT_STOP_TIMEOUT_MILLIS), replay = 1)

    private val reminders: Flow<List<ExpenseReminder>> = dao.observeExpenseReminders()
        .map { entities -> entities.map { it.toDomain() } }
        .shareIn(scope, SharingStarted.WhileSubscribed(SNAPSHOT_STOP_TIMEOUT_MILLIS), replay = 1)

    // Multiple screens observe the full snapshot. Sharing the upstream keeps the expense mapping
    // from running once per collector.
    private val snapshot: Flow<SpendWiseSnapshot> = buildSnapshot(
        expensesFlow = dao.observeExpenses().map { entities ->
            entities.map { it.toDomain() }
        }
    ).shareIn(scope, SharingStarted.WhileSubscribed(SNAPSHOT_STOP_TIMEOUT_MILLIS), replay = 1)

    // Tag names only read the small tags table; sharing keeps one query for all filter UIs.
    private val tagNames: Flow<List<String>> = dao.observeTagNames()
        .shareIn(scope, SharingStarted.WhileSubscribed(SNAPSHOT_STOP_TIMEOUT_MILLIS), replay = 1)

    // Aggregates the whole history; only subscribed while the Settings tag screen is visible.
    private val tagUsageStats: Flow<List<TagUsage>> = dao.observeTagUsage()
        .map { rows -> rows.map { it.toDomain() } }
        .shareIn(scope, SharingStarted.WhileSubscribed(SNAPSHOT_STOP_TIMEOUT_MILLIS), replay = 1)

    override fun observeSnapshot(): Flow<SpendWiseSnapshot> = snapshot

    override fun observeSnapshot(window: ExpenseWindow): Flow<SpendWiseSnapshot> =
        buildSnapshot(
            expensesFlow = dao.observeExpensesInRange(window.startMillis, window.endMillis)
                .map { entities -> entities.map { it.toDomain() } }
        )

    override fun observeEditorSnapshot(): Flow<ExpenseEditorSnapshot> =
        combine(
            categories,
            tagNames,
            settingsRepository.settings
        ) { categories, tags, settings ->
            ExpenseEditorSnapshot(
                categories = categories,
                tags = tags,
                baseCurrencyCode = settings.baseCurrencyCode
            )
        }

    override fun observeTagUsageStats(): Flow<List<TagUsage>> = tagUsageStats

    override fun observeExpenseIdsForTags(
        tags: Set<String>,
        window: ExpenseWindow?
    ): Flow<Set<Long>> {
        val normalizedTags = normalizeFilterTags(tags).ifEmpty { return flowOf(emptySet()) }
        val idsFlow = if (window == null) {
            dao.observeExpenseIdsForTags(normalizedTags)
        } else {
            dao.observeExpenseIdsForTagsInRange(
                tags = normalizedTags,
                startMillis = window.startMillis,
                endMillis = window.endMillis
            )
        }
        return idsFlow.map { ids -> ids.toSet() }
    }

    override fun observeReminders(): Flow<List<ExpenseReminder>> = reminders

    override fun transactionsPagingSource(
        filters: TransactionFilters
    ): PagingSource<Int, TransactionDay> {
        val params = filters.toQueryParams()
        return DayGroupedTransactionPagingSource(
            loadExpenses = { offset, limit ->
                dao.getFilteredExpensesPage(
                    categoryId = params.categoryId,
                    minAmountCents = params.minAmountCents,
                    normalizedQuery = params.normalizedQuery,
                    hasTags = params.hasTags,
                    tags = params.tags,
                    limit = limit,
                    offset = offset
                ).map { it.toDomain() }
            },
            timeZone = TimeZone.currentSystemDefault()
        )
    }

    override fun observeTransactionTotals(filters: TransactionFilters): Flow<TransactionTotals> {
        val params = filters.toQueryParams()
        return dao.observeFilteredExpenseTotals(
            categoryId = params.categoryId,
            minAmountCents = params.minAmountCents,
            normalizedQuery = params.normalizedQuery,
            hasTags = params.hasTags,
            tags = params.tags
        ).map { row ->
            TransactionTotals(
                expenseCount = row.expenseCount.toInt(),
                totalBaseAmountCents = row.totalBaseAmountCents
            )
        }
    }

    private data class FilterQueryParams(
        val categoryId: Long?,
        val minAmountCents: Long,
        val normalizedQuery: String,
        val hasTags: Int,
        val tags: List<String>
    )

    private fun TransactionFilters.toQueryParams(): FilterQueryParams {
        val normalizedTags = normalizeFilterTags(selectedTags)
        return FilterQueryParams(
            categoryId = categoryId,
            minAmountCents = minAmountCents,
            normalizedQuery = query.ifBlank { "" }.removeAccents().lowercase(),
            hasTags = if (normalizedTags.isEmpty()) 0 else 1,
            tags = normalizedTags.ifEmpty { listOf("") }
        )
    }

    private fun normalizeFilterTags(tags: Set<String>): List<String> =
        tags.mapNotNullTo(mutableSetOf()) { tag ->
            TagParser.normalize(tag).ifEmpty { null }
        }.sorted()

    override fun observeTransactionChangeVersion(): Flow<String> =
        dao.observeExpenseChangeSignal()

    override fun observeExpenseCount(): Flow<Int> = dao.observeExpenseCount()

    override suspend fun getLatestExpenseUpdatedAtMillis(): Long? =
        dao.getLatestExpenseUpdatedAtMillis()

    override suspend fun getAllExpensesOnce(): List<Expense> =
        dao.getAllExpensesOnce().map { it.toDomain() }

    private fun buildSnapshot(
        expensesFlow: Flow<List<Expense>>
    ): Flow<SpendWiseSnapshot> {
        val withoutReminders = combine(
            categories,
            expensesFlow,
            tagNames,
            settingsRepository.settings
        ) { categories, expenses, tags, settings ->
            SpendWiseSnapshot(
                categories = categories,
                expenses = expenses,
                tags = tags,
                settings = settings
            )
        }
        return combine(withoutReminders, reminders) { snapshot, reminders ->
            snapshot.copy(reminders = reminders)
        }
    }

    override suspend fun seedDefaults() {
        if (dao.countCategories() == 0) {
            dao.insertCategories(defaultCategories.mapIndexed { index, category ->
                CategoryEntity(
                    name = category.name,
                    icon = category.icon,
                    color = category.color,
                    sortOrder = index
                )
            })
        }
    }

    override suspend fun saveExpense(input: AddExpenseInput): Long {
        val now = Clock.System.now().toEpochMilliseconds()
        val expense = ExpenseEntity(
            id = input.id ?: 0L,
            originalAmountCents = input.originalAmountCents,
            originalCurrencyCode = input.originalCurrencyCode,
            baseAmountCents = input.baseAmountCents,
            baseCurrencyCode = input.baseCurrencyCode,
            exchangeRate = input.exchangeRate,
            categoryId = input.categoryId,
            note = input.note,
            normalizedNote = input.note.removeAccents().lowercase(),
            spentAtMillis = input.spentAtMillis,
            createdAtMillis = now,
            updatedAtMillis = now
        )
        val tags = input.tags.map {
            val normalized = TagParser.normalize(it)
            TagEntity(
                normalizedName = normalized,
                displayName = normalized,
                createdAtMillis = now,
                lastUsedAtMillis = now
            )
        }
        if (input.originalCurrencyCode != input.baseCurrencyCode) {
            dao.upsertExchangeRate(
                ExchangeRateEntity(
                    fromCurrencyCode = input.originalCurrencyCode,
                    toCurrencyCode = input.baseCurrencyCode,
                    effectiveDateEpochDay = (input.spentAtMillis / 86_400_000L).toInt(),
                    rate = input.exchangeRate
                )
            )
        }
        return if (input.id == null) {
            dao.insertExpenseWithTags(expense, tags)
        } else {
            dao.updateExpenseWithTags(expense, tags)
            input.id
        }
    }

    override suspend fun deleteExpense(id: Long) {
        dao.getExpense(id)?.let { dao.deleteExpense(it) }
    }

    override suspend fun saveCategory(draft: CategoryDraft): Long {
        val existing = draft.editingCategoryId?.let { dao.getCategory(it) }
        val entity = CategoryEntity(
            id = draft.editingCategoryId ?: 0L,
            name = draft.name.trim().ifBlank { "Category" },
            icon = draft.icon.trim().ifBlank { "other" },
            color = draft.color,
            sortOrder = existing?.sortOrder ?: dao.countCategories()
        )
        return if (existing == null) {
            dao.insertCategory(entity)
        } else {
            dao.updateCategory(entity)
            entity.id
        }
    }

    override suspend fun deleteCategory(id: Long) {
        dao.deleteCategory(id)
    }

    override suspend fun moveCategory(id: Long, direction: Int) {
        dao.moveCategory(id, direction)
    }

    override suspend fun saveReminder(reminder: ExpenseReminder): Long {
        return dao.upsertExpenseReminder(
            ExpenseReminderEntity(
                id = reminder.id,
                hour = reminder.hour.coerceIn(0, 23),
                minute = reminder.minute.coerceIn(0, 59),
                enabled = reminder.enabled
            )
        )
    }

    override suspend fun setReminderEnabled(id: Long, enabled: Boolean) {
        dao.setExpenseReminderEnabled(id, enabled)
    }

    override suspend fun deleteReminder(id: Long) {
        dao.deleteExpenseReminder(id)
    }

    override suspend fun renameTag(oldTag: String, newTag: String) {
        dao.renameTag(oldTag, newTag, Clock.System.now().toEpochMilliseconds())
    }

    override suspend fun deleteTag(tag: String) {
        dao.deleteTag(tag, Clock.System.now().toEpochMilliseconds())
    }

    override suspend fun getLatestExchangeRate(fromCurrencyCode: String, toCurrencyCode: String): Double? {
        if (fromCurrencyCode == toCurrencyCode) return 1.0
        val fetched = runCatching {
            exchangeRateClient.getLatestRate(fromCurrencyCode, toCurrencyCode)
        }.getOrNull()
        if (fetched != null) {
            dao.upsertExchangeRate(
                ExchangeRateEntity(
                    fromCurrencyCode = fetched.fromCurrencyCode,
                    toCurrencyCode = fetched.toCurrencyCode,
                    effectiveDateEpochDay = fetched.effectiveDateEpochDay,
                    rate = fetched.rate
                )
            )
            return fetched.rate
        }
        return dao.getLatestExchangeRate(fromCurrencyCode, toCurrencyCode)?.rate
    }

    override suspend fun getBackupCsv(): String {
        val expenses = dao.getAllExpensesOnce().map { it.toDomain() }
        val categories = dao.getAllCategoriesOnce().map { it.toDomain() }
        return formatSpendWiseCsv(expenses, categories)
    }

    override suspend fun getBackupJson(): String {
        val expenses = dao.getAllExpensesOnce().map { it.toDomain() }
        val categories = dao.getAllCategoriesOnce().map { it.toDomain() }
        val settings = settingsRepository.settings.first()
        val backup = SpendWiseBackup(
            expenses = expenses,
            categories = categories,
            settings = settings
        )
        return backupJson.encodeToString(SpendWiseBackup.serializer(), backup)
    }

    override suspend fun restoreFromJson(json: String) {
        val backup = backupJsonReader.decodeFromString(SpendWiseBackup.serializer(), json)

        val categories = backup.categories.map {
            CategoryEntity(it.id, it.name, it.icon, it.color, it.sortOrder)
        }
        val expenses = backup.expenses.map {
            ExpenseEntity(
                id = it.id,
                originalAmountCents = it.originalAmountCents,
                originalCurrencyCode = it.originalCurrencyCode,
                baseAmountCents = it.baseAmountCents,
                baseCurrencyCode = it.baseCurrencyCode,
                exchangeRate = it.exchangeRate,
                categoryId = it.categoryId,
                note = it.note,
                normalizedNote = it.note.removeAccents().lowercase(),
                spentAtMillis = it.spentAtMillis,
                createdAtMillis = it.createdAtMillis,
                updatedAtMillis = it.updatedAtMillis
            )
        }

        val tagMap = mutableMapOf<String, TagEntity>()
        val expenseTags = mutableListOf<ExpenseTagEntity>()
        backup.expenses.forEach { expense ->
            expense.tags.forEach { tag ->
                val normalized = TagParser.normalize(tag)
                if (normalized !in tagMap) {
                    tagMap[normalized] = TagEntity(
                        normalizedName = normalized,
                        displayName = tag,
                        createdAtMillis = expense.createdAtMillis,
                        lastUsedAtMillis = expense.spentAtMillis
                    )
                }
                expenseTags.add(ExpenseTagEntity(expense.id, normalized))
            }
        }

        dao.restoreData(categories, expenses, tagMap.values.toList(), expenseTags)
        settingsRepository.saveSettings(backup.settings)
    }

    private fun CategoryEntity.toDomain(): Category =
        Category(
            id = id,
            name = name,
            icon = icon,
            color = color,
            sortOrder = sortOrder
        )

    private fun ExpenseEntity.toDomain(tags: List<String> = emptyList()): Expense =
        Expense(
            id = id,
            originalAmountCents = originalAmountCents,
            originalCurrencyCode = originalCurrencyCode,
            baseAmountCents = baseAmountCents,
            baseCurrencyCode = baseCurrencyCode,
            exchangeRate = exchangeRate,
            categoryId = categoryId,
            note = note,
            tags = tags,
            spentAtMillis = spentAtMillis,
            createdAtMillis = createdAtMillis,
            updatedAtMillis = updatedAtMillis
        )

    private fun ExpenseReminderEntity.toDomain(): ExpenseReminder =
        ExpenseReminder(
            id = id,
            hour = hour,
            minute = minute,
            enabled = enabled
        )

    private fun TagUsageRow.toDomain(): TagUsage =
        TagUsage(
            name = name,
            expenseCount = (expenseCount ?: 0L).toInt(),
            totalBaseAmountCents = totalBaseAmountCents ?: 0L,
            lastUsedAtMillis = lastUsedAtMillis
        )

    private val defaultCategories = listOf(
        Category(0L, "Food", "restaurant", 0xFFE76F51, 0),
        Category(0L, "Coffee", "local_cafe", 0xFF8D6E63, 1),
        Category(0L, "Groceries", "shopping_cart", 0xFF2A9D8F, 2),
        Category(0L, "Transport", "directions_bus", 0xFF457B9D, 3),
        Category(0L, "Shopping", "shopping_bag", 0xFFE9C46A, 4),
        Category(0L, "Bills", "lightbulb", 0xFF6D597A, 5),
        Category(0L, "Health", "medication", 0xFF43AA8B, 6),
        Category(0L, "Travel", "flight", 0xFF277DA1, 7),
        Category(0L, "Family", "home", 0xFFF4A261, 8),
        Category(0L, "Other", "other", 0xFF6C757D, 9)
    )

    private companion object {
        const val SNAPSHOT_STOP_TIMEOUT_MILLIS = 5_000L
        val backupJson = Json {
            prettyPrint = true
            encodeDefaults = true
        }
        val backupJsonReader = Json {
            ignoreUnknownKeys = true
        }
    }
}
