package com.example.ai

import android.content.Context
import android.content.Intent
import android.util.Log
import com.example.BuildConfig
import com.google.firebase.FirebaseApp
import com.google.firebase.appcheck.FirebaseAppCheck
import com.google.firebase.appcheck.debug.DebugAppCheckProviderFactory
import com.google.firebase.appcheck.recaptcha.RecaptchaAppCheckProviderFactory
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume

private const val TAG = "AppCheckInit"

private const val DEBUG_TOKEN_EXTRA = "FIREBASE_APPCHECK_DEBUG_TOKEN"
private const val DEBUG_STORE_PREFIX = "com.google.firebase.appcheck.debug.store."
private const val DEBUG_SECRET_KEY = "com.google.firebase.appcheck.debug.DEBUG_SECRET"
private const val EXPLICIT_DEBUG_PREFS = "clm_appcheck_explicit_prefs"
private const val KEY_EXPLICIT_DEBUG_TOKEN = "explicit_debug_token"
private const val RECAPTCHA_SITE_KEY_RES = "recaptcha_site_key"

@Volatile
private var firstAppCheckFailureReason: String? = null

enum class DebugAppCheckResolution {
    USE_INTENT_DEBUG_TOKEN,
    USE_SAVED_EXPLICIT_DEBUG_TOKEN,
    USE_BUILD_DEBUG_TOKEN,
    USE_RECAPTCHA_FALLBACK,
}

internal fun resolveDebugAppCheckMode(
    intentDebugToken: String?,
    savedExplicitDebugToken: String?,
    buildConfigDebugToken: String? = null,
): DebugAppCheckResolution = when {
    !intentDebugToken.isNullOrBlank() -> DebugAppCheckResolution.USE_INTENT_DEBUG_TOKEN
    !savedExplicitDebugToken.isNullOrBlank() -> DebugAppCheckResolution.USE_SAVED_EXPLICIT_DEBUG_TOKEN
    !buildConfigDebugToken.isNullOrBlank() -> DebugAppCheckResolution.USE_BUILD_DEBUG_TOKEN
    else -> DebugAppCheckResolution.USE_RECAPTCHA_FALLBACK
}

fun ensureFirebaseInitialized(context: Context): Boolean {
    val appContext = context.applicationContext ?: context
    if (FirebaseApp.getApps(appContext).isNotEmpty()) {
        return true
    }
    return try {
        FirebaseApp.initializeApp(appContext) != null &&
            FirebaseApp.getApps(appContext).isNotEmpty()
    } catch (e: Exception) {
        Log.e(TAG, "FirebaseApp.initializeApp failed", e)
        false
    }
}

fun configureAppCheck(context: Context, intent: Intent?) {
    try {
        val appContext = context.applicationContext ?: context
        if (!ensureFirebaseInitialized(appContext)) {
            Log.e(
                TAG,
                "Default FirebaseApp could not be initialized. Ensure app/google-services.json is present in the APK build."
            )
            return
        }

        if (BuildConfig.DEBUG) {
            val intentDebugToken = intent?.getStringExtra(DEBUG_TOKEN_EXTRA)?.trim()
            val persistenceKey = FirebaseApp.getInstance().persistenceKey
            val sdkDebugPrefs = appContext.getSharedPreferences(
                "$DEBUG_STORE_PREFIX$persistenceKey",
                Context.MODE_PRIVATE
            )
            val explicitPrefs = appContext.getSharedPreferences(
                EXPLICIT_DEBUG_PREFS,
                Context.MODE_PRIVATE
            )
            val savedExplicitToken = explicitPrefs.getString(KEY_EXPLICIT_DEBUG_TOKEN, null)?.trim()
            val buildDebugToken = BuildConfig.APP_CHECK_DEBUG_TOKEN.trim().takeIf { it.isNotEmpty() }

            when (resolveDebugAppCheckMode(intentDebugToken, savedExplicitToken, buildDebugToken)) {
                DebugAppCheckResolution.USE_INTENT_DEBUG_TOKEN -> {
                    val token = intentDebugToken!!
                    // Synchronous commit() ensures the debug token is persisted before factory init.
                    sdkDebugPrefs.edit()
                        .putString(DEBUG_SECRET_KEY, token)
                        .commit()
                    explicitPrefs.edit()
                        .putString(KEY_EXPLICIT_DEBUG_TOKEN, token)
                        .commit()
                    Log.d(TAG, "App Check debug secret configured from launch intent.")
                    FirebaseAppCheck.getInstance().installAppCheckProviderFactory(
                        DebugAppCheckProviderFactory.getInstance()
                    )
                    Log.d(TAG, "DebugAppCheckProviderFactory installed.")
                }

                DebugAppCheckResolution.USE_SAVED_EXPLICIT_DEBUG_TOKEN -> {
                    val token = savedExplicitToken!!
                    sdkDebugPrefs.edit()
                        .putString(DEBUG_SECRET_KEY, token)
                        .commit()
                    Log.d(TAG, "Using previously persisted explicit App Check debug secret.")
                    FirebaseAppCheck.getInstance().installAppCheckProviderFactory(
                        DebugAppCheckProviderFactory.getInstance()
                    )
                }

                DebugAppCheckResolution.USE_BUILD_DEBUG_TOKEN -> {
                    val token = buildDebugToken!!
                    sdkDebugPrefs.edit()
                        .putString(DEBUG_SECRET_KEY, token)
                        .commit()
                    Log.d(TAG, "Using build-configured App Check debug secret.")
                    FirebaseAppCheck.getInstance().installAppCheckProviderFactory(
                        DebugAppCheckProviderFactory.getInstance()
                    )
                }

                DebugAppCheckResolution.USE_RECAPTCHA_FALLBACK -> {
                    // Clear any stale SDK-generated random UUID from earlier installs so physical
                    // sideloaded devices are not trapped using an unregistered debug secret.
                    if (sdkDebugPrefs.contains(DEBUG_SECRET_KEY)) {
                        sdkDebugPrefs.edit()
                            .remove(DEBUG_SECRET_KEY)
                            .commit()
                        Log.d(TAG, "Cleared unregistered SDK debug secret before installing reCAPTCHA.")
                    }
                    Log.w(TAG, "No explicit debug token found; installing reCAPTCHA Enterprise provider.")
                    if (!installRecaptchaProvider(appContext)) {
                        FirebaseAppCheck.getInstance().installAppCheckProviderFactory(
                            DebugAppCheckProviderFactory.getInstance()
                        )
                        Log.d(TAG, "DebugAppCheckProviderFactory fallback installed.")
                    }
                }
            }
        } else {
            installRecaptchaProvider(appContext)
        }
    } catch (e: Exception) {
        Log.e(TAG, "Failed to initialize Firebase App Check", e)
    }
}

