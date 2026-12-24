package com.example.data.ai

import androidx.compose.runtime.Immutable
import com.example.core.EngineSnapshot
import com.example.core.MarketSessionClock
import com.example.core.SignalRecapSummary
import com.example.core.SmtDivergenceState
import com.example.core.XauCommittee
import java.util.Locale

@Immutable
data class AiInsightResult(
    val title: String,
    val body: String,
    val isPlaceholder: Boolean,
    val notice: String,
    val groundingStamp: String = ""
)

/**
 * Local, deterministic discipline & risk evaluator decoupled from the 10 core quantitative engines.
 * Runs 100% offline without Firebase or external API keys.
 */
interface AiCompanionRepository {
    val isConnected: Boolean
    suspend fun reviewPerformance(recap: SignalRecapSummary): AiInsightResult
    suspend fun summarizeMacroRisk(snapshot: EngineSnapshot): AiInsightResult
}

/**
 * 100% offline implementation calculating real performance & macro-risk evaluations
 * directly from SignalRecapSummary and live EngineSnapshot data.
 */
class OfflineDisciplineEvaluator : AiCompanionRepository {
    override val isConnected: Boolean = true

    override suspend fun reviewPerformance(recap: SignalRecapSummary): AiInsightResult {
        if (recap.closedCount == 0) {
            return AiInsightResult(
                title = "Evaluasi Jurnal · ${recap.period.label}",
                body = "• Belum ada trade selesai pada periode ${recap.period.label}.\n" +
                    "• Tandai hasil WIN / BE / LOSS / TIME_STOP pada sinyal agar evaluasi Profit Factor, Playbook terbaik, dan kontrol lot streak loss dapat dihitung otomatis.\n" +
                    "• Aturan awal: mulai dengan risiko 0.5% per posisi dan geser SL ke BE saat menyentuh +1.0R.",
                isPlaceholder = false,
                notice = "Dihitung 100% offline dari data Room Vault lokal.",
                groundingStamp = "BUKTI JURNAL · ${recap.period.label} · 0 trade tertutup"
            )
        }

        val pfStatus = when {
            recap.profitFactor >= 1.50 ->
                String.format(Locale.US, "Profit Factor %.2f (SEHAT KUAT) — pertahankan disiplin eksekusi & BE +1.0R.", recap.profitFactor)
            recap.profitFactor >= 1.20 ->
                String.format(Locale.US, "Profit Factor %.2f (LULUS ≥ 1.20) — konsisten, hindari menambah risiko di luar rencana.", recap.profitFactor)
            recap.profitFactor >= 1.00 ->
                String.format(Locale.US, "Profit Factor %.2f (TIPIS) — perketat filter hanya ambil konfluensi ≥ 3/10.", recap.profitFactor)
            else ->
                String.format(Locale.US, "Profit Factor %.2f (DI BAWAH 1.00) — pangkas lot 50%% dan evaluasi setup yang sering kena SL.", recap.profitFactor)
        }

        val activePlaybooks = recap.playbookRows.filter { it.totalClosed > 0 }
        val bestPb = activePlaybooks.maxByOrNull { it.netR }
        val worstPb = activePlaybooks.minByOrNull { it.netR }

        val bestText = if (bestPb != null && bestPb.netR > 0.0) {
            String.format(
                Locale.US,
                "Playbook terbaik: PB %s (%s) · %+.2fR · WR %.0f%% (%dW/%dL).",
                bestPb.playbook.code, bestPb.playbook.title, bestPb.netR, bestPb.winRatePct, bestPb.wins, bestPb.losses
            )
        } else {
            "Playbook terbaik: belum ada Playbook dengan hasil positif pada periode ini."
        }

        val avoidText = if (worstPb != null && worstPb.netR < 0.0 && worstPb != bestPb) {
            String.format(
                Locale.US,
                "Perlu dihindari sementara: PB %s (%s) · %+.2fR (%dW/%dL).",
                worstPb.playbook.code, worstPb.playbook.title, worstPb.netR, worstPb.wins, worstPb.losses
            )
        } else if (worstPb != null && worstPb.netR < 0.0) {
            String.format(
                Locale.US,
                "Perlu evaluasi ketat: PB %s masih negatif (%+.2fR).",
                worstPb.playbook.code, worstPb.netR
            )
        } else {
            "Tidak ada Playbook merugi pada periode ini."
        }

        val streakAdvice = when {
            recap.worstLossStreak >= 3 ->
                String.format(
                    Locale.US,
                    "Kontrol lot (PERINGATAN): sempat terjadi streak loss %d× beruntun (Max DD %.1fR). Aktifkan Mode Dingin & turunkan lot ke 25%%–50%% sampai kembali profit.",
                    recap.worstLossStreak, recap.maxDrawdownR
                )
            recap.worstLossStreak == 2 ->
                String.format(
                    Locale.US,
                    "Kontrol lot (WASPADA): streak loss %d× beruntun (Max DD %.1fR). Kurangi lot setengah sampai tercipta 1 WIN bersih.",
                    recap.worstLossStreak, recap.maxDrawdownR
                )
            else ->
                String.format(
                    Locale.US,
                    "Kontrol lot (TERKENDALI): streak loss maks %d× (Max DD %.1fR). Tetap patuhi batas drawdown harian.",
                    recap.worstLossStreak, recap.maxDrawdownR
                )
        }

        val directionLine = String.format(
            Locale.US,
            "Bias arah: BUY %d (%+.2fR) · SELL %d (%+.2fR) · Expectancy %+.2fR.",
            recap.buyClosed, recap.buyNetR, recap.sellClosed, recap.sellNetR, recap.expectancyR
        )

        val body = buildString {
            appendLine("• $pfStatus")
            appendLine("• $bestText")
            appendLine("• $avoidText")
            appendLine("• $streakAdvice")
            append("• $directionLine")
        }

        return AiInsightResult(
            title = String.format(
                Locale.US,
                "Evaluasi Jurnal · %s (%d trade, %+.2fR)",
                recap.period.label, recap.closedCount, recap.totalNetR
            ),
            body = body,
            isPlaceholder = false,
            notice = "Dihitung 100% offline dari data SignalRecapSummary lokal.",
            groundingStamp = String.format(
                Locale.US,
                "BUKTI JURNAL · %s · %d trade · PF %.2f · Exp %+.2fR · MaxDD %.1fR",
                recap.period.label, recap.closedCount, recap.profitFactor, recap.expectancyR, recap.maxDrawdownR
            )
        )
    }

