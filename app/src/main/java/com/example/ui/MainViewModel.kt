package com.example.ui

import android.app.Application
import android.util.Log
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.ai.FirebaseAiPredictionEngine
import com.example.ai.ensureFirebaseInitialized
import com.example.data.AuthResult
import com.example.data.PersistedPreferences
import com.example.data.PredictionArchiveManager
import com.example.data.PredictionRepository
import com.example.data.UserPreferencesRepository
import com.example.data.VipCodeManager
import com.example.data.VipCodeValidationResult
import com.example.model.DailyPredictionRecord
import com.example.model.MatchPrediction
import com.example.model.MatchResultStatus
import com.example.model.MonthlyArchiveState
import com.example.model.PredictionUiState
import com.example.model.UserProfile
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

private const val TAG = "MainViewModel"
const val FREE_MATCH_LIMIT = 3

data class AppShellState(
    val isPreferencesLoaded: Boolean = false,
    val isDarkMode: Boolean = true,
    val userProfile: UserProfile = UserProfile(),
    val vipExpiresAtEpochMillis: Long = 0L,
    val isVipActive: Boolean = false,
    val hasStoredAccounts: Boolean = false,
    val authError: String? = null,
    val authInfoMessage: String? = null,
    val todayDateIso: String = PredictionArchiveManager.todayIso(),
    val yesterdayDateIso: String = PredictionArchiveManager.yesterdayIso(),
    val archiveState: MonthlyArchiveState = MonthlyArchiveState(),
    val predictionState: PredictionUiState = PredictionUiState.Idle,
    val checkingResultsForDateIso: String? = null,
    val resultsStatusMessage: String? = null,
    val vipActivationError: String? = null,
    val vipActivationSuccess: Boolean = false,
) {
    val yesterdayRecord: DailyPredictionRecord?
        get() = archiveState.days.firstOrNull { it.dateIso == yesterdayDateIso }
}

class MainViewModel(application: Application) : AndroidViewModel(application) {

    private val preferencesRepository = UserPreferencesRepository(application.applicationContext)
    private val predictionRepository = PredictionRepository(
        aiEngine = FirebaseAiPredictionEngine(),
        preferencesRepository = preferencesRepository,
    )

    private val _uiState = MutableStateFlow(AppShellState())
    val uiState: StateFlow<AppShellState> = _uiState.asStateFlow()

    private var scanJob: Job? = null
    private var resultsJob: Job? = null
    private var lastAutoScannedDateIso: String? = null
    private val autoCheckedResultDates = mutableSetOf<String>()

    init {
        viewModelScope.launch {
            preferencesRepository.preferencesFlow.collect { prefs: PersistedPreferences ->
                val todayIso = PredictionArchiveManager.todayIso()
                val yesterdayIso = PredictionArchiveManager.yesterdayIso()
                val todayLockedRecord = prefs.archiveState.days.firstOrNull {
                    it.dateIso == todayIso &&
                        it.isGroundedVerified &&
                        it.predictions.isNotEmpty() &&
                        it.engineVersion >= PredictionArchiveManager.CURRENT_ENGINE_VERSION
                }

                _uiState.update { current ->
                    val nextPredictionState = when {
                        current.predictionState is PredictionUiState.Loading -> current.predictionState
                        todayLockedRecord != null -> PredictionUiState.Success(
                            predictions = todayLockedRecord.predictions,
                            lastUpdatedEpochMillis = todayLockedRecord.generatedAtEpochMillis,
                            dateIso = todayLockedRecord.dateIso,
                            isLockedForToday = true,
                            groundingSources = todayLockedRecord.groundingSources,
                        )
                        current.predictionState is PredictionUiState.Success &&
                            current.predictionState.dateIso == todayIso -> current.predictionState
                        current.predictionState is PredictionUiState.Error &&
                            current.predictionState.dateIso == todayIso -> current.predictionState
                        else -> PredictionUiState.Idle
                    }

                    current.copy(
                        isPreferencesLoaded = true,
                        isDarkMode = prefs.isDarkMode,
                        userProfile = prefs.userProfile,
                        vipExpiresAtEpochMillis = prefs.vipExpiresAtEpochMillis,
                        isVipActive = prefs.isVipActive,
                        hasStoredAccounts = prefs.hasStoredAccounts,
                        todayDateIso = todayIso,
                        yesterdayDateIso = yesterdayIso,
                        archiveState = prefs.archiveState,
                        predictionState = nextPredictionState,
                    )
                }

                if (prefs.userProfile.isRegistered &&
                    todayLockedRecord == null &&
                    lastAutoScannedDateIso != todayIso
                ) {
                    lastAutoScannedDateIso = todayIso
                    scanPredictions()
                }
            }
        }
    }

