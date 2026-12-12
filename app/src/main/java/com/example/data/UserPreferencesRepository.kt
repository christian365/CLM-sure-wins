package com.example.data

import android.content.Context
import android.util.Base64
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.example.ai.PredictionJsonParser
import com.example.model.DailyPredictionRecord
import com.example.model.MatchResultUpdate
import com.example.model.MonthlyArchiveState
import com.example.model.UserProfile
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest
import java.security.SecureRandom

private val Context.dataStore: DataStore<Preferences> by preferencesDataStore(
    name = "clm_sure_wins_preferences"
)

data class StoredAccount(
    val fullName: String,
    val phoneNumber: String,
    val email: String,
    val passwordSalt: String,
    val passwordHash: String,
    val vipExpiresAtEpochMillis: Long = 0L,
)

data class PersistedPreferences(
    val isDarkMode: Boolean = true,
    val userProfile: UserProfile = UserProfile(),
    val vipExpiresAtEpochMillis: Long = 0L,
    val isVipActive: Boolean = false,
    val hasStoredAccounts: Boolean = false,
    val archiveState: MonthlyArchiveState = MonthlyArchiveState(),
)

sealed interface AuthResult {
    data object Success : AuthResult
    data class Error(val message: String) : AuthResult
}

class UserPreferencesRepository(private val context: Context) {

    private object Keys {
        val DARK_MODE = booleanPreferencesKey("dark_mode")
        val IS_LOGGED_IN = booleanPreferencesKey("is_logged_in")
        val IS_REGISTERED = booleanPreferencesKey("is_registered")
        val FULL_NAME = stringPreferencesKey("full_name")
        val PHONE_NUMBER = stringPreferencesKey("phone_number")
        val EMAIL = stringPreferencesKey("email")
        val VIP_EXPIRES_AT = longPreferencesKey("vip_expires_at_epoch_millis")
        val ACCOUNTS_JSON = stringPreferencesKey("stored_accounts_json")
        val CACHED_PREDICTIONS_JSON = stringPreferencesKey("cached_predictions_json")
        val LAST_UPDATED_MILLIS = longPreferencesKey("last_updated_millis")
        val DAILY_ARCHIVE_JSON = stringPreferencesKey("daily_archive_json")
    }

    val preferencesFlow: Flow<PersistedPreferences> = context.dataStore.data.map { prefs ->
        val accounts = parseAccounts(prefs[Keys.ACCOUNTS_JSON])
        val isLoggedIn = prefs[Keys.IS_LOGGED_IN] ?: (prefs[Keys.IS_REGISTERED] ?: false)
        val activeEmail = prefs[Keys.EMAIL].orEmpty()
        val matchedAccount = accounts.firstOrNull {
            it.email.equals(activeEmail, ignoreCase = true)
        }

        val vipExpiresAt = matchedAccount?.vipExpiresAtEpochMillis ?: (prefs[Keys.VIP_EXPIRES_AT] ?: 0L)
        val now = System.currentTimeMillis()
        val todayIso = PredictionArchiveManager.todayIso(now)

        val rawArchive = PredictionArchiveManager.parseArchive(prefs[Keys.DAILY_ARCHIVE_JSON])
        val migratedArchive = if (rawArchive.days.isEmpty()) {
            migrateLegacyCacheIfPresent(
                legacyJson = prefs[Keys.CACHED_PREDICTIONS_JSON],
                legacyUpdatedMillis = prefs[Keys.LAST_UPDATED_MILLIS] ?: 0L,
                todayIso = todayIso,
            )
        } else {
            rawArchive
        }
        val rolledArchive = PredictionArchiveManager.applyMonthlyRollover(migratedArchive, todayIso)

        PersistedPreferences(
            isDarkMode = prefs[Keys.DARK_MODE] ?: true,
            userProfile = UserProfile(
                fullName = prefs[Keys.FULL_NAME].orEmpty(),
                phoneNumber = prefs[Keys.PHONE_NUMBER].orEmpty(),
                email = activeEmail,
                isRegistered = isLoggedIn,
            ),
            vipExpiresAtEpochMillis = vipExpiresAt,
            isVipActive = vipExpiresAt > now,
            hasStoredAccounts = accounts.isNotEmpty(),
            archiveState = rolledArchive,
        )
    }

