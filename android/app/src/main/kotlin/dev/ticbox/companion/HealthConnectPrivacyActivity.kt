package dev.ticbox.companion

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import dev.ticbox.companion.ui.designsystem.CompanionTheme
import dev.ticbox.companion.ui.settings.HealthConnectPrivacyScreen

class HealthConnectPrivacyActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent { CompanionTheme { HealthConnectPrivacyScreen(onBack = ::finish) } }
    }
}
