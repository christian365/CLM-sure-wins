package com.example

import android.content.Context
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import com.example.ai.DebugAppCheckResolution
import com.example.ai.configureAppCheck
import com.example.ai.ensureFirebaseInitialized
import com.example.ai.resolveDebugAppCheckMode
import com.google.firebase.FirebaseApp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class AppCheckHelperTest {

    @Test
    fun `resolveDebugAppCheckMode prioritizes explicit intent and saved explicit token`() {
        assertEquals(
            DebugAppCheckResolution.USE_INTENT_DEBUG_TOKEN,
            resolveDebugAppCheckMode("intent-token", null),
        )
        assertEquals(
            DebugAppCheckResolution.USE_INTENT_DEBUG_TOKEN,
            resolveDebugAppCheckMode("intent-token", "old-explicit"),
        )
        assertEquals(
            DebugAppCheckResolution.USE_SAVED_EXPLICIT_DEBUG_TOKEN,
            resolveDebugAppCheckMode(null, "saved-explicit", "build-token"),
        )
        assertEquals(
            DebugAppCheckResolution.USE_BUILD_DEBUG_TOKEN,
            resolveDebugAppCheckMode(null, null, "build-token"),
        )
        assertEquals(
            DebugAppCheckResolution.USE_RECAPTCHA_FALLBACK,
            resolveDebugAppCheckMode(null, null, null),
        )
        assertEquals(
            DebugAppCheckResolution.USE_RECAPTCHA_FALLBACK,
            resolveDebugAppCheckMode("   ", "", "  "),
        )
    }

    @Test
    fun `configureAppCheck clears stale SDK debug secret when no explicit token exists`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        assertTrue(ensureFirebaseInitialized(context))
        val persistenceKey = FirebaseApp.getInstance().persistenceKey
        val sdkDebugPrefs = context.getSharedPreferences(
            "com.google.firebase.appcheck.debug.store.$persistenceKey",
            Context.MODE_PRIVATE,
        )
        val explicitPrefs = context.getSharedPreferences(
            "clm_appcheck_explicit_prefs",
            Context.MODE_PRIVATE,
        )

        // Simulate an earlier debug install where the SDK wrote a random unregistered UUID
        explicitPrefs.edit().clear().commit()
        sdkDebugPrefs.edit()
            .putString("com.google.firebase.appcheck.debug.DEBUG_SECRET", "unregistered-random-uuid")
            .commit()

        configureAppCheck(context, Intent())

        assertFalse(sdkDebugPrefs.contains("com.google.firebase.appcheck.debug.DEBUG_SECRET"))
    }

    @Test
    fun `configureAppCheck persists explicit intent debug token synchronously`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        assertTrue(ensureFirebaseInitialized(context))
        val persistenceKey = FirebaseApp.getInstance().persistenceKey
        val sdkDebugPrefs = context.getSharedPreferences(
            "com.google.firebase.appcheck.debug.store.$persistenceKey",
            Context.MODE_PRIVATE,
        )
        val explicitPrefs = context.getSharedPreferences(
            "clm_appcheck_explicit_prefs",
            Context.MODE_PRIVATE,
        )

        val intent = Intent().putExtra("FIREBASE_APPCHECK_DEBUG_TOKEN", "emulator-registered-token")
        configureAppCheck(context, intent)

        assertEquals(
            "emulator-registered-token",
            sdkDebugPrefs.getString("com.google.firebase.appcheck.debug.DEBUG_SECRET", null),
        )
        assertEquals(
            "emulator-registered-token",
            explicitPrefs.getString("explicit_debug_token", null),
        )
    }
}
