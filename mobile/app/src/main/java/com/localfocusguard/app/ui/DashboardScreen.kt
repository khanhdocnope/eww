package com.localfocusguard.app.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.localfocusguard.app.data.SessionRow
import com.localfocusguard.app.domain.Phase
import com.localfocusguard.app.guard.GuardCoordinator
import com.localfocusguard.app.guard.GuardNotice
import com.localfocusguard.app.guard.MonitoringMode
import com.localfocusguard.app.guard.SessionView
import com.localfocusguard.app.guard.StartRequest
import com.localfocusguard.app.platform.PermissionState
import kotlinx.coroutines.launch

@Composable
fun DashboardScreen(
    view: SessionView,
    notice: GuardNotice?,
    permissions: PermissionState,
    onStart: suspend (StartRequest) -> Result<Unit>,
    onAbandon: suspend () -> Result<Unit>,
    onOpenPermissions: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    var taskText by rememberSaveable { mutableStateOf("") }
    var durationMinutes by rememberSaveable { mutableIntStateOf(25) }
    var graceSeconds by rememberSaveable { mutableIntStateOf(30) }
    var targetsText by rememberSaveable { mutableStateOf("") }
    var formError by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var showAbandonDialog by remember { mutableStateOf(false) }
    var abandonError by remember { mutableStateOf<String?>(null) }
    var recent by remember { mutableStateOf<List<SessionRow>>(emptyList()) }

    LaunchedEffect(view.active, view.sessionId, view.phase) {
        if (!view.active) {
            recent = GuardCoordinator.recentSessions(5)
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp, vertical = 16.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Column {
                Text("Local Focus Guard", color = GuardColors.Text, fontSize = 22.sp, fontWeight = FontWeight.Bold)
                Text("Local-first • Android", color = GuardColors.Muted, fontSize = 12.sp)
            }
            MonitoringPill(view.monitoring)
        }

        Spacer(Modifier.height(16.dp))

        if (notice != null) {
            NoticeCard(notice)
            Spacer(Modifier.height(12.dp))
        }

        if (view.active) {
            ActiveSessionCard(
                view = view,
                permissions = permissions,
                onAbandonClick = {
                    abandonError = null
                    showAbandonDialog = true
                },
                onOpenPermissions = onOpenPermissions,
            )
        } else {
            StartFormCard(
                taskText = taskText,
                onTaskChange = { taskText = it; formError = null },
                durationMinutes = durationMinutes,
                onDurationChange = { durationMinutes = it },
                graceSeconds = graceSeconds,
                onGraceChange = { graceSeconds = it },
                targetsText = targetsText,
                onTargetsChange = { targetsText = it },
                busy = busy,
                formError = formError,
                onStart = {
                    busy = true
                    formError = null
                    scope.launch {
                        val targets = targetsText
                            .split(',', '\n', ' ')
                            .map { it.trim().lowercase() }
                            .filter { it.isNotEmpty() }
                        val req = StartRequest(
                            task = taskText,
                            durationMinutes = durationMinutes,
                            gracePeriodSeconds = graceSeconds,
                            allowedTargets = targets,
                        )
                        val res = onStart(req)
                        busy = false
                        res.exceptionOrNull()?.let { formError = it.message ?: "Không bắt đầu được phiên" }
                    }
                },
            )

            if (!permissions.canMonitor) {
                Spacer(Modifier.height(12.dp))
                GuardCard {
                    Text(
                        "Chưa có quyền giám sát",
                        color = GuardColors.Warn,
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 15.sp,
                    )
                    Spacer(Modifier.height(6.dp))
                    Text(
                        "Chưa bật Accessibility hoặc Usage Access. Phiên vẫn đếm giờ nhưng chưa phát hiện được xao nhãng.",
                        color = GuardColors.Muted,
                        fontSize = 13.sp,
                    )
                    Spacer(Modifier.height(10.dp))
                    OutlinedButton(
                        onClick = onOpenPermissions,
                        border = BorderStroke(1.dp, GuardColors.BorderStrong),
                    ) {
                        Text("Mở cài đặt quyền", color = GuardColors.Accent)
                    }
                }
            }

            if (recent.isNotEmpty()) {
                Spacer(Modifier.height(16.dp))
                SectionTitle("PHIÊN GẦN ĐÂY")
                Spacer(Modifier.height(8.dp))
                GuardCard {
                    recent.forEachIndexed { index, row ->
                        if (index > 0) {
                            Box(
                                Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = 10.dp)
                                    .height(1.dp)
                                    .background(GuardColors.Border),
                            )
                        }
                        RecentSessionRow(row)
                    }
                }
            }
        }

        Spacer(Modifier.height(24.dp))
    }

    if (showAbandonDialog) {
        AlertDialog(
            onDismissRequest = { if (!busy) showAbandonDialog = false },
            containerColor = GuardColors.Surface,
            titleContentColor = GuardColors.Text,
            textContentColor = GuardColors.Muted,
            title = { Text("Kết thúc sớm phiên này?") },
            text = {
                Column {
                    Text(
                        "Phiên sẽ chuyển sang ABANDONED và bị trừ ${view.abandonPenaltyPoints} điểm kỷ luật. " +
                            "Hành động này không thể hoàn tác.",
                    )
                    abandonError?.let {
                        Spacer(Modifier.height(8.dp))
                        Text(it, color = GuardColors.Danger, fontSize = 13.sp)
                    }
                }
            },
            confirmButton = {
                TextButton(
                    enabled = !busy,
                    onClick = {
                        busy = true
                        abandonError = null
                        scope.launch {
                            val res = onAbandon()
                            busy = false
                            if (res.isSuccess) {
                                showAbandonDialog = false
                            } else {
                                abandonError = res.exceptionOrNull()?.message ?: "Không kết thúc được phiên"
                            }
                        }
                    },
                ) {
                    Text("Kết thúc sớm (-${view.abandonPenaltyPoints})", color = GuardColors.Danger)
                }
            },
            dismissButton = {
                TextButton(enabled = !busy, onClick = { showAbandonDialog = false }) {
                    Text("Tiếp tục tập trung", color = GuardColors.Accent)
                }
            },
        )
    }
}

