package dev.ticbox.companion

import android.app.Application
import android.content.ComponentName
import android.content.Intent
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollTo
import dev.ticbox.companion.ui.R
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34, 35], application = Application::class)
class HealthConnectPrivacyTest {
    @get:Rule val compose = createAndroidComposeRule<HealthConnectPrivacyActivity>()

    @Test
    fun systemCanShowThePrivacyNoticeWithoutAWatch() {
        val activity = compose.activity
        val packages = activity.packageManager
        val request =
            Intent("android.intent.action.VIEW_PERMISSION_USAGE")
                .addCategory("android.intent.category.HEALTH_PERMISSIONS")
                .setPackage(activity.packageName)
        val alias = checkNotNull(packages.resolveActivity(request, 0)).activityInfo
        assertEquals(HealthConnectPrivacyActivity::class.java.name, alias.targetActivity)
        assertTrue(alias.exported)
        assertEquals("android.permission.START_VIEW_PERMISSION_USAGE", alias.permission)
        assertFalse(
            packages
                .getActivityInfo(
                    ComponentName(activity, HealthConnectPrivacyActivity::class.java),
                    0,
                )
                .exported
        )
        compose
            .onNodeWithText(activity.getString(R.string.health_connect_privacy))
            .assertIsDisplayed()
        compose
            .onNodeWithText(activity.getString(R.string.health_connect_note))
            .performScrollTo()
            .assertIsDisplayed()
    }
}
