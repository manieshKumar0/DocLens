package com.example.data.local

import android.content.Context
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

private val Context.dataStore by preferencesDataStore(name = "doclens_prefs")

data class UserPreferences(
    val darkMode: Boolean = false,
    val autoEdgeDetection: Boolean = true,
    val autoCloudSync: Boolean = true,
    val defaultFilter: ScanFilter = ScanFilter.MAGIC_COLOR
)

class SettingsPreferences(private val context: Context) {
    private object Keys {
        val DARK_MODE = booleanPreferencesKey("dark_mode")
        val AUTO_EDGE_DETECTION = booleanPreferencesKey("auto_edge_detection")
        val AUTO_CLOUD_SYNC = booleanPreferencesKey("auto_cloud_sync")
        val DEFAULT_FILTER = stringPreferencesKey("default_filter")
    }

    val preferencesFlow: Flow<UserPreferences> = context.dataStore.data.map { prefs ->
        UserPreferences(
            darkMode = prefs[Keys.DARK_MODE] ?: false,
            autoEdgeDetection = prefs[Keys.AUTO_EDGE_DETECTION] ?: true,
            autoCloudSync = prefs[Keys.AUTO_CLOUD_SYNC] ?: true,
            defaultFilter = enumValues<ScanFilter>()
                .firstOrNull { it.name == prefs[Keys.DEFAULT_FILTER] }
                ?: ScanFilter.MAGIC_COLOR
        )
    }

    suspend fun setDarkMode(enabled: Boolean) {
        context.dataStore.edit { it[Keys.DARK_MODE] = enabled }
    }

    suspend fun setAutoEdgeDetection(enabled: Boolean) {
        context.dataStore.edit { it[Keys.AUTO_EDGE_DETECTION] = enabled }
    }

    suspend fun setAutoCloudSync(enabled: Boolean) {
        context.dataStore.edit { it[Keys.AUTO_CLOUD_SYNC] = enabled }
    }

    suspend fun setDefaultFilter(filter: ScanFilter) {
        context.dataStore.edit { it[Keys.DEFAULT_FILTER] = filter.name }
    }
}
