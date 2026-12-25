package com.localfocusguard.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.localfocusguard.app.domain.OffenderRow
import com.localfocusguard.app.domain.Report
import com.localfocusguard.app.domain.ReportSlice
import com.localfocusguard.app.domain.ReportWindow
import com.localfocusguard.app.guard.GuardCoordinator

@Composable
fun ReportScreen() {
    var days by rememberSaveable { mutableIntStateOf(7) }
    var report by remember { mutableStateOf<Report?>(null) }
    var loading by remember { mutableStateOf(true) }
    var error by remember { mutableStateOf<String?>(null) }
    var reloadKey by remember { mutableIntStateOf(0) }

    LaunchedEffect(days, reloadKey) {
        loading = true
        error = null
        try {
            report = GuardCoordinator.loadReport(days)
        } catch (e: Exception) {
            error = e.message ?: "Không tải được báo cáo"
        } finally {
            loading = false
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
                Text("Báo cáo kỷ luật", color = GuardColors.Text, fontSize = 22.sp, fontWeight = FontWeight.Bold)
                Text("Thời gian thiết bị • lưu cục bộ", color = GuardColors.Muted, fontSize = 12.sp)
            }
            TextButton(onClick = { reloadKey += 1 }) {
                Text("Làm mới", color = GuardColors.Accent)
            }
        }

        Spacer(Modifier.height(12.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            GuardChoiceChip("7 ngày", days == 7) { days = 7 }
            GuardChoiceChip("30 ngày", days == 30) { days = 30 }
        }
        Spacer(Modifier.height(14.dp))

        when {
            loading && report == null -> {
                Box(Modifier.fillMaxWidth().padding(32.dp), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(color = GuardColors.Accent, strokeWidth = 2.dp)
                }
            }
            error != null -> {
                GuardCard {
                    Text("Không tải được báo cáo", color = GuardColors.Danger, fontWeight = FontWeight.SemiBold)
                    Spacer(Modifier.height(6.dp))
                    Text(error ?: "", color = GuardColors.Muted, fontSize = 13.sp)
                }
            }
            report != null -> {
                val r = report!!
                OverallCard(r.overall, r.window)
                Spacer(Modifier.height(12.dp))
                PlatformCard("Desktop", "windows", r.desktop, GuardColors.Windows)
                Spacer(Modifier.height(12.dp))
                PlatformCard("Android", "android", r.android, GuardColors.Accent)
                Spacer(Modifier.height(12.dp))
                TopOffendersCard(r.overall.topOffenders)
            }
        }
        Spacer(Modifier.height(24.dp))
    }
}

@Composable
private fun OverallCard(slice: ReportSlice, window: ReportWindow) {
    GuardCard {
        SectionTitle("TỔNG HỢP ${window.days} NGÀY")
        Spacer(Modifier.height(10.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.Bottom,
        ) {
            Column {
                Text("Tỉ lệ tập trung thực tế", color = GuardColors.Muted, fontSize = 12.sp)
                Spacer(Modifier.height(2.dp))
                Text(
                    text = formatRate(slice.focusRate),
                    color = GuardColors.Accent,
                    fontSize = 34.sp,
                    fontWeight = FontWeight.Bold,
                )
            }
            Column(horizontalAlignment = Alignment.End) {
                Text("Tổng điểm phạt", color = GuardColors.Muted, fontSize = 12.sp)
                Spacer(Modifier.height(2.dp))
                Text(
                    text = "${slice.penaltyPoints}",
                    color = if (slice.penaltyPoints > 0) GuardColors.Warn else GuardColors.Text,
                    fontSize = 26.sp,
                    fontWeight = FontWeight.Bold,
                )
            }
        }

        Spacer(Modifier.height(14.dp))
        TimeBar(slice)
        Spacer(Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            LegendDot("Tập trung ${formatDurationVi(slice.focusMs)}", GuardColors.Accent)
            LegendDot("Ân hạn ${formatDurationVi(slice.graceMs)}", GuardColors.Warn)
        }
        Spacer(Modifier.height(4.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            LegendDot("Bị phạt ${formatDurationVi(slice.penalizedMs)}", GuardColors.Danger)
        }

        Spacer(Modifier.height(16.dp))
        StatRow(
            listOf(
                "Hoàn thành" to "${slice.completed}",
                "Bỏ dở" to "${slice.abandoned}",
                "Tỉ lệ hoàn thành" to formatRate(slice.completionRate),
            ),
        )
        Spacer(Modifier.height(10.dp))
        Text(
            text = "Cửa sổ: ${formatDateTime(window.startUtcMs)} → ${formatDateTime(window.endUtcMs)}",
            color = GuardColors.Muted,
            fontSize = 11.sp,
        )
    }
}

@Composable
private fun PlatformCard(title: String, badge: String, slice: ReportSlice, accent: Color) {
    GuardCard {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(title, color = GuardColors.Text, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.width(8.dp))
                Pill(badge, accent)
            }
            Text(
                text = formatRate(slice.focusRate),
                color = accent,
                fontSize = 20.sp,
                fontWeight = FontWeight.Bold,
            )
        }
        Spacer(Modifier.height(10.dp))
        TimeBar(slice)
        Spacer(Modifier.height(12.dp))
        StatRow(
            listOf(
                "Tập trung" to formatDurationVi(slice.focusMs),
                "Điểm phạt" to "${slice.penaltyPoints}",
                "Xong / bỏ" to "${slice.completed}/${slice.abandoned}",
            ),
        )
        if (slice.topOffenders.isNotEmpty()) {
            Spacer(Modifier.height(14.dp))
            Box(
                Modifier
                    .fillMaxWidth()
                    .height(1.dp)
                    .background(GuardColors.Border),
            )
            Spacer(Modifier.height(10.dp))
            slice.topOffenders.forEachIndexed { index, row ->
                if (index > 0) Spacer(Modifier.height(8.dp))
                OffenderLine(rank = index + 1, row = row, accent = accent)
            }
        }
    }
}

