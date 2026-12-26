package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Calculate
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.core.BacktestEngine
import com.example.core.BacktestHypothesisRecord
import com.example.core.BacktestPreset
import com.example.core.BacktestReport
import com.example.core.EngineConfig
import com.example.core.EngineSnapshot
import com.example.core.LotCalculationResult
import com.example.core.MarketSessionClock
import com.example.core.MonteCarloResult
import com.example.core.ResonanceMismatchResult
import com.example.core.SignalAccuracyAnalyzer
import com.example.core.SignalDirection
import com.example.core.TradingSignal
import com.example.ui.components.AccuracyDiagnosticsSection
import com.example.ui.components.MetricCell
import com.example.ui.components.MonteCarloFanChart
import com.example.ui.components.SectionHeader
import com.example.ui.components.StatusPill
import com.example.ui.components.TerminalCard
import com.example.ui.theme.AmberDim
import com.example.ui.theme.AmberGate
import com.example.ui.theme.BullionGold
import com.example.ui.theme.ChampagneGold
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
import com.example.ui.theme.VoidObsidian
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale
import kotlin.math.min

@Composable
fun CalculatorScreen(
    snapshot: EngineSnapshot,
    config: EngineConfig,
    monteCarloResult: MonteCarloResult?,
    isRunningMc: Boolean,
    backtestReport: BacktestReport?,
    selectedBacktestPreset: BacktestPreset = BacktestPreset.NO_NY_WHIPSAW,
    useAtrTrailForBacktest: Boolean = true,
    isRunningBacktest: Boolean,
    hypothesisHistory: List<BacktestHypothesisRecord> = emptyList(),
    signals: List<TradingSignal> = emptyList(),
    resonance: ResonanceMismatchResult,
    onComputeLot: (Double, Double, Double, Double, Double, Double, Double, Double, Double, Double) -> LotCalculationResult,
    onRunMonteCarlo: (Double, Double, Double, Double, Int) -> Unit,
    onSelectBacktestPreset: (BacktestPreset) -> Unit = {},
    onToggleAtrTrailForBacktest: (Boolean) -> Unit = {},
    onRunBacktest: () -> Unit,
    onClearHypotheses: () -> Unit = {}
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var backtestExportMsg by remember { mutableStateOf<Pair<String, Boolean>?>(null) }
    val hasLiveRef = snapshot.activeSignal != null || snapshot.quote != null
    val liveEntryDefault = snapshot.activeSignal?.entryPrice ?: snapshot.quote?.mid ?: 2900.0
    val isLiveSell = (snapshot.activeSignal?.direction ?: snapshot.confluence.direction) == SignalDirection.SELL
    val liveSlDist = maxOf(snapshot.indicators.atrM15 * 1.2, 4.0)
    val liveSlDefault = snapshot.activeSignal?.stopLoss ?: if (isLiveSell) liveEntryDefault + liveSlDist else liveEntryDefault - liveSlDist

    var hasUserEditedPrice by remember { mutableStateOf(false) }
    var equityText by remember(config.equityUsd) { mutableStateOf(String.format(Locale.US, "%.0f", config.equityUsd)) }
    var riskText by remember(config.baseRiskPct) { mutableStateOf(String.format(Locale.US, "%.2f", config.baseRiskPct)) }
    var entryText by remember { mutableStateOf(String.format(Locale.US, "%.2f", liveEntryDefault)) }
    var slText by remember { mutableStateOf(String.format(Locale.US, "%.2f", liveSlDefault)) }
    var openCorrText by remember(config.openCorrelatedRiskPct) { mutableStateOf(String.format(Locale.US, "%.2f", config.openCorrelatedRiskPct)) }
    var isMiniContract by remember(config.contractSizeOz) { mutableStateOf(config.contractSizeOz <= 20.0) }

    LaunchedEffect(hasLiveRef, liveEntryDefault, liveSlDefault) {
        if (hasLiveRef && !hasUserEditedPrice) {
            entryText = String.format(Locale.US, "%.2f", liveEntryDefault)
            slText = String.format(Locale.US, "%.2f", liveSlDefault)
        }
    }

    var mcWrText by remember(config.oosBenchmarkWrPct) { mutableStateOf(String.format(Locale.US, "%.0f", config.oosBenchmarkWrPct)) }
    var mcRrText by remember { mutableStateOf("1.65") }
    var mcCostText by remember { mutableStateOf("0.08") }

    val equity = equityText.toDoubleOrNull() ?: config.equityUsd
    val rawRisk = riskText.toDoubleOrNull() ?: config.baseRiskPct
    val cappedRisk = min(rawRisk, snapshot.stress.tier.riskCapPct)
    val entry = entryText.toDoubleOrNull() ?: liveEntryDefault
    val sl = slText.toDoubleOrNull() ?: liveSlDefault
    val openCorr = openCorrText.toDoubleOrNull() ?: 0.0
    val contractSize = if (isMiniContract) 10.0 else 100.0
    // Scale RT commission proportionally when switching between 100oz standard & 10oz mini contracts
    val scaledCommission = config.commissionRtPerLot * (contractSize / config.contractSizeOz.coerceAtLeast(1.0))

    val lotRes = onComputeLot(
        equity, cappedRisk, entry, sl,
        config.slippageBufferUsd, contractSize, scaledCommission,
        config.lotStep, config.minLot, openCorr
    )

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .testTag("calculator_screen_list"),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // 1. Volatility Parity Exact Lot Calculator (Bab 5.2)
        item {
            TerminalCard {
                SectionHeader(
                    title = "Kalkulator Lot Volatility Parity",
                    badge = if (lotRes.isSkippedBelowMinLot) "SKIP" else "AMAN",
                    badgeColor = if (lotRes.isSkippedBelowMinLot) CrimsonSell else EmeraldBuy
                )
                Spacer(modifier = Modifier.height(8.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Cap tier saat ini: ${String.format(Locale.US, "%.2f%%", snapshot.stress.tier.riskCapPct)} (${snapshot.stress.tier.name})",
                        style = MaterialTheme.typography.labelSmall,
                        color = BullionGold
                    )
                    Box(
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .clip(RoundedCornerShape(8.dp))
                            .clickable {
                                val p = snapshot.quote?.mid ?: return@clickable
                                val atr = maxOf(snapshot.indicators.atrM15 * 1.2, 3.5)
                                val isSell = (snapshot.activeSignal?.direction ?: snapshot.confluence.direction) == SignalDirection.SELL
                                hasUserEditedPrice = false
                                entryText = String.format(Locale.US, "%.2f", p)
                                slText = String.format(Locale.US, "%.2f", if (isSell) p + atr else p - atr)
                            }
                            .testTag("use_live_price_button"),
                        contentAlignment = Alignment.Center
                    ) {
                        StatusPill(
                            text = if (hasUserEditedPrice) "Pakai Harga Live" else "Auto Live",
                            color = if (hasUserEditedPrice) IceCyan else EmeraldBuy,
                            bgColor = if (hasUserEditedPrice) ElevatedGraphite else EmeraldDim,
                            showDot = !hasUserEditedPrice
                        )
                    }
                }

                Spacer(modifier = Modifier.height(6.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    NumField("Ekuitas ($)", equityText, { equityText = it }, Modifier.weight(1f))
                    NumField("Risiko Dasar (%)", riskText, { riskText = it }, Modifier.weight(1f))
                }
                Spacer(modifier = Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    NumField("Entry XAUUSD", entryText, { hasUserEditedPrice = true; entryText = it }, Modifier.weight(1f))
                    NumField("Stop Loss", slText, { hasUserEditedPrice = true; slText = it }, Modifier.weight(1f))
                }
                Spacer(modifier = Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    NumField("Risiko Korelasi (%)", openCorrText, { openCorrText = it }, Modifier.weight(1f))
                    Row(
                        modifier = Modifier
                            .weight(1f)
                            .padding(top = 6.dp),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        ContractToggle("100 oz", !isMiniContract, Modifier.weight(1f)) { isMiniContract = false }
                        ContractToggle("10 oz", isMiniContract, Modifier.weight(1f)) { isMiniContract = true }
                    }
                }

                Spacer(modifier = Modifier.height(12.dp))
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp),
                    color = if (lotRes.isSkippedBelowMinLot) CrimsonDim else GoldContainer,
                    border = BorderStroke(1.dp, if (lotRes.isSkippedBelowMinLot) CrimsonSell else BullionGold)
                ) {
                    Column(modifier = Modifier.padding(14.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column {
                                Text("UKURAN LOT AMAN (FLOOR)", style = MaterialTheme.typography.labelSmall, color = InkSecondary)
                                Text(
                                    text = if (lotRes.isSkippedBelowMinLot) "0.00 (SKIP)" else String.format(Locale.US, "%.2f LOT", lotRes.safeLots),
                                    style = MaterialTheme.typography.headlineMedium.copy(fontFamily = MonoFont),
                                    color = if (lotRes.isSkippedBelowMinLot) CrimsonSell else ChampagneGold,
                                    fontWeight = FontWeight.Bold
                                )
                            }
                            Icon(
                                imageVector = if (lotRes.isSkippedBelowMinLot) Icons.Rounded.Warning else Icons.Rounded.Calculate,
                                contentDescription = null,
                                tint = if (lotRes.isSkippedBelowMinLot) CrimsonSell else BullionGold,
                                modifier = Modifier.size(28.dp)
                            )
                        }
                        Spacer(modifier = Modifier.height(8.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                            MetricCell("Budget $", String.format(Locale.US, "$%.2f", lotRes.riskBudgetUsd), Modifier.weight(1f), InkPrimary)
                            MetricCell("Jarak SL", String.format(Locale.US, "$%.2f", lotRes.slDistancePrice), Modifier.weight(1f), InkPrimary)
                            MetricCell("Cost/Lot", String.format(Locale.US, "$%.0f", lotRes.costPerLotUsd), Modifier.weight(1f), IceCyan)
                        }
                        if (lotRes.warning != null) {
                            Spacer(modifier = Modifier.height(8.dp))
                            Text(lotRes.warning, style = MaterialTheme.typography.labelSmall, color = CrimsonSell)
                        }
                    }
                }
            }
        }

        // 2. Resonance Mismatch Z-Score Monitor (Bab 9.2)
        item {
            val zColor = if (resonance.isAlertTriggered) CrimsonSell else EmeraldBuy
            TerminalCard(borderColor = if (resonance.isAlertTriggered) CrimsonSell else HairlineBorder) {
                SectionHeader(
                    title = "Resonance Mismatch (Bab 9.2)",
                    badge = if (resonance.isAlertTriggered) "ALERT" else "STABIL",
                    badgeColor = zColor
                )
                Spacer(modifier = Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    MetricCell("WR OOS", String.format(Locale.US, "%.1f%%", resonance.oosWinRatePct), Modifier.weight(1f), BullionGold)
                    MetricCell("WR Live", String.format(Locale.US, "%.1f%%", resonance.liveWinRatePct), Modifier.weight(1f), zColor, "N = ${resonance.liveTradesCount}")
                    MetricCell("Z-Score", String.format(Locale.US, "%+.2f", resonance.zScore), Modifier.weight(1f), zColor, "Batas ≤ -2.0")
                }
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = if (resonance.liveTradesCount < 20) {
                        "Butuh minimal 20 trade tertutup di Vault Sinyal untuk memicu alert statistik."
                    } else if (resonance.isAlertTriggered) {
                        "Deviasi ekstrem terdeteksi: turunkan risiko ke 25% (paper-shadow) & lakukan evaluasi Walk-Forward."
                    } else {
                        "Performa live selaras secara statistik dengan ekspektasi Out-of-Sample."
                    },
                    style = MaterialTheme.typography.labelSmall,
                    color = InkSecondary
                )
            }
        }

        // 3. Monte Carlo & 2x Cost Stress Lab (Bab 9.1)
        item {
            TerminalCard {
                SectionHeader(
                    title = "Lab Monte Carlo & 2× Cost Stress",
                    badge = if (monteCarloResult?.passesReleaseGates == true) "LULUS" else "UJI",
                    badgeColor = if (monteCarloResult?.passesReleaseGates == true) EmeraldBuy else AmberGate
                )
                Spacer(modifier = Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    NumField("WR %", mcWrText, { mcWrText = it }, Modifier.weight(1f))
                    NumField("Avg R", mcRrText, { mcRrText = it }, Modifier.weight(1f))
                    NumField("Drag R", mcCostText, { mcCostText = it }, Modifier.weight(1f))
                }
                Spacer(modifier = Modifier.height(10.dp))
                Button(
                    onClick = {
                        onRunMonteCarlo(
                            mcWrText.toDoubleOrNull() ?: 52.0,
                            mcRrText.toDoubleOrNull() ?: 1.65,
                            cappedRisk.coerceAtLeast(0.1),
                            mcCostText.toDoubleOrNull() ?: 0.08,
                            1000
                        )
                    },
                    enabled = !isRunningMc,
                    colors = ButtonDefaults.buttonColors(containerColor = BullionGold, contentColor = VoidObsidian),
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .testTag("run_monte_carlo_button")
                ) {
                    if (isRunningMc) {
                        CircularProgressIndicator(modifier = Modifier.size(18.dp), color = VoidObsidian, strokeWidth = 2.dp)
                    } else {
                        Icon(Icons.Rounded.PlayArrow, contentDescription = null)
                    }
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Jalankan 1.000 Permutasi (2× Cost)", fontWeight = FontWeight.Bold)
                }

                if (monteCarloResult != null) {
                    Spacer(modifier = Modifier.height(10.dp))
                    MonteCarloFanChart(curves = monteCarloResult.sampleCurves)
                    Spacer(modifier = Modifier.height(10.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                        MetricCell(
                            "PF 2× Cost",
                            String.format(Locale.US, "%.2f", monteCarloResult.profitFactor2xCost),
                            Modifier.weight(1f),
                            if (monteCarloResult.profitFactor2xCost > 1.20) EmeraldBuy else CrimsonSell,
                            "> 1.20"
                        )
                        MetricCell(
                            "Max DD P95",
                            String.format(Locale.US, "%.1f%%", monteCarloResult.maxDdP95Pct),
                            Modifier.weight(1f),
                            if (monteCarloResult.maxDdP95Pct <= 15.0) EmeraldBuy else CrimsonSell,
                            "≤ 15.0%"
                        )
                        MetricCell(
                            "RoR (−10%)",
                            String.format(Locale.US, "%.1f%%", monteCarloResult.riskOfRuin10Pct),
                            Modifier.weight(1f),
                            if (monteCarloResult.riskOfRuin10Pct < 2.0) EmeraldBuy else CrimsonSell,
                            "< 2.0%"
                        )
                    }
                    Spacer(modifier = Modifier.height(8.dp))
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .background(if (monteCarloResult.passesReleaseGates) EmeraldDim else AmberDim)
                            .padding(horizontal = 10.dp, vertical = 7.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = if (monteCarloResult.passesReleaseGates) Icons.Rounded.CheckCircle else Icons.Rounded.Warning,
                            contentDescription = null,
                            tint = if (monteCarloResult.passesReleaseGates) EmeraldBuy else AmberGate,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = String.format(
                                Locale.US,
                                "Ekuitas Akhir (100 trade): P5 %.0f%% · Median %.0f%% · P95 %.0f%%",
                                monteCarloResult.p5FinalEquityPct,
                                monteCarloResult.medianFinalEquityPct,
                                monteCarloResult.p95FinalEquityPct
                            ),
                            style = MaterialTheme.typography.labelSmall.copy(fontFamily = MonoFont),
                            color = InkPrimary
                        )
                    }
                }
            }
        }

        // 4. Free On-Device Historical Backtest Lab
        item {
            TerminalCard {
                SectionHeader(
                    title = "Backtest Historis Real (Gratis)",
                    badge = backtestReport?.let { "${it.barsTested} BAR" } ?: "SIAP",
                    badgeColor = IceCyan
                )
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = "Uji walk-forward hingga 1.400 bar M15 terkalibrasi tanpa lookahead (asumsi konservatif SL dulu, +1.0R BE, biaya real + offset spread broker).",
                    style = MaterialTheme.typography.labelSmall,
                    color = InkSecondary
                )
                Spacer(modifier = Modifier.height(8.dp))
                Text(
                    text = "Preset Uji A/B Backtest",
                    style = MaterialTheme.typography.labelSmall,
                    color = InkTertiary
                )
                Spacer(modifier = Modifier.height(4.dp))
                Column(verticalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                    listOf(
                        listOf(BacktestPreset.BASELINE, BacktestPreset.SL_FLOOR_TRI),
                        listOf(BacktestPreset.NO_NY_WHIPSAW, BacktestPreset.SELECTIVE_CORE),
                        listOf(BacktestPreset.ORTHOGONAL_V2, BacktestPreset.ACADEMIC_V3),
                        listOf(BacktestPreset.ALL_ENGINES_RECAP, BacktestPreset.TOP5_PROVEN)
                    ).forEach { rowPresets ->
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                            rowPresets.forEach { preset ->
                                val selected = preset == selectedBacktestPreset
                                Surface(
                                    onClick = { onSelectBacktestPreset(preset) },
                                    shape = RoundedCornerShape(8.dp),
                                    color = if (selected) GoldContainer else ElevatedGraphite,
                                    border = BorderStroke(1.dp, if (selected) BullionGold else HairlineBorder),
                                    modifier = Modifier
                                        .weight(1f)
                                        .heightIn(min = 48.dp)
                                        .testTag("bt_preset_${preset.name.lowercase(Locale.US)}")
                                ) {
                                    Box(contentAlignment = Alignment.Center, modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp)) {
                                        Text(
                                            text = preset.shortLabel,
                                            style = MaterialTheme.typography.labelSmall,
                                            color = if (selected) ChampagneGold else InkSecondary,
                                            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                            maxLines = 1
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
                Spacer(modifier = Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                    listOf(true to "Exit: ATR Trail 2.8×", false to "Exit: Fixed TP1 2.0R").forEach { (isTrail, label) ->
                        val active = useAtrTrailForBacktest == isTrail
                        Surface(
                            onClick = { onToggleAtrTrailForBacktest(isTrail) },
                            shape = RoundedCornerShape(8.dp),
                            color = if (active) GoldContainer else ElevatedGraphite,
                            border = BorderStroke(1.dp, if (active) IceCyan else HairlineBorder),
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 48.dp)
                                .testTag(if (isTrail) "bt_exit_trail" else "bt_exit_fixed")
                        ) {
                            Box(contentAlignment = Alignment.Center, modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp)) {
                                Text(
                                    text = label,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (active) IceCyan else InkSecondary,
                                    fontWeight = if (active) FontWeight.Bold else FontWeight.Medium,
                                    maxLines = 1
                                )
                            }
                        }
                    }
                }
                Spacer(modifier = Modifier.height(10.dp))
                Button(
                    onClick = onRunBacktest,
                    enabled = !isRunningBacktest,
                    colors = ButtonDefaults.buttonColors(containerColor = IceCyan, contentColor = VoidObsidian),
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .testTag("run_backtest_button")
                ) {
                    if (isRunningBacktest) {
                        CircularProgressIndicator(modifier = Modifier.size(18.dp), color = VoidObsidian, strokeWidth = 2.dp)
                    } else {
                        Icon(Icons.Rounded.PlayArrow, contentDescription = null)
                    }
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Jalankan ${selectedBacktestPreset.shortLabel}", fontWeight = FontWeight.Bold, maxLines = 1)
                }

                if (backtestReport != null && backtestReport.rows.isNotEmpty()) {
                    Spacer(modifier = Modifier.height(10.dp))
                    val gateOk = backtestReport.oosGatePassed
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .background(if (gateOk) EmeraldBuy.copy(alpha = 0.14f) else AmberDim)
                            .padding(horizontal = 10.dp, vertical = 7.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = if (gateOk) Icons.Rounded.CheckCircle else Icons.Rounded.Warning,
                            contentDescription = if (gateOk) "Lolos uji OOS" else "Belum lolos uji OOS",
                            tint = if (gateOk) EmeraldBuy else AmberGate,
                            modifier = Modifier.size(18.dp)
                        )
                        Text(
                            text = if (gateOk) {
                                "LOLOS GERBANG OOS (${backtestReport.profileLabel}) · Siap uji Forward Paper ≥60 hari sebelum live."
                            } else {
                                "BELUM LOLOS OOS (${backtestReport.profileLabel}) · PAPER ONLY (syarat: OOS ≥10t, PF ≥1.15, WR ≥40%, Net >0R)."
                            },
                            style = MaterialTheme.typography.labelSmall,
                            color = if (gateOk) EmeraldBuy else AmberGate,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                    if (backtestReport.walkForwardSummary.isNotBlank()) {
                        Spacer(modifier = Modifier.height(6.dp))
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(8.dp))
                                .background(GoldContainer)
                                .padding(horizontal = 10.dp, vertical = 7.dp)
                        ) {
                            Text(
                                text = backtestReport.walkForwardSummary,
                                style = MaterialTheme.typography.labelSmall.copy(fontFamily = MonoFont),
                                color = ChampagneGold,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }
                    Spacer(modifier = Modifier.height(8.dp))
                    if (backtestReport.leaderboardEntries.isNotEmpty()) {
                        Column(
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                            modifier = Modifier.testTag("leaderboard_17_list")
                        ) {
                            backtestReport.leaderboardEntries.forEachIndexed { idx, e ->
                                val vColor = when (e.verdict) {
                                    "TERBUKTI" -> EmeraldBuy
                                    "MODERAT" -> BullionGold
                                    "KURANG" -> InkSecondary
                                    else -> CrimsonSell
                                }
                                val vBg = when (e.verdict) {
                                    "TERBUKTI" -> EmeraldDim
                                    "MODERAT" -> GoldContainer
                                    "KURANG" -> ElevatedGraphite
                                    else -> CrimsonDim
                                }
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(8.dp))
                                        .background(ElevatedGraphite)
                                        .padding(horizontal = 10.dp, vertical = 8.dp),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Row(
                                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Text(
                                                text = "#${idx + 1} ${e.engineName}",
                                                style = MaterialTheme.typography.bodySmall,
                                                color = InkPrimary,
                                                fontWeight = FontWeight.Bold
                                            )
                                            StatusPill(text = e.verdict, color = vColor, bgColor = vBg)
                                        }
                                        Text(
                                            text = String.format(
                                                Locale.US,
                                                "%s · %dt (%dW/%dL) · DD %.1fR",
                                                e.group, e.totalTrades, e.wins, e.losses, e.maxDrawdownR
                                            ),
                                            style = MaterialTheme.typography.labelSmall.copy(fontFamily = MonoFont),
                                            color = InkTertiary
                                        )
                                        Text(
                                            text = String.format(
                                                Locale.US,
                                                "t=%+.2f · DSR %.1f%% · CVaR5 %.2fR",
                                                e.tStat, e.dsrPct, e.cvar5R
                                            ),
                                            style = MaterialTheme.typography.labelSmall.copy(fontFamily = MonoFont),
                                            color = IceCyan
                                        )
                                        Text(
                                            text = String.format(
                                                Locale.US,
                                                "B:%d (%+.1fR · PF %.2f) | S:%d (%+.1fR · PF %.2f)",
                                                e.buyTrades, e.buyNetR, e.buyPf,
                                                e.sellTrades, e.sellNetR, e.sellPf
                                            ),
                                            style = MaterialTheme.typography.labelSmall.copy(fontFamily = MonoFont),
                                            color = if (e.buyNetR > 0 && e.sellNetR < 0) AmberGate else InkSecondary,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                    Column(horizontalAlignment = Alignment.End) {
                                        Text(
                                            text = String.format(Locale.US, "%.0f%% · PF %.2f", e.winRatePct, e.profitFactor),
                                            style = MaterialTheme.typography.labelMedium.copy(fontFamily = MonoFont),
                                            color = vColor,
                                            fontWeight = FontWeight.Bold
                                        )
                                        Text(
                                            text = String.format(Locale.US, "Net %+.1fR", e.totalNetR),
                                            style = MaterialTheme.typography.labelSmall.copy(fontFamily = MonoFont),
                                            color = vColor
                                        )
                                    }
                                }
                            }
                        }
                    } else {
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            backtestReport.rows.forEach { row ->
                                val rowColor = when {
                                    row.totalTrades < 3 -> InkSecondary
                                    row.profitFactor >= 1.20 && row.totalNetR > 0 -> EmeraldBuy
                                    row.totalNetR >= 0 -> BullionGold
                                    else -> CrimsonSell
                                }
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(8.dp))
                                        .background(ElevatedGraphite)
                                        .padding(horizontal = 10.dp, vertical = 8.dp),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(row.engineName, style = MaterialTheme.typography.bodySmall, color = InkPrimary, fontWeight = FontWeight.SemiBold)
                                        Text(
                                            text = String.format(Locale.US, "%d trade (%dW/%dL) · DD %.1fR", row.totalTrades, row.wins, row.losses, row.maxDrawdownR),
                                            style = MaterialTheme.typography.labelSmall.copy(fontFamily = MonoFont),
                                            color = InkTertiary
                                        )
                                    }
                                    Column(horizontalAlignment = Alignment.End) {
                                        Text(
                                            text = String.format(Locale.US, "%.0f%% · PF %.2f", row.winRatePct, row.profitFactor),
                                            style = MaterialTheme.typography.labelMedium.copy(fontFamily = MonoFont),
                                            color = rowColor,
                                            fontWeight = FontWeight.Bold
                                        )
                                        Text(
                                            text = String.format(Locale.US, "Net %+.2fR · BE %+.2fR", row.totalNetR, row.beProtectedNetR),
                                            style = MaterialTheme.typography.labelSmall.copy(fontFamily = MonoFont),
                                            color = rowColor
                                        )
                                    }
                                }
                            }
                        }
                    }
                    if (backtestReport.spectraSummary.isNotBlank()) {
                        Spacer(modifier = Modifier.height(6.dp))
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(8.dp))
                                .background(ElevatedGraphite)
                                .padding(horizontal = 10.dp, vertical = 7.dp)
                        ) {
                            Text(
                                text = backtestReport.spectraSummary,
                                style = MaterialTheme.typography.labelSmall.copy(fontFamily = MonoFont),
                                color = IceCyan,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                    }
                    if (backtestReport.corePairSummary.isNotBlank()) {
                        Spacer(modifier = Modifier.height(6.dp))
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(8.dp))
                                .background(EmeraldDim.copy(alpha = 0.35f))
                                .padding(horizontal = 10.dp, vertical = 7.dp)
                        ) {
                            Text(
                                text = backtestReport.corePairSummary,
                                style = MaterialTheme.typography.labelSmall.copy(fontFamily = MonoFont),
                                color = EmeraldBuy,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                    }
                    Spacer(modifier = Modifier.height(8.dp))
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .background(ElevatedGraphite)
                            .padding(horizontal = 10.dp, vertical = 7.dp),
                        verticalArrangement = Arrangement.spacedBy(2.dp)
                    ) {
                        Text(
                            text = "Jam Terbaik (WIB): ${backtestReport.bestHoursWib}",
                            style = MaterialTheme.typography.labelSmall.copy(fontFamily = MonoFont),
                            color = EmeraldBuy
                        )
                        Text(
                            text = "Jam Hindari (WIB): ${backtestReport.worstHoursWib}",
                            style = MaterialTheme.typography.labelSmall.copy(fontFamily = MonoFont),
                            color = AmberGate
                        )
                    }
                    if (backtestReport.costStressSummary.isNotBlank()) {
                        Spacer(modifier = Modifier.height(6.dp))
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(8.dp))
                                .background(ElevatedGraphite)
                                .padding(horizontal = 10.dp, vertical = 7.dp)
                        ) {
                            Text(
                                text = backtestReport.costStressSummary,
                                style = MaterialTheme.typography.labelSmall.copy(fontFamily = MonoFont),
                                color = ChampagneGold,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                    }
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(backtestReport.note, style = MaterialTheme.typography.labelSmall, color = InkTertiary)
                    Spacer(modifier = Modifier.height(8.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OutlinedButton(
                            onClick = {
                                scope.launch {
                                    val result = withContext(Dispatchers.IO) {
                                        val csv = BacktestEngine.toTradesCsv(backtestReport)
                                        writeTempExportFile(context, "trades.csv", csv)
                                    }
                                    result.onSuccess { file ->
                                        shareExportViaFileProvider(
                                            context = context,
                                            file = file,
                                            mimeType = "text/csv",
                                            subject = "GoldNote XAU — Backtest trades.csv",
                                            chooserTitle = "Bagikan trades.csv"
                                        ).onSuccess {
                                            backtestExportMsg = "trades.csv (${backtestReport.trades.size} baris) siap dibagikan." to true
                                        }.onFailure { err ->
                                            backtestExportMsg = "Gagal membagikan trades.csv: ${err.message}" to false
                                        }
                                    }.onFailure { err ->
                                        backtestExportMsg = "Gagal membuat trades.csv: ${err.message}" to false
                                    }
                                }
                            },
                            enabled = backtestReport.trades.isNotEmpty(),
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 48.dp)
                                .testTag("export_backtest_csv_button"),
                            border = BorderStroke(1.dp, HairlineBorder)
                        ) {
                            Icon(Icons.Rounded.Download, contentDescription = "Ekspor trades.csv", modifier = Modifier.size(16.dp), tint = IceCyan)
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("trades.csv", style = MaterialTheme.typography.labelSmall, color = IceCyan, maxLines = 1)
                        }
                        OutlinedButton(
                            onClick = {
                                scope.launch {
                                    val result = withContext(Dispatchers.IO) {
                                        val json = BacktestEngine.toMetricsJson(backtestReport)
                                        writeTempExportFile(context, "metrics.json", json)
                                    }
                                    result.onSuccess { file ->
                                        shareExportViaFileProvider(
                                            context = context,
                                            file = file,
                                            mimeType = "application/json",
                                            subject = "GoldNote XAU — Backtest metrics.json",
                                            chooserTitle = "Bagikan metrics.json"
                                        ).onSuccess {
                                            backtestExportMsg = "metrics.json siap dibagikan." to true
                                        }.onFailure { err ->
                                            backtestExportMsg = "Gagal membagikan metrics.json: ${err.message}" to false
                                        }
                                    }.onFailure { err ->
                                        backtestExportMsg = "Gagal membuat metrics.json: ${err.message}" to false
                                    }
                                }
                            },
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 48.dp)
                                .testTag("export_backtest_json_button"),
                            border = BorderStroke(1.dp, HairlineBorder)
                        ) {
                            Icon(Icons.Rounded.Download, contentDescription = "Ekspor metrics.json", modifier = Modifier.size(16.dp), tint = BullionGold)
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("metrics.json", style = MaterialTheme.typography.labelSmall, color = BullionGold, maxLines = 1)
                        }
                    }
                    backtestExportMsg?.let { (msg, ok) ->
                        Spacer(modifier = Modifier.height(6.dp))
                        Text(
                            text = msg,
                            style = MaterialTheme.typography.labelSmall,
                            color = if (ok) EmeraldBuy else CrimsonSell
                        )
                    }
                } else if (backtestReport != null) {
                    Spacer(modifier = Modifier.height(8.dp))
                    Text(backtestReport.note, style = MaterialTheme.typography.labelSmall, color = AmberGate)
                }
            }
        }

        if (backtestReport != null && backtestReport.barsTested > 0) {
            item {
                val driftReport = remember(signals, backtestReport.outOfSampleRow) {
                    SignalAccuracyAnalyzer.evaluateShadowDrift(signals, backtestReport.outOfSampleRow)
                }
                AccuracyDiagnosticsSection(
                    maeMfe = backtestReport.maeMfeSummary,
                    matrix = backtestReport.regimeSessionMatrix,
                    drift = driftReport
                )
            }
        }

        if (hypothesisHistory.isNotEmpty()) {
            item {
                TerminalCard(
                    modifier = Modifier.testTag("hypothesis_registry_card"),
                    borderColor = IceCyan.copy(alpha = 0.35f)
                ) {
                    SectionHeader(
                        title = "Registry Hipotesis Backtest XAUUSD",
                        badge = "${hypothesisHistory.size}/10",
                        badgeColor = IceCyan
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = "Bandingkan hasil In-Sample vs Out-of-Sample, biaya spread/slippage/komisi, dan sumber candle antar percobaan lokal.",
                        style = MaterialTheme.typography.labelSmall,
                        color = InkSecondary
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        hypothesisHistory.forEach { rec ->
                            val oosColor = if (rec.oosNetR >= 0.0) EmeraldBuy else CrimsonSell
                            Surface(
                                modifier = Modifier.fillMaxWidth(),
                                shape = RoundedCornerShape(8.dp),
                                color = ElevatedGraphite,
                                border = BorderStroke(1.dp, HairlineBorder)
                            ) {
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 10.dp, vertical = 8.dp),
                                    verticalArrangement = Arrangement.spacedBy(3.dp)
                                ) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Text(
                                            text = "${rec.id} · ${MarketSessionClock.formatWibShortDateTime(rec.timestampMs)}",
                                            style = MaterialTheme.typography.labelSmall.copy(fontFamily = MonoFont),
                                            color = InkPrimary,
                                            fontWeight = FontWeight.Bold
                                        )
                                        StatusPill(
                                            text = String.format(Locale.US, "OOS %+.2fR", rec.oosNetR),
                                            color = oosColor,
                                            bgColor = if (rec.oosNetR >= 0.0) EmeraldDim else CrimsonDim
                                        )
                                    }
                                    Text(
                                        text = String.format(
                                            Locale.US,
                                            "%d bar · %s · Spd $%.2f / Slip $%.2f / Kom $%.2f",
                                            rec.barsTested,
                                            rec.sourceTag,
                                            rec.spreadUsd,
                                            rec.slippageUsd,
                                            rec.commissionPerOzUsd
                                        ),
                                        style = MaterialTheme.typography.labelSmall.copy(fontFamily = MonoFont),
                                        color = InkTertiary
                                    )
                                    Text(
                                        text = String.format(
                                            Locale.US,
                                            "IS %+.2fR | OOS %+.2fR · WR %.0f%% · PF %.2f · DD %.1fR · Cost %.2fR/trd",
                                            rec.isNetR,
                                            rec.oosNetR,
                                            rec.oosWinRatePct,
                                            rec.oosProfitFactor,
                                            rec.oosMaxDdR,
                                            rec.costDragPerTradeR
                                        ),
                                        style = MaterialTheme.typography.labelSmall.copy(fontFamily = MonoFont),
                                        color = InkSecondary
                                    )
                                    if (rec.basisAnomalySkipped) {
                                        Text(
                                            text = "Catatan: Anomali basis spot/futures terdeteksi & dilewati saat uji ini.",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = AmberGate
                                        )
                                    }
                                }
                            }
                        }
                    }
                    Spacer(modifier = Modifier.height(6.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.End
                    ) {
                        TextButton(
                            onClick = onClearHypotheses,
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .testTag("clear_hypotheses_button")
                        ) {
                            Text(
                                text = "Hapus Riwayat Hipotesis",
                                style = MaterialTheme.typography.labelMedium,
                                color = CrimsonSell
                            )
                        }
                    }
                }
            }
        }

        item { Spacer(modifier = Modifier.height(8.dp)) }
    }
}

