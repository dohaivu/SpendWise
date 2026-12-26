package com.spendwise.data

import androidx.room3.Dao
import androidx.room3.Delete
import androidx.room3.Insert
import androidx.room3.OnConflictStrategy
import androidx.room3.Query
import androidx.room3.Transaction
import androidx.room3.Update
import androidx.room3.Upsert
import com.spendwise.domain.TagParser
import com.spendwise.domain.removeAccents
import kotlinx.coroutines.flow.Flow
import kotlin.math.max

@Dao
interface SpendWiseDao {
    @Query("SELECT * FROM categories ORDER BY sortOrder, name")
    fun observeCategories(): Flow<List<CategoryEntity>>

    @Query("SELECT * FROM categories ORDER BY sortOrder, name")
    suspend fun getAllCategoriesOnce(): List<CategoryEntity>

    @Query("SELECT COUNT(*) FROM categories")
    suspend fun countCategories(): Int

    @Insert
    suspend fun insertCategories(categories: List<CategoryEntity>)

    @Insert
    suspend fun insertCategory(category: CategoryEntity): Long

    @Update
    suspend fun updateCategory(category: CategoryEntity)

    @Query("SELECT * FROM categories WHERE name = :name AND id != :excludeId ORDER BY sortOrder, id LIMIT 1")
    suspend fun getCategoryByNameExcludingId(name: String, excludeId: Long): CategoryEntity?

    @Query("SELECT COUNT(*) FROM expenses WHERE categoryId = :categoryId")
    suspend fun countExpensesForCategory(categoryId: Long): Int

    @Query("UPDATE expenses SET categoryId = :toCategoryId WHERE categoryId = :fromCategoryId")
    suspend fun moveExpensesToCategory(fromCategoryId: Long, toCategoryId: Long)

    @Query("DELETE FROM categories WHERE id = :id")
    suspend fun deleteCategoryById(id: Long)

    @Transaction
    suspend fun deleteCategory(id: Long) {
        val category = getCategory(id) ?: return
        if (countExpensesForCategory(id) > 0) {
            val otherCategoryId = getCategoryByNameExcludingId("Other", id)?.id
                ?: insertCategory(
                    CategoryEntity(
                        name = "Other",
                        icon = "other",
                        color = 0xFF6C757D,
                        sortOrder = countCategories()
                    )
                )
            moveExpensesToCategory(fromCategoryId = category.id, toCategoryId = otherCategoryId)
        }
        deleteCategoryById(category.id)
    }

    @Transaction
    suspend fun moveCategory(id: Long, direction: Int) {
        val categories = getAllCategoriesOnce()
        val index = categories.indexOfFirst { it.id == id }
        if (index < 0) return
        val swapIndex = (index + direction).coerceIn(categories.indices)
        if (index == swapIndex) return
        val first = categories[index]
        val second = categories[swapIndex]
        updateCategory(first.copy(sortOrder = second.sortOrder))
        updateCategory(second.copy(sortOrder = first.sortOrder))
    }

    @Query("SELECT * FROM categories WHERE id = :id")
    suspend fun getCategory(id: Long): CategoryEntity?

    @Query("SELECT * FROM expenses ORDER BY spentAtMillis DESC, id DESC")
    fun observeExpenses(): Flow<List<ExpenseEntity>>

    @Query(
        """
        SELECT * FROM expenses
        WHERE spentAtMillis >= :startMillis AND spentAtMillis < :endMillis
        ORDER BY spentAtMillis DESC, id DESC
        """
    )
    fun observeExpensesInRange(startMillis: Long, endMillis: Long): Flow<List<ExpenseEntity>>

    @Query("SELECT * FROM expenses ORDER BY spentAtMillis DESC, id DESC")
    suspend fun getAllExpensesOnce(): List<ExpenseEntity>

    @Query(
        """
        SELECT * FROM expenses
        WHERE (:categoryId IS NULL OR categoryId = :categoryId)
          AND baseAmountCents >= :minAmountCents
          AND (:normalizedQuery = '' OR instr(normalizedNote, :normalizedQuery) > 0)
          AND (:hasTags = 0 OR EXISTS (
              SELECT 1 FROM expense_tags
              WHERE expense_tags.expenseId = expenses.id
                AND expense_tags.tagName IN (:tags)
          ))
        ORDER BY spentAtMillis DESC, id DESC
        LIMIT :limit OFFSET :offset
        """
    )
    suspend fun getFilteredExpensesPage(
        categoryId: Long?,
        minAmountCents: Long,
        normalizedQuery: String,
        hasTags: Int,
        tags: List<String>,
        limit: Int,
        offset: Int
    ): List<ExpenseEntity>

