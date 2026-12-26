package com.example.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.core.MaeMfeSummary
import com.example.core.RegimeSessionMatrix
import com.example.core.ShadowDriftReport
import com.example.ui.theme.AmberDim
import com.example.ui.theme.AmberGate
import com.example.ui.theme.BullionGold
import com.example.ui.theme.CrimsonDim
import com.example.ui.theme.CrimsonSell
import com.example.ui.theme.ElevatedGraphite
import com.example.ui.theme.EmeraldBuy
import com.example.ui.theme.EmeraldDim
import com.example.ui.theme.IceCyan
import com.example.ui.theme.InkPrimary
import com.example.ui.theme.InkSecondary
import com.example.ui.theme.InkTertiary
import com.example.ui.theme.MonoFont
import java.util.Locale

@Composable
fun AccuracyDiagnosticsSection(
    maeMfe: MaeMfeSummary?,
    matrix: RegimeSessionMatrix?,
    drift: ShadowDriftReport
) {
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        if (maeMfe != null) {
            MaeMfeAuditCard(maeMfe)
        }
        if (matrix != null && matrix.cells.isNotEmpty()) {
            RegimeSessionMatrixCard(matrix)
        }
        ShadowDriftMonitorCard(drift)
    }
}

@Composable
private fun MaeMfeAuditCard(summary: MaeMfeSummary) {
    val badgeColor = when (summary.verdict) {
        "SEHAT" -> EmeraldBuy
        "SL SEMPIT", "TP/BE KETAT" -> AmberGate
        "ENTRY TELAT" -> CrimsonSell
        else -> IceCyan
    }
    TerminalCard(
        modifier = Modifier.testTag("mae_mfe_audit_card"),
        borderColor = badgeColor.copy(alpha = 0.35f)
    ) {
        SectionHeader(
            title = "Audit MAE / MFE (${summary.scopeLabel})",
            badge = summary.verdict,
            badgeColor = badgeColor
        )
        Spacer(modifier = Modifier.height(8.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            DiagMetricBox(
                label = "MAE Win (Med/P75)",
                value = String.format(Locale.US, "%.2f / %.2fR", summary.winMaeMedianR, summary.winMaeP75R),
                accent = AmberGate,
                modifier = Modifier.weight(1f)
            )
            DiagMetricBox(
                label = "MFE Rugi (Med/P75)",
                value = String.format(Locale.US, "+%.2f / +%.2fR", summary.lossMfeMedianR, summary.lossMfeP75R),
                accent = IceCyan,
                modifier = Modifier.weight(1f)
            )
        }
        Spacer(modifier = Modifier.height(6.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            DiagMetricBox(
                label = "SL Tertekan ≥0.75R",
                value = String.format(Locale.US, "%.0f%% (%dW)", summary.tightSlRiskPct, summary.winCount),
                accent = if (summary.tightSlRiskPct >= 40.0) AmberGate else EmeraldBuy,
                modifier = Modifier.weight(1f)
            )
            DiagMetricBox(
                label = "Rugi Sempat ≥+0.6R",
                value = String.format(Locale.US, "%.0f%% (%dL)", summary.prematureReversalPct, summary.lossCount),
                accent = if (summary.prematureReversalPct >= 45.0) CrimsonSell else EmeraldBuy,
                modifier = Modifier.weight(1f)
            )
        }
        Spacer(modifier = Modifier.height(8.dp))
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(8.dp))
                .background(ElevatedGraphite)
                .padding(horizontal = 10.dp, vertical = 7.dp)
        ) {
            Text(
                text = summary.insight,
                style = MaterialTheme.typography.labelSmall,
                color = InkPrimary
            )
        }
    }
}

