package com.localfocusguard.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.localfocusguard.app.guard.GuardCoordinator
import com.localfocusguard.app.guard.GuardState
import com.localfocusguard.app.platform.Permissions

private val TABS = listOf("Phiên", "Báo cáo", "Cài đặt")

@Composable
fun GuardApp(requestNotificationPermission: () -> Unit) {
    val context = LocalContext.current
    val view by GuardState.view.collectAsState()
    val notice by GuardState.notice.collectAsState()
    val permissionTick by GuardState.permissionsTick.collectAsState()
    var tab by rememberSaveable { mutableIntStateOf(0) }

    val permissions = remember(permissionTick, tab, view.monitoring, view.guardActive) {
        Permissions.snapshot(context)
    }

    fun refreshPermissions() {
        GuardState.bumpPermissions()
        GuardCoordinator.onPermissionsChanged()
    }

    Scaffold(
        containerColor = GuardColors.Bg,
        bottomBar = {
            NavigationBar(containerColor = GuardColors.Surface, tonalElevation = 0.dp) {
                TABS.forEachIndexed { index, label ->
                    val selected = tab == index
                    NavigationBarItem(
                        selected = selected,
                        onClick = {
                            tab = index
                            refreshPermissions()
                        },
                        icon = {
                            Box(
                                modifier = Modifier
                                    .size(8.dp)
                                    .clip(CircleShape)
                                    .background(if (selected) GuardColors.Accent else GuardColors.BorderStrong),
                            )
                        },
                        label = { Text(label, fontSize = 12.sp) },
                        colors = NavigationBarItemDefaults.colors(
                            selectedIconColor = GuardColors.Accent,
                            selectedTextColor = GuardColors.Accent,
                            indicatorColor = GuardColors.Accent.copy(alpha = 0.10f),
                            unselectedIconColor = GuardColors.Muted,
                            unselectedTextColor = GuardColors.Muted,
                        ),
                    )
                }
            }
        },
    ) { padding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
        ) {
            when (tab) {
                0 -> DashboardScreen(
                    view = view,
                    notice = notice,
                    permissions = permissions,
                    onStart = { req -> GuardCoordinator.startSession(req) },
                    onAbandon = { GuardCoordinator.abandonSession(true) },
                    onOpenPermissions = { tab = 2 },
                )
                1 -> ReportScreen()
                else -> SettingsScreen(
                    permissions = permissions,
                    view = view,
                    requestNotificationPermission = requestNotificationPermission,
                    onPermissionsChanged = { refreshPermissions() },
                )
            }
        }
    }
}
