package com.example

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import com.example.ai.configureAppCheck
import com.example.ui.MainViewModel
import android.net.Uri
import androidx.navigation.NavType
import androidx.navigation.navArgument
import com.example.model.PredictionUiState
import com.example.ui.screens.AccountScreen
import com.example.ui.screens.DashboardScreen
import com.example.ui.screens.LoginScreen
import com.example.ui.screens.MatchDetailScreen
import com.example.ui.screens.RegistrationScreen
import com.example.ui.screens.VipSubscriptionScreen
import com.example.ui.theme.ClmSureWinsTheme

const val ROUTE_LOGIN = "login"
const val ROUTE_REGISTRATION = "registration"
const val ROUTE_DASHBOARD = "dashboard"
const val ROUTE_MATCH_DETAIL = "match_detail"
const val ROUTE_VIP = "vip_subscription"
const val ROUTE_ACCOUNT = "account"

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // STEP 1: Configure Firebase App Check with launch intent before any UI or Firebase calls.
        configureAppCheck(this, intent)

        enableEdgeToEdge()

        setContent {
            val viewModel: MainViewModel = viewModel()
            val state by viewModel.uiState.collectAsStateWithLifecycle()

            ClmSureWinsTheme(darkTheme = state.isDarkMode) {
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = MaterialTheme.colorScheme.background,
                ) {
                    if (!state.isPreferencesLoaded) {
                        Box(
                            modifier = Modifier.fillMaxSize(),
                            contentAlignment = Alignment.Center,
                        ) {
                            CircularProgressIndicator(color = MaterialTheme.colorScheme.primary)
                        }
                    } else {
                        ClmNavGraph(viewModel = viewModel)
                    }
                }
            }
        }
    }
}

@Composable
private fun ClmNavGraph(viewModel: MainViewModel) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val navController = rememberNavController()
    val startDestination = if (state.userProfile.isRegistered) ROUTE_DASHBOARD else ROUTE_LOGIN

    NavHost(
        navController = navController,
        startDestination = startDestination,
    ) {
        composable(ROUTE_LOGIN) {
            LoginScreen(
                isDarkMode = state.isDarkMode,
                authError = state.authError,
                authInfoMessage = state.authInfoMessage,
                onToggleDarkMode = viewModel::toggleDarkMode,
                onLoginSubmit = { identifier, password ->
                    viewModel.loginUser(identifier, password) {
                        navController.navigate(ROUTE_DASHBOARD) {
                            popUpTo(ROUTE_LOGIN) { inclusive = true }
                            launchSingleTop = true
                        }
                    }
                },
                onResetPassword = viewModel::resetPassword,
                onNavigateToRegister = {
                    navController.navigate(ROUTE_REGISTRATION) {
                        launchSingleTop = true
                    }
                },
                onClearFeedback = viewModel::clearAuthFeedback,
            )
        }

        composable(ROUTE_REGISTRATION) {
            RegistrationScreen(
                isDarkMode = state.isDarkMode,
                authError = state.authError,
                onToggleDarkMode = viewModel::toggleDarkMode,
                onRegisterSuccess = { fullName, phone, email, password ->
                    viewModel.registerUser(fullName, phone, email, password) {
                        navController.navigate(ROUTE_DASHBOARD) {
                            popUpTo(0) { inclusive = true }
                            launchSingleTop = true
                        }
                    }
                },
                onNavigateBackToLogin = {
                    navController.popBackStack()
                },
                onClearError = viewModel::clearAuthFeedback,
            )
        }

        composable(ROUTE_DASHBOARD) {
            DashboardScreen(
                state = state,
                onToggleDarkMode = viewModel::toggleDarkMode,
                onScanPredictions = viewModel::scanPredictions,
                onRefreshDateRollover = viewModel::refreshDateRollover,
                onCheckResultsForDate = viewModel::checkResultsForDate,
                onAutoCheckResults = viewModel::autoCheckResultsIfNeeded,
                onCheckPendingResults = viewModel::checkNextPendingPastDay,
                onDismissResultsMessage = viewModel::clearResultsStatusMessage,
                onOpenMatchDetail = { dateIso, matchId ->
                    val encodedDate = Uri.encode(dateIso)
                    val encodedId = Uri.encode(matchId)
                    navController.navigate("$ROUTE_MATCH_DETAIL/$encodedDate/$encodedId") {
                        launchSingleTop = true
                    }
                },
                onOpenVip = {
                    viewModel.clearVipFeedback()
                    navController.navigate(ROUTE_VIP)
                },
                onOpenAccount = {
                    navController.navigate(ROUTE_ACCOUNT)
                },
            )
        }

        composable(
            route = "$ROUTE_MATCH_DETAIL/{dateIso}/{matchId}",
            arguments = listOf(
                navArgument("dateIso") { type = NavType.StringType },
                navArgument("matchId") { type = NavType.StringType },
            ),
        ) { backStackEntry ->
            val dateIso = backStackEntry.arguments?.getString("dateIso").orEmpty()
            val matchId = backStackEntry.arguments?.getString("matchId").orEmpty()
            val dayRecord = state.archiveState.days.firstOrNull { it.dateIso == dateIso }
            val currentSuccess = state.predictionState as? PredictionUiState.Success
            val prediction = dayRecord?.predictions?.firstOrNull { it.id == matchId }
                ?: currentSuccess?.predictions?.firstOrNull { it.id == matchId }
            val sources = dayRecord?.groundingSources
                ?: currentSuccess?.groundingSources
                ?: emptyList()

            MatchDetailScreen(
                prediction = prediction,
                isDarkMode = state.isDarkMode,
                groundingSources = sources,
                onToggleDarkMode = viewModel::toggleDarkMode,
                onBack = { navController.popBackStack() },
            )
        }

        composable(ROUTE_VIP) {
            VipSubscriptionScreen(
                userProfile = state.userProfile,
                isVipActive = state.isVipActive,
                vipExpiresAtEpochMillis = state.vipExpiresAtEpochMillis,
                activationError = state.vipActivationError,
                activationSuccess = state.vipActivationSuccess,
                onActivateCode = viewModel::activateVipWithCode,
                onBack = { navController.popBackStack() },
            )
        }

        composable(ROUTE_ACCOUNT) {
            AccountScreen(
                userProfile = state.userProfile,
                isDarkMode = state.isDarkMode,
                isVipActive = state.isVipActive,
                vipExpiresAtEpochMillis = state.vipExpiresAtEpochMillis,
                onToggleDarkMode = viewModel::toggleDarkMode,
                onOpenVip = {
                    viewModel.clearVipFeedback()
                    navController.navigate(ROUTE_VIP)
                },
                onSignOut = {
                    viewModel.signOut {
                        navController.navigate(ROUTE_LOGIN) {
                            popUpTo(0) { inclusive = true }
                            launchSingleTop = true
                        }
                    }
                },
                onBack = { navController.popBackStack() },
            )
        }
    }
}
