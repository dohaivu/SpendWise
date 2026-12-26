package com.spendwise.ui.settings

import com.spendwise.data.ExpenseRepository
import com.spendwise.data.SettingsRepository
import com.spendwise.domain.ExpenseReminder
import com.spendwise.platform.BackupScheduler
import com.spendwise.platform.ReminderScheduler
import com.spendwise.ui.AppColorSchemeMode
import com.spendwise.ui.AppLanguage
import com.spendwise.ui.AppThemeMode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * App-level settings state needed on every launch (theme, language, reminders, backup scheduling).
 * Intentionally independent of expenses/categories so startup never loads expense history.
 */
data class AppSettingsState(
    val language: AppLanguage = AppLanguage.English,
    val themeMode: AppThemeMode = AppThemeMode.System,
    val colorSchemeMode: AppColorSchemeMode = AppColorSchemeMode.SkyBlue,
    val reminders: List<ExpenseReminder> = emptyList(),
    val backupFolderUri: String? = null,
    val message: String? = null
)

class AppSettingsController(
    private val settingsRepository: SettingsRepository,
    private val expenseRepository: ExpenseRepository,
    private val reminderScheduler: ReminderScheduler,
    private val backupScheduler: BackupScheduler,
    private val scope: CoroutineScope
) {
    private val _state = MutableStateFlow(AppSettingsState())
    val state: StateFlow<AppSettingsState> = _state.asStateFlow()

    init {
        scope.launch {
            var scheduledReminders = emptyList<ExpenseReminder>()
            var lastBackupFolderUri: String? = null
            combine(
                settingsRepository.settings,
                expenseRepository.observeReminders()
            ) { settings, reminders ->
                settings to reminders.sortedBy { it.minutesSinceMidnight }
            }.collect { (settings, reminders) ->
                _state.update {
                    it.copy(
                        language = AppLanguage.fromCode(settings.languageCode),
                        themeMode = AppThemeMode.fromCode(settings.themeModeCode),
                        colorSchemeMode = AppColorSchemeMode.fromCode(settings.colorSchemeModeCode),
                        reminders = reminders,
                        backupFolderUri = settings.backupFolderUri
                    )
                }
                if (scheduledReminders != reminders) {
                    scheduledReminders = reminders
                    reminderScheduler.schedule(reminders)
                }
                if (lastBackupFolderUri != settings.backupFolderUri) {
                    lastBackupFolderUri = settings.backupFolderUri
                    if (settings.backupFolderUri != null) {
                        backupScheduler.scheduleDailyBackup()
                    } else {
                        backupScheduler.cancelDailyBackup()
                    }
                }
            }
        }
    }

    /**
     * Only enqueues an immediate backup when a backup folder is configured and expenses changed
     * since the last successful backup. The daily periodic worker remains the fallback.
     */
    suspend fun runStartupBackupIfNeeded() {
        val settings = settingsRepository.settings.first()
        if (settings.backupFolderUri == null) return
        val latestExpenseUpdate = expenseRepository.getLatestExpenseUpdatedAtMillis()
        if (!shouldRunStartupBackup(settings.lastBackupAtMillis, latestExpenseUpdate)) return
        backupScheduler.backupNow()
    }

    fun setBackupFolderUri(uri: String?, name: String?) {
        scope.launch {
            val current = settingsRepository.settings.first()
            settingsRepository.saveSettings(
                current.copy(backupFolderUri = uri, backupFolderName = name)
            )
        }
    }

    fun restoreFromBackup(jsonContent: String, folderUri: String, folderName: String?) {
        scope.launch {
            try {
                expenseRepository.restoreFromJson(jsonContent)
                val current = settingsRepository.settings.first()
                settingsRepository.saveSettings(
                    current.copy(backupFolderUri = folderUri, backupFolderName = folderName)
                )
                showMessage("Restore successful")
            } catch (e: Exception) {
                showMessage("Restore failed: ${e.message}")
            }
        }
    }

    fun showMessage(message: String) {
        _state.update { it.copy(message = message) }
    }

    fun consumeMessage() {
        _state.update { it.copy(message = null) }
    }
}

internal fun shouldRunStartupBackup(
    lastBackupAtMillis: Long?,
    latestExpenseUpdatedAtMillis: Long?
): Boolean {
    if (latestExpenseUpdatedAtMillis == null) return false
    return lastBackupAtMillis == null || latestExpenseUpdatedAtMillis > lastBackupAtMillis
}
