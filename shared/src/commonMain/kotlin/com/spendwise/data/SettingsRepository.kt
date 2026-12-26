package com.spendwise.data

import com.spendwise.domain.UserSettings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.shareIn

interface SettingsRepository {
    val settings: Flow<UserSettings>
    suspend fun saveSettings(settings: UserSettings)
}

class DataStoreSettingsRepository(
    private val dataStore: AppDataStore,
    scope: CoroutineScope
) : SettingsRepository {
    // One shared DataStore subscription for the app instead of one per collector.
    override val settings: Flow<UserSettings> = dataStore.settings
        .shareIn(scope, SharingStarted.WhileSubscribed(SETTINGS_STOP_TIMEOUT_MILLIS), replay = 1)

    override suspend fun saveSettings(settings: UserSettings) {
        dataStore.saveSettings(settings)
    }

    private companion object {
        const val SETTINGS_STOP_TIMEOUT_MILLIS = 5_000L
    }
}
