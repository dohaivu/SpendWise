package com.spendwise.ui.settings

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class AppSettingsControllerTest {
    @Test
    fun skipsBackupWhenThereAreNoExpenses() {
        assertFalse(shouldRunStartupBackup(lastBackupAtMillis = null, latestExpenseUpdatedAtMillis = null))
    }

    @Test
    fun runsBackupWhenExpensesExistAndNeverBackedUp() {
        assertTrue(shouldRunStartupBackup(lastBackupAtMillis = null, latestExpenseUpdatedAtMillis = 100L))
    }

    @Test
    fun skipsBackupWhenLatestBackupCoversAllChanges() {
        assertFalse(shouldRunStartupBackup(lastBackupAtMillis = 200L, latestExpenseUpdatedAtMillis = 100L))
        assertFalse(shouldRunStartupBackup(lastBackupAtMillis = 100L, latestExpenseUpdatedAtMillis = 100L))
    }

    @Test
    fun runsBackupWhenExpensesChangedAfterLastBackup() {
        assertTrue(shouldRunStartupBackup(lastBackupAtMillis = 100L, latestExpenseUpdatedAtMillis = 200L))
    }
}
