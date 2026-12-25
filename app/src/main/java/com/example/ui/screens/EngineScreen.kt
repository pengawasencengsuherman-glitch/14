package com.example.ui.screens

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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Cancel
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.VerifiedUser
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.core.ApexDirection
import com.example.core.DeskVote
import com.example.core.EngineSnapshot
import com.example.core.MarketRegime
import com.example.core.XauCommittee
import com.example.core.ZfCoreEngine
import com.example.ui.components.MetricCell
import com.example.ui.components.SectionHeader
import com.example.ui.components.StatusPill
import com.example.ui.components.TerminalCard
import com.example.ui.components.regimeColor
import com.example.ui.components.stressTierColor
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
fun EngineScreen(snapshot: EngineSnapshot) {
    val stress = snapshot.stress
    val tierColor = stressTierColor(stress.tier)

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .testTag("engine_screen_list"),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // -2. Free Public WebSocket Momentum Radar + Regime-Conditional Adaptive Brain
        item {
            val tape = snapshot.fastTape
            val tapeColor = when {
                !tape.isConnected -> InkTertiary
                tape.burstLabel == "SURGE BUY" -> EmeraldBuy
                tape.burstLabel == "SURGE SELL" -> CrimsonSell
                tape.burstLabel.startsWith("DORONG") -> AmberGate
                else -> IceCyan
            }
            val metaColor = when {
                snapshot.metaQualityPct >= 68 -> EmeraldBuy
                snapshot.metaQualityPct >= 52 -> IceCyan
                snapshot.metaQualityPct >= 38 -> AmberGate
                snapshot.metaQualityPct > 0 -> CrimsonSell
                else -> InkTertiary
            }
            TerminalCard(
                borderColor = if (tape.isBurstActive) tapeColor.copy(alpha = 0.7f) else HairlineBorder,
                modifier = Modifier.testTag("speed_and_brain_card")
            ) {
                SectionHeader(
                    title = "Radar Kecepatan & Otak Adaptif",
                    badge = if (tape.isConnected) "LIVE WS" else "STANDBY",
                    badgeColor = if (tape.isConnected) EmeraldBuy else AmberGate
                )
                Spacer(modifier = Modifier.height(8.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    MetricCell(
                        label = "MOMENTUM PAXG",
                        value = tape.burstLabel,
                        valueColor = tapeColor,
                        modifier = Modifier.weight(1f)
                    )
                    MetricCell(
                        label = "Δ10 DETIK",
                        value = String.format(Locale.US, "%+.2f$", tape.delta10sUsd),
                        valueColor = when {
                            tape.delta10sUsd > 0.25 -> EmeraldBuy
                            tape.delta10sUsd < -0.25 -> CrimsonSell
                            else -> InkPrimary
                        },
                        modifier = Modifier.weight(1f)
                    )
                    MetricCell(
                        label = "ARUS TICK",
                        value = String.format(Locale.US, "%.1f/dtk", tape.ticksPerSec),
                        valueColor = IceCyan,
                        modifier = Modifier.weight(0.85f)
                    )
                }
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = "Sensor publik Binance PAXGUSDT (gratis) · Reconnect: ${tape.reconnectCount}× · Tidak mengubah harga spot MT5.",
                    style = MaterialTheme.typography.labelSmall,
                    color = InkTertiary
                )
                Spacer(modifier = Modifier.height(10.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = snapshot.metaQualityNote,
                        style = MaterialTheme.typography.labelMedium,
                        color = metaColor,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    Text(
                        text = "Heuristik",
                        style = MaterialTheme.typography.labelSmall,
                        color = InkTertiary
                    )
                }
                Spacer(modifier = Modifier.height(4.dp))
                LinearProgressIndicator(
                    progress = { (snapshot.metaQualityPct.coerceIn(0, 100)) / 100f },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(6.dp)
                        .clip(RoundedCornerShape(3.dp)),
                    color = metaColor,
                    trackColor = ElevatedGraphite
                )
                Spacer(modifier = Modifier.height(8.dp))
                Text(
                    text = snapshot.adaptiveWeightsSummary,
                    style = MaterialTheme.typography.labelSmall.copy(fontFamily = MonoFont),
                    color = InkSecondary
                )
            }
        }

        // -1. Live H1 Shadow Monitor: Academic V3 (3) + Orthogonal V2 (7)
        item {
            val v3 = snapshot.academicV3Signals
            val v2 = snapshot.orthogonalV2Signals
            val activeCount = v3.count { it.isActionable } + v2.count { it.isActionable }
            TerminalCard(
                borderColor = if (activeCount > 0) IceCyan.copy(alpha = 0.55f) else HairlineBorder,
                modifier = Modifier.testTag("research_v2_v3_live_card")
            ) {
                SectionHeader(
                    title = "Riset V3 & V2 Ortogonal (H1 Shadow)",
                    badge = if (v3.isEmpty() && v2.isEmpty()) "WARMUP" else "$activeCount AKTIF",
                    badgeColor = if (activeCount > 0) EmeraldBuy else IceCyan
                )
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = snapshot.researchConsensusLabel,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (activeCount > 0) EmeraldBuy else InkSecondary,
                    fontWeight = FontWeight.SemiBold
                )
                if (v3.isNotEmpty() || v2.isNotEmpty()) {
                    Spacer(modifier = Modifier.height(8.dp))
                    Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                        v3.forEach { sig ->
                            val c = when {
                                sig.isActionable && sig.direction == ApexDirection.BUY -> EmeraldBuy
                                sig.isActionable && sig.direction == ApexDirection.SELL -> CrimsonSell
                                else -> InkTertiary
                            }
                            val bg = when {
                                sig.isActionable && sig.direction == ApexDirection.BUY -> EmeraldDim
                                sig.isActionable && sig.direction == ApexDirection.SELL -> CrimsonDim
                                else -> ElevatedGraphite
                            }
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(ElevatedGraphite)
                                    .padding(horizontal = 10.dp, vertical = 6.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text("${sig.engineName} · V3", style = MaterialTheme.typography.labelMedium, color = InkPrimary, fontWeight = FontWeight.Bold)
                                    Text(sig.readout, style = MaterialTheme.typography.labelSmall, color = InkSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                                StatusPill(text = if (sig.isActionable) sig.direction.label else "WAIT", color = c, bgColor = bg)
                            }
                        }
                        if (v2.isNotEmpty()) {
                            val v2Buy = v2.count { it.isActionable && it.direction == ApexDirection.BUY }
                            val v2Sell = v2.count { it.isActionable && it.direction == ApexDirection.SELL }
                            val v2Summary = buildString {
                                append("V2 Ortogonal: ")
                                append(if (v2Buy == 0 && v2Sell == 0) "7/7 netral" else "${v2Buy} BUY · ${v2Sell} SELL")
                                val activeNames = v2.filter { it.isActionable }.joinToString(", ") { "${it.engineName.substringBefore(" ")}:${it.direction.label.first()}" }
                                if (activeNames.isNotEmpty()) append(" ($activeNames)")
                            }
                            Text(
                                text = v2Summary,
                                style = MaterialTheme.typography.labelSmall.copy(fontFamily = MonoFont),
                                color = IceCyan
                            )
                        }
                    }
                }
            }
        }

        // 0. XAUUSD Investment Committee (4 Desk Seats + Grounding Stamp)
        item {
            val committee = XauCommittee.evaluate(snapshot)
            val overallColor = when (committee.overallVote) {
                DeskVote.BUY -> EmeraldBuy
                DeskVote.SELL -> CrimsonSell
                DeskVote.VETO, DeskVote.CONFLICT -> AmberGate
                DeskVote.CLEAR -> EmeraldBuy
                DeskVote.NEUTRAL -> InkSecondary
            }
            TerminalCard(
                borderColor = overallColor.copy(alpha = 0.4f),
                modifier = Modifier.testTag("xau_committee_card")
            ) {
                SectionHeader(
                    title = "Komite Desk XAUUSD (4 Kursi)",
                    badge = committee.overallVote.label,
                    badgeColor = overallColor
                )
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = committee.headline,
                    style = MaterialTheme.typography.bodySmall,
                    color = overallColor,
                    fontWeight = FontWeight.Bold
                )
                Spacer(modifier = Modifier.height(8.dp))
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    committee.seats.forEach { seat ->
                        val seatColor = when (seat.vote) {
                            DeskVote.BUY, DeskVote.CLEAR -> EmeraldBuy
                            DeskVote.SELL -> CrimsonSell
                            DeskVote.VETO, DeskVote.CONFLICT -> AmberGate
                            DeskVote.NEUTRAL -> InkTertiary
                        }
                        val seatBg = when (seat.vote) {
                            DeskVote.BUY, DeskVote.CLEAR -> EmeraldDim
                            DeskVote.SELL -> CrimsonDim
                            DeskVote.VETO, DeskVote.CONFLICT -> AmberDim
                            DeskVote.NEUTRAL -> ElevatedGraphite
                        }
                        Surface(
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(8.dp),
                            color = ElevatedGraphite,
                            border = BorderStroke(1.dp, HairlineBorder)
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 10.dp, vertical = 7.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = seat.title,
                                        style = MaterialTheme.typography.labelMedium,
                                        color = InkPrimary,
                                        fontWeight = FontWeight.Bold,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Text(
                                        text = "${seat.enginesLabel} — ${seat.rationale}",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = InkSecondary,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                Spacer(modifier = Modifier.width(8.dp))
                                StatusPill(
                                    text = seat.vote.label,
                                    color = seatColor,
                                    bgColor = seatBg
                                )
                            }
                        }
                    }
                }
                Spacer(modifier = Modifier.height(8.dp))
                Text(
                    text = committee.evidenceStamp,
                    style = MaterialTheme.typography.labelSmall.copy(fontFamily = MonoFont),
                    color = IceCyan
                )
            }
        }

        // 1. Adaptive Stress Index (Unclamped S_raw + tanh S_norm)
        item {
            TerminalCard {
                SectionHeader(
                    title = "Indeks Stres Adaptif (Bab 3.2)",
                    badge = "${stress.tier.riskCapPct}% CAP",
                    badgeColor = tierColor
                )
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = stress.tier.label,
                    style = MaterialTheme.typography.titleSmall,
                    color = tierColor,
                    fontWeight = FontWeight.Bold
                )
                Spacer(modifier = Modifier.height(8.dp))

                LinearProgressIndicator(
                    progress = { stress.sNorm.toFloat().coerceIn(0f, 1f) },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(10.dp)
                        .clip(RoundedCornerShape(6.dp)),
                    color = tierColor,
                    trackColor = ElevatedGraphite
                )
                Spacer(modifier = Modifier.height(6.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text("S_norm = tanh(S_raw/P90): ${String.format(Locale.US, "%.3f", stress.sNorm)}", style = MaterialTheme.typography.labelSmall.copy(fontFamily = MonoFont), color = InkSecondary)
                    Text("Unclamped S_raw: ${String.format(Locale.US, "%.2f", stress.sRaw)}", style = MaterialTheme.typography.labelSmall.copy(fontFamily = MonoFont), color = InkPrimary)
                }

                Spacer(modifier = Modifier.height(10.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    MetricCell("P50", String.format(Locale.US, "%.2f", stress.p50), Modifier.weight(1f), EmeraldBuy)
                    MetricCell("P80", String.format(Locale.US, "%.2f", stress.p80), Modifier.weight(1f), IceCyan)
                    MetricCell("P90 (k)", String.format(Locale.US, "%.2f", stress.p90), Modifier.weight(1f), BullionGold)
                    MetricCell("P95", String.format(Locale.US, "%.2f", stress.p95), Modifier.weight(1f), CrimsonSell)
                }
                Spacer(modifier = Modifier.height(8.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    MetricCell("z_drift", String.format(Locale.US, "%+.2f", stress.zDrift), Modifier.weight(1f), InkPrimary, "unit ATR_M15")
                    MetricCell("V_ratio", String.format(Locale.US, "%.2f×", stress.vRatio), Modifier.weight(1f), IceCyan, "vs median jam")
                    MetricCell("StressImpulse", String.format(Locale.US, "%.2f", stress.stressImpulse), Modifier.weight(1f), BullionGold, "α = 0.85")
                }
            }
        }

        // 2. 2x2 Regime Switcher Matrix with 3-bar hysteresis
        item {
            TerminalCard {
                SectionHeader(
                    title = "Matriks Rezim 2×2 (Bab 3.4)",
                    badge = "HISTERESIS ${snapshot.regimeStreak}/${ZfCoreEngine.HYSTERESIS_BARS_REQUIRED}",
                    badgeColor = BullionGold
                )
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = String.format(
                        Locale.US,
                        "ADX_14 = %.1f  ·  ER_14 = %.2f  ·  Aktif: %s",
                        snapshot.indicators.adx14, snapshot.indicators.er14, snapshot.regime.label
                    ),
                    style = MaterialTheme.typography.labelSmall.copy(fontFamily = MonoFont),
                    color = InkSecondary
                )
                Spacer(modifier = Modifier.height(10.dp))

                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                    RegimeMatrixCell(
                        title = "CHOPPY",
                        cond = "ADX≥25 · ER≤0.25",
                        sub = "Sweep A+ (25%)",
                        isActive = snapshot.regime == MarketRegime.CHOPPY,
                        color = regimeColor(MarketRegime.CHOPPY),
                        modifier = Modifier.weight(1f)
                    )
                    RegimeMatrixCell(
                        title = "TRENDING",
                        cond = "ADX≥25 · ER≥0.35",
                        sub = "Playbook A & D",
                        isActive = snapshot.regime == MarketRegime.TRENDING,
                        color = regimeColor(MarketRegime.TRENDING),
                        modifier = Modifier.weight(1f)
                    )
                }
                Spacer(modifier = Modifier.height(6.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                    RegimeMatrixCell(
                        title = "RANGING",
                        cond = "ADX<20 · ER≤0.25",
                        sub = "Playbook B & C",
                        isActive = snapshot.regime == MarketRegime.RANGING,
                        color = regimeColor(MarketRegime.RANGING),
                        modifier = Modifier.weight(1f)
                    )
                    RegimeMatrixCell(
                        title = "EARLY EXP.",
                        cond = "ADX<25 · ER≥0.35",
                        sub = "Playbook D (50%)",
                        isActive = snapshot.regime == MarketRegime.EARLY_EXPANSION,
                        color = regimeColor(MarketRegime.EARLY_EXPANSION),
                        modifier = Modifier.weight(1f)
                    )
                }
                Spacer(modifier = Modifier.height(6.dp))
                RegimeMatrixCell(
                    title = "ZONA TRANSISI",
                    cond = "0.25 < ER < 0.35 atau 20 ≤ ADX < 25",
                    sub = "Seleksi ketat A+ (pengali risiko ×0.50)",
                    isActive = snapshot.regime == MarketRegime.TRANSITION,
                    color = regimeColor(MarketRegime.TRANSITION),
                    modifier = Modifier.fillMaxWidth()
                )
            }
        }

        // 3. Corrected Calculus Momentum Exhaustion (Bab 3.5)
        item {
            val mom = snapshot.momentum
            TerminalCard {
                SectionHeader(
                    title = "Deselerasi Momentum (Bab 3.5)",
                    badge = if (mom.isDecelerating) "DESELERASI" else "NORMAL",
                    badgeColor = if (mom.isDecelerating) AmberGate else InkSecondary
                )
                Spacer(modifier = Modifier.height(8.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    MetricCell("v_t (kecepatan)", String.format(Locale.US, "%+.3f", mom.velocity), Modifier.weight(1f), if (mom.velocity >= 0) EmeraldBuy else CrimsonSell)
                    MetricCell("a_t (percepatan)", String.format(Locale.US, "%+.3f", mom.acceleration), Modifier.weight(1f), IceCyan)
                    MetricCell("RSI(14)", String.format(Locale.US, "%.1f", snapshot.indicators.rsi14), Modifier.weight(1f), BullionGold)
                }
                Spacer(modifier = Modifier.height(8.dp))
                Text(
                    text = "Koreksi ZF-V3: d²P/dt² = 0 adalah titik belok (kecepatan maksimum), bukan sinyal balik pasti. Entry tetap wajib menunggu BOS/CHoCH body candle.",
                    style = MaterialTheme.typography.labelSmall,
                    color = InkTertiary
                )
            }
        }

        // 3b. Independent Companion Engine (APEX-Q V1)
        item {
            val apex = snapshot.apexSignal
            TerminalCard(
                borderColor = when (apex?.direction) {
                    com.example.core.ApexDirection.BUY -> EmeraldBuy.copy(alpha = 0.55f)
                    com.example.core.ApexDirection.SELL -> CrimsonSell.copy(alpha = 0.55f)
                    else -> HairlineBorder
                }
            ) {
                SectionHeader(
                    title = "Pendamping APEX-Q V1 (Independen)",
                    badge = apex?.let { "${it.direction.label} ${it.convictionPct}%" } ?: "MEMUAT",
                    badgeColor = when (apex?.direction) {
                        com.example.core.ApexDirection.BUY -> EmeraldBuy
                        com.example.core.ApexDirection.SELL -> CrimsonSell
                        else -> IceCyan
                    }
                )
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = "Murni terpisah dari ZF-Core V3: tanpa VWAP z_drift, tanpa S_raw, tanpa ADX/ER. Membaca OHLCV mentah secara mandiri.",
                    style = MaterialTheme.typography.labelSmall,
                    color = InkTertiary
                )
                if (apex != null) {
                    Spacer(modifier = Modifier.height(10.dp))
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        apex.factors.forEach { f ->
                            val fc = when {
                                f.vote > 0 -> EmeraldBuy
                                f.vote < 0 -> CrimsonSell
                                else -> InkSecondary
                            }
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(fc.copy(alpha = 0.12f))
                                    .padding(horizontal = 10.dp, vertical = 7.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(f.name, style = MaterialTheme.typography.bodySmall, color = InkPrimary, fontWeight = FontWeight.Medium)
                                    Text(f.readout, style = MaterialTheme.typography.labelSmall.copy(fontFamily = MonoFont), color = InkSecondary)
                                }
                                StatusPill(
                                    text = when {
                                        f.vote > 0 -> "BULL"
                                        f.vote < 0 -> "BEAR"
                                        else -> "NETRAL"
                                    },
                                    color = fc,
                                    bgColor = fc.copy(alpha = 0.18f)
                                )
                            }
                        }
                    }
                    Spacer(modifier = Modifier.height(8.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                        MetricCell("ENTRY", String.format(Locale.US, "%.2f", apex.entryPrice), Modifier.weight(1f), InkPrimary)
                        MetricCell("SL (ST/ATR)", String.format(Locale.US, "%.2f", apex.stopLoss), Modifier.weight(1f), CrimsonSell)
                        MetricCell("TP1 (1.8R)", String.format(Locale.US, "%.2f", apex.tp1Price), Modifier.weight(1f), EmeraldBuy)
                    }
                }
            }
        }

        // 3c. Third Independent Companion Engine (STRAT-X V1)
        item {
            val strat = snapshot.stratSignal
            TerminalCard(
                borderColor = when (strat?.direction) {
                    com.example.core.ApexDirection.BUY -> EmeraldBuy.copy(alpha = 0.55f)
                    com.example.core.ApexDirection.SELL -> CrimsonSell.copy(alpha = 0.55f)
                    else -> HairlineBorder
                }
            ) {
                SectionHeader(
                    title = "Pendamping STRAT-X V1 (Struktur)",
                    badge = strat?.let { "${it.direction.label} ${it.convictionPct}%" } ?: "MEMUAT",
                    badgeColor = when (strat?.direction) {
                        com.example.core.ApexDirection.BUY -> EmeraldBuy
                        com.example.core.ApexDirection.SELL -> CrimsonSell
                        else -> BullionGold
                    }
                )
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = "Murni terpisah dari ZF-Core V3 & APEX-Q V1: tanpa VWAP/S_raw/ADX/ER maupun Supertrend/HMA/LinReg/Donchian/CLV.",
                    style = MaterialTheme.typography.labelSmall,
                    color = InkTertiary
                )
                if (strat != null) {
                    Spacer(modifier = Modifier.height(10.dp))
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        strat.factors.forEach { f ->
                            val fc = when {
                                f.vote > 0 -> EmeraldBuy
                                f.vote < 0 -> CrimsonSell
                                else -> InkSecondary
                            }
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(fc.copy(alpha = 0.12f))
                                    .padding(horizontal = 10.dp, vertical = 7.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(f.name, style = MaterialTheme.typography.bodySmall, color = InkPrimary, fontWeight = FontWeight.Medium)
                                    Text(f.readout, style = MaterialTheme.typography.labelSmall.copy(fontFamily = MonoFont), color = InkSecondary)
                                }
                                StatusPill(
                                    text = when {
                                        f.vote > 0 -> "BULL"
                                        f.vote < 0 -> "BEAR"
                                        else -> "NETRAL"
                                    },
                                    color = fc,
                                    bgColor = fc.copy(alpha = 0.18f)
                                )
                            }
                        }
                    }
                    Spacer(modifier = Modifier.height(8.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                        MetricCell("ENTRY", String.format(Locale.US, "%.2f", strat.entryPrice), Modifier.weight(1f), InkPrimary)
                        MetricCell("SL (1.6 ATR)", String.format(Locale.US, "%.2f", strat.stopLoss), Modifier.weight(1f), CrimsonSell)
                        MetricCell("TP1 (1.75R)", String.format(Locale.US, "%.2f", strat.tp1Price), Modifier.weight(1f), EmeraldBuy)
                    }
                }
            }
        }

        // 3d. Fourth Independent Companion Engine (PULSE-V V1)
        item {
            val pulse = snapshot.pulseSignal
            TerminalCard(
                borderColor = when (pulse?.direction) {
                    com.example.core.ApexDirection.BUY -> EmeraldBuy.copy(alpha = 0.55f)
                    com.example.core.ApexDirection.SELL -> CrimsonSell.copy(alpha = 0.55f)
                    else -> HairlineBorder
                }
            ) {
                SectionHeader(
                    title = "Pendamping PULSE-V V1 (Vol/FVG)",
                    badge = pulse?.let { "${it.direction.label} ${it.convictionPct}%" } ?: "MEMUAT",
                    badgeColor = when (pulse?.direction) {
                        com.example.core.ApexDirection.BUY -> EmeraldBuy
                        com.example.core.ApexDirection.SELL -> CrimsonSell
                        else -> IceCyan
                    }
                )
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = "Murni terpisah dari 3 mesin lain: fokus kompresi TTM Squeeze, imbalance FVG institusional, ROC(10), impuls body 3-bar, & ekspansi ATR H1.",
                    style = MaterialTheme.typography.labelSmall,
                    color = InkTertiary
                )
                if (pulse != null) {
                    Spacer(modifier = Modifier.height(10.dp))
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        pulse.factors.forEach { f ->
                            val fc = when {
                                f.vote > 0 -> EmeraldBuy
                                f.vote < 0 -> CrimsonSell
                                else -> InkSecondary
                            }
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(fc.copy(alpha = 0.12f))
                                    .padding(horizontal = 10.dp, vertical = 7.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(f.name, style = MaterialTheme.typography.bodySmall, color = InkPrimary, fontWeight = FontWeight.Medium)
                                    Text(f.readout, style = MaterialTheme.typography.labelSmall.copy(fontFamily = MonoFont), color = InkSecondary)
                                }
                                StatusPill(
                                    text = when {
                                        f.vote > 0 -> "BULL"
                                        f.vote < 0 -> "BEAR"
                                        else -> "NETRAL"
                                    },
                                    color = fc,
                                    bgColor = fc.copy(alpha = 0.18f)
                                )
                            }
                        }
                    }
                    Spacer(modifier = Modifier.height(8.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                        MetricCell("ENTRY", String.format(Locale.US, "%.2f", pulse.entryPrice), Modifier.weight(1f), InkPrimary)
                        MetricCell("SL (1.45 ATR)", String.format(Locale.US, "%.2f", pulse.stopLoss), Modifier.weight(1f), CrimsonSell)
                        MetricCell("TP1 (1.70R)", String.format(Locale.US, "%.2f", pulse.tp1Price), Modifier.weight(1f), EmeraldBuy)
                    }
                }
            }
        }

        // 3e. Fifth Truly Orthogonal Engine (MACRO-X V1)
        item {
            val macro = snapshot.macroSignal
            TerminalCard(
                borderColor = when (macro?.direction) {
                    com.example.core.ApexDirection.BUY -> EmeraldBuy.copy(alpha = 0.55f)
                    com.example.core.ApexDirection.SELL -> CrimsonSell.copy(alpha = 0.55f)
                    else -> HairlineBorder
                }
            ) {
                SectionHeader(
                    title = "Pendamping MACRO-X V1 (Makro)",
                    badge = macro?.let { "${it.direction.label} ${it.convictionPct}%" } ?: "MEMUAT",
                    badgeColor = when (macro?.direction) {
                        com.example.core.ApexDirection.BUY -> EmeraldBuy
                        com.example.core.ApexDirection.SELL -> CrimsonSell
                        else -> BullionGold
                    }
                )
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = "SUMBER DATA BERBEDA TOTAL (nol candle emas): murni membaca DXY, imbal hasil US10Y, Silver (SI=F), divergensi SMT, & kualitas spread live.",
                    style = MaterialTheme.typography.labelSmall,
                    color = InkTertiary
                )
                if (macro != null) {
                    Spacer(modifier = Modifier.height(10.dp))
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        macro.factors.forEach { f ->
                            val isLiq = f.id == "liq"
                            val fc = when {
                                isLiq -> if (macro.isLiquidityHealthy) EmeraldBuy else AmberGate
                                f.vote > 0 -> EmeraldBuy
                                f.vote < 0 -> CrimsonSell
                                else -> InkSecondary
                            }
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(fc.copy(alpha = 0.12f))
                                    .padding(horizontal = 10.dp, vertical = 7.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(f.name, style = MaterialTheme.typography.bodySmall, color = InkPrimary, fontWeight = FontWeight.Medium)
                                    Text(f.readout, style = MaterialTheme.typography.labelSmall.copy(fontFamily = MonoFont), color = InkSecondary)
                                }
                                StatusPill(
                                    text = when {
                                        isLiq -> if (macro.isLiquidityHealthy) "AMAN" else "LEBAR"
                                        f.vote > 0 -> "BULL"
                                        f.vote < 0 -> "BEAR"
                                        else -> "NETRAL"
                                    },
                                    color = fc,
                                    bgColor = fc.copy(alpha = 0.18f)
                                )
                            }
                        }
                    }
                }
            }
        }

        // 3f. Sixth Independent Engine (SPECTRA-Z V1 — Tri-Timeframe Auction & Gaussian)
        item {
            val spectra = snapshot.spectraSignal
            TerminalCard(
                borderColor = when (spectra?.direction) {
                    com.example.core.ApexDirection.BUY -> EmeraldBuy.copy(alpha = 0.55f)
                    com.example.core.ApexDirection.SELL -> CrimsonSell.copy(alpha = 0.55f)
                    else -> HairlineBorder
                }
            ) {
                SectionHeader(
                    title = "Pendamping SPECTRA-Z V1 (M5/Lelang)",
                    badge = spectra?.let { "${it.direction.label} ${it.convictionPct}%" } ?: "MEMUAT",
                    badgeColor = when (spectra?.direction) {
                        com.example.core.ApexDirection.BUY -> EmeraldBuy
                        com.example.core.ApexDirection.SELL -> CrimsonSell
                        else -> IceCyan
                    }
                )
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = "Mesin ortogonal ke-6: memadukan Aroon(25), CCI(20), Ehlers Fisher Gaussian(10), Ekilibrium Harian (PDH/PDL), & konfirmasi mikro M5.",
                    style = MaterialTheme.typography.labelSmall,
                    color = InkTertiary
                )
                if (spectra != null) {
                    Spacer(modifier = Modifier.height(10.dp))
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        spectra.factors.forEach { f ->
                            val fc = when {
                                f.vote > 0 -> EmeraldBuy
                                f.vote < 0 -> CrimsonSell
                                else -> InkSecondary
                            }
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(fc.copy(alpha = 0.12f))
                                    .padding(horizontal = 10.dp, vertical = 7.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(f.name, style = MaterialTheme.typography.bodySmall, color = InkPrimary, fontWeight = FontWeight.Medium)
                                    Text(f.readout, style = MaterialTheme.typography.labelSmall.copy(fontFamily = MonoFont), color = InkSecondary)
                                }
                                StatusPill(
                                    text = when {
                                        f.vote > 0 -> "BULL"
                                        f.vote < 0 -> "BEAR"
                                        else -> "NETRAL"
                                    },
                                    color = fc,
                                    bgColor = fc.copy(alpha = 0.18f)
                                )
                            }
                        }
                    }
                    Spacer(modifier = Modifier.height(8.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                        MetricCell("ENTRY", String.format(Locale.US, "%.2f", spectra.entryPrice), Modifier.weight(1f), InkPrimary)
                        MetricCell("SL (1.5 ATR)", String.format(Locale.US, "%.2f", spectra.stopLoss), Modifier.weight(1f), CrimsonSell)
                        MetricCell("TP1 (1.75R)", String.format(Locale.US, "%.2f", spectra.tp1Price), Modifier.weight(1f), EmeraldBuy)
                    }
                }
            }
        }

        // 3g. Seventh Independent Engine (VORTEX-M V1 — Microstructure & Statistical Regime)
        item {
            val vortex = snapshot.vortexSignal
            TerminalCard(
                borderColor = when (vortex?.direction) {
                    com.example.core.ApexDirection.BUY -> EmeraldBuy.copy(alpha = 0.55f)
                    com.example.core.ApexDirection.SELL -> CrimsonSell.copy(alpha = 0.55f)
                    else -> HairlineBorder
                }
            ) {
                SectionHeader(
                    title = "Pendamping VORTEX-M V1 (Mikro/SAR)",
                    badge = vortex?.let { "${it.direction.label} ${it.convictionPct}%" } ?: "MEMUAT",
                    badgeColor = when (vortex?.direction) {
                        com.example.core.ApexDirection.BUY -> EmeraldBuy
                        com.example.core.ApexDirection.SELL -> CrimsonSell
                        else -> IceCyan
                    }
                )
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = "Mesin ortogonal ke-7 ultra-ringan O(N): Variance Ratio VR(4), Parabolic SAR, Money Flow Index(14), Order Block Rejection, & migrasi POC Volume Profile.",
                    style = MaterialTheme.typography.labelSmall,
                    color = InkTertiary
                )
                if (vortex != null) {
                    Spacer(modifier = Modifier.height(10.dp))
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        vortex.factors.forEach { f ->
                            val fc = when {
                                f.vote > 0 -> EmeraldBuy
                                f.vote < 0 -> CrimsonSell
                                else -> InkSecondary
                            }
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(fc.copy(alpha = 0.12f))
                                    .padding(horizontal = 10.dp, vertical = 7.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(f.name, style = MaterialTheme.typography.bodySmall, color = InkPrimary, fontWeight = FontWeight.Medium)
                                    Text(f.readout, style = MaterialTheme.typography.labelSmall.copy(fontFamily = MonoFont), color = InkSecondary)
                                }
                                StatusPill(
                                    text = when {
                                        f.vote > 0 -> "BULL"
                                        f.vote < 0 -> "BEAR"
                                        else -> "NETRAL"
                                    },
                                    color = fc,
                                    bgColor = fc.copy(alpha = 0.18f)
                                )
                            }
                        }
                    }
                    Spacer(modifier = Modifier.height(8.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                        MetricCell("ENTRY", String.format(Locale.US, "%.2f", vortex.entryPrice), Modifier.weight(1f), InkPrimary)
                        MetricCell("SL (SAR/ATR)", String.format(Locale.US, "%.2f", vortex.stopLoss), Modifier.weight(1f), CrimsonSell)
                        MetricCell("TP1 (NET ${String.format(Locale.US, "%.1f", vortex.netRr)}R)", String.format(Locale.US, "%.2f", vortex.tp1Price), Modifier.weight(1f), EmeraldBuy)
                    }
                }
            }
        }

        // 3h. Eighth Independent Engine (CHRONO-F V1 — Session / LBMA Fix / Asian Sweep)
        item {
            val chrono = snapshot.chronoSignal
            TerminalCard(
                borderColor = when {
                    chrono?.isPrimeWindow == true && chrono.direction == com.example.core.ApexDirection.BUY -> EmeraldBuy.copy(alpha = 0.55f)
                    chrono?.isPrimeWindow == true && chrono.direction == com.example.core.ApexDirection.SELL -> CrimsonSell.copy(alpha = 0.55f)
                    else -> HairlineBorder
                }
            ) {
                SectionHeader(
                    title = "Pendamping CHRONO-F V1 (Sesi/Fix)",
                    badge = chrono?.let {
                        if (!it.isPrimeWindow) "SIAGA · ${it.windowLabel}"
                        else "${it.direction.label} ${it.convictionPct}%"
                    } ?: "MEMUAT",
                    badgeColor = when {
                        chrono == null || !chrono.isPrimeWindow -> InkSecondary
                        chrono.direction == com.example.core.ApexDirection.BUY -> EmeraldBuy
                        chrono.direction == com.example.core.ApexDirection.SELL -> CrimsonSell
                        else -> BullionGold
                    }
                )
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = "Mesin ortogonal ke-8 (O(N), 0 HTTP ekstra): Sweep & Reclaim Range Asia, arus LBMA AM/PM Fix, Opening Range Breakout (ORB), drift vs tengah Asia, & guard jam likuiditas DST-aware.",
                    style = MaterialTheme.typography.labelSmall,
                    color = InkTertiary
                )
                if (chrono != null) {
                    Spacer(modifier = Modifier.height(10.dp))
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        chrono.factors.forEach { f ->
                            val fc = when {
                                f.vote > 0 -> EmeraldBuy
                                f.vote < 0 -> CrimsonSell
                                else -> InkSecondary
                            }
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(fc.copy(alpha = 0.12f))
                                    .padding(horizontal = 10.dp, vertical = 7.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(f.name, style = MaterialTheme.typography.bodySmall, color = InkPrimary, fontWeight = FontWeight.Medium)
                                    Text(f.readout, style = MaterialTheme.typography.labelSmall.copy(fontFamily = MonoFont), color = InkSecondary)
                                }
                                StatusPill(
                                    text = when {
                                        f.vote > 0 -> "BULL"
                                        f.vote < 0 -> "BEAR"
                                        else -> "NETRAL"
                                    },
                                    color = fc,
                                    bgColor = fc.copy(alpha = 0.18f)
                                )
                            }
                        }
                    }
                    Spacer(modifier = Modifier.height(8.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                        MetricCell("ENTRY", String.format(Locale.US, "%.2f", chrono.entryPrice), Modifier.weight(1f), InkPrimary)
                        MetricCell("SL (1.45 ATR)", String.format(Locale.US, "%.2f", chrono.stopLoss), Modifier.weight(1f), CrimsonSell)
                        MetricCell("TP1 (NET ${String.format(Locale.US, "%.1f", chrono.netRr)}R)", String.format(Locale.US, "%.2f", chrono.tp1Price), Modifier.weight(1f), EmeraldBuy)
                    }
                }
            }
        }

        // 3i. Ninth Independent Engine (RELVAL-G V1 — Cross-Asset Relative Value)
        item {
            val relVal = snapshot.relValSignal
            TerminalCard(
                borderColor = when {
                    relVal != null && relVal.onlineInputs >= 2 && relVal.direction == com.example.core.ApexDirection.BUY -> EmeraldBuy.copy(alpha = 0.55f)
                    relVal != null && relVal.onlineInputs >= 2 && relVal.direction == com.example.core.ApexDirection.SELL -> CrimsonSell.copy(alpha = 0.55f)
                    else -> HairlineBorder
                }
            ) {
                SectionHeader(
                    title = "Pendamping RELVAL-G V1 (RelVal)",
                    badge = relVal?.let {
                        if (it.onlineInputs < 2) "OFFLINE (${it.onlineInputs}/4)"
                        else "${it.direction.label} ${it.convictionPct}%"
                    } ?: "MEMUAT",
                    badgeColor = when {
                        relVal == null || relVal.onlineInputs < 2 -> InkSecondary
                        relVal.direction == com.example.core.ApexDirection.BUY -> EmeraldBuy
                        relVal.direction == com.example.core.ApexDirection.SELL -> CrimsonSell
                        else -> IceCyan
                    }
                )
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = "Mesin ortogonal ke-9 (0 HTTP ekstra, jujur offline jika <2 feed): spread GSR (XAG vs XAU), alpha residual beta DXY sinkron M15, elastisitas yield US10Y/safe-haven, basis Spot vs GC=F, & guard dispersi.",
                    style = MaterialTheme.typography.labelSmall,
                    color = InkTertiary
                )
                if (relVal != null) {
                    Spacer(modifier = Modifier.height(10.dp))
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        relVal.factors.forEach { f ->
                            val fc = when {
                                f.vote > 0 -> EmeraldBuy
                                f.vote < 0 -> CrimsonSell
                                else -> InkSecondary
                            }
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(fc.copy(alpha = 0.12f))
                                    .padding(horizontal = 10.dp, vertical = 7.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(f.name, style = MaterialTheme.typography.bodySmall, color = InkPrimary, fontWeight = FontWeight.Medium)
                                    Text(f.readout, style = MaterialTheme.typography.labelSmall.copy(fontFamily = MonoFont), color = InkSecondary)
                                }
                                StatusPill(
                                    text = when {
                                        f.vote > 0 -> "BULL"
                                        f.vote < 0 -> "BEAR"
                                        else -> "NETRAL"
                                    },
                                    color = fc,
                                    bgColor = fc.copy(alpha = 0.18f)
                                )
                            }
                        }
                    }
                    if (relVal.onlineInputs >= 2 && relVal.entryPrice > 0.0) {
                        Spacer(modifier = Modifier.height(8.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                            MetricCell("ENTRY", String.format(Locale.US, "%.2f", relVal.entryPrice), Modifier.weight(1f), InkPrimary)
                            MetricCell("SL (1.6 ATR)", String.format(Locale.US, "%.2f", relVal.stopLoss), Modifier.weight(1f), CrimsonSell)
                            MetricCell("TP1 (NET ${String.format(Locale.US, "%.1f", relVal.netRr)}R)", String.format(Locale.US, "%.2f", relVal.tp1Price), Modifier.weight(1f), EmeraldBuy)
                        }
                    }
                }
            }
        }

        // 3j. Tenth Independent Engine (ENTROPY-K V1 — Quantitative Physics & Information Theory)
        item {
            val ent = snapshot.entropySignal
            TerminalCard(
                borderColor = when {
                    ent != null && ent.isActionable && ent.direction == com.example.core.ApexDirection.BUY -> EmeraldBuy.copy(alpha = 0.55f)
                    ent != null && ent.isActionable && ent.direction == com.example.core.ApexDirection.SELL -> CrimsonSell.copy(alpha = 0.55f)
                    else -> HairlineBorder
                }
            ) {
                SectionHeader(
                    title = "Pendamping ENTROPY-K V1 (Entropi/Kalman)",
                    badge = ent?.let {
                        when {
                            it.regimeMode == "STANDBY" -> "STANDBY"
                            it.isActionable -> "${it.direction.label} ${it.convictionPct}%"
                            else -> "NETRAL · ${it.regimeMode}"
                        }
                    } ?: "MEMUAT",
                    badgeColor = when {
                        ent == null || ent.regimeMode == "STANDBY" -> InkSecondary
                        ent.isActionable && ent.direction == com.example.core.ApexDirection.BUY -> EmeraldBuy
                        ent.isActionable && ent.direction == com.example.core.ApexDirection.SELL -> CrimsonSell
                        else -> IceCyan
                    }
                )
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = "Mesin ortogonal ke-10 (0 HTTP ekstra, bar M15 tertutup): 2-state Kalman Filter, detektor change-point Page-Hinkley, Shannon Permutation Entropy (m=3), Hurst R/S (48 bar), serta rasio variansi Garman-Klass & skewness ekor.",
                    style = MaterialTheme.typography.labelSmall,
                    color = InkTertiary
                )
                if (ent != null) {
                    Spacer(modifier = Modifier.height(10.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                        MetricCell(
                            label = "HURST (R/S)",
                            value = String.format(Locale.US, "%.2f", ent.hurstExponent),
                            valueColor = when {
                                ent.hurstExponent > 0.56 -> EmeraldBuy
                                ent.hurstExponent < 0.44 -> AmberGate
                                else -> InkSecondary
                            },
                            subtext = ent.regimeMode,
                            modifier = Modifier.weight(1f)
                        )
                        MetricCell(
                            label = "ENTROPY (m=3)",
                            value = String.format(Locale.US, "%.2f", ent.permEntropy),
                            valueColor = when {
                                ent.permEntropy > 0.88 -> CrimsonSell
                                ent.permEntropy < 0.72 -> EmeraldBuy
                                else -> InkPrimary
                            },
                            subtext = if (ent.permEntropy > 0.88) "Acak (Blok)" else if (ent.permEntropy < 0.72) "Teratur" else "Sedang",
                            modifier = Modifier.weight(1f)
                        )
                        MetricCell(
                            label = "CHANGE-POINT",
                            value = ent.changePointLabel,
                            valueColor = when {
                                ent.phUp && !ent.phDown -> EmeraldBuy
                                ent.phDown && !ent.phUp -> CrimsonSell
                                ent.phUp && ent.phDown -> AmberGate
                                else -> InkSecondary
                            },
                            subtext = "Page-Hinkley",
                            modifier = Modifier.weight(1f)
                        )
                    }
                    Spacer(modifier = Modifier.height(6.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                        MetricCell(
                            label = "KALMAN v (bps)",
                            value = String.format(Locale.US, "%+.2f", ent.kalmanVelocityBps),
                            valueColor = if (ent.kalmanVelocityBps > 0.15) EmeraldBuy else if (ent.kalmanVelocityBps < -0.15) CrimsonSell else InkSecondary,
                            subtext = String.format(Locale.US, "InnovZ %+.2f", ent.innovationZ),
                            modifier = Modifier.weight(1f)
                        )
                        MetricCell(
                            label = "GK VR & SKEW",
                            value = String.format(Locale.US, "%.2f×", ent.gkVarianceRatio),
                            valueColor = if (ent.gkVarianceRatio >= 0.65) IceCyan else AmberGate,
                            subtext = String.format(Locale.US, "Skew %+.2f", ent.tailSkewness),
                            modifier = Modifier.weight(1f)
                        )
                    }
                    if (ent.regimeMode != "STANDBY" && ent.entryPrice > 0.0) {
                        Spacer(modifier = Modifier.height(8.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                            MetricCell("ENTRY", String.format(Locale.US, "%.2f", ent.entryPrice), Modifier.weight(1f), InkPrimary)
                            MetricCell("SL (≥1.35 ATR)", String.format(Locale.US, "%.2f", ent.stopLoss), Modifier.weight(1f), CrimsonSell)
                            MetricCell("TP1 (NET ${String.format(Locale.US, "%.1f", ent.netRr)}R)", String.format(Locale.US, "%.2f", ent.tp1Price), Modifier.weight(1f), EmeraldBuy)
                        }
                    }
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = ent.summary,
                        style = MaterialTheme.typography.labelSmall,
                        color = InkSecondary
                    )
                }
            }
        }

        // 4. Execution Realism Gate Checklist (7 gates)
        item {
            TerminalCard {
                SectionHeader(
                    title = "Gerbang Execution Realism (7 Gate)",
                    badge = snapshot.gate.status,
                    badgeColor = if (snapshot.gate.passed) EmeraldBuy else AmberGate
                )
                Spacer(modifier = Modifier.height(10.dp))
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    snapshot.gate.items.forEach { item ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(8.dp))
                                .background(if (item.passed) EmeraldDim.copy(alpha = 0.35f) else CrimsonDim.copy(alpha = 0.45f))
                                .padding(horizontal = 10.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                imageVector = if (item.passed) Icons.Rounded.CheckCircle else Icons.Rounded.Cancel,
                                contentDescription = null,
                                tint = if (item.passed) EmeraldBuy else CrimsonSell,
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(item.title, style = MaterialTheme.typography.bodySmall, color = InkPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text("Ambang: ${item.thresholdText}", style = MaterialTheme.typography.labelSmall, color = InkTertiary)
                            }
                            Text(
                                text = item.valueText,
                                style = MaterialTheme.typography.labelSmall.copy(fontFamily = MonoFont),
                                color = if (item.passed) EmeraldBuy else CrimsonSell,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }
                }
            }
        }

        // 5. Feed Health & Failover Diagnostics + Vault Checksum
        item {
            TerminalCard {
                SectionHeader(
                    title = "Feed Gratis & Archival Vault",
                    badge = "${snapshot.vaultSessionsCount} SESI",
                    badgeColor = if (snapshot.vaultSessionsCount >= ZfCoreEngine.MIN_WARMUP_SESSIONS) EmeraldBuy else IceCyan
                )
                Spacer(modifier = Modifier.height(8.dp))
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(8.dp))
                        .background(ElevatedGraphite)
                        .padding(horizontal = 10.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(Icons.Rounded.VerifiedUser, contentDescription = null, tint = BullionGold, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = "SHA-256 Vault: ${snapshot.vaultChecksum}  ·  Target ≥ 120 sesi",
                        style = MaterialTheme.typography.labelSmall.copy(fontFamily = MonoFont),
                        color = InkPrimary
                    )
                }
                Spacer(modifier = Modifier.height(6.dp))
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
                        text = "Kalibrasi Basis OHLCV → Spot",
                        style = MaterialTheme.typography.labelSmall,
                        color = InkSecondary
                    )
                    val basisStr = when {
                        snapshot.basisAnomalySkipped -> String.format(Locale.US, "ANOMALI %+.2f (skip)", snapshot.basisRawOffsetUsd)
                        kotlin.math.abs(snapshot.basisOffsetUsd) > 0.01 -> String.format(Locale.US, "%+.2f USD", snapshot.basisOffsetUsd)
                        else -> "$0.00 (selaras)"
                    }
                    val basisColor = when {
                        snapshot.basisAnomalySkipped -> CrimsonSell
                        kotlin.math.abs(snapshot.basisOffsetUsd) > 0.05 -> BullionGold
                        else -> EmeraldBuy
                    }
                    Text(
                        text = basisStr,
                        style = MaterialTheme.typography.labelSmall.copy(fontFamily = MonoFont),
                        color = basisColor,
                        fontWeight = FontWeight.Bold
                    )
                }
                Spacer(modifier = Modifier.height(8.dp))
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    snapshot.feedHealthList.forEach { fh ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(8.dp))
                                .background(ElevatedGraphite)
                                .padding(horizontal = 10.dp, vertical = 7.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(fh.name, style = MaterialTheme.typography.bodySmall, color = InkPrimary, fontWeight = FontWeight.Medium)
                                Text(
                                    text = fh.lastError ?: fh.role,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (fh.lastError != null) CrimsonSell else InkTertiary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                if (fh.latencyMs > 0L) {
                                    Text(
                                        text = "${fh.latencyMs}ms",
                                        style = MaterialTheme.typography.labelSmall.copy(fontFamily = MonoFont),
                                        color = InkSecondary
                                    )
                                    Spacer(modifier = Modifier.width(6.dp))
                                }
                                StatusPill(
                                    text = when {
                                        fh.isActive -> "AKTIF"
                                        fh.isHealthy -> "SIAP"
                                        else -> "WAIT"
                                    },
                                    color = when {
                                        fh.isActive -> EmeraldBuy
                                        fh.isHealthy -> IceCyan
                                        else -> AmberGate
                                    },
                                    bgColor = when {
                                        fh.isActive -> EmeraldDim
                                        fh.isHealthy -> GoldContainer
                                        else -> AmberDim
                                    }
                                )
                            }
                        }
                    }
                }
            }
        }

        item { Spacer(modifier = Modifier.height(8.dp)) }
    }
}

@Composable
private fun RegimeMatrixCell(
    title: String,
    cond: String,
    sub: String,
    isActive: Boolean,
    color: androidx.compose.ui.graphics.Color,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(10.dp),
        color = if (isActive) color.copy(alpha = 0.16f) else ElevatedGraphite,
        border = BorderStroke(if (isActive) 1.5.dp else 1.dp, if (isActive) color else HairlineBorder)
    ) {
        Column(modifier = Modifier.padding(10.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.labelLarge,
                    color = if (isActive) color else InkPrimary,
                    fontWeight = FontWeight.Bold
                )
                if (isActive) {
                    Box(
                        modifier = Modifier
                            .size(8.dp)
                            .clip(RoundedCornerShape(4.dp))
                            .background(color)
                    )
                }
            }
            Spacer(modifier = Modifier.height(2.dp))
            Text(cond, style = MaterialTheme.typography.labelSmall.copy(fontFamily = MonoFont), color = InkTertiary, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(sub, style = MaterialTheme.typography.labelSmall, color = InkSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}