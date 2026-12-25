package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.core.RecapPeriod
import com.example.core.SignalRecapSummary
import com.example.data.ai.AiInsightResult
import com.example.data.ai.GeminiAnalystUiState
import com.example.ui.components.MetricCell
import com.example.ui.components.SectionHeader
import com.example.ui.components.StatusPill
import com.example.ui.components.TerminalCard
import com.example.ui.theme.AmberDim
import com.example.ui.theme.AmberGate
import com.example.ui.theme.BullionGold
import com.example.ui.theme.CrimsonDim
import com.example.ui.theme.CrimsonSell
import com.example.ui.theme.ElevatedGraphite
import com.example.ui.theme.EmeraldBuy
import com.example.ui.theme.EmeraldDim
import com.example.ui.theme.GoldContainer
import com.example.ui.theme.HairlineBorder
import com.example.ui.theme.IceCyan
import com.example.ui.theme.InkPrimary
import com.example.ui.theme.InkSecondary
import com.example.ui.theme.InkTertiary
import com.example.ui.theme.MonoFont
import java.util.Locale

@Composable
fun SignalRecapCard(
    recap: SignalRecapSummary,
    selectedPeriod: RecapPeriod,
    shadowSummary: String,
    onSelectPeriod: (RecapPeriod) -> Unit
) {
    val netColor = when {
        recap.closedCount == 0 -> InkSecondary
        recap.totalNetR > 0.0 -> EmeraldBuy
        recap.totalNetR < 0.0 -> CrimsonSell
        else -> BullionGold
    }

    TerminalCard(
        borderColor = BullionGold.copy(alpha = 0.35f),
        modifier = Modifier.testTag("signal_recap_card")
    ) {
        SectionHeader(
            title = "Rekap Capaian Sinyal",
            badge = "${recap.closedCount} SELESAI",
            badgeColor = if (recap.closedCount > 0) netColor else BullionGold
        )
        Spacer(modifier = Modifier.height(8.dp))

        // Period Selector Chips
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            RecapPeriod.entries.forEach { period ->
                val selected = period == selectedPeriod
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .clickable { onSelectPeriod(period) }
                        .testTag("recap_period_${period.name.lowercase()}"),
                    contentAlignment = Alignment.Center
                ) {
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(8.dp),
                        color = if (selected) GoldContainer else ElevatedGraphite,
                        border = BorderStroke(1.dp, if (selected) BullionGold else HairlineBorder)
                    ) {
                        Box(
                            modifier = Modifier.padding(vertical = 8.dp, horizontal = 2.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = period.label,
                                style = MaterialTheme.typography.labelSmall,
                                color = if (selected) BullionGold else InkSecondary,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1
                            )
                        }
                    }
                }
            }
        }

        Spacer(modifier = Modifier.height(10.dp))

        // Top KPI Grid
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            MetricCell(
                label = "WIN RATE",
                value = if (recap.wins + recap.losses > 0) String.format(Locale.US, "%.0f%%", recap.winRatePct) else "—",
                valueColor = if (recap.winRatePct >= 50.0 && recap.wins + recap.losses > 0) EmeraldBuy else InkPrimary,
                subtext = "${recap.wins}W/${recap.losses}L",
                modifier = Modifier.weight(1f)
            )
            MetricCell(
                label = "NET R",
                value = if (recap.closedCount > 0) String.format(Locale.US, "%+.2fR", recap.totalNetR) else "0.00R",
                valueColor = netColor,
                subtext = "DD ${String.format(Locale.US, "%.1fR", recap.maxDrawdownR)}",
                modifier = Modifier.weight(1f)
            )
            MetricCell(
                label = "PROFIT F.",
                value = if (recap.closedCount > 0) String.format(Locale.US, "%.2f", recap.profitFactor) else "—",
                valueColor = when {
                    recap.closedCount == 0 -> InkSecondary
                    recap.profitFactor >= 1.25 -> EmeraldBuy
                    recap.profitFactor >= 1.0 -> BullionGold
                    else -> CrimsonSell
                },
                subtext = "Exp ${String.format(Locale.US, "%+.2fR", recap.expectancyR)}",
                modifier = Modifier.weight(1f)
            )
        }

        Spacer(modifier = Modifier.height(8.dp))

        // Secondary breakdown strip: BUY vs SELL, BE/TS, Streaks
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(8.dp))
                .background(ElevatedGraphite)
                .padding(horizontal = 10.dp, vertical = 7.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = String.format(
                    Locale.US,
                    "BUY %d (%+.1fR) · SELL %d (%+.1fR)",
                    recap.buyClosed, recap.buyNetR, recap.sellClosed, recap.sellNetR
                ),
                style = MaterialTheme.typography.labelSmall.copy(fontFamily = MonoFont),
                color = InkPrimary
            )
            Text(
                text = "BE ${recap.breakevens} · TS ${recap.timeStops}",
                style = MaterialTheme.typography.labelSmall.copy(fontFamily = MonoFont),
                color = InkSecondary
            )
        }

        // Cumulative Equity R Mini Sparkline
        if (recap.equityCurveR.size >= 2) {
            Spacer(modifier = Modifier.height(8.dp))
            EquityRSparkline(
                curve = recap.equityCurveR,
                lineColor = netColor
            )
        }

        // Playbook A-D Breakdown
        if (recap.closedCount > 0) {
            Spacer(modifier = Modifier.height(8.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                recap.playbookRows.forEach { row ->
                    val pbColor = when {
                        row.totalClosed == 0 -> InkTertiary
                        row.netR > 0.0 -> EmeraldBuy
                        row.netR < 0.0 -> CrimsonSell
                        else -> BullionGold
                    }
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(8.dp))
                            .background(ElevatedGraphite)
                            .padding(vertical = 6.dp, horizontal = 4.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Text(
                            text = "PB ${row.playbook.code}",
                            style = MaterialTheme.typography.labelSmall,
                            color = InkSecondary,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = if (row.totalClosed > 0) String.format(Locale.US, "%+.1fR", row.netR) else "—",
                            style = MaterialTheme.typography.labelSmall.copy(fontFamily = MonoFont),
                            color = pbColor,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = if (row.totalClosed > 0) "${row.wins}W/${row.losses}L" else "0t",
                            style = MaterialTheme.typography.labelSmall.copy(fontFamily = MonoFont),
                            color = InkTertiary
                        )
                    }
                }
            }
        } else {
            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = "Belum ada sinyal selesai pada periode ${selectedPeriod.label.lowercase()}. Tandai WIN / BE / LOSS / T-STOP pada sinyal di bawah untuk mengisi rekap.",
                style = MaterialTheme.typography.labelSmall,
                color = InkTertiary
            )
        }

        Spacer(modifier = Modifier.height(8.dp))
        Text(
            text = "Shadow Live: $shadowSummary",
            style = MaterialTheme.typography.labelSmall.copy(fontFamily = MonoFont),
            color = IceCyan
        )
        Spacer(modifier = Modifier.height(2.dp))
        Text(
            text = "Evaluasi otomatis TP1 / BE (+1.0R) / SL / Time-Stop aktif dari harga live & catch-up M15.",
            style = MaterialTheme.typography.labelSmall,
            color = InkTertiary
        )
    }
}

