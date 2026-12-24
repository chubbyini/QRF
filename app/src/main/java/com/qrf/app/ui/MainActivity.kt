package com.qrf.app.ui

import android.os.Bundle
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.fragment.app.FragmentActivity
import com.qrf.app.QrfApplication
import com.qrf.app.ui.navigation.QrfNavHost
import com.qrf.app.ui.theme.QrfTheme

class MainActivity : FragmentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(SCRIM_COLOR),
            navigationBarStyle = SystemBarStyle.dark(SCRIM_COLOR)
        )
        val container = (application as QrfApplication).container
        setContent {
            QrfTheme {
                QrfNavHost(container = container)
            }
        }
    }

    override fun onResume() {
        super.onResume()
        (application as? QrfApplication)?.container?.notificationHealthMonitor?.refresh()
    }

    private companion object {
        const val SCRIM_COLOR = 0xFF0B1020.toInt()
    }
}