    @Query(
        """
        SELECT COUNT(*) AS expenseCount,
               COALESCE(SUM(baseAmountCents), 0) AS totalBaseAmountCents
        FROM expenses
        WHERE (:categoryId IS NULL OR categoryId = :categoryId)
          AND baseAmountCents >= :minAmountCents
          AND (:normalizedQuery = '' OR instr(normalizedNote, :normalizedQuery) > 0)
          AND (:hasTags = 0 OR EXISTS (
              SELECT 1 FROM expense_tags
              WHERE expense_tags.expenseId = expenses.id
                AND expense_tags.tagName IN (:tags)
          ))
        """
    )
    fun observeFilteredExpenseTotals(
        categoryId: Long?,
        minAmountCents: Long,
        normalizedQuery: String,
        hasTags: Int,
        tags: List<String>
    ): Flow<TransactionTotalsRow>

    @Query("SELECT COUNT(*) || ':' || COALESCE(MAX(updatedAtMillis), 0) FROM expenses")
    fun observeExpenseChangeSignal(): Flow<String>

    @Query("SELECT COUNT(*) FROM expenses")
    fun observeExpenseCount(): Flow<Int>

    @Query("SELECT MAX(updatedAtMillis) FROM expenses")
    suspend fun getLatestExpenseUpdatedAtMillis(): Long?

    @Query("SELECT * FROM expenses WHERE id = :id")
    suspend fun getExpense(id: Long): ExpenseEntity?

    @Query(
        """
        SELECT expenses.* FROM expenses
        INNER JOIN expense_tags ON expense_tags.expenseId = expenses.id
        WHERE expense_tags.tagName = :tagName
        ORDER BY spentAtMillis DESC, id DESC
        """
    )
    suspend fun getExpensesForTag(tagName: String): List<ExpenseEntity>

    @Insert
    suspend fun insertExpense(expense: ExpenseEntity): Long

    @Update
    suspend fun updateExpense(expense: ExpenseEntity)

    @Delete
    suspend fun deleteExpense(expense: ExpenseEntity)

    @Query("DELETE FROM expense_tags WHERE expenseId = :expenseId")
    suspend fun deleteTagsForExpense(expenseId: Long)

    @Query("DELETE FROM expense_tags WHERE tagName = :tagName")
    suspend fun deleteExpenseTagRefs(tagName: String)

    @Query("DELETE FROM expense_tags WHERE expenseId = :expenseId AND tagName = :tagName")
    suspend fun deleteExpenseTagRef(expenseId: Long, tagName: String)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertExpenseTags(tags: List<ExpenseTagEntity>)

    @Upsert
    suspend fun upsertTags(tags: List<TagEntity>)

    @Query("SELECT * FROM tags WHERE normalizedName = :tagName")
    suspend fun getTag(tagName: String): TagEntity?

    @Query("DELETE FROM tags WHERE normalizedName = :tagName")
    suspend fun deleteTagEntity(tagName: String)

    @Query("SELECT * FROM tags ORDER BY lastUsedAtMillis DESC")
    fun observeTags(): Flow<List<TagEntity>>

    /** Lightweight tag names ordered by recent use; no expense joins or aggregation. */
    @Query("SELECT displayName FROM tags ORDER BY lastUsedAtMillis DESC, displayName")
    fun observeTagNames(): Flow<List<String>>

    @Query(
        """
        SELECT DISTINCT expense_tags.expenseId FROM expense_tags
        INNER JOIN expenses ON expenses.id = expense_tags.expenseId
        WHERE expense_tags.tagName IN (:tags)
          AND expenses.spentAtMillis >= :startMillis
          AND expenses.spentAtMillis < :endMillis
        """
    )
    fun observeExpenseIdsForTagsInRange(
        tags: List<String>,
        startMillis: Long,
        endMillis: Long
    ): Flow<List<Long>>

    @Query(
        """
        SELECT DISTINCT expenseId FROM expense_tags
        WHERE tagName IN (:tags)
        """
    )
    fun observeExpenseIdsForTags(tags: List<String>): Flow<List<Long>>

    /**
     * Full tag statistics, only needed by the Settings tag usage screen. Screens that just need
     * tag names should use [observeTagNames] instead.
     */
    @Query(
        """
        SELECT tags.displayName AS name,
               tags.lastUsedAtMillis AS lastUsedAtMillis,
               COUNT(expenses.id) AS expenseCount,
               COALESCE(SUM(expenses.baseAmountCents), 0) AS totalBaseAmountCents
        FROM tags
        LEFT JOIN expense_tags ON expense_tags.tagName = tags.normalizedName
        LEFT JOIN expenses ON expenses.id = expense_tags.expenseId
        GROUP BY tags.normalizedName, tags.displayName, tags.lastUsedAtMillis
        ORDER BY expenseCount DESC, tags.displayName
        """
    )
    fun observeTagUsage(): Flow<List<TagUsageRow>>

    @Transaction
    suspend fun insertExpenseWithTags(expense: ExpenseEntity, tags: List<TagEntity>): Long {
        val expenseId = insertExpense(expense)
        if (tags.isNotEmpty()) {
            upsertTags(tags)
            insertExpenseTags(tags.map { ExpenseTagEntity(expenseId = expenseId, tagName = it.normalizedName) })
        }
        return expenseId
    }