@Composable
private fun MonitoringPill(mode: MonitoringMode) {
    when (mode) {
        MonitoringMode.ACCESSIBILITY -> Pill("Accessibility", GuardColors.Accent)
        MonitoringMode.USAGE_STATS -> Pill("UsageStats", GuardColors.Warn)
        MonitoringMode.NONE -> Pill("Chưa giám sát", GuardColors.Danger)
    }
}

@Composable
private fun NoticeCard(notice: GuardNotice) {
    val color: Color = when (notice.kind) {
        "violation", "abandoned", "error" -> GuardColors.Danger
        "warn" -> GuardColors.Warn
        "completed" -> GuardColors.Windows
        else -> GuardColors.Accent
    }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(GuardColors.Surface2, RoundedCornerShape(16.dp))
            .border(1.dp, color.copy(alpha = 0.35f), RoundedCornerShape(16.dp))
            .padding(14.dp),
    ) {
        Text(notice.title, color = color, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
        if (notice.message.isNotBlank()) {
            Spacer(Modifier.height(4.dp))
            Text(notice.message, color = GuardColors.Text, fontSize = 13.sp)
        }
    }
}

@Composable
private fun ActiveSessionCard(
    view: SessionView,
    permissions: PermissionState,
    onAbandonClick: () -> Unit,
    onOpenPermissions: () -> Unit,
) {
    val total = view.durationMs.coerceAtLeast(1L)
    val progress = (view.elapsedMs.toFloat() / total.toFloat()).coerceIn(0f, 1f)
    GuardCard {
        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
            TimerRing(progress = progress, remainingMs = view.remainingMs, phase = view.phase)
        }
        Spacer(Modifier.height(8.dp))
        Text(
            text = view.task ?: "Phiên tập trung",
            color = GuardColors.Text,
            fontSize = 18.sp,
            fontWeight = FontWeight.SemiBold,
            textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth(),
        )
        Spacer(Modifier.height(6.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Pill(phaseLabel(view.phase), phaseColor(view.phase))
            if (view.guardOn) {
                Spacer(Modifier.width(8.dp))
                Pill("Guard đang bật", GuardColors.Danger)
            }
        }

        Spacer(Modifier.height(18.dp))
        StatRow(
            listOf(
                "Điểm phạt" to "${view.penaltyPoints}",
                "Kết thúc sớm" to "-${view.abandonPenaltyPoints}",
                "Ân hạn" to "${view.gracePeriodMs / 1000}s",
                "Về đích" to "${view.cleanReturnMs / 1000}s",
            ),
        )

        Spacer(Modifier.height(16.dp))
        Text(
            text = if (view.allowedTargets.isEmpty()) {
                "Chưa đặt allowlist: mọi ứng dụng không thuộc hệ thống đều bị coi là xao nhãng."
            } else {
                "Ứng dụng được phép: ${view.allowedTargets.joinToString(", ")}"
            },
            color = GuardColors.Muted,
            fontSize = 12.sp,
        )
        Spacer(Modifier.height(8.dp))
        val monitorText = when (view.monitoring) {
            MonitoringMode.ACCESSIBILITY -> "Đang quan sát bằng Accessibility (chỉ tên package, không đọc nội dung)."
            MonitoringMode.USAGE_STATS -> "Đang quan sát bằng UsageStats (fallback). Có thể trễ vài giây."
            MonitoringMode.NONE -> "Chưa có quyền giám sát: phiên chỉ đếm giờ, không phát hiện xao nhãng."
        }
        Text(
            text = monitorText,
            color = if (view.monitoring == MonitoringMode.NONE) GuardColors.Warn else GuardColors.Muted,
            fontSize = 12.sp,
        )
        if (view.monitoring == MonitoringMode.NONE) {
            Spacer(Modifier.height(6.dp))
            TextButton(onClick = onOpenPermissions, contentPadding = androidx.compose.foundation.layout.PaddingValues(0.dp)) {
                Text("Bật quyền giám sát", color = GuardColors.Accent, fontSize = 13.sp)
            }
        }
        if (!permissions.overlay) {
            Spacer(Modifier.height(4.dp))
            Text(
                "Chưa có quyền overlay: khi hết ân hạn sẽ dùng thông báo và Accessibility (nếu bật) thay vì màn hình Guard.",
                color = GuardColors.Warn,
                fontSize = 12.sp,
            )
        }

        Spacer(Modifier.height(18.dp))
        OutlinedButton(
            onClick = onAbandonClick,
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(14.dp),
            border = BorderStroke(1.dp, GuardColors.Danger.copy(alpha = 0.55f)),
            colors = ButtonDefaults.outlinedButtonColors(contentColor = GuardColors.Danger),
        ) {
            Text("Kết thúc sớm (-${view.abandonPenaltyPoints} điểm)", fontWeight = FontWeight.SemiBold)
        }
    }
}