@Composable
private fun TopOffendersCard(rows: List<OffenderRow>) {
    GuardCard {
        SectionTitle("TOP THỦ PHẠM XAO NHÃNG — TỔNG HỢP")
        Spacer(Modifier.height(10.dp))
        if (rows.isEmpty()) {
            EmptyHint("Chưa có vi phạm nào trong cửa sổ này.")
        } else {
            rows.forEachIndexed { index, row ->
                if (index > 0) {
                    Spacer(Modifier.height(10.dp))
                    Box(
                        Modifier
                            .fillMaxWidth()
                            .height(1.dp)
                            .background(GuardColors.Border),
                    )
                    Spacer(Modifier.height(10.dp))
                }
                val accent = if (row.platform == "windows") GuardColors.Windows else GuardColors.Accent
                OffenderLine(rank = index + 1, row = row, accent = accent)
            }
        }
    }
}

@Composable
private fun OffenderLine(rank: Int, row: OffenderRow, accent: Color) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = "$rank",
            color = GuardColors.Muted,
            fontSize = 13.sp,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.width(22.dp),
        )
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = row.appLabel?.takeIf { it.isNotBlank() } ?: row.appId,
                color = GuardColors.Text,
                fontSize = 14.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(2.dp))
            Text(
                text = "${row.appId} • ${row.count} lần • ${formatDurationVi(row.distractionMs)}",
                color = GuardColors.Muted,
                fontSize = 11.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Spacer(Modifier.width(8.dp))
        Column(horizontalAlignment = Alignment.End) {
            Text(
                text = "${row.penaltyPoints} điểm",
                color = GuardColors.Warn,
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold,
            )
            Spacer(Modifier.height(2.dp))
            Pill(if (row.platform == "windows") "Windows" else "Android", accent)
        }
    }
}

@Composable
private fun TimeBar(slice: ReportSlice) {
    val total = slice.focusMs + slice.graceMs + slice.penalizedMs
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(10.dp)
            .clip(RoundedCornerShape(50))
            .background(GuardColors.Surface2),
    ) {
        if (total > 0L) {
            Row(modifier = Modifier.fillMaxHeight()) {
                if (slice.focusMs > 0L) {
                    Box(
                        Modifier
                            .weight(slice.focusMs.toFloat())
                            .fillMaxHeight()
                            .background(GuardColors.Accent),
                    )
                }
                if (slice.graceMs > 0L) {
                    Box(
                        Modifier
                            .weight(slice.graceMs.toFloat())
                            .fillMaxHeight()
                            .background(GuardColors.Warn),
                    )
                }
                if (slice.penalizedMs > 0L) {
                    Box(
                        Modifier
                            .weight(slice.penalizedMs.toFloat())
                            .fillMaxHeight()
                            .background(GuardColors.Danger),
                    )
                }
            }
        }
    }
}

@Composable
private fun LegendDot(text: String, color: Color) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Dot(color = color, size = 8)
        Spacer(Modifier.width(5.dp))
        Text(text = text, color = GuardColors.Muted, fontSize = 11.sp)
    }
}