private fun readStringResourceSafely(context: Context, resourceName: String): String? {
    val resId = context.resources.getIdentifier(resourceName, "string", context.packageName)
    if (resId == 0) return null
    return context.getString(resId).trim().takeIf { it.isNotEmpty() }
}

private fun installRecaptchaProvider(appContext: Context): Boolean {
    val siteKey = readStringResourceSafely(appContext, RECAPTCHA_SITE_KEY_RES)
    if (!siteKey.isNullOrBlank()) {
        FirebaseAppCheck.getInstance().installAppCheckProviderFactory(
            RecaptchaAppCheckProviderFactory.getInstance(siteKey)
        )
        Log.d(TAG, "RecaptchaAppCheckProviderFactory installed.")
        return true
    } else {
        Log.e(TAG, "recaptcha_site_key string resource missing or blank in package.")
    }
    return false
}

/**
 * Verifies an App Check token can be obtained BEFORE calling Firebase.ai so we capture the
 * exact underlying provider error (e.g., 403 / reCAPTCHA rejection) before SDK RetryManager
 * masks subsequent calls as "Too many attempts."
 */
suspend fun ensureAppCheckTokenReady(): String? {
    val result = withTimeoutOrNull(8_000L) {
        suspendCancellableCoroutine<String?> { continuation ->
            try {
                FirebaseAppCheck.getInstance()
                    .getAppCheckToken(false)
                    .addOnSuccessListener { tokenResult ->
                        if (continuation.isActive) {
                            if (tokenResult.token.isNotBlank()) {
                                firstAppCheckFailureReason = null
                                continuation.resume(null)
                            } else {
                                continuation.resume("App Check provider returned an empty token.")
                            }
                        }
                    }
                    .addOnFailureListener { exception ->
                        if (continuation.isActive) {
                            val detail = exception.localizedMessage
                                ?: exception.message
                                ?: exception.javaClass.simpleName
                            val formatted = "${exception.javaClass.simpleName}: $detail"
                            val isRetryBackoff = "too many attempts" in detail.lowercase()
                            if (!isRetryBackoff || firstAppCheckFailureReason == null) {
                                firstAppCheckFailureReason = formatted
                            }
                            continuation.resume(
                                if (isRetryBackoff && firstAppCheckFailureReason != null &&
                                    "too many attempts" !in firstAppCheckFailureReason!!.lowercase()
                                ) {
                                    "${firstAppCheckFailureReason} (Retry cooldown active; reopen app after fixing Firebase App Check)"
                                } else {
                                    formatted
                                }
                            )
                        }
                    }
            } catch (e: Exception) {
                if (continuation.isActive) {
                    continuation.resume("${e.javaClass.simpleName}: ${e.localizedMessage ?: e.message}")
                }
            }
        }
    }
    return result
}

suspend fun diagnoseAppCheckFailure(): String? = ensureAppCheckTokenReady()