    fun refreshDateRollover() {
        val currentToday = PredictionArchiveManager.todayIso()
        val currentYesterday = PredictionArchiveManager.yesterdayIso()
        if (_uiState.value.todayDateIso != currentToday) {
            viewModelScope.launch {
                preferencesRepository.syncMonthlyArchiveRollover(currentToday)
                val todayRecord = predictionRepository.getLockedRecordForDate(
                    currentToday,
                    requireGrounded = true,
                    minEngineVersion = PredictionArchiveManager.CURRENT_ENGINE_VERSION,
                )
                _uiState.update { state ->
                    state.copy(
                        todayDateIso = currentToday,
                        yesterdayDateIso = currentYesterday,
                        predictionState = if (todayRecord != null) {
                            PredictionUiState.Success(
                                predictions = todayRecord.predictions,
                                lastUpdatedEpochMillis = todayRecord.generatedAtEpochMillis,
                                dateIso = todayRecord.dateIso,
                                isLockedForToday = true,
                                groundingSources = todayRecord.groundingSources,
                            )
                        } else {
                            PredictionUiState.Idle
                        },
                    )
                }
                if (_uiState.value.userProfile.isRegistered && todayRecord == null) {
                    lastAutoScannedDateIso = currentToday
                    scanPredictions()
                }
            }
        }
    }

    fun toggleDarkMode(enabled: Boolean) {
        viewModelScope.launch {
            preferencesRepository.setDarkMode(enabled)
        }
    }

    fun clearAuthFeedback() {
        _uiState.update { it.copy(authError = null, authInfoMessage = null) }
    }

    fun loginUser(
        identifier: String,
        password: String,
        onSuccess: () -> Unit,
    ) {
        viewModelScope.launch {
            _uiState.update { it.copy(authError = null, authInfoMessage = null) }
            when (val result = preferencesRepository.loginUser(identifier, password)) {
                is AuthResult.Success -> {
                    onSuccess()
                    val todayIso = PredictionArchiveManager.todayIso()
                    val lockedToday = predictionRepository.getLockedRecordForDate(
                        todayIso,
                        requireGrounded = true,
                        minEngineVersion = PredictionArchiveManager.CURRENT_ENGINE_VERSION,
                    )
                    if (lockedToday != null) {
                        _uiState.update {
                            it.copy(
                                todayDateIso = todayIso,
                                predictionState = PredictionUiState.Success(
                                    predictions = lockedToday.predictions,
                                    lastUpdatedEpochMillis = lockedToday.generatedAtEpochMillis,
                                    dateIso = lockedToday.dateIso,
                                    isLockedForToday = true,
                                    groundingSources = lockedToday.groundingSources,
                                ),
                            )
                        }
                    } else if (lastAutoScannedDateIso != todayIso) {
                        lastAutoScannedDateIso = todayIso
                        scanPredictions()
                    }
                }
                is AuthResult.Error -> {
                    _uiState.update { it.copy(authError = result.message) }
                }
            }
        }
    }

    fun registerUser(
        fullName: String,
        phoneNumber: String,
        email: String,
        password: String,
        onComplete: () -> Unit,
    ) {
        viewModelScope.launch {
            _uiState.update { it.copy(authError = null, authInfoMessage = null) }
            when (val result = preferencesRepository.registerUser(fullName, phoneNumber, email, password)) {
                is AuthResult.Success -> {
                    onComplete()
                    val todayIso = PredictionArchiveManager.todayIso()
                    val lockedToday = predictionRepository.getLockedRecordForDate(
                        todayIso,
                        requireGrounded = true,
                        minEngineVersion = PredictionArchiveManager.CURRENT_ENGINE_VERSION,
                    )
                    if (lockedToday == null && lastAutoScannedDateIso != todayIso) {
                        lastAutoScannedDateIso = todayIso
                        scanPredictions()
                    }
                }
                is AuthResult.Error -> {
                    _uiState.update { it.copy(authError = result.message) }
                }
            }
        }
    }