    suspend fun getArchiveSnapshot(todayIso: String = PredictionArchiveManager.todayIso()): MonthlyArchiveState {
        val prefs = context.dataStore.data.first()
        val raw = PredictionArchiveManager.parseArchive(prefs[Keys.DAILY_ARCHIVE_JSON])
        val migrated = if (raw.days.isEmpty()) {
            migrateLegacyCacheIfPresent(
                legacyJson = prefs[Keys.CACHED_PREDICTIONS_JSON],
                legacyUpdatedMillis = prefs[Keys.LAST_UPDATED_MILLIS] ?: 0L,
                todayIso = todayIso,
            )
        } else {
            raw
        }
        return PredictionArchiveManager.applyMonthlyRollover(migrated, todayIso)
    }

    suspend fun saveLockedDailyRecord(
        record: DailyPredictionRecord,
        todayIso: String = PredictionArchiveManager.todayIso(),
    ): MonthlyArchiveState {
        var resultingState = MonthlyArchiveState()
        context.dataStore.edit { prefs ->
            val currentRaw = PredictionArchiveManager.parseArchive(prefs[Keys.DAILY_ARCHIVE_JSON])
            val migrated = if (currentRaw.days.isEmpty()) {
                migrateLegacyCacheIfPresent(
                    legacyJson = prefs[Keys.CACHED_PREDICTIONS_JSON],
                    legacyUpdatedMillis = prefs[Keys.LAST_UPDATED_MILLIS] ?: 0L,
                    todayIso = todayIso,
                )
            } else {
                currentRaw
            }
            val updated = PredictionArchiveManager.upsertLockedDay(migrated, record, todayIso)
            prefs[Keys.DAILY_ARCHIVE_JSON] = PredictionArchiveManager.serializeArchive(updated)
            resultingState = updated
        }
        return resultingState
    }

    suspend fun saveEvaluatedResultsForDate(
        dateIso: String,
        updates: List<MatchResultUpdate>,
        checkedAtMillis: Long = System.currentTimeMillis(),
    ): MonthlyArchiveState {
        var resultingState = MonthlyArchiveState()
        context.dataStore.edit { prefs ->
            val todayIso = PredictionArchiveManager.todayIso(checkedAtMillis)
            val current = PredictionArchiveManager.applyMonthlyRollover(
                PredictionArchiveManager.parseArchive(prefs[Keys.DAILY_ARCHIVE_JSON]),
                todayIso,
            )
            val updated = PredictionArchiveManager.applyResultsToDay(
                archive = current,
                dateIso = dateIso,
                updates = updates,
                checkedAtMillis = checkedAtMillis,
            )
            prefs[Keys.DAILY_ARCHIVE_JSON] = PredictionArchiveManager.serializeArchive(updated)
            resultingState = updated
        }
        return resultingState
    }