    @Transaction
    suspend fun updateExpenseWithTags(expense: ExpenseEntity, tags: List<TagEntity>) {
        updateExpense(expense)
        deleteTagsForExpense(expense.id)
        if (tags.isNotEmpty()) {
            upsertTags(tags)
            insertExpenseTags(tags.map { ExpenseTagEntity(expenseId = expense.id, tagName = it.normalizedName) })
        }
    }

    @Transaction
    suspend fun renameTag(oldTag: String, newTag: String, nowMillis: Long) {
        val oldNormalized = TagParser.normalize(oldTag)
        val newNormalized = TagParser.normalize(newTag)
        if (oldNormalized.isBlank() || newNormalized.isBlank() || oldNormalized == newNormalized) return

        val oldEntity = getTag(oldNormalized)
        val existingNewEntity = getTag(newNormalized)
        val expenses = getExpensesForTag(oldNormalized)
        if (oldEntity == null && expenses.isEmpty()) return

        val nextTag = existingNewEntity?.copy(
            lastUsedAtMillis = max(existingNewEntity.lastUsedAtMillis, oldEntity?.lastUsedAtMillis ?: nowMillis)
        ) ?: TagEntity(
            normalizedName = newNormalized,
            displayName = newNormalized,
            createdAtMillis = oldEntity?.createdAtMillis ?: nowMillis,
            lastUsedAtMillis = oldEntity?.lastUsedAtMillis ?: nowMillis
        )
        upsertTags(listOf(nextTag))

        expenses.forEach { expense ->
            val renamedNote = TagParser.renameTagInNote(expense.note, oldNormalized, newNormalized)
            updateExpense(
                expense.copy(
                    note = renamedNote,
                    normalizedNote = renamedNote.removeAccents().lowercase(),
                    updatedAtMillis = nowMillis
                )
            )
            insertExpenseTags(listOf(ExpenseTagEntity(expenseId = expense.id, tagName = newNormalized)))
            deleteExpenseTagRef(expense.id, oldNormalized)
        }
        deleteTagEntity(oldNormalized)
    }

    @Transaction
    suspend fun deleteTag(tag: String, nowMillis: Long) {
        val normalized = TagParser.normalize(tag)
        if (normalized.isBlank()) return

        getExpensesForTag(normalized).forEach { expense ->
            val nextNote = TagParser.removeTagFromNote(expense.note, normalized)
            updateExpense(
                expense.copy(
                    note = nextNote,
                    normalizedNote = nextNote.removeAccents().lowercase(),
                    updatedAtMillis = nowMillis
                )
            )
        }
        deleteExpenseTagRefs(normalized)
        deleteTagEntity(normalized)
    }

    @Query(
        """
        SELECT * FROM exchange_rates 
        WHERE fromCurrencyCode = :fromCurrencyCode AND toCurrencyCode = :toCurrencyCode 
        ORDER BY effectiveDateEpochDay DESC 
        LIMIT 1
        """
    )
    suspend fun getLatestExchangeRate(fromCurrencyCode: String, toCurrencyCode: String): ExchangeRateEntity?

    @Upsert
    suspend fun upsertExchangeRate(rate: ExchangeRateEntity)

    @Query("SELECT * FROM expense_reminders ORDER BY hour, minute")
    fun observeExpenseReminders(): Flow<List<ExpenseReminderEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertExpenseReminder(reminder: ExpenseReminderEntity): Long

    @Query("UPDATE expense_reminders SET enabled = :enabled WHERE id = :id")
    suspend fun setExpenseReminderEnabled(id: Long, enabled: Boolean)

    @Query("DELETE FROM expense_reminders WHERE id = :id")
    suspend fun deleteExpenseReminder(id: Long)

    @Query("DELETE FROM expenses")
    suspend fun deleteAllExpenses()

    @Query("DELETE FROM categories")
    suspend fun deleteAllCategories()

    @Query("DELETE FROM tags")
    suspend fun deleteAllTags()

    @Query("DELETE FROM expense_tags")
    suspend fun deleteAllExpenseTags()

    @Query("DELETE FROM exchange_rates")
    suspend fun deleteAllExchangeRates()

    @Insert
    suspend fun insertExpenses(expenses: List<ExpenseEntity>)

    @Transaction
    suspend fun restoreData(
        categories: List<CategoryEntity>,
        expenses: List<ExpenseEntity>,
        tags: List<TagEntity>,
        expenseTags: List<ExpenseTagEntity>
    ) {
        deleteAllExpenseTags()
        deleteAllExpenses()
        deleteAllCategories()
        deleteAllTags()
        
        insertCategories(categories)
        insertExpenses(expenses)
        upsertTags(tags)
        insertExpenseTags(expenseTags)
    }
}

data class TagUsageRow(
    val name: String,
    val lastUsedAtMillis: Long,
    val expenseCount: Long?,
    val totalBaseAmountCents: Long?
)

data class TransactionTotalsRow(
    val expenseCount: Long,
    val totalBaseAmountCents: Long
)
