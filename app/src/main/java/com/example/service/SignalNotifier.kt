package com.example.service

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.example.MainActivity
import com.example.R
import com.example.core.ApexQuantSignal
import com.example.core.ChronoFixSignal
import com.example.core.DualEngineComparison
import com.example.core.EngineSnapshot
import com.example.core.EntropyKalmanSignal
import com.example.core.RelValSpreadSignal
import com.example.core.SignalDirection
import com.example.core.SpectraQuantSignal
import com.example.core.TradingSignal
import com.example.core.VortexMicroSignal
import java.util.Locale
import java.util.concurrent.atomic.AtomicInteger

class SignalNotifier(private val context: Context) {

    companion object {
        const val CHANNEL_STATUS = "zuhri_status_24_5"
        const val CHANNEL_SIGNAL = "zuhri_signal_alerts"
        const val CHANNEL_CONFLUENCE = "zuhri_dual_confluence"
        const val NOTIFICATION_ID_STATUS = 3001
        private val signalNotifCounter = AtomicInteger(0)

        private fun nextNotifId(): Int = 3100 + (signalNotifCounter.getAndIncrement() % 25)
    }

    private val manager: NotificationManager =
        context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

    private val voiceSpeaker = VoiceAlertSpeaker(context)

    init {
        createChannels()
    }

    private fun createChannels() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val statusChannel = NotificationChannel(
                CHANNEL_STATUS,
                context.getString(R.string.channel_status_name),
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = context.getString(R.string.channel_status_desc)
                setShowBadge(false)
            }

            val signalChannel = NotificationChannel(
                CHANNEL_SIGNAL,
                context.getString(R.string.channel_signal_name),
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                description = context.getString(R.string.channel_signal_desc)
                enableVibration(true)
            }

            val confluenceChannel = NotificationChannel(
                CHANNEL_CONFLUENCE,
                context.getString(R.string.channel_confluence_name),
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                description = context.getString(R.string.channel_confluence_desc)
                enableVibration(true)
                vibrationPattern = longArrayOf(0, 220, 120, 220, 120, 400)
                enableLights(true)
                lightColor = 0xFFE5B54D.toInt()
            }

