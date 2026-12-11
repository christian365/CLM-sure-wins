package com.example.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.example.model.UserProfile
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

private val Context.dataStore: DataStore<Preferences> by preferencesDataStore(
    name = "clm_sure_wins_preferences"
)

data class PersistedPreferences(
    val isDarkMode: Boolean = true,
    val userProfile: UserProfile = UserProfile(),
    val isVipActive: Boolean = false,
    val cachedPredictionsJson: String? = null,
    val lastUpdatedEpochMillis: Long = 0L,
)

class UserPreferencesRepository(private val context: Context) {

    private object Keys {
        val DARK_MODE = booleanPreferencesKey("dark_mode")
        val IS_REGISTERED = booleanPreferencesKey("is_registered")
        val FULL_NAME = stringPreferencesKey("full_name")
        val PHONE_NUMBER = stringPreferencesKey("phone_number")
        val EMAIL = stringPreferencesKey("email")
        val IS_VIP_ACTIVE = booleanPreferencesKey("is_vip_active")
        val CACHED_PREDICTIONS_JSON = stringPreferencesKey("cached_predictions_json")
        val LAST_UPDATED_MILLIS = longPreferencesKey("last_updated_millis")
    }

    val preferencesFlow: Flow<PersistedPreferences> = context.dataStore.data.map { prefs ->
        PersistedPreferences(
            isDarkMode = prefs[Keys.DARK_MODE] ?: true,
            userProfile = UserProfile(
                fullName = prefs[Keys.FULL_NAME].orEmpty(),
                phoneNumber = prefs[Keys.PHONE_NUMBER].orEmpty(),
                email = prefs[Keys.EMAIL].orEmpty(),
                isRegistered = prefs[Keys.IS_REGISTERED] ?: false,
            ),
            isVipActive = prefs[Keys.IS_VIP_ACTIVE] ?: false,
            cachedPredictionsJson = prefs[Keys.CACHED_PREDICTIONS_JSON],
            lastUpdatedEpochMillis = prefs[Keys.LAST_UPDATED_MILLIS] ?: 0L,
        )
    }

    suspend fun setDarkMode(enabled: Boolean) {
        context.dataStore.edit { prefs ->
            prefs[Keys.DARK_MODE] = enabled
        }
    }

    suspend fun registerUser(
        fullName: String,
        phoneNumber: String,
        email: String,
    ) {
        context.dataStore.edit { prefs ->
            prefs[Keys.FULL_NAME] = fullName.trim()
            prefs[Keys.PHONE_NUMBER] = phoneNumber.trim()
            prefs[Keys.EMAIL] = email.trim()
            prefs[Keys.IS_REGISTERED] = true
        }
    }

    suspend fun signOut() {
        context.dataStore.edit { prefs ->
            prefs[Keys.IS_REGISTERED] = false
            prefs.remove(Keys.FULL_NAME)
            prefs.remove(Keys.PHONE_NUMBER)
            prefs.remove(Keys.EMAIL)
            prefs[Keys.IS_VIP_ACTIVE] = false
        }
    }

    suspend fun setVipActive(active: Boolean) {
        context.dataStore.edit { prefs ->
            prefs[Keys.IS_VIP_ACTIVE] = active
        }
    }

    suspend fun savePredictionsCache(rawJson: String, timestampMillis: Long) {
        context.dataStore.edit { prefs ->
            prefs[Keys.CACHED_PREDICTIONS_JSON] = rawJson
            prefs[Keys.LAST_UPDATED_MILLIS] = timestampMillis
        }
    }
}
