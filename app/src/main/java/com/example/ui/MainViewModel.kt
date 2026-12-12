package com.example.ui

import android.app.Application
import android.util.Log
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.ai.FirebaseAiPredictionEngine
import com.example.ai.ensureFirebaseInitialized
import com.example.data.AuthResult
import com.example.data.PersistedPreferences
import com.example.data.PredictionRepository
import com.example.data.UserPreferencesRepository
import com.example.data.VipCodeManager
import com.example.data.VipCodeValidationResult
import com.example.model.MatchPrediction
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
    val predictionState: PredictionUiState = PredictionUiState.Idle,
    val vipActivationError: String? = null,
    val vipActivationSuccess: Boolean = false,
)

class MainViewModel(application: Application) : AndroidViewModel(application) {

    private val preferencesRepository = UserPreferencesRepository(application.applicationContext)
    private val predictionRepository = PredictionRepository(
        aiEngine = FirebaseAiPredictionEngine(),
        preferencesRepository = preferencesRepository,
    )

    private val _uiState = MutableStateFlow(AppShellState())
    val uiState: StateFlow<AppShellState> = _uiState.asStateFlow()

    private var scanJob: Job? = null
    private var hasAutoScanned = false

    init {
        viewModelScope.launch {
            preferencesRepository.preferencesFlow.collect { prefs: PersistedPreferences ->
                val cachedList = predictionRepository.parseCachedPredictions(prefs.cachedPredictionsJson)
                _uiState.update { current ->
                    val nextPredictionState = when {
                        current.predictionState is PredictionUiState.Loading -> current.predictionState
                        current.predictionState is PredictionUiState.Success -> current.predictionState
                        cachedList.isNotEmpty() -> PredictionUiState.Success(
                            predictions = cachedList,
                            lastUpdatedEpochMillis = prefs.lastUpdatedEpochMillis,
                        )
                        else -> current.predictionState
                    }
                    current.copy(
                        isPreferencesLoaded = true,
                        isDarkMode = prefs.isDarkMode,
                        userProfile = prefs.userProfile,
                        vipExpiresAtEpochMillis = prefs.vipExpiresAtEpochMillis,
                        isVipActive = prefs.isVipActive,
                        hasStoredAccounts = prefs.hasStoredAccounts,
                        predictionState = nextPredictionState,
                    )
                }

                if (prefs.userProfile.isRegistered && cachedList.isEmpty() && !hasAutoScanned) {
                    hasAutoScanned = true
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
                    if (_uiState.value.predictionState is PredictionUiState.Idle && !hasAutoScanned) {
                        hasAutoScanned = true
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
                    if (_uiState.value.predictionState is PredictionUiState.Idle && !hasAutoScanned) {
                        hasAutoScanned = true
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
            hasAutoScanned = false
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

    fun scanPredictions() {
        if (scanJob?.isActive == true) return
        val previousCached = when (val current = _uiState.value.predictionState) {
            is PredictionUiState.Success -> current.predictions to current.lastUpdatedEpochMillis
            is PredictionUiState.Error -> current.cachedPredictions to current.lastUpdatedEpochMillis
            else -> emptyList<MatchPrediction>() to 0L
        }

        if (!ensureFirebaseInitialized(getApplication())) {
            _uiState.update {
                it.copy(
                    predictionState = PredictionUiState.Error(
                        message = "Firebase is not configured in this APK build (missing google-services.json). Include app/google-services.json or set GOOGLE_SERVICES_JSON in GitHub Secrets and rebuild.",
                        cachedPredictions = previousCached.first,
                        lastUpdatedEpochMillis = previousCached.second,
                    )
                )
            }
            return
        }

        scanJob = viewModelScope.launch {
            _uiState.update { it.copy(predictionState = PredictionUiState.Loading(receivedChunks = 0)) }
            try {
                val (matches, timestamp) = predictionRepository.generateFreshThreeZeroPredictions(
                    onChunkProgress = { chunks ->
                        _uiState.update { state ->
                            if (state.predictionState is PredictionUiState.Loading) {
                                state.copy(predictionState = PredictionUiState.Loading(chunks))
                            } else {
                                state
                            }
                        }
                    }
                )
                _uiState.update {
                    it.copy(
                        predictionState = PredictionUiState.Success(
                            predictions = matches,
                            lastUpdatedEpochMillis = timestamp,
                        )
                    )
                }
            } catch (e: TimeoutCancellationException) {
                Log.e(TAG, "AI prediction scan timed out", e)
                _uiState.update {
                    it.copy(
                        predictionState = PredictionUiState.Error(
                            message = "The AI 3-0 scan timed out. Please check your connection and try again.",
                            cachedPredictions = previousCached.first,
                            lastUpdatedEpochMillis = previousCached.second,
                        )
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "AI prediction scan failed", e)
                _uiState.update {
                    it.copy(
                        predictionState = PredictionUiState.Error(
                            message = e.localizedMessage ?: "Unable to complete AI 3-0 prediction scan.",
                            cachedPredictions = previousCached.first,
                            lastUpdatedEpochMillis = previousCached.second,
                        )
                    )
                }
            }
        }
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