            manager.createNotificationChannel(statusChannel)
            manager.createNotificationChannel(signalChannel)
            manager.createNotificationChannel(confluenceChannel)
        }
    }

    private fun canPostNotifications(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
        } else {
            true
        }
    }

    private fun launchPendingIntent(): PendingIntent {
        val intent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        return PendingIntent.getActivity(
            context,
            0,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    fun buildStatusNotification(snapshot: EngineSnapshot, priceOffsetUsd: Double = 0.0): Notification {
        val priceText = snapshot.quote?.let {
            String.format(Locale.US, "XAUUSD $%.2f (Spd $%.2f)", it.mid + priceOffsetUsd, it.spreadPrice)
        } ?: "Menghubungkan feed live XAUUSD…"
        val subtitle = "${snapshot.systemState.shortLabel} · ${snapshot.regime.shortLabel} · ${snapshot.session.label}"
        return NotificationCompat.Builder(context, CHANNEL_STATUS)
            .setSmallIcon(R.drawable.ic_stat_gold)
            .setContentTitle(priceText)
            .setContentText(subtitle)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .setContentIntent(launchPendingIntent())
            .build()
    }

    private fun safeNotify(id: Int, notification: Notification) {
        if (!canPostNotifications()) return
        try {
            manager.notify(id, notification)
        } catch (_: SecurityException) {
            // Permission may have been revoked between check and notify on Android 13+
        }
    }

    fun updateStatus(snapshot: EngineSnapshot, priceOffsetUsd: Double = 0.0) {
        safeNotify(NOTIFICATION_ID_STATUS, buildStatusNotification(snapshot, priceOffsetUsd))
    }

    fun notifyNewSignal(signal: TradingSignal, priceOffsetUsd: Double = 0.0) {
        if (!canPostNotifications()) return
        val title = "SINYAL ${signal.direction.label} XAUUSD · Playbook ${signal.playbook.code}"
        val body = String.format(
            Locale.US,
            "Entry %.2f | SL %.2f | TP1 %.2f | Lot %.2f | Net RR %.2fR",
            signal.entryPrice + priceOffsetUsd,
            signal.stopLoss + priceOffsetUsd,
            signal.tp1Price + priceOffsetUsd,
            signal.suggestedLots,
            signal.netRr
        )
        val notif = NotificationCompat.Builder(context, CHANNEL_SIGNAL)
            .setSmallIcon(R.drawable.ic_stat_gold)
            .setContentTitle(title)
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText("$body\n${signal.rationale}"))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .setContentIntent(launchPendingIntent())
            .build()
        safeNotify(nextNotifId(), notif)
    }

    fun notifyDualConfluence(
        mainSignal: TradingSignal?,
        companion: ApexQuantSignal?,
        thirdEngine: com.example.core.StratStructSignal?,
        fourthEngine: com.example.core.PulseVolSignal?,
        fifthEngine: com.example.core.MacroEngineSignal?,
        comparison: DualEngineComparison,
        sixthEngine: SpectraQuantSignal? = null,
        priceOffsetUsd: Double = 0.0,
        seventhEngine: VortexMicroSignal? = null,
        eighthEngine: ChronoFixSignal? = null,
        ninthEngine: RelValSpreadSignal? = null,
        tenthEngine: EntropyKalmanSignal? = null
    ) {
        if (!canPostNotifications()) return
        val dir = comparison.direction?.label
            ?: mainSignal?.direction?.label
            ?: companion?.direction?.label
            ?: thirdEngine?.direction?.label
            ?: fourthEngine?.direction?.label
            ?: fifthEngine?.direction?.label
            ?: sixthEngine?.direction?.label
            ?: seventhEngine?.direction?.label
            ?: eighthEngine?.direction?.label
            ?: ninthEngine?.direction?.label
            ?: tenthEngine?.direction?.label
            ?: return
        val rawEntry = mainSignal?.entryPrice
            ?: companion?.takeIf { it.isActionable }?.entryPrice
            ?: thirdEngine?.takeIf { it.isActionable }?.entryPrice
            ?: fourthEngine?.takeIf { it.isActionable }?.entryPrice
            ?: sixthEngine?.takeIf { it.isActionable }?.entryPrice
            ?: seventhEngine?.takeIf { it.isActionable }?.entryPrice
            ?: eighthEngine?.takeIf { it.isActionable }?.entryPrice
            ?: ninthEngine?.takeIf { it.isActionable }?.entryPrice
            ?: tenthEngine?.takeIf { it.isActionable }?.entryPrice ?: return
        val rawSl = mainSignal?.stopLoss
            ?: companion?.takeIf { it.isActionable }?.stopLoss
            ?: thirdEngine?.takeIf { it.isActionable }?.stopLoss
            ?: fourthEngine?.takeIf { it.isActionable }?.stopLoss
            ?: sixthEngine?.takeIf { it.isActionable }?.stopLoss
            ?: seventhEngine?.takeIf { it.isActionable }?.stopLoss
            ?: eighthEngine?.takeIf { it.isActionable }?.stopLoss
            ?: ninthEngine?.takeIf { it.isActionable }?.stopLoss
            ?: tenthEngine?.takeIf { it.isActionable }?.stopLoss ?: return
        val rawTp1 = mainSignal?.tp1Price
            ?: companion?.takeIf { it.isActionable }?.tp1Price
            ?: thirdEngine?.takeIf { it.isActionable }?.tp1Price
            ?: fourthEngine?.takeIf { it.isActionable }?.tp1Price
            ?: sixthEngine?.takeIf { it.isActionable }?.tp1Price
            ?: seventhEngine?.takeIf { it.isActionable }?.tp1Price
            ?: eighthEngine?.takeIf { it.isActionable }?.tp1Price
            ?: ninthEngine?.takeIf { it.isActionable }?.tp1Price
            ?: tenthEngine?.takeIf { it.isActionable }?.tp1Price ?: return
        val entry = rawEntry + priceOffsetUsd
        val sl = rawSl + priceOffsetUsd
        val tp1 = rawTp1 + priceOffsetUsd

        val title = when {
            comparison.isDecaConfluence -> "KONFLUENSI TINGGI 10/10 SEARAH $dir · XAUUSD"
            comparison.isNonaConfluence -> "KONFLUENSI TINGGI 9/${comparison.totalEngines} SEARAH $dir · XAUUSD"
            comparison.isOctaConfluence -> "KONFLUENSI TINGGI 8/${comparison.totalEngines} SEARAH $dir · XAUUSD"
            comparison.isHeptaConfluence -> "KONFLUENSI KUAT 7/${comparison.totalEngines} SEARAH $dir · XAUUSD"
            comparison.isHexaConfluence -> "KONFLUENSI KUAT 6/${comparison.totalEngines} SEARAH $dir · XAUUSD"
            comparison.isPentaConfluence -> "KONFLUENSI KUAT 5/${comparison.totalEngines} SEARAH $dir · XAUUSD"
            comparison.isQuadConfluence -> "KONFLUENSI 4/${comparison.totalEngines} SEARAH $dir · XAUUSD"
            comparison.isTripleConfluence -> "KUAT 3/${comparison.totalEngines} SEARAH $dir · XAUUSD"
            else -> "KONFLUENSI ${comparison.agreementCount}/${comparison.totalEngines} SEARAH $dir · XAUUSD"
        }
        val parts = buildList {
            mainSignal?.let { add("ZF-Core (${it.playbook.code})") }
            companion?.takeIf { it.isActionable }?.let { add("APEX-Q ${it.convictionPct}%") }
            thirdEngine?.takeIf { it.isActionable }?.let { add("STRAT-X ${it.convictionPct}%") }
            fourthEngine?.takeIf { it.isActionable }?.let { add("PULSE-V ${it.convictionPct}%") }
            fifthEngine?.takeIf { it.isActionable }?.let { add("MACRO-X ${it.convictionPct}%") }
            sixthEngine?.takeIf { it.isActionable }?.let { add("SPECTRA-Z ${it.convictionPct}%") }
            seventhEngine?.takeIf { it.isActionable }?.let { add("VORTEX-M ${it.convictionPct}%") }
            eighthEngine?.takeIf { it.isActionable }?.let { add("CHRONO-F ${it.convictionPct}%") }
            ninthEngine?.takeIf { it.isActionable }?.let { add("RELVAL-G ${it.convictionPct}%") }
            tenthEngine?.takeIf { it.isActionable }?.let { add("ENTROPY-K ${it.convictionPct}%") }
        }.joinToString(" + ")
        val body = String.format(
            Locale.US,
            "%s (%d%% bobot · %d/%d klrg) | Entry %.2f · SL %.2f · TP1 %.2f",
            parts,
            comparison.weightedConfidencePct,
            comparison.familyCount,
            comparison.totalFamilies,
            entry,
            sl,
            tp1
        )
        val extra = if (mainSignal != null && mainSignal.suggestedLots > 0.0) {
            "\nLot Aman: ${String.format(Locale.US, "%.2f", mainSignal.suggestedLots)} | Net RR ZF: ${String.format(Locale.US, "%.2f", mainSignal.netRr)}R"
        } else {
            "\nKonfluensi aman lolos gate berita & spread — wajib patuhi SL."
        }
        val notif = NotificationCompat.Builder(context, CHANNEL_CONFLUENCE)
            .setSmallIcon(R.drawable.ic_stat_gold)
            .setColor(0xFFE5B54D.toInt())
            .setContentTitle(title)
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText("$body$extra"))
            .setPriority(NotificationCompat.PRIORITY_MAX)
            .setCategory(NotificationCompat.CATEGORY_ALARM)
            .setVibrate(longArrayOf(0, 220, 120, 220, 120, 400))
            .setAutoCancel(true)
            .setContentIntent(launchPendingIntent())
            .build()
        safeNotify(nextNotifId(), notif)
    }

    fun notifyCircuitBreaker(title: String, detail: String) {
        if (!canPostNotifications()) return
        val notif = NotificationCompat.Builder(context, CHANNEL_SIGNAL)
            .setSmallIcon(R.drawable.ic_stat_gold)
            .setContentTitle(title)
            .setContentText(detail)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .setContentIntent(launchPendingIntent())
            .build()
        safeNotify(nextNotifId(), notif)
    }

    fun speakConfluence(
        mainSignal: TradingSignal?,
        comparison: DualEngineComparison
    ) {
        val dir = comparison.direction ?: mainSignal?.direction ?: return
        voiceSpeaker.speakConfluence(
            direction = dir,
            playbookCode = mainSignal?.playbook?.code ?: "pendamping",
            agreementCount = comparison.agreementCount,
            totalEngines = comparison.totalEngines
        )
    }

    fun testVoiceAlert(direction: SignalDirection) {
        voiceSpeaker.speakTest(direction)
    }

    fun notifyTradeMilestone(title: String, detail: String) {
        if (!canPostNotifications()) return
        val notif = NotificationCompat.Builder(context, CHANNEL_SIGNAL)
            .setSmallIcon(R.drawable.ic_stat_gold)
            .setColor(0xFFE5B54D.toInt())
            .setContentTitle(title)
            .setContentText(detail)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .setContentIntent(launchPendingIntent())
            .build()
        safeNotify(nextNotifId(), notif)
    }

    fun speakTradeMilestone(idText: String, enText: String) {
        voiceSpeaker.speakTradeMilestone(idText, enText)
    }

    fun shutdown() {
        voiceSpeaker.shutdown()
    }
}