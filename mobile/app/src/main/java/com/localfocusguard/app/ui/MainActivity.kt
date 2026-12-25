package com.localfocusguard.app.ui

import android.Manifest
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import com.localfocusguard.app.guard.GuardCoordinator
import com.localfocusguard.app.guard.GuardState
import com.localfocusguard.app.platform.AppVisibility
import com.localfocusguard.app.platform.Permissions

class MainActivity : ComponentActivity() {

    private val notificationPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { _ ->
            GuardState.bumpPermissions()
            GuardCoordinator.onPermissionsChanged()
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // DB + recovery đồng bộ, nhẹ (một truy vấn active session). Không crash nếu DB lỗi.
        GuardCoordinator.ensureInitialized(applicationContext)
        setContent {
            GuardTheme {
                GuardApp(requestNotificationPermission = { requestNotificationPermission() })
            }
        }
    }

    override fun onResume() {
        super.onResume()
        AppVisibility.isVisible = true
        GuardState.bumpPermissions()
        GuardCoordinator.onPermissionsChanged()
    }

    override fun onPause() {
        AppVisibility.isVisible = false
        super.onPause()
    }

    private fun requestNotificationPermission() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            try {
                notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            } catch (_: Exception) {
                Permissions.openNotificationSettings(this)
            }
        } else {
            Permissions.openNotificationSettings(this)
        }
    }
}