    fun resetPassword(
        identifier: String,
        newPassword: String,
        onResetSuccess: () -> Unit,
    ) {
        viewModelScope.launch {
            _uiState.update { it.copy(authError = null, authInfoMessage = null) }
            when (val result = preferencesRepository.resetPassword(identifier, newPassword)) {
                is AuthResult.Success -> {
                    _uiState.update {
                        it.copy(
                            authError = null,
                            authInfoMessage = "Password updated. You can now log in with your new password.",
                        )
                    }
                    onResetSuccess()
                }
                is AuthResult.Error -> {
                    _uiState.update { it.copy(authError = result.message) }
                }
            }
        }
    }

    fun signOut(onSignedOut: () -> Unit) {
        viewModelScope.launch {
            scanJob?.cancel()
            resultsJob?.cancel()
            lastAutoScannedDateIso = null
            preferencesRepository.signOut()
            _uiState.update {
                it.copy(
                    authError = null,
                    authInfoMessage = null,
                    vipActivationError = null,
                    vipActivationSuccess = false,
                )
            }
            onSignedOut()
        }
    }

    /**
     * Generates today's date-specific 3-0 predictions ONCE per calendar date and locks them.
     * Any subsequent reload or refresh on the same date returns the exact locked predictions.
     */
    fun scanPredictions() {
        if (scanJob?.isActive == true) return
        val todayIso = PredictionArchiveManager.todayIso()
        val yesterdayIso = PredictionArchiveManager.yesterdayIso()

        val previousCached = when (val current = _uiState.value.predictionState) {
            is PredictionUiState.Success -> if (current.dateIso == todayIso) current.predictions to current.lastUpdatedEpochMillis else emptyList<MatchPrediction>() to 0L
            is PredictionUiState.Error -> if (current.dateIso == todayIso) current.cachedPredictions to current.lastUpdatedEpochMillis else emptyList<MatchPrediction>() to 0L
            else -> emptyList<MatchPrediction>() to 0L
        }

        scanJob = viewModelScope.launch {
            // 1. Check locked grounded archive first — refreshing must NEVER replace today's verified picks.
            val lockedToday = predictionRepository.getLockedRecordForDate(
                todayIso,
                requireGrounded = true,
                minEngineVersion = PredictionArchiveManager.CURRENT_ENGINE_VERSION,
            )
            if (lockedToday != null && lockedToday.isLocked) {
                _uiState.update {
                    it.copy(
                        todayDateIso = todayIso,
                        yesterdayDateIso = yesterdayIso,
                        predictionState = PredictionUiState.Success(
                            predictions = lockedToday.predictions,
                            lastUpdatedEpochMillis = lockedToday.generatedAtEpochMillis,
                            dateIso = lockedToday.dateIso,
                            isLockedForToday = true,
                            groundingSources = lockedToday.groundingSources,
                        ),
                    )
                }
                return@launch
            }

            if (!ensureFirebaseInitialized(getApplication())) {
                _uiState.update {
                    it.copy(
                        todayDateIso = todayIso,
                        yesterdayDateIso = yesterdayIso,
                        predictionState = PredictionUiState.Error(
                            message = "Firebase is not configured in this APK build (missing google-services.json). Include app/google-services.json or set GOOGLE_SERVICES_JSON in GitHub Secrets and rebuild.",
                            cachedPredictions = previousCached.first,
                            lastUpdatedEpochMillis = previousCached.second,
                            dateIso = todayIso,
                        ),
                    )
                }
                return@launch
            }

            _uiState.update {
                it.copy(
                    todayDateIso = todayIso,
                    yesterdayDateIso = yesterdayIso,
                    predictionState = PredictionUiState.Loading,
                )
            }
            try {
                val record = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                    predictionRepository.getOrGenerateLockedPredictionsForDate(
                        targetDateIso = todayIso,
                    )
                }
                _uiState.update {
                    it.copy(
                        predictionState = PredictionUiState.Success(
                            predictions = record.predictions,
                            lastUpdatedEpochMillis = record.generatedAtEpochMillis,
                            dateIso = record.dateIso,
                            isLockedForToday = true,
                            groundingSources = record.groundingSources,
                        )
                    )
                }
            } catch (e: TimeoutCancellationException) {
                Log.e(TAG, "Match prediction search timed out", e)
                _uiState.update {
                    it.copy(
                        predictionState = PredictionUiState.Error(
                            message = "Loading matches timed out. Please check your connection and try again.",
                            cachedPredictions = previousCached.first,
                            lastUpdatedEpochMillis = previousCached.second,
                            dateIso = todayIso,
                        )
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Match prediction search failed", e)
                _uiState.update {
                    it.copy(
                        predictionState = PredictionUiState.Error(
                            message = e.localizedMessage ?: "Unable to load today's matches.",
                            cachedPredictions = previousCached.first,
                            lastUpdatedEpochMillis = previousCached.second,
                            dateIso = todayIso,
                        )
                    )
                }
            }
        }
    }

    fun autoCheckResultsIfNeeded(dateIso: String) {
        if (dateIso >= _uiState.value.todayDateIso) return
        if (dateIso in autoCheckedResultDates) return
        val dayRecord = _uiState.value.archiveState.days.firstOrNull { it.dateIso == dateIso } ?: return
        val hasPending = dayRecord.predictions.any { it.resultStatus == MatchResultStatus.PENDING }
        if (!hasPending) return
        autoCheckedResultDates.add(dateIso)
        checkResultsForDate(dateIso)
    }

    fun checkResultsForDate(dateIso: String) {
        if (resultsJob?.isActive == true) return
        val dayRecord = _uiState.value.archiveState.days.firstOrNull { it.dateIso == dateIso } ?: return
        if (dayRecord.predictions.isEmpty()) return

        if (!ensureFirebaseInitialized(getApplication())) {
            _uiState.update {
                it.copy(resultsStatusMessage = "Firebase is not configured in this APK build to check match results.")
            }
            return
        }

        resultsJob = viewModelScope.launch {
            _uiState.update {
                it.copy(
                    checkingResultsForDateIso = dateIso,
                    resultsStatusMessage = null,
                )
            }
            try {
                predictionRepository.evaluateResultsForDate(
                    dateIso = dateIso,
                    matches = dayRecord.predictions,
                )
                _uiState.update {
                    it.copy(
                        checkingResultsForDateIso = null,
                        resultsStatusMessage = "Results updated for ${PredictionArchiveManager.formatShortDate(dateIso)}.",
                    )
                }
            } catch (e: TimeoutCancellationException) {
                Log.e(TAG, "Result verification timed out for $dateIso", e)
                _uiState.update {
                    it.copy(
                        checkingResultsForDateIso = null,
                        resultsStatusMessage = "Result check timed out. Tap Check Results to retry.",
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Result verification failed for $dateIso", e)
                _uiState.update {
                    it.copy(
                        checkingResultsForDateIso = null,
                        resultsStatusMessage = e.localizedMessage ?: "Unable to verify results right now.",
                    )
                }
            }
        }
    }

    fun checkNextPendingPastDay() {
        val todayIso = _uiState.value.todayDateIso
        val nextPendingDay = _uiState.value.archiveState.days.firstOrNull { day ->
            day.dateIso < todayIso && day.predictions.any { it.resultStatus == MatchResultStatus.PENDING }
        }
        if (nextPendingDay != null) {
            checkResultsForDate(nextPendingDay.dateIso)
        } else {
            _uiState.update {
                it.copy(resultsStatusMessage = "All past archived predictions are already up to date.")
            }
        }
    }

    fun clearResultsStatusMessage() {
        _uiState.update { it.copy(resultsStatusMessage = null) }
    }

    fun activateVipWithCode(rawCode: String) {
        val registeredPhone = _uiState.value.userProfile.phoneNumber
        when (val result = VipCodeManager.verifyCode(rawCode, registeredPhone)) {
            is VipCodeValidationResult.Invalid -> {
                _uiState.update {
                    it.copy(
                        vipActivationError = result.reason,
                        vipActivationSuccess = false,
                    )
                }
            }
            is VipCodeValidationResult.Valid -> {
                viewModelScope.launch {
                    preferencesRepository.activateVipUntil(result.expiresAtEpochMillis)
                    _uiState.update {
                        it.copy(
                            vipActivationError = null,
                            vipActivationSuccess = true,
                        )
                    }
                }
            }
        }
    }

    fun clearVipFeedback() {
        _uiState.update {
            it.copy(vipActivationError = null, vipActivationSuccess = false)
        }
    }
}
