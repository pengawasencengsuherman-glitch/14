# GOLDNOTE XAU — BLUEPRINT ARSITEKTUR & SISTEM

## 0. Ringkasan Identitas
- Nama Aplikasi: GoldNote XAU
- Versi: versionName 4.2 (versionCode 12)
- Application ID: com.aistudio.zuhrixau.vkmqtz (namespace: com.example)
- Platform: Android Native — Kotlin, Jetpack Compose (Material 3), Coroutines/Flow
- SDK: minSdk 24, compileSdk / targetSdk 37
- Build Release: R8 isMinifyEnabled = true, isShrinkResources = true
- Database Lokal: Room (zuhri_vault_v3.db, v1) + DataStore (zuhri_engine_prefs_v3)
- Kompatibilitas Backup JSON: schema tag "app": "ZuhriXauV3" + checksum SHA-256
- Status Verifikasi Terakhir: 28 suite unit test, 136 tes lulus, 0 gagal

---

## 1. Alur Sistem End-to-End

1. FEED GRATIS MULTI-SUMBER
   - FreeMarketClient (HTTPS-only, timeout ketat, backoff eksponensial, batas 4 MB,
     User-Agent GoldNoteXau/4.2, kalibrasi clock drift dari header Date).
   - PaxgWebSocketStream (wss://stream.binance.com:9443/ws/paxgusdt@bookTicker)
     sebagai radar momentum/burst tambahan (tidak menimpa quote Bid/Ask resmi).

2. DATA IMMUNITY GATE & KALIBRASI
   - BasisCalibrator: menyelaraskan candle futures GC=F ke skala Spot XAUUSD.
   - closedBarsOnly: membuang candle yang belum tutup & timestamp masa depan (clock skew).
   - PaxgWebSocketStream guard: menolak timestamp mundur & mengkarantina spike tunggal >3% dalam 5 detik.
   - BadTickFilter (EngineAccounting.kt): karantina anomali tick terhadap ATR_M5.

3. LAPISAN MESIN SINYAL (DETERMINISTIC CORE FIRST)
   - 10 Mesin Live Ortogonal:
     ZF-Core, APEX-Q, STRAT-X, PULSE-V, MACRO-X, SPECTRA-Z, VORTEX-M,
     CHRONO-F, RELVAL-G, ENTROPY-K.
   - Komite & Konfluensi: DualEngineConfluence & XauCommittee.
   - AdaptiveWeightTracker: bobot adaptif per rezim terkunci [0.50..1.55]
     (netral 1.00x sampai >=3 shadow trade selesai per mesin).
   - Mesin Riset Generasi Baru:
     * OrthogonalQuantEngines (V2)
     * AcademicQuantEngines (V3: EWMAC, VolTgt, Session, Rekap 17 mesin)

4. EXECUTION GATES & RISK CIRCUIT-BREAKER
   - MarketSessionClock: DST-aware America/New_York (Rollover blackout 16:50-18:15 ET).
   - Filter spread/ATR, NY-Open whipsaw, cooldown pasca loss-streak, batas drawdown
     (Daily -2%, Weekly -5%, Monthly -10%).
   - Volatility Parity Lot Sizing (invers risiko, lot selalu dibulatkan ke bawah):
     Normal <=1%, Moderat <=0.5%, Defensif <=0.25%, Fracture >=P95 = 0%.

5. PERSISTENCE, MONITOR 24/5 & FEEDBACK LOOP
   - Room Vault: signal_history (maks 2.000 tertutup; ACTIVE/EXECUTED dijaga),
     session_snapshots (maks 1.200 bar M15 ~120+ sesi), audit_logs (maks 400 baris).
   - ZuhriSignalService (foregroundServiceType="specialUse", exported="false", stopWithTask="false").
   - BootRestartReceiver (BOOT_COMPLETED, MY_PACKAGE_REPLACED, WATCHDOG_RESTART).
   - AppHealthMonitor: crash handler sinkron + tulis state di thread daemon (goldnote-health-io)
     + pembersihan file ekspor lama di thread daemon saat startup (goldnote-startup-prune).
   - SignalAutoResolver & ShadowPositionEvaluator: penyelesaian konservatif (SL-first, costR simetris).

6. AI PENDAMPING (OPSIONAL & TERBATAS)
   - GeminiAiAnalyst via Firebase AI Logic + App Check (keep.xml menjaga recaptcha_site_key).
   - Hanya untuk analisis kualitatif (ringkasan makro, penjelasan sinyal, review jurnal).
   - Dilarang mengubah Entry/SL/TP atau melewati filter risiko.

---

## 2. Peta 5 Layar Utama (UI Jetpack Compose)

1. Live (LiveScreen.kt)
   - Harga live XAUUSD, grafik candlestick + overlay VWAP/EMA/level sinyal.
   - Simple Verdict 10 mesin, status gate, radar tape PAXG, salin Entry/SL/TP/Lot ke MT4/MT5.

2. Sinyal (SignalsScreen.kt)
   - Riwayat sinyal Room, status ACTIVE/EXECUTED/WIN/LOSS/BE, rekap SignalRecapCard.
   - Salin setup sinyal & panel analisis kualitatif Gemini AI.

3. Engine (EngineScreen.kt)
   - Status detail per mesin (vote, conviction, faktor lintas aset, stale/offline).
   - Ringkasan bobot adaptif per rezim & meta setup quality.

4. Kalkulator (CalculatorScreen.kt)
   - Kalkulator lot Volatility Parity.
   - Lab Monte Carlo (>=1.000 permutasi, 2x Cost Stress, P95 Max DD, Risk of Ruin).
   - Backtest bebas lookahead (Standar, V2, V3, Fokus Top-5, Rekap Semua 17).
   - 3 Modul Akurasi (AccuracyDiagnosticsCards.kt + SignalAccuracyAnalyzer.kt):
     * Audit MAE / MFE (SL SEMPIT, TP/BE KETAT, ENTRY TELAT, SEHAT).
     * Matriks Rezim x Sesi (TREND/RANGE/CHOPPY/EXPAND x ASIA/LONDON/OVERLAP/NY).
     * Drift Monitor Live vs OOS (WARMUP, OUTPERFORM, ALIGNED, WATCH, DECAY).
   - Ekspor trades.csv (termasuk mae_r, mfe_r, regime, session) & metrics.json.

5. Kontrol (ControlScreen.kt)
   - Kontrol service 24/5, aturan risiko/cooldown/drawdown, diagnostik AppHealthMonitor.
   - Backup/Restore JSON ber-SHA-256 (goldnote-xau-backup.json) & ekspor CSV (goldnote-xau-export.csv).

---

## 3. Mesin Validasi & Akurasi Kuantitatif

- BacktestEngine.kt / OrthogonalQuantEngines.kt / AcademicQuantEngines.kt:
  * Simulasi event M15/H1 zero-lookahead (window 160 M15 / 120 H1, pointer H1 <= m15CloseMs).
  * Pemisahan ketat IS / OOS / STRADDLE + rolling purged walk-forward.
  * Akuntansi biaya penuh: spread, slippage, komisi, swap, penalti rollover 1.8x-2.5x.
  * SL-first tie-break & gap fill realistis (SL_GAP, TP_GAP, GAP_EXIT).
- SignalAccuracyAnalyzer.kt:
  * classifyBarRegime kausal (Kaufman ER 14 + rasio ATR 14 vs 56).
  * analyzeMaeMfe (sampel min 8 trade; evaluasi drawdown pemenang & reversal rugi).
  * buildRegimeSessionMatrix (sampel min 5 trade/kantong; label HIDUP / NETRAL / HINDARI / KURANG).
  * evaluateShadowDrift (sampel min 10 sinyal live selesai vs benchmark OOS).

---

## 4. Keamanan, Privasi & Penyimpanan

- AndroidManifest.xml: allowBackup="false", backup_rules.xml & data_extraction_rules.xml
  mengecualikan semua domain.
- networkSecurityConfig: cleartextTrafficPermitted="false" (HTTPS only, cert sistem).
- FileProvider: exported="false", terbatas pada direktori cache exports/.
- BackupSerializer.kt: batas 5 MB, validasi geometri/finite/domain, MessageDigest.isEqual SHA-256.
- ProGuard / R8: rules khusus Room/Enum/Metadata + res/raw/keep.xml untuk recaptcha_site_key.
- Tidak ada trustAllCerts, hostnameVerifier bypass, runBlocking di Main thread, atau empty catch {}.

---

## 5. CI/CD Release Otomatis (.github/workflows/build-personal-release.yml)

- Tanpa GitHub Secrets (keystore ephemeral RSA-4096 di $RUNNER_TEMP, dihapus di if: always()).
- Urutan verifikasi:
  1. ./gradlew :app:testDebugUnitTest --no-daemon --stacktrace
  2. ./gradlew :app:assembleRelease --no-daemon --stacktrace
  3. Generate release-sha256.txt & jalankan sha256sum -c release-sha256.txt
  4. apksigner verify --verbose --print-certs -> apksigner-report.txt
- Artefak (goldnote-xau-personal-release, retensi 30 hari):
  * app-release.apk
  * release-sha256.txt
  * apksigner-report.txt
  * mapping.* (mapping.prt & mapping.txt)
- Catatan Batasan Keystore Ephemeral:
  Fitur yang terikat signing fingerprint tetap (validasi ketat Firebase App Check / reCAPTCHA
  atau Google Sign-In) tidak valid pada APK ephemeral karena SHA-1/SHA-256 berubah setiap build CI.

---

## 6. Struktur Direktori Utama

app/src/main/java/com/example/
├── MainActivity.kt
├── ZuhriApp.kt
├── core/         (29 file: mesin sinyal V1/V2/V3, guards, backtest, MAE/MFE, drift, backup)
├── data/         (FreeMarketClient, PaxgWebSocketStream, ZuhriRepository)
│   ├── ai/       (AppCheckInit, GeminiAiAnalyst, AiCompanionRepository)
│   └── local/    (VaultDatabase, VaultEntities, SettingsStore)
├── service/      (ZuhriSignalService, BootRestartReceiver, SignalNotifier, VoiceAlertSpeaker)
└── ui/
    ├── components/ (AccuracyDiagnosticsCards, Charts, TerminalComponents)
    └── screens/    (LiveScreen, SignalsScreen, EngineScreen, CalculatorScreen, ControlScreen, BlueprintSheet, SignalRecapCard)

---

## 7. Ringkasan 10 Bab ZF-Core V3.0 (BlueprintReference.kt)

- Bab 1: Mikrostruktur OTC & Hierarki MTF (H4/H1 -> M15 -> LTF)
- Bab 2: Execution Realism & DST-Aware (America/New_York 16:50-18:15 ET)
- Bab 3: Matematika Adaptif ZF-Core V3.0 (S_raw unclamped, S_norm = tanh(S_raw / P90))
- Bab 4: Playbook Eksekusi A-D (TTL, Net RR >= 1.35R pasca biaya)
- Bab 5: Volatility Parity Lot Sizing (invers risiko, pembulatan ke bawah)
- Bab 6: Exit Cerdas, MAE/MFE & Time-Stop (default 8 bar M15 / 6 bar Playbook C)
- Bab 7: Mode Dingin & Failsafe Teknis (Daily -2%, Weekly -5%, Monthly -10%)
- Bab 8: Arsitektur Data & Archival Vault (Room lokal >=120 sesi, SHA-256)
- Bab 9: Anti-Overfitting & Resonance Alert (Monte Carlo >=1.000, 2x Cost Stress, Z <= -2.0)
- Bab 10: Karantina Legacy V16.x (pensiunkan sizing berbahaya & rumus salah dimensi)

---

## 8. Hal yang Tetap Wajib Diverifikasi di Perangkat Nyata

- Performa UI / animasi Compose & konsumsi baterai 24/5 di bawah Doze mode.
- Izin notifikasi (POST_NOTIFICATIONS), suara alert, dan BOOT_COMPLETED.
- Respons runtime Gemini AI Logic via Firebase App Check (tergantung fingerprint keystore).