    suspend fun syncMonthlyArchiveRollover(todayIso: String = PredictionArchiveManager.todayIso()) {
        context.dataStore.edit { prefs ->
            val raw = PredictionArchiveManager.parseArchive(prefs[Keys.DAILY_ARCHIVE_JSON])
            val migrated = if (raw.days.isEmpty()) {
                migrateLegacyCacheIfPresent(
                    legacyJson = prefs[Keys.CACHED_PREDICTIONS_JSON],
                    legacyUpdatedMillis = prefs[Keys.LAST_UPDATED_MILLIS] ?: 0L,
                    todayIso = todayIso,
                )
            } else {
                raw
            }
            val rolled = PredictionArchiveManager.applyMonthlyRollover(migrated, todayIso)
            prefs[Keys.DAILY_ARCHIVE_JSON] = PredictionArchiveManager.serializeArchive(rolled)
        }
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
        password: String,
    ): AuthResult {
        val cleanName = fullName.trim()
        val cleanPhone = phoneNumber.trim()
        val cleanEmail = email.trim()

        val prefs = context.dataStore.data.first()
        val accounts = parseAccounts(prefs[Keys.ACCOUNTS_JSON]).toMutableList()

        val duplicate = accounts.any {
            it.email.equals(cleanEmail, ignoreCase = true) ||
                VipCodeManager.normalizePhone(it.phoneNumber) == VipCodeManager.normalizePhone(cleanPhone)
        }
        if (duplicate) {
            return AuthResult.Error("An account with this email or phone number already exists. Please log in.")
        }

        val salt = generateSalt()
        val hash = hashPassword(password, salt)
        accounts.add(
            StoredAccount(
                fullName = cleanName,
                phoneNumber = cleanPhone,
                email = cleanEmail,
                passwordSalt = salt,
                passwordHash = hash,
                vipExpiresAtEpochMillis = 0L,
            )
        )

        context.dataStore.edit { mutablePrefs ->
            mutablePrefs[Keys.ACCOUNTS_JSON] = serializeAccounts(accounts)
            mutablePrefs[Keys.FULL_NAME] = cleanName
            mutablePrefs[Keys.PHONE_NUMBER] = cleanPhone
            mutablePrefs[Keys.EMAIL] = cleanEmail
            mutablePrefs[Keys.IS_LOGGED_IN] = true
            mutablePrefs[Keys.IS_REGISTERED] = true
            mutablePrefs[Keys.VIP_EXPIRES_AT] = 0L
        }
        return AuthResult.Success
    }

    suspend fun loginUser(
        identifier: String,
        password: String,
    ): AuthResult {
        val cleanIdentifier = identifier.trim()
        val normalizedPhone = VipCodeManager.normalizePhone(cleanIdentifier)

        val prefs = context.dataStore.data.first()
        val accounts = parseAccounts(prefs[Keys.ACCOUNTS_JSON])

        val account = accounts.firstOrNull { acc ->
            acc.email.equals(cleanIdentifier, ignoreCase = true) ||
                (normalizedPhone.isNotEmpty() && VipCodeManager.normalizePhone(acc.phoneNumber) == normalizedPhone)
        } ?: return AuthResult.Error("No account found for that email or phone number. Please register first.")

        val computedHash = hashPassword(password, account.passwordSalt)
        if (computedHash != account.passwordHash) {
            return AuthResult.Error("Incorrect password. Please try again or tap Forgot Password.")
        }

        context.dataStore.edit { mutablePrefs ->
            mutablePrefs[Keys.FULL_NAME] = account.fullName
            mutablePrefs[Keys.PHONE_NUMBER] = account.phoneNumber
            mutablePrefs[Keys.EMAIL] = account.email
            mutablePrefs[Keys.IS_LOGGED_IN] = true
            mutablePrefs[Keys.IS_REGISTERED] = true
            mutablePrefs[Keys.VIP_EXPIRES_AT] = account.vipExpiresAtEpochMillis
        }
        return AuthResult.Success
    }

    suspend fun resetPassword(
        identifier: String,
        newPassword: String,
    ): AuthResult {
        val cleanIdentifier = identifier.trim()
        val normalizedPhone = VipCodeManager.normalizePhone(cleanIdentifier)

        val prefs = context.dataStore.data.first()
        val accounts = parseAccounts(prefs[Keys.ACCOUNTS_JSON]).toMutableList()

        val index = accounts.indexOfFirst { acc ->
            acc.email.equals(cleanIdentifier, ignoreCase = true) ||
                (normalizedPhone.isNotEmpty() && VipCodeManager.normalizePhone(acc.phoneNumber) == normalizedPhone)
        }
        if (index < 0) {
            return AuthResult.Error("No registered account matches that email or phone number.")
        }

        val salt = generateSalt()
        val hash = hashPassword(newPassword, salt)
        accounts[index] = accounts[index].copy(
            passwordSalt = salt,
            passwordHash = hash,
        )

        context.dataStore.edit { mutablePrefs ->
            mutablePrefs[Keys.ACCOUNTS_JSON] = serializeAccounts(accounts)
        }
        return AuthResult.Success
    }