@Composable
private fun NumField(
    label: String,
    value: String,
    onChange: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    OutlinedTextField(
        value = value,
        onValueChange = { next ->
            if (next.length <= 10 && next.all { it.isDigit() || it == '.' || it == '-' }) {
                onChange(next)
            }
        },
        label = { Text(label, maxLines = 1, style = MaterialTheme.typography.labelSmall) },
        singleLine = true,
        textStyle = MaterialTheme.typography.bodyMedium.copy(fontFamily = MonoFont, color = InkPrimary),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
        colors = OutlinedTextFieldDefaults.colors(
            focusedBorderColor = BullionGold,
            unfocusedBorderColor = HairlineBorder,
            focusedContainerColor = ElevatedGraphite,
            unfocusedContainerColor = ElevatedGraphite,
            focusedLabelColor = BullionGold,
            unfocusedLabelColor = InkTertiary
        ),
        modifier = modifier
    )
}

@Composable
private fun ContractToggle(
    label: String,
    selected: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    Box(
        modifier = modifier
            .heightIn(min = 48.dp)
            .clip(RoundedCornerShape(8.dp))
            .clickable { onClick() },
        contentAlignment = Alignment.Center
    ) {
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(8.dp),
            color = if (selected) GoldContainer else ElevatedGraphite,
            border = BorderStroke(1.dp, if (selected) BullionGold else HairlineBorder)
        ) {
            Box(modifier = Modifier.padding(vertical = 10.dp), contentAlignment = Alignment.Center) {
                Text(
                    text = label,
                    style = MaterialTheme.typography.labelSmall.copy(fontFamily = MonoFont),
                    color = if (selected) BullionGold else InkSecondary,
                    fontWeight = FontWeight.Bold
                )
            }
        }
    }
}