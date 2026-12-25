package com.localfocusguard.app.ui

import android.os.Build
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.localfocusguard.app.BuildConfig
import com.localfocusguard.app.guard.GuardCoordinator
import com.localfocusguard.app.guard.SessionView
import com.localfocusguard.app.platform.PermissionState
import com.localfocusguard.app.platform.Permissions
import com.localfocusguard.app.sync.LanSync
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@Composable
fun SettingsScreen(
    permissions: PermissionState,
    view: SessionView,
    requestNotificationPermission: () -> Unit,
    onPermissionsChanged: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var lanRefresh by remember { mutableIntStateOf(0) }
    val lanConfig = remember(lanRefresh) { LanSync.state() }
    var hubUrl by rememberSaveable { mutableStateOf("") }
    var pairCode by rememberSaveable { mutableStateOf("") }
    var lanBusy by remember { mutableStateOf(false) }
    var lanMessage by remember { mutableStateOf<String?>(null) }
    var lanOk by remember { mutableStateOf(false) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp, vertical = 16.dp),
    ) {
        Text("Cài đặt", color = GuardColors.Text, fontSize = 22.sp, fontWeight = FontWeight.Bold)
        Text("Quyền, pin và đồng bộ LAN", color = GuardColors.Muted, fontSize = 12.sp)

        Spacer(Modifier.height(16.dp))
        SectionTitle("QUYỀN & GIÁM SÁT")
        Spacer(Modifier.height(8.dp))
        GuardCard {
            PermissionRow(
                title = "Usage Access",
                description = "Fallback khi Accessibility chưa bật. Chỉ đọc tên package foreground.",
                granted = permissions.usageAccess,
                actionLabel = if (permissions.usageAccess) "Mở" else "Bật",
                onClick = {
                    Permissions.openUsageAccessSettings(context)
                    onPermissionsChanged()
                },
            )
            CardDivider()
            PermissionRow(
                title = "Accessibility",
                description = "Nguồn quan sát chính, gần như tức thời. Không đọc nội dung màn hình, không ghi phím.",
                granted = permissions.accessibility,
                actionLabel = if (permissions.accessibility) "Mở" else "Bật",
                onClick = {
                    Permissions.openAccessibilitySettings(context)
                    onPermissionsChanged()
                },
            )
            CardDivider()
            PermissionRow(
                title = "Overlay",
                description = "Màn hình Guard khi hết ân hạn. Thiếu quyền này sẽ giảm hiệu quả khóa xao nhãng.",
                granted = permissions.overlay,
                actionLabel = if (permissions.overlay) "Mở" else "Bật",
                onClick = {
                    Permissions.openOverlaySettings(context)
                    onPermissionsChanged()
                },
            )
            CardDivider()
            PermissionRow(
                title = "Thông báo",
                description = "Thông báo thường trực của phiên và cảnh báo trừ điểm.",
                granted = permissions.notifications,
                actionLabel = if (permissions.notifications) "Mở" else "Bật",
                onClick = {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && !permissions.notifications) {
                        requestNotificationPermission()
                    } else {
                        Permissions.openNotificationSettings(context)
                        onPermissionsChanged()
                    }
                },
            )
            Spacer(Modifier.height(8.dp))
            Text(
                text = "Nếu thiếu cả Accessibility lẫn Usage Access, phiên vẫn chạy nhưng chỉ đếm giờ và không phát hiện xao nhãng.",
                color = GuardColors.Muted,
                fontSize = 12.sp,
            )
        }

        Spacer(Modifier.height(16.dp))
        SectionTitle("PIN & OEM")
        Spacer(Modifier.height(8.dp))
        GuardCard {
            Text(
                text = "Một số hãng (Xiaomi/HyperOS, Samsung, OPPO, vivo, Huawei…) có thể kill tiến trình nền dù đã có foreground service. " +
                    "Hãy tắt tối ưu pin và cho phép tự khởi động nếu máy yêu cầu. Ứng dụng không tự bật các cài đặt này.",
                color = GuardColors.Muted,
                fontSize = 13.sp,
            )
            Spacer(Modifier.height(8.dp))
            Text(
                text = "Nếu app bị kill giữa phiên: mở lại sẽ khôi phục phiên còn hạn kèm sự kiện SESSION_INTERRUPTED (không tự trừ điểm).",
                color = GuardColors.Muted,
                fontSize = 12.sp,
            )
            Spacer(Modifier.height(12.dp))
            GuardChipFlow {
                OutlinedButton(
                    onClick = { Permissions.openBatterySettings(context) },
                    border = BorderStroke(1.dp, GuardColors.BorderStrong),
                    shape = RoundedCornerShape(12.dp),
                ) {
                    Text("Tối ưu pin", color = GuardColors.Text, fontSize = 13.sp)
                }
                OutlinedButton(
                    onClick = { Permissions.openOemPowerSettings(context) },
                    border = BorderStroke(1.dp, GuardColors.BorderStrong),
                    shape = RoundedCornerShape(12.dp),
                ) {
                    Text("Cài đặt hãng (${Build.MANUFACTURER})", color = GuardColors.Text, fontSize = 13.sp)
                }
            }
        }

        Spacer(Modifier.height(16.dp))
        SectionTitle("ĐỒNG BỘ LAN")
        Spacer(Modifier.height(8.dp))
        GuardCard {
            if (lanConfig != null) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Pill("Đã ghép đôi", GuardColors.Accent)
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = lanConfig.hubName.ifBlank { "Desktop hub" },
                        color = GuardColors.Text,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
                Spacer(Modifier.height(8.dp))
                Text("Hub: ${lanConfig.baseUrl}", color = GuardColors.Muted, fontSize = 12.sp)
                Text("Hub device id: ${lanConfig.hubDeviceId}", color = GuardColors.Muted, fontSize = 12.sp)
                Spacer(Modifier.height(6.dp))
                Text(
                    text = "Hàng đợi LAN còn ${view.pendingOutbox} sự kiện chưa gửi.",
                    color = if (view.pendingOutbox > 0) GuardColors.Warn else GuardColors.Muted,
                    fontSize = 12.sp,
                )
                Spacer(Modifier.height(10.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(
                        onClick = {
                            LanSync.kick()
                            lanOk = true
                            lanMessage = "Đang đẩy hàng đợi lên hub…"
                            scope.launch {
                                delay(1_500)
                                GuardCoordinator.refresh()
                                lanRefresh += 1
                            }
                        },
                        border = BorderStroke(1.dp, GuardColors.BorderStrong),
                        shape = RoundedCornerShape(12.dp),
                    ) {
                        Text("Đẩy ngay", color = GuardColors.Accent, fontSize = 13.sp)
                    }
                    OutlinedButton(
                        onClick = {
                            LanSync.unpair()
                            lanOk = true
                            lanMessage = "Đã ngắt ghép đôi và xoá token trên thiết bị."
                            lanRefresh += 1
                        },
                        border = BorderStroke(1.dp, GuardColors.Danger.copy(alpha = 0.5f)),
                        shape = RoundedCornerShape(12.dp),
                    ) {
                        Text("Ngắt ghép đôi", color = GuardColors.Danger, fontSize = 13.sp)
                    }
                }
            } else {
                Text(
                    text = "Mở tab LAN trên desktop để lấy mã 6 số (hết hạn sau 120 giây, dùng một lần), rồi nhập địa chỉ PC và mã tại đây. " +
                        "Cùng Wi-Fi với PC, hoặc dùng adb reverse tcp:47820 tcp:47820 và địa chỉ 127.0.0.1:47820 cho emulator.",
                    color = GuardColors.Muted,
                    fontSize = 12.sp,
                )
                Spacer(Modifier.height(12.dp))
                OutlinedTextField(
                    value = hubUrl,
                    onValueChange = { hubUrl = it; lanMessage = null },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("Địa chỉ hub") },
                    placeholder = { Text("192.168.1.10:47820") },
                    singleLine = true,
                    shape = RoundedCornerShape(12.dp),
                    colors = guardTextFieldColors(),
                )
                Spacer(Modifier.height(10.dp))
                OutlinedTextField(
                    value = pairCode,
                    onValueChange = { value ->
                        pairCode = value.filter { it.isDigit() }.take(6)
                        lanMessage = null
                    },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("Mã ghép đôi (6 số)") },
                    placeholder = { Text("123456") },
                    singleLine = true,
                    shape = RoundedCornerShape(12.dp),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                    colors = guardTextFieldColors(),
                )
                Spacer(Modifier.height(12.dp))
                Button(
                    onClick = {
                        lanBusy = true
                        scope.launch {
                            val res = LanSync.pair(hubUrl, pairCode)
                            lanBusy = false
                            if (res.isSuccess) {
                                val info = res.getOrNull()
                                lanOk = true
                                lanMessage = "Ghép đôi thành công với ${info?.hubName?.ifBlank { "desktop hub" } ?: "desktop hub"}."
                                pairCode = ""
                                onPermissionsChanged()
                                lanRefresh += 1
                            } else {
                                lanOk = false
                                lanMessage = res.exceptionOrNull()?.message ?: "Ghép đôi thất bại"
                            }
                        }
                    },
                    enabled = !lanBusy,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp),
                    shape = RoundedCornerShape(12.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = GuardColors.Accent,
                        contentColor = GuardColors.OnAccent,
                        disabledContainerColor = GuardColors.BorderStrong,
                        disabledContentColor = GuardColors.Muted,
                    ),
                ) {
                    Text(if (lanBusy) "Đang ghép đôi…" else "Ghép đôi", fontWeight = FontWeight.SemiBold)
                }
            }
            lanMessage?.let { msg ->
                Spacer(Modifier.height(10.dp))
                Text(
                    text = msg,
                    color = if (lanOk) GuardColors.Accent else GuardColors.Danger,
                    fontSize = 13.sp,
                )
            }
        }

        Spacer(Modifier.height(16.dp))
        SectionTitle("THIẾT BỊ & RIÊNG TƯ")
        Spacer(Modifier.height(8.dp))
        GuardCard {
            Text("Device id: ${GuardCoordinator.deviceId()}", color = GuardColors.Muted, fontSize = 12.sp)
            Spacer(Modifier.height(4.dp))
            Text("Phiên bản: ${BuildConfig.VERSION_NAME}", color = GuardColors.Muted, fontSize = 12.sp)
            Spacer(Modifier.height(8.dp))
            Text(
                text = "Dữ liệu nằm trong SQLite cục bộ, không có tài khoản hay cloud. Ứng dụng chỉ đọc tên package ứng dụng foreground; " +
                    "không đọc nội dung màn hình, không ghi phím, không đọc văn bản.",
                color = GuardColors.Muted,
                fontSize = 12.sp,
            )
        }

        Spacer(Modifier.height(24.dp))
    }
}

@Composable
private fun PermissionRow(
    title: String,
    description: String,
    granted: Boolean,
    actionLabel: String,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(title, color = GuardColors.Text, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.width(8.dp))
                Pill(
                    text = if (granted) "Đã bật" else "Chưa bật",
                    color = if (granted) GuardColors.Accent else GuardColors.Warn,
                )
            }
            Spacer(Modifier.height(3.dp))
            Text(description, color = GuardColors.Muted, fontSize = 12.sp)
        }
        Spacer(Modifier.width(8.dp))
        TextButton(onClick = onClick) {
            Text(actionLabel, color = GuardColors.Accent, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
        }
    }
}

@Composable
private fun CardDivider() {
    Box(
        Modifier
            .fillMaxWidth()
            .padding(vertical = 12.dp)
            .height(1.dp)
            .background(GuardColors.Border),
    )
}