@Composable
private fun RegimeSessionMatrixCard(matrix: RegimeSessionMatrix) {
    TerminalCard(
        modifier = Modifier.testTag("regime_session_matrix_card"),
        borderColor = IceCyan.copy(alpha = 0.30f)
    ) {
        SectionHeader(
            title = "Matriks Rezim × Sesi (${matrix.scopeLabel})",
            badge = "${matrix.totalTrades}t",
            badgeColor = IceCyan
        )
        Spacer(modifier = Modifier.height(6.dp))
        Text(
            text = matrix.summary,
            style = MaterialTheme.typography.labelSmall,
            color = BullionGold,
            fontWeight = FontWeight.SemiBold
        )
        Spacer(modifier = Modifier.height(8.dp))
        Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
            matrix.cells.take(8).forEach { cell ->
                val col = when (cell.status) {
                    "HIDUP" -> EmeraldBuy
                    "HINDARI" -> CrimsonSell
                    "NETRAL" -> AmberGate
                    else -> InkTertiary
                }
                val bg = when (cell.status) {
                    "HIDUP" -> EmeraldDim.copy(alpha = 0.30f)
                    "HINDARI" -> CrimsonDim.copy(alpha = 0.30f)
                    "NETRAL" -> AmberDim.copy(alpha = 0.25f)
                    else -> ElevatedGraphite
                }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(8.dp))
                        .background(bg)
                        .padding(horizontal = 10.dp, vertical = 6.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "${cell.regime} × ${cell.session}",
                            style = MaterialTheme.typography.labelSmall.copy(fontFamily = MonoFont),
                            color = InkPrimary,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = String.format(
                                Locale.US,
                                "%dt · WR %.0f%% · PF %.2f",
                                cell.trades, cell.winRatePct, cell.profitFactor
                            ),
                            style = MaterialTheme.typography.labelSmall.copy(fontFamily = MonoFont),
                            color = InkSecondary
                        )
                    }
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = String.format(Locale.US, "%+.1fR", cell.netR),
                            style = MaterialTheme.typography.labelSmall.copy(fontFamily = MonoFont),
                            color = if (cell.netR >= 0.0) EmeraldBuy else CrimsonSell,
                            fontWeight = FontWeight.Bold
                        )
                        StatusPill(cell.status, col, col.copy(alpha = 0.14f))
                    }
                }
            }
        }
        if (matrix.cells.size > 8) {
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = "Menampilkan 8 dari ${matrix.cells.size} kantong Rezim × Sesi (lengkap ada di metrics.json).",
                style = MaterialTheme.typography.labelSmall,
                color = InkTertiary
            )
        }
    }
}

@Composable
private fun ShadowDriftMonitorCard(drift: ShadowDriftReport) {
    val col = when (drift.verdict) {
        "OUTPERFORM", "ALIGNED" -> EmeraldBuy
        "WATCH" -> AmberGate
        "DECAY" -> CrimsonSell
        else -> IceCyan
    }
    TerminalCard(
        modifier = Modifier.testTag("shadow_drift_monitor_card"),
        borderColor = col.copy(alpha = 0.35f)
    ) {
        SectionHeader(
            title = "Drift Monitor (Live vs OOS)",
            badge = drift.verdict,
            badgeColor = col
        )
        Spacer(modifier = Modifier.height(8.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            DiagMetricBox(
                label = "Live (${drift.liveTrades}t)",
                value = String.format(Locale.US, "%+.2fR/t · %.0f%%", drift.liveExpectancyR, drift.liveWinRatePct),
                accent = if (drift.liveExpectancyR >= 0.0) EmeraldBuy else CrimsonSell,
                modifier = Modifier.weight(1f)
            )
            DiagMetricBox(
                label = "OOS (${drift.oosTrades}t)",
                value = String.format(Locale.US, "%+.2fR/t · %.0f%%", drift.oosExpectancyR, drift.oosWinRatePct),
                accent = BullionGold,
                modifier = Modifier.weight(1f)
            )
        }
        Spacer(modifier = Modifier.height(6.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            DiagMetricBox(
                label = "Delta Expectancy",
                value = String.format(Locale.US, "%+.2fR/t", drift.expectancyDeltaR),
                accent = if (drift.expectancyDeltaR >= 0.0) EmeraldBuy else AmberGate,
                modifier = Modifier.weight(1f)
            )
            DiagMetricBox(
                label = "Max DD Live / OOS",
                value = String.format(Locale.US, "%.2f / %.2fR", drift.liveMaxDrawdownR, drift.oosMaxDrawdownR),
                accent = IceCyan,
                modifier = Modifier.weight(1f)
            )
        }
        Spacer(modifier = Modifier.height(8.dp))
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(8.dp))
                .background(ElevatedGraphite)
                .padding(horizontal = 10.dp, vertical = 7.dp)
        ) {
            Text(
                text = drift.reason,
                style = MaterialTheme.typography.labelSmall,
                color = InkPrimary
            )
        }
    }
}

@Composable
private fun DiagMetricBox(
    label: String,
    value: String,
    accent: androidx.compose.ui.graphics.Color,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(8.dp))
            .background(ElevatedGraphite)
            .padding(horizontal = 10.dp, vertical = 7.dp)
    ) {
        Text(label, style = MaterialTheme.typography.labelSmall, color = InkTertiary, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Spacer(modifier = Modifier.height(2.dp))
        Text(
            value,
            style = MaterialTheme.typography.labelSmall.copy(fontFamily = MonoFont),
            color = accent,
            fontWeight = FontWeight.Bold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}