@Composable
private fun StartFormCard(
    taskText: String,
    onTaskChange: (String) -> Unit,
    durationMinutes: Int,
    onDurationChange: (Int) -> Unit,
    graceSeconds: Int,
    onGraceChange: (Int) -> Unit,
    targetsText: String,
    onTargetsChange: (String) -> Unit,
    busy: Boolean,
    formError: String?,
    onStart: () -> Unit,
) {
    GuardCard {
        Text("Phiên tập trung mới", color = GuardColors.Text, fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
        Spacer(Modifier.height(12.dp))
        OutlinedTextField(
            value = taskText,
            onValueChange = onTaskChange,
            modifier = Modifier.fillMaxWidth(),
            label = { Text("Bạn sẽ làm gì?") },
            placeholder = { Text("Ví dụ: Ôn Rust 25 phút") },
            singleLine = true,
            shape = RoundedCornerShape(12.dp),
            colors = guardTextFieldColors(),
        )

        Spacer(Modifier.height(14.dp))
        Text("Thời lượng", color = GuardColors.Muted, fontSize = 12.sp)
        Spacer(Modifier.height(6.dp))
        GuardChipFlow {
            listOf(15, 25, 45, 60, 90).forEach { minutes ->
                GuardChoiceChip(
                    label = "${minutes}p",
                    selected = durationMinutes == minutes,
                    onClick = { onDurationChange(minutes) },
                )
            }
        }

        Spacer(Modifier.height(14.dp))
        Text("Thời gian ân hạn", color = GuardColors.Muted, fontSize = 12.sp)
        Spacer(Modifier.height(6.dp))
        GuardChipFlow {
            listOf(15, 30, 60).forEach { seconds ->
                GuardChoiceChip(
                    label = "${seconds}s",
                    selected = graceSeconds == seconds,
                    onClick = { onGraceChange(seconds) },
                )
            }
        }

        Spacer(Modifier.height(14.dp))
        OutlinedTextField(
            value = targetsText,
            onValueChange = onTargetsChange,
            modifier = Modifier.fillMaxWidth(),
            label = { Text("Ứng dụng được phép (package, cách nhau bằng dấu phẩy)") },
            placeholder = { Text("com.google.android.keep, com.android.notes") },
            singleLine = true,
            shape = RoundedCornerShape(12.dp),
            colors = guardTextFieldColors(),
        )
        Spacer(Modifier.height(6.dp))
        Text(
            "Mặc định phạt 5 điểm mỗi vi phạm; cảnh báo ở giây thứ 10; phải hợp lệ liên tục 5 giây mới hết Guard.",
            color = GuardColors.Muted,
            fontSize = 12.sp,
        )

        if (formError != null) {
            Spacer(Modifier.height(10.dp))
            Text(formError, color = GuardColors.Danger, fontSize = 13.sp)
        }

        Spacer(Modifier.height(16.dp))
        Button(
            onClick = onStart,
            enabled = !busy,
            modifier = Modifier
                .fillMaxWidth()
                .height(52.dp),
            shape = RoundedCornerShape(14.dp),
            colors = ButtonDefaults.buttonColors(
                containerColor = GuardColors.Accent,
                contentColor = GuardColors.OnAccent,
                disabledContainerColor = GuardColors.BorderStrong,
                disabledContentColor = GuardColors.Muted,
            ),
        ) {
            Text(if (busy) "Đang bắt đầu…" else "Bắt đầu tập trung", fontSize = 16.sp, fontWeight = FontWeight.Bold)
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun GuardChipFlow(content: @Composable () -> Unit) {
    FlowRow(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        content()
    }
}

@Composable
fun GuardChoiceChip(label: String, selected: Boolean, onClick: () -> Unit) {
    FilterChip(
        selected = selected,
        onClick = onClick,
        label = { Text(label, fontSize = 13.sp) },
        shape = RoundedCornerShape(50),
        colors = FilterChipDefaults.filterChipColors(
            containerColor = GuardColors.Surface2,
            labelColor = GuardColors.Text,
            selectedContainerColor = GuardColors.Accent,
            selectedLabelColor = GuardColors.OnAccent,
        ),
    )
}

@Composable
fun guardTextFieldColors() = OutlinedTextFieldDefaults.colors(
    focusedTextColor = GuardColors.Text,
    unfocusedTextColor = GuardColors.Text,
    disabledTextColor = GuardColors.Muted,
    cursorColor = GuardColors.Accent,
    focusedBorderColor = GuardColors.Accent,
    unfocusedBorderColor = GuardColors.BorderStrong,
    focusedLabelColor = GuardColors.Accent,
    unfocusedLabelColor = GuardColors.Muted,
    focusedContainerColor = GuardColors.Surface2,
    unfocusedContainerColor = GuardColors.Surface2,
    focusedPlaceholderColor = GuardColors.Muted,
    unfocusedPlaceholderColor = GuardColors.Muted,
)

@Composable
private fun RecentSessionRow(row: SessionRow) {
    val color = when (row.state) {
        "COMPLETED" -> GuardColors.Accent
        "ABANDONED" -> GuardColors.Danger
        "PENALIZED" -> GuardColors.Danger
        "GRACE" -> GuardColors.Warn
        else -> GuardColors.Windows
    }
    val label = when (row.state) {
        "COMPLETED" -> "Hoàn thành"
        "ABANDONED" -> "Kết thúc sớm"
        "PENALIZED" -> "Đã bị trừ điểm"
        "GRACE" -> "Ân hạn"
        "RUNNING" -> "Đang chạy"
        else -> row.state
    }
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = row.task,
                color = GuardColors.Text,
                fontSize = 14.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(3.dp))
            Text(
                text = "${formatDateTime(row.startedAtUtcMs)} • ${row.durationMs / 60_000} phút",
                color = GuardColors.Muted,
                fontSize = 12.sp,
            )
        }
        Spacer(Modifier.width(10.dp))
        Pill(label, color)
    }
}