    suspend fun signOut() {
        context.dataStore.edit { prefs ->
            prefs[Keys.IS_LOGGED_IN] = false
            prefs[Keys.IS_REGISTERED] = false
        }
    }

    suspend fun activateVipUntil(expiresAtEpochMillis: Long) {
        context.dataStore.edit { prefs ->
            prefs[Keys.VIP_EXPIRES_AT] = expiresAtEpochMillis
            val activeEmail = prefs[Keys.EMAIL].orEmpty()
            val accounts = parseAccounts(prefs[Keys.ACCOUNTS_JSON]).toMutableList()
            val idx = accounts.indexOfFirst { it.email.equals(activeEmail, ignoreCase = true) }
            if (idx >= 0) {
                accounts[idx] = accounts[idx].copy(vipExpiresAtEpochMillis = expiresAtEpochMillis)
                prefs[Keys.ACCOUNTS_JSON] = serializeAccounts(accounts)
            }
        }
    }

    private fun migrateLegacyCacheIfPresent(
        legacyJson: String?,
        legacyUpdatedMillis: Long,
        todayIso: String,
    ): MonthlyArchiveState {
        if (legacyJson.isNullOrBlank() || legacyUpdatedMillis <= 0L) {
            return MonthlyArchiveState()
        }
        val legacyDateIso = PredictionArchiveManager.todayIso(legacyUpdatedMillis)
        val parsed = runCatching { PredictionJsonParser.parse(legacyJson, legacyDateIso) }.getOrDefault(emptyList())
        if (parsed.isEmpty()) return MonthlyArchiveState()
        val record = DailyPredictionRecord(
            dateIso = legacyDateIso,
            generatedAtEpochMillis = legacyUpdatedMillis,
            isLocked = true,
            predictions = parsed,
        )
        return PredictionArchiveManager.upsertLockedDay(MonthlyArchiveState(), record, todayIso)
    }

    private fun generateSalt(): String {
        val bytes = ByteArray(16)
        SecureRandom().nextBytes(bytes)
        return Base64.encodeToString(bytes, Base64.NO_WRAP)
    }

    private fun hashPassword(password: String, salt: String): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val input = "$salt:$password".toByteArray(Charsets.UTF_8)
        return Base64.encodeToString(digest.digest(input), Base64.NO_WRAP)
    }

    private fun parseAccounts(raw: String?): List<StoredAccount> {
        if (raw.isNullOrBlank()) return emptyList()
        return runCatching {
            val array = JSONArray(raw)
            buildList {
                for (i in 0 until array.length()) {
                    val obj = array.getJSONObject(i)
                    add(
                        StoredAccount(
                            fullName = obj.optString("fullName"),
                            phoneNumber = obj.optString("phoneNumber"),
                            email = obj.optString("email"),
                            passwordSalt = obj.optString("passwordSalt"),
                            passwordHash = obj.optString("passwordHash"),
                            vipExpiresAtEpochMillis = obj.optLong("vipExpiresAtEpochMillis", 0L),
                        )
                    )
                }
            }
        }.getOrDefault(emptyList())
    }

    private fun serializeAccounts(accounts: List<StoredAccount>): String {
        val array = JSONArray()
        accounts.forEach { acc ->
            array.put(
                JSONObject().apply {
                    put("fullName", acc.fullName)
                    put("phoneNumber", acc.phoneNumber)
                    put("email", acc.email)
                    put("passwordSalt", acc.passwordSalt)
                    put("passwordHash", acc.passwordHash)
                    put("vipExpiresAtEpochMillis", acc.vipExpiresAtEpochMillis)
                }
            )
        }
        return array.toString()
    }
}