@Composable
private fun EquityRSparkline(
    curve: List<Double>,
    lineColor: androidx.compose.ui.graphics.Color
) {
    Canvas(
        modifier = Modifier
            .fillMaxWidth()
            .height(48.dp)
            .clip(RoundedCornerShape(8.dp))
            .background(ElevatedGraphite)
            .padding(horizontal = 8.dp, vertical = 6.dp)
    ) {
        val minV = curve.minOrNull() ?: 0.0
        val maxV = curve.maxOrNull() ?: 0.0
        val span = (maxV - minV).coerceAtLeast(0.5)
        val zeroY = size.height - (((0.0 - minV) / span) * size.height).toFloat().coerceIn(0f, size.height)

        // Baseline 0.0R dashed-style subtle line
        drawLine(
            color = InkTertiary.copy(alpha = 0.35f),
            start = Offset(0f, zeroY),
            end = Offset(size.width, zeroY),
            strokeWidth = 1.5f
        )

        val path = Path()
        curve.forEachIndexed { idx, v ->
            val x = (idx.toFloat() / (curve.size - 1).coerceAtLeast(1)) * size.width
            val y = size.height - (((v - minV) / span) * size.height).toFloat().coerceIn(0f, size.height)
            if (idx == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }
        drawPath(
            path = path,
            color = lineColor,
            style = Stroke(width = 3.5f, cap = StrokeCap.Round, join = StrokeJoin.Round)
        )
    }
}

@Composable
fun AiCompanionOptionalCard(
    insight: AiInsightResult?,
    onRequestReview: () -> Unit,
    onRequestMacro: () -> Unit,
    onDismissInsight: () -> Unit,
    geminiState: GeminiAnalystUiState = GeminiAnalystUiState.Idle,
    onRequestGeminiReview: () -> Unit = {},
    onRequestGeminiMacro: () -> Unit = {},
    onRequestGeminiExplain: () -> Unit = {},
    onDismissGemini: () -> Unit = {}
) {
    TerminalCard(
        borderColor = EmeraldBuy.copy(alpha = 0.35f),
        modifier = Modifier.testTag("ai_companion_card")
    ) {
        SectionHeader(
            title = "Otak Analis: Gemini AI + Evaluasi Offline",
            badge = "LIVE · GRATIS",
            badgeColor = IceCyan
        )
        Spacer(modifier = Modifier.height(6.dp))
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(8.dp))
                .background(EmeraldDim.copy(alpha = 0.45f))
                .padding(horizontal = 10.dp, vertical = 7.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = Icons.Rounded.Shield,
                contentDescription = null,
                tint = EmeraldBuy,
                modifier = Modifier.size(16.dp)
            )
            Spacer(modifier = Modifier.width(6.dp))
            Text(
                text = "Gemini hanya menjelaskan data live/jurnal — tidak pernah mengubah rumus Entry/SL/TP atau mengarang angka.",
                style = MaterialTheme.typography.labelSmall,
                color = InkPrimary
            )
        }
        Spacer(modifier = Modifier.height(8.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Icon(
                imageVector = Icons.Rounded.Bolt,
                contentDescription = null,
                tint = IceCyan,
                modifier = Modifier.size(16.dp)
            )
            Text(
                text = "Analis Gemini AI (Live · Tanpa API Key Manual)",
                style = MaterialTheme.typography.labelMedium,
                color = IceCyan,
                fontWeight = FontWeight.SemiBold
            )
        }
        Spacer(modifier = Modifier.height(6.dp))
        val isGeminiBusy = geminiState is GeminiAnalystUiState.Loading || geminiState is GeminiAnalystUiState.Streaming
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            OutlinedButton(
                onClick = onRequestGeminiReview,
                enabled = !isGeminiBusy,
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp),
                border = BorderStroke(1.dp, BullionGold.copy(alpha = 0.7f)),
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 48.dp)
                    .testTag("gemini_journal_button")
            ) {
                Text("Jurnal AI", color = BullionGold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            OutlinedButton(
                onClick = onRequestGeminiMacro,
                enabled = !isGeminiBusy,
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp),
                border = BorderStroke(1.dp, IceCyan.copy(alpha = 0.7f)),
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 48.dp)
                    .testTag("gemini_macro_button")
            ) {
                Text("Makro AI", color = IceCyan, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            OutlinedButton(
                onClick = onRequestGeminiExplain,
                enabled = !isGeminiBusy,
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp),
                border = BorderStroke(1.dp, EmeraldBuy.copy(alpha = 0.7f)),
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 48.dp)
                    .testTag("gemini_signal_button")
            ) {
                Text("Bedah", color = EmeraldBuy, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }

        if (geminiState !is GeminiAnalystUiState.Idle) {
            Spacer(modifier = Modifier.height(8.dp))
            GeminiStreamingOutputBox(
                state = geminiState,
                onDismiss = onDismissGemini
            )
        }

        Spacer(modifier = Modifier.height(10.dp))
        HorizontalDivider(color = HairlineBorder)
        Spacer(modifier = Modifier.height(8.dp))
        Text(
            text = "Evaluasi Disiplin Instan (100% Offline)",
            style = MaterialTheme.typography.labelSmall,
            color = InkTertiary
        )
        Spacer(modifier = Modifier.height(6.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            OutlinedButton(
                onClick = onRequestReview,
                border = BorderStroke(1.dp, BullionGold.copy(alpha = 0.6f)),
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 48.dp)
                    .testTag("ai_review_button")
            ) {
                Icon(Icons.Rounded.AutoAwesome, contentDescription = null, tint = BullionGold, modifier = Modifier.size(16.dp))
                Spacer(modifier = Modifier.width(5.dp))
                Text("Review Jurnal", color = BullionGold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            OutlinedButton(
                onClick = onRequestMacro,
                border = BorderStroke(1.dp, IceCyan.copy(alpha = 0.6f)),
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 48.dp)
                    .testTag("ai_macro_button")
            ) {
                Text("Risiko USD", color = IceCyan, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }

        if (insight != null) {
            Spacer(modifier = Modifier.height(8.dp))
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(10.dp),
                color = ElevatedGraphite,
                border = BorderStroke(1.dp, HairlineBorder)
            ) {
                Column(modifier = Modifier.padding(10.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        StatusPill(
                            text = "ANALISIS OFFLINE",
                            color = EmeraldBuy,
                            bgColor = EmeraldDim
                        )
                        IconButton(
                            onClick = onDismissInsight,
                            modifier = Modifier.testTag("ai_dismiss_button")
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Close,
                                contentDescription = "Tutup evaluasi offline",
                                tint = InkSecondary,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }
                    Text(
                        text = insight.title,
                        style = MaterialTheme.typography.titleSmall,
                        color = InkPrimary,
                        fontWeight = FontWeight.Bold
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = insight.body,
                        style = MaterialTheme.typography.bodySmall,
                        color = InkSecondary
                    )
                    if (insight.groundingStamp.isNotBlank()) {
                        Spacer(modifier = Modifier.height(6.dp))
                        Text(
                            text = insight.groundingStamp,
                            style = MaterialTheme.typography.labelSmall.copy(fontFamily = MonoFont),
                            color = IceCyan
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun GeminiStreamingOutputBox(
    state: GeminiAnalystUiState,
    onDismiss: () -> Unit
) {
    val borderColor = when (state) {
        is GeminiAnalystUiState.Error -> CrimsonSell.copy(alpha = 0.55f)
        is GeminiAnalystUiState.Success -> IceCyan.copy(alpha = 0.55f)
        else -> AmberGate.copy(alpha = 0.5f)
    }
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("gemini_output_box"),
        shape = RoundedCornerShape(10.dp),
        color = ElevatedGraphite,
        border = BorderStroke(1.dp, borderColor)
    ) {
        Column(modifier = Modifier.padding(10.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                when (state) {
                    is GeminiAnalystUiState.Loading -> StatusPill(
                        text = "MENYUSUN...",
                        color = AmberGate,
                        bgColor = AmberDim
                    )
                    is GeminiAnalystUiState.Streaming -> StatusPill(
                        text = state.modelLabel.uppercase(Locale.US),
                        color = IceCyan,
                        bgColor = GoldContainer
                    )
                    is GeminiAnalystUiState.Success -> StatusPill(
                        text = state.modelLabel.uppercase(Locale.US),
                        color = EmeraldBuy,
                        bgColor = EmeraldDim
                    )
                    is GeminiAnalystUiState.Error -> StatusPill(
                        text = "GAGAL AI",
                        color = CrimsonSell,
                        bgColor = CrimsonDim
                    )
                    is GeminiAnalystUiState.Idle -> Unit
                }
                IconButton(
                    onClick = onDismiss,
                    modifier = Modifier.testTag("gemini_dismiss_button")
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Close,
                        contentDescription = "Tutup analisis Gemini",
                        tint = InkSecondary,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }
            when (state) {
                is GeminiAnalystUiState.Loading -> {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(16.dp),
                            color = IceCyan,
                            strokeWidth = 2.dp
                        )
                        Text(
                            text = "Menghubungi Gemini AI untuk ${state.topic}...",
                            style = MaterialTheme.typography.bodySmall,
                            color = InkSecondary
                        )
                    }
                }
                is GeminiAnalystUiState.Streaming -> {
                    Text(
                        text = state.topic,
                        style = MaterialTheme.typography.titleSmall,
                        color = InkPrimary,
                        fontWeight = FontWeight.Bold
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = state.text,
                        style = MaterialTheme.typography.bodySmall,
                        color = InkPrimary
                    )
                }
                is GeminiAnalystUiState.Success -> {
                    Text(
                        text = state.topic,
                        style = MaterialTheme.typography.titleSmall,
                        color = InkPrimary,
                        fontWeight = FontWeight.Bold
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = state.text,
                        style = MaterialTheme.typography.bodySmall,
                        color = InkSecondary
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = "Data: ${state.stamp}",
                        style = MaterialTheme.typography.labelSmall.copy(fontFamily = MonoFont),
                        color = IceCyan
                    )
                }
                is GeminiAnalystUiState.Error -> {
                    Text(
                        text = state.topic,
                        style = MaterialTheme.typography.titleSmall,
                        color = CrimsonSell,
                        fontWeight = FontWeight.Bold
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = state.message,
                        style = MaterialTheme.typography.bodySmall,
                        color = InkSecondary
                    )
                }
                is GeminiAnalystUiState.Idle -> Unit
            }
        }
    }
}