    override suspend fun summarizeMacroRisk(snapshot: EngineSnapshot): AiInsightResult {
        val session = snapshot.session
        val sessionLine = if (session.isTradable) {
            "Sesi aktif: ${session.label} (likuiditas terbuka untuk pemantauan sinyal)."
        } else {
            "Sesi aktif: ${session.label} (entry baru ditahan — hindari spread lebar)."
        }

        val highImpactCount = snapshot.economicEvents.count { it.isHighImpactUsd }
        val nextNews = snapshot.nextHighImpactNews
        val mins = snapshot.minutesToNextNews
        val newsLine = when {
            nextNews != null && mins != null && mins in -15.0..15.0 ->
                String.format(
                    Locale.US,
                    "Berita USD (BAHAYA): %s sedang berlangsung/segera tiba (%.0f mnt, %s WIB). Tahan semua entry baru!",
                    nextNews.title, mins, MarketSessionClock.formatWibShortDateTime(nextNews.timestampMs)
                )
            nextNews != null && mins != null && mins in 15.0..60.0 ->
                String.format(
                    Locale.US,
                    "Berita USD (SIAGA): %s dalam %.0f mnt (%s WIB). Siapkan BE pada posisi aktif.",
                    nextNews.title, mins, MarketSessionClock.formatWibShortDateTime(nextNews.timestampMs)
                )
            nextNews != null ->
                String.format(
                    Locale.US,
                    "Agenda USD berikutnya: %s (%s WIB) · total %d event High-Impact pekan ini.",
                    nextNews.title, MarketSessionClock.formatWibShortDateTime(nextNews.timestampMs), highImpactCount
                )
            else ->
                if (highImpactCount > 0) {
                    "Tidak ada berita Tier-1 USD terdekat ($highImpactCount event tercatat di kalender pekan ini)."
                } else {
                    "Tidak ada berita Tier-1 USD terdekat yang memblokir sesi ini."
                }
        }

        val safetyLine = if (snapshot.globalSafety.isSafeForConfluenceAlert) {
            String.format(
                Locale.US,
                "Status proteksi: AMAN · Stres %s (S_raw %.2f).",
                snapshot.stress.tier.name, snapshot.stress.sRaw
            )
        } else {
            "Status proteksi: DITAHAN (${snapshot.globalSafety.blockingReason ?: "filter aktif"})."
        }

        val macroParts = buildList {
            snapshot.macro.dxyChangePct?.let { add(String.format(Locale.US, "DXY %+.2f%%", it)) }
            snapshot.macro.us10yChangePct?.let { add(String.format(Locale.US, "US10Y %+.2f%%", it)) }
            if (snapshot.macro.smtDivergence != SmtDivergenceState.NONE) {
                add("SMT ${snapshot.macro.smtDivergence.label}")
            }
        }
        val intermarketLine = if (macroParts.isNotEmpty()) {
            "Konteks intermarket: ${macroParts.joinToString(" · ")}."
        } else {
            "Konteks intermarket: menunggu pembaruan feed DXY/US10Y lokal."
        }

        return AiInsightResult(
            title = "Ringkasan Risiko & Agenda USD",
            body = buildString {
                appendLine("• $sessionLine")
                appendLine("• $newsLine")
                appendLine("• $safetyLine")
                append("• $intermarketLine")
            },
            isPlaceholder = false,
            notice = "Dihitung 100% offline dari sesi, stres pasar, dan kalender USD tersimpan.",
            groundingStamp = XauCommittee.buildEvidenceStamp(snapshot)
        )
    }
}
