package com.example.core

import java.util.Locale

/**
 * Formats trading signal levels into a crisp plain-text snippet ready for
 * quick 1-tap copy/paste into MT4/MT5 or trading journals.
 */
object SignalCopyFormatter {

    fun formatSignal(signal: TradingSignal, brokerPriceOffsetUsd: Double = 0.0): String {
        val off = if (brokerPriceOffsetUsd.isFinite()) brokerPriceOffsetUsd.coerceIn(-5.0, 5.0) else 0.0
        return buildString {
            appendLine("XAUUSD ${signal.direction.label} · Playbook ${signal.playbook.code} (${signal.playbook.title})")
            appendLine(String.format(Locale.US, "Entry : %.2f", signal.entryPrice + off))
            appendLine(String.format(Locale.US, "SL    : %.2f", signal.stopLoss + off))
            appendLine(String.format(Locale.US, "TP1   : %.2f", signal.tp1Price + off))
            appendLine(String.format(Locale.US, "TP2   : %.2f", signal.tp2Price + off))
            appendLine(String.format(Locale.US, "Lot   : %.2f (Net RR %.2fR)", signal.suggestedLots, signal.netRr))
            if (kotlin.math.abs(off) >= 0.01) {
                appendLine(String.format(Locale.US, "Broker: %+.2f USD (terkalibrasi)", off))
            }
            append("Status: ${signal.status.label} · ${MarketSessionClock.formatWibShortDateTime(signal.timestampMs)}")
        }
    }

    fun formatLevels(
        headline: String,
        entry: Double,
        stopLoss: Double,
        tp1: Double,
        lots: Double? = null,
        netRr: Double? = null,
        zoneText: String? = null,
        brokerPriceOffsetUsd: Double = 0.0
    ): String {
        val off = if (brokerPriceOffsetUsd.isFinite()) brokerPriceOffsetUsd.coerceIn(-5.0, 5.0) else 0.0
        return buildString {
            appendLine("XAUUSD · $headline")
            appendLine(String.format(Locale.US, "Entry : %.2f", entry + off))
            appendLine(String.format(Locale.US, "SL    : %.2f", stopLoss + off))
            appendLine(String.format(Locale.US, "TP1   : %.2f", tp1 + off))
            if (lots != null) {
                append(String.format(Locale.US, "Lot   : %.2f", lots))
                if (netRr != null) append(String.format(Locale.US, " (Net RR %.2fR)", netRr))
            } else if (netRr != null) {
                append(String.format(Locale.US, "Net RR: %.2fR", netRr))
            }
            if (kotlin.math.abs(off) >= 0.01) {
                appendLine()
                append(String.format(Locale.US, "Broker: %+.2f USD (terkalibrasi)", off))
            }
            if (!zoneText.isNullOrBlank()) {
                appendLine()
                append(zoneText)
            }
        }.trim()
    }
}
