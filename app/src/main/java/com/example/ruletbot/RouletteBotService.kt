package com.example.ruletbot

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Context
import android.graphics.*
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.view.*
import android.view.accessibility.AccessibilityEvent
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.Text
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.TextRecognizer
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import kotlinx.coroutines.*
import kotlin.coroutines.resume
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.random.Random

class RouletteBotService : AccessibilityService() {

    private val scope = CoroutineScope(Dispatchers.Main + SupervisorJob())
    private var botJob: Job? = null
    private var isRunning = false
    private var isCollapsed = false

    private var windowManager: WindowManager? = null
    private var overlayView: View? = null
    private var overlayParams: WindowManager.LayoutParams? = null
    private var calibView: View? = null
    private var previewView: View? = null

    private lateinit var headerTitle: TextView
    private lateinit var miniToggleBtn: TextView
    private lateinit var statusText: TextView
    private lateinit var statsText: TextView
    private lateinit var logText: TextView
    private lateinit var toggleBtn: Button
    private lateinit var bodyContainer: LinearLayout

    private val recognizer: TextRecognizer =
        TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)

    private var lastScreenshotAt = 0L
    private var virtualBalance = 500.0
    private var lastKnownBalance = 0.0
    private var hasPendingBet = false
    private var balanceBeforeBet = 0.0
    private var chipSelectedOnCurrentTable = false

    private val recentLogs = ArrayDeque<String>()
    private val tableCooldownMap = mutableMapOf<String, Long>()

    private val fullManualSteps = listOf(
        "chip05" to "Taban fişine dokun (örn. 0.50 veya 0.20)",
        "BAL_CENTER" to "Bakiye sayısının (örn. 49 999.80) tam ortasına dokun",
        "RED" to "Kırmızı (Red) kutusuna dokun",
        "BLACK" to "Siyah (Black) kutusuna dokun",
        "LOW_1_18" to "1-18 kutusuna dokun",
        "HIGH_19_36" to "19-36 kutusuna dokun",
        "EVEN_NUM" to "EVEN (Çift) kutusuna dokun",
        "ODD_NUM" to "ODD (Tek) kutusuna dokun",
        "DOZEN" to "1. Düzine (1st 12) ortasına dokun",
        "DOZEN_2" to "2. Düzine (2nd 12) ortasına dokun",
        "DOZEN_3" to "3. Düzine (3rd 12) ortasına dokun",
        "ZERO" to "0 (Sıfır) kutusuna dokun",
        "STRAIGHT" to "Tek Sayı (örn. 17) ortasına dokun",
        "SIX_LINE" to "Altılı (13-18) dış köşesine dokun"
    )
    private var activeManualSteps: List<Pair<String, String>> = fullManualSteps
    private var calibIndex = 0

    override fun onServiceConnected() {
        super.onServiceConnected()
        showOverlay()
    }

    private fun currentSettings(): BotSettings = BotPrefs.loadSettings(this)

    private fun appendLog(msg: String) {
        if (recentLogs.size >= 3) recentLogs.removeFirst()
        recentLogs.addLast("• $msg")
        if (::logText.isInitialized) {
            logText.text = recentLogs.joinToString("\n")
        }
    }

    private fun vibrateShort(patternMs: Long = 180L) {
        if (!currentSettings().vibrateOnAlert) return
        runCatching {
            @Suppress("DEPRECATION")
            val v = getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator ?: return
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                v.vibrate(VibrationEffect.createOneShot(patternMs, VibrationEffect.DEFAULT_AMPLITUDE))
            } else {
                @Suppress("DEPRECATION")
                v.vibrate(patternMs)
            }
        }
    }

    private fun updateKeepScreenOn(enable: Boolean) {
        val p = overlayParams ?: return
        val want = enable && currentSettings().keepScreenOn
        val newFlags = if (want) {
            p.flags or WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
        } else {
            p.flags and WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON.inv()
        }
        if (newFlags != p.flags) {
            p.flags = newFlags
            runCatching { windowManager?.updateViewLayout(overlayView, p) }
        }
    }

    private fun showOverlay() {
        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#E60F172A"))
            setPadding(18, 12, 18, 14)
        }

        val headerRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(Color.parseColor("#FF1E293B"))
            setPadding(12, 8, 8, 8)
        }

        headerTitle = TextView(this).apply {
            text = "≡ RuletBot v3.0"
            setTextColor(Color.parseColor("#38BDF8"))
            textSize = 12f
            setTypeface(null, Typeface.BOLD)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }

        // Küçültülmüş halde bile çalışan Mini Başlat/Durdur düğmesi
        miniToggleBtn = TextView(this).apply {
            text = "  ▶  "
            setTextColor(Color.WHITE)
            textSize = 14f
            setTypeface(null, Typeface.BOLD)
            setBackgroundColor(Color.parseColor("#16A34A"))
            setPadding(10, 4, 10, 4)
            setOnClickListener {
                if (isRunning) stopBot("Kullanıcı durdurdu") else startBot()
            }
        }

        val spacer = View(this).apply {
            layoutParams = LinearLayout.LayoutParams(8, 1)
        }

        val collapseBtn = TextView(this).apply {
            text = "  −  "
            setTextColor(Color.WHITE)
            textSize = 14f
            setTypeface(null, Typeface.BOLD)
            setBackgroundColor(Color.parseColor("#334155"))
            setPadding(10, 4, 10, 4)
            setOnClickListener {
                isCollapsed = !isCollapsed
                bodyContainer.visibility = if (isCollapsed) View.GONE else View.VISIBLE
                text = if (isCollapsed) "  +  " else "  −  "
                updateHeaderSummary()
            }
        }

        headerRow.addView(headerTitle)
        headerRow.addView(miniToggleBtn)
        headerRow.addView(spacer)
        headerRow.addView(collapseBtn)

        var initX = 0
        var initY = 0
        var touchX = 0f
        var touchY = 0f
        headerRow.setOnTouchListener { _, event ->
            val p = overlayParams ?: return@setOnTouchListener false
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    initX = p.x
                    initY = p.y
                    touchX = event.rawX
                    touchY = event.rawY
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    p.x = (initX + (event.rawX - touchX).toInt()).coerceAtLeast(0)
                    p.y = (initY + (event.rawY - touchY).toInt()).coerceAtLeast(0)
                    runCatching { windowManager?.updateViewLayout(overlayView, p) }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    BotPrefs.savePanelPos(this, p.x, p.y)
                    true
                }
                else -> false
            }
        }

        bodyContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, 8, 0, 0)
        }

        statusText = TextView(this).apply {
            text = "Hazır — Oto Kalibre ile tara veya Başlat"
            setTextColor(Color.WHITE)
            textSize = 11.5f
        }

        statsText = TextView(this).apply {
            text = "Bal: - | K/Z: 0.00 | El: 0"
            setTextColor(Color.parseColor("#CBD5E1"))
            textSize = 11f
            setPadding(0, 3, 0, 4)
        }

        logText = TextView(this).apply {
            text = "• v3.0 hazır"
            setTextColor(Color.parseColor("#94A3B8"))
            textSize = 10f
            setPadding(0, 2, 0, 6)
        }

        toggleBtn = Button(this).apply {
            text = "Başlat"
            textSize = 12f
            setOnClickListener {
                if (isRunning) stopBot("Kullanıcı durdurdu") else startBot()
            }
        }

        val scanRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val autoCalibBtn = smallBtn("Oto Kalibre") {
            stopBot()
            runAutoCalibration()
        }
        val previewBtn = smallBtn("Noktaları Göster") {
            showCalibrationPreview()
        }
        scanRow.addView(autoCalibBtn)
        scanRow.addView(previewBtn)

        // Tek Nokta Hızlı Kalibrasyon satırı
        val quickCalibRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        quickCalibRow.addView(smallBtn("Bakiye") {
            stopBot()
            startManualSteps(listOf("BAL_CENTER" to "Bakiye sayısının tam ortasına dokun"))
        })
        quickCalibRow.addView(smallBtn("Fiş") {
            stopBot()
            startManualSteps(listOf("chip05" to "Taban fişine dokun"))
        })
        quickCalibRow.addView(smallBtn("Spin ▶") {
            stopBot()
            startManualSteps(listOf("SPIN_BTN" to "Oyunun Döndür/Spin tuşuna dokun"))
        })
        quickCalibRow.addView(smallBtn("Çıkış ←") {
            stopBot()
            startManualSteps(listOf("EXIT_BTN" to "Masadan lobiye çıkış (←/X) tuşuna dokun"))
        })

        val bottomRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        bottomRow.addView(smallBtn("Tam Manuel") {
            stopBot()
            startManualSteps(fullManualSteps)
        })
        bottomRow.addView(smallBtn("Sıfırla") {
            stopBot()
            StrategyEngine.resetSession(0.0)
            virtualBalance = 500.0
            lastKnownBalance = 0.0
            hasPendingBet = false
            chipSelectedOnCurrentTable = false
            tableCooldownMap.clear()
            recentLogs.clear()
            statsText.text = "Bal: - | K/Z: 0.00 | El: 0"
            statusText.text = "Oturum ve kara liste sıfırlandı"
            appendLog("Oturum sıfırlandı")
            updateHeaderSummary()
        })

        bodyContainer.addView(statusText)
        bodyContainer.addView(statsText)
        bodyContainer.addView(logText)
        bodyContainer.addView(toggleBtn)
        bodyContainer.addView(scanRow)
        bodyContainer.addView(quickCalibRow)
        bodyContainer.addView(bottomRow)

        root.addView(headerRow)
        root.addView(bodyContainer)
        overlayView = root

        val savedPos = BotPrefs.getPanelPos(this)
        overlayParams = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = savedPos.first
            y = savedPos.second
        }

        windowManager?.addView(overlayView, overlayParams)
        updateHeaderSummary()
    }

    private fun smallBtn(label: String, onClick: () -> Unit): Button = Button(this).apply {
        text = label
        textSize = 10.5f
        setPadding(8, 4, 8, 4)
        minHeight = 0
        minimumHeight = 76
        layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        setOnClickListener { onClick() }
    }

    private fun updateHeaderSummary() {
        val s = currentSettings()
        val modeTag = when {
            s.dryRunMode -> "TEST"
            s.botMode == BotMode.LOBBY_SNIPER -> "AVCI"
            s.botMode == BotMode.HYBRID_FIND_AND_STAY -> "HİBRİT"
            else -> "MASA"
        }
        headerTitle.text = if (isCollapsed) {
            val balStr = if (lastKnownBalance > 0.0) "%.2f".format(lastKnownBalance) else "-"
            "≡ $modeTag | $balStr"
        } else {
            "≡ RuletBot v3.0 ($modeTag)"
        }
        if (::miniToggleBtn.isInitialized) {
            miniToggleBtn.text = if (isRunning) "  ■  " else "  ▶  "
            miniToggleBtn.setBackgroundColor(
                Color.parseColor(if (isRunning) "#DC2626" else "#16A34A")
            )
        }
    }

    private fun updateStatsUi(currentBal: Double) {
        lastKnownBalance = currentBal
        val net = if (StrategyEngine.startBalance > 0.0) currentBal - StrategyEngine.startBalance else 0.0
        val sign = if (net >= 0.0) "+" else ""
        statsText.text = "Bal: %.2f | K/Z: %s%.2f | El:%d (%dG/%dK)".format(
            currentBal, sign, net,
            StrategyEngine.totalRounds, StrategyEngine.totalWins, StrategyEngine.totalLosses
        )
        statsText.setTextColor(
            when {
                net > 0.001 -> Color.parseColor("#4ADE80")
                net < -0.001 -> Color.parseColor("#F87171")
                else -> Color.parseColor("#CBD5E1")
            }
        )
        updateHeaderSummary()
    }

    private fun showCalibrationPreview() {
        val s = currentSettings()
        val pts = BotPrefs.getAllSavedPoints(this, s.profileId)
        if (pts.isEmpty()) {
            statusText.text = "Kayıtlı nokta yok — önce Oto Kalibre yap"
            return
        }
        previewView?.let { runCatching { windowManager?.removeView(it) } }

        val markerView = object : View(this) {
            private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
            private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE
                strokeWidth = 4f
                color = Color.WHITE
            }
            private val txtPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.WHITE
                textSize = 26f
                typeface = Typeface.DEFAULT_BOLD
            }
            private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.parseColor("#CC0F172A")
            }

            override fun onDraw(canvas: Canvas) {
                super.onDraw(canvas)
                for ((key, pt) in pts) {
                    val color = when (key) {
                        "BAL_CENTER" -> Color.parseColor("#22C55E")
                        "chip05" -> Color.parseColor("#F59E0B")
                        "SPIN_BTN", "EXIT_BTN" -> Color.parseColor("#A855F7")
                        "RED" -> Color.parseColor("#EF4444")
                        "BLACK" -> Color.parseColor("#64748B")
                        else -> Color.parseColor("#38BDF8")
                    }
                    dotPaint.color = color
                    canvas.drawCircle(pt.x, pt.y, 16f, dotPaint)
                    canvas.drawCircle(pt.x, pt.y, 16f, ringPaint)

                    val tag = when (key) {
                        "BAL_CENTER" -> "BAL"
                        "chip05" -> "FİŞ"
                        "SPIN_BTN" -> "SPIN"
                        "EXIT_BTN" -> "ÇIKIŞ"
                        "LOW_1_18" -> "1-18"
                        "HIGH_19_36" -> "19-36"
                        "EVEN_NUM" -> "ÇİFT"
                        "ODD_NUM" -> "TEK"
                        "DOZEN" -> "1.DÜZ"
                        "DOZEN_2" -> "2.DÜZ"
                        "DOZEN_3" -> "3.DÜZ"
                        else -> key
                    }
                    val tw = txtPaint.measureText(tag)
                    val rx = (pt.x - tw / 2f - 8f).coerceAtLeast(4f)
                    val ry = (pt.y - 48f).coerceAtLeast(32f)
                    canvas.drawRoundRect(rx, ry - 26f, rx + tw + 16f, ry + 8f, 8f, 8f, bgPaint)
                    canvas.drawText(tag, rx + 8f, ry, txtPaint)
                }
            }
        }

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE,
            PixelFormat.TRANSLUCENT
        )
        previewView = markerView
        runCatching { windowManager?.addView(markerView, params) }
        statusText.text = "${pts.size} kalibrasyon noktası gösteriliyor (3.5 sn)"

        scope.launch {
            delay(3500L)
            previewView?.let { runCatching { windowManager?.removeView(it) } }
            previewView = null
        }
    }

    private fun runAutoCalibration() {
        val s = currentSettings()
        statusText.text = "Masa ekranı taranıyor..."
        scope.launch {
            val bmp = captureFullScreen(hidePanel = true)
            if (bmp == null) {
                statusText.text = "Ekran alınamadı, tekrar dene"
                return@launch
            }
            try {
                val report = UniversalTableScanner.scanAndSave(
                    context = this@RouletteBotService,
                    bitmap = bmp,
                    recognizer = recognizer,
                    settings = s
                )
                statusText.text = report.summary
                appendLog(report.summary)
                if (report.detectedBalance != null) {
                    updateStatsUi(report.detectedBalance)
                }
                showCalibrationPreview()
            } finally {
                if (!bmp.isRecycled) bmp.recycle()
            }
        }
    }

    private fun startManualSteps(steps: List<Pair<String, String>>) {
        val s = currentSettings()
        activeManualSteps = steps
        calibIndex = 0
        statusText.text = "1/${steps.size}: ${steps[0].second}"

        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            setBackgroundColor(Color.parseColor("#2A00E5FF"))
            setPadding(0, 0, 0, 96)
        }

        val hintTxt = TextView(this).apply {
            text = steps[0].second
            setTextColor(Color.WHITE)
            setBackgroundColor(Color.parseColor("#DD0F172A"))
            textSize = 14f
            setTypeface(null, Typeface.BOLD)
            setPadding(28, 18, 28, 18)
        }

        val cancelBtn = Button(this).apply {
            text = "İptal Et"
            setOnClickListener {
                calibView?.let { runCatching { windowManager?.removeView(it) } }
                calibView = null
                statusText.text = "Kalibrasyon iptal edildi"
            }
        }
        container.addView(hintTxt)
        container.addView(cancelBtn)

        container.setOnTouchListener { _, event ->
            if (event.action == MotionEvent.ACTION_DOWN) {
                val key = activeManualSteps[calibIndex].first
                BotPrefs.savePoint(this, s.profileId, key, event.rawX, event.rawY)
                if (key == "RED") {
                    BotPrefs.savePoint(this, s.profileId, "EVEN", event.rawX, event.rawY)
                }
                calibIndex++
                if (calibIndex >= activeManualSteps.size) {
                    statusText.text = "Kalibrasyon kaydedildi!"
                    appendLog("Manuel nokta kaydedildi ($key)")
                    calibView?.let { runCatching { windowManager?.removeView(it) } }
                    calibView = null
                } else {
                    val nextMsg = "${calibIndex + 1}/${activeManualSteps.size}: ${activeManualSteps[calibIndex].second}"
                    statusText.text = nextMsg
                    hintTxt.text = activeManualSteps[calibIndex].second
                }
                true
            } else {
                false
            }
        }

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        )

        calibView?.let { runCatching { windowManager?.removeView(it) } }
        calibView = container
        windowManager?.addView(container, params)
    }

    private fun startBot() {
        val settings = currentSettings()
        isRunning = true
        toggleBtn.text = "Durdur"
        hasPendingBet = false
        chipSelectedOnCurrentTable = false
        updateKeepScreenOn(true)
        updateHeaderSummary()

        appendLog("Başladı: ${settings.botMode.displayName}")
        statusText.text = "Başlatılıyor (${settings.botMode.displayName})..."

        botJob = scope.launch {
            when {
                settings.dryRunMode -> runDryRunLoop()
                settings.botMode == BotMode.SINGLE_TABLE -> runSingleTableLoop()
                else -> runLobbySniperLoop()
            }
        }
    }

    private fun stopBot(reason: String? = null) {
        val wasRunning = isRunning
        isRunning = false
        botJob?.cancel()
        updateKeepScreenOn(false)
        if (::toggleBtn.isInitialized) {
            toggleBtn.text = "Başlat"
        }
        if (reason != null && ::statusText.isInitialized) {
            statusText.text = "Durdu: $reason"
            appendLog("Durdu: $reason")
            if (wasRunning && reason != "Kullanıcı durdurdu") {
                vibrateShort(260L)
            }
        }
        updateHeaderSummary()
    }

    // =========================================================================
    // 1) SANAL TEST DÖNGÜSÜ (DRY-RUN)
    // =========================================================================
    private suspend fun runDryRunLoop() {
        var lastRoll: Int? = null
        while (scope.isActive && isRunning) {
            val s = currentSettings()
            if (StrategyEngine.startBalance <= 0.0) {
                val screenBal = readBalanceAndState(s).balance
                virtualBalance = screenBal ?: 500.0
                StrategyEngine.resetSession(virtualBalance)
            }
            updateStatsUi(virtualBalance)

            val decision = StrategyEngine.nextMove(virtualBalance, s, lastRoll)
            if (decision.shouldStop) {
                stopBot("[TEST] ${decision.reason}")
                return
            }
            if (decision.skipRound) {
                statusText.text = "[TEST] ${decision.reason}"
                delay(2000L)
                continue
            }

            val rolled = Random.nextInt(0, 37)
            lastRoll = rolled
            val netUnits = StrategyEngine.evaluateDryRun(decision.orders, rolled)
            virtualBalance = (virtualBalance + netUnits * s.baseChipValue).coerceAtLeast(0.0)
            StrategyEngine.recordOutcome(won = netUnits > 0, netProfitUnits = netUnits, settings = s)

            statusText.text = "[TEST] Geldi:$rolled | ${decision.summaryLabel()}"
            updateStatsUi(virtualBalance)
            delay(3500L)
        }
    }

    // =========================================================================
    // 2) TEK MASA MODU (VE HİBRİT MODDA MASADA KALMA)
    // =========================================================================
    private suspend fun runSingleTableLoop() {
        var readFailures = 0
        var pendingWaitCount = 0
        var suspiciousBalance: Double? = null

        while (scope.isActive && isRunning) {
            val s = currentSettings()
            val screenData = readBalanceAndState(s)

            if (screenData.connectionError) {
                stopBot("Bağlantı/Oturum uyarısı algılandı")
                return
            }
            if (screenData.bettingClosed) {
                statusText.text = "Bahisler kapalı, çark bekleniyor..."
                delay(2500L)
                continue
            }

            val balance = screenData.balance
            if (balance == null) {
                readFailures++
                statusText.text = "Bakiye okunamadı ($readFailures/3)..."
                if (s.autoRescanOnFail && readFailures >= 3) {
                    readFailures = 0
                    statusText.text = "Ekran otomatik yeniden taranıyor..."
                    val bmp = captureFullScreen(hidePanel = true)
                    if (bmp != null) {
                        try {
                            UniversalTableScanner.scanAndSave(this@RouletteBotService, bmp, recognizer, s)
                        } finally {
                            if (!bmp.isRecycled) bmp.recycle()
                        }
                    }
                }
                delay(3000L)
                continue
            }
            readFailures = 0

            // Tek karelik sahte sıfır / OCR sıçrama koruması
            if (isSuspiciousBalance(balance, s)) {
                val prevSusp = suspiciousBalance
                if (prevSusp == null || abs(prevSusp - balance) > 0.01) {
                    suspiciousBalance = balance
                    statusText.text = "Bakiye doğrulanıyor (%.2f)...".format(balance)
                    delay(2000L)
                    continue
                }
            }
            suspiciousBalance = null

            if (StrategyEngine.startBalance <= 0.0) {
                StrategyEngine.resetSession(balance)
            }

            if (hasPendingBet) {
                val diff = balance - balanceBeforeBet
                if (abs(diff) > 0.001) {
                    val netUnits = (diff / s.baseChipValue).roundToInt()
                    StrategyEngine.recordOutcome(won = diff > 0.0, netProfitUnits = netUnits, settings = s)
                    appendLog(if (diff > 0) "Kazanç: +%.2f".format(diff) else "Kayıp: %.2f".format(diff))
                    hasPendingBet = false
                    pendingWaitCount = 0
                } else {
                    pendingWaitCount++
                    if (pendingWaitCount >= 4) {
                        hasPendingBet = false
                        pendingWaitCount = 0
                        statusText.text = "Bakiye değişmedi, yeni el başlatılıyor..."
                    } else {
                        statusText.text = "Sonuç bekleniyor (%.2f) [%d/4]...".format(balance, pendingWaitCount)
                        delay(3000L)
                        continue
                    }
                }
            }

            updateStatsUi(balance)

            // Tek masada seri bekleme aktifse üst şeridi kontrol et
            val historyNumbers = readCurrentTableHistory()
            val lastRolled = historyNumbers.firstOrNull()

            if (s.singleTableWaitTrigger && StrategyEngine.liveState.stepIndex == 0) {
                val sig = StreakAnalyzer.findBestSignal(historyNumbers, s, s.tableConfirmStreak)
                if (sig == null) {
                    statusText.text = "Seri bekleniyor (Eşik:${s.tableConfirmStreak}) | Son:${historyNumbers.take(5).joinToString(",")}"
                    delay(4000L)
                    continue
                }
                appendLog("Masa sinyali: ${sig.description}")
            }

            val decision = StrategyEngine.nextMove(balance, s, lastRolled)
            if (decision.shouldStop) {
                stopBot(decision.reason)
                return
            }
            if (decision.skipRound) {
                statusText.text = decision.reason
                delay(s.roundDelaySec * 1000L)
                continue
            }

            statusText.text = "${s.strategy.displayName} | ${decision.summaryLabel()}"
            balanceBeforeBet = balance

            placeOrdersOnTable(decision.orders, s)

            hasPendingBet = true
            pendingWaitCount = 0
            delay(jitterDelay(s.roundDelaySec * 1000L, s.naturalTapEnabled))
        }
    }

    // =========================================================================
    // 3) TAM OTOMATİK LOBİ AVCISI (SNIPER + HİBRİT)
    // =========================================================================
    private suspend fun runLobbySniperLoop() {
        var scrollDepth = 0
        var lastSignature = ""
        val maxScrollDepth = 5

        while (scope.isActive && isRunning) {
            val s = currentSettings()
            statusText.text = "Lobi taranıyor (Eşik: Lobi ${s.lobbyPreFilterStreak} / Masa ${s.tableConfirmStreak})..."

            val lobbyBmp = captureFullScreen(hidePanel = true)
            if (lobbyBmp == null) {
                statusText.text = "Lobi ekranı alınamadı, tekrar deneniyor..."
                delay(2000L)
                continue
            }

            val cards = try {
                LobbyScanner.scanLobby(lobbyBmp, recognizer)
            } finally {
                if (!lobbyBmp.isRecycled) lobbyBmp.recycle()
            }

            if (cards.isEmpty()) {
                // Kullanıcı zaten bir masanın içindeyse lobiye çıkmayı dene
                statusText.text = "Lobi kartı bulunamadı — lobi ekranında olduğundan emin ol"
                delay(3000L)
                continue
            }

            val now = System.currentTimeMillis()
            val cooldownMs = s.tableCooldownMin * 60_000L
            val screenSig = cards.joinToString("|") { it.tableName }

            val candidates = cards
                .filter { card ->
                    val cdUntil = tableCooldownMap[card.tableKey] ?: 0L
                    val notCooling = now >= cdUntil
                    val limitOk = card.minBet == null || card.minBet <= s.maxTableMinBet + 0.001
                    notCooling && limitOk && card.numbers.size >= s.lobbyPreFilterStreak
                }
                .mapNotNull { card ->
                    val sig = StreakAnalyzer.findBestSignal(card.numbers, s, s.lobbyPreFilterStreak)
                    if (sig != null) Pair(card, sig) else null
                }
                .sortedWith(
                    compareByDescending<Pair<LobbyScanner.LobbyCard, StreakSignal>> { (card, _) ->
                        if (s.preferFastTables && card.isFastTable) 1 else 0
                    }.thenByDescending { (_, sig) -> sig.streakLength }
                )

            val bestSeen = cards.mapNotNull { c ->
                StreakAnalyzer.findBestSignal(c.numbers, s, 2)?.let { "${c.shortName}:${it.streakLength}" }
            }.take(2).joinToString(" ")

            if (candidates.isEmpty()) {
                statusText.text = "Tarandı: ${cards.size} masa | En iyi: ${bestSeen.ifEmpty { "yok" }}"
                if (screenSig == lastSignature || scrollDepth >= maxScrollDepth) {
                    // En alta inildi -> başa dön
                    statusText.text = "Lobi başına dönülüyor..."
                    repeat(scrollDepth.coerceAtLeast(3)) {
                        if (!isRunning) return
                        performLobbySwipe(scrollDown = false)
                        delay(700L)
                    }
                    scrollDepth = 0
                    lastSignature = ""
                    delay(1200L)
                } else {
                    lastSignature = screenSig
                    performLobbySwipe(scrollDown = true)
                    scrollDepth++
                    delay(1100L)
                }
                continue
            }

            // Aday masa bulundu -> masaya gir ve içeriden doğrula!
            val (targetCard, lobbySignal) = candidates.first()
            statusText.text = "Aday: ${targetCard.shortName} (${lobbySignal.description}) -> Giriliyor..."
            appendLog("Giriş: ${targetCard.shortName} (${lobbySignal.description})")

            performSafeTap(targetCard.tapX, targetCard.tapY, s.naturalTapEnabled)
            chipSelectedOnCurrentTable = false

            // Masa yüklenene kadar bekle (üst şerit okunana kadar en fazla 14 sn)
            var tableNumbers: List<Int> = emptyList()
            for (attempt in 1..6) {
                if (!isRunning) return
                delay(2300L)
                tableNumbers = readCurrentTableHistory()
                if (tableNumbers.size >= 4) break
                statusText.text = "${targetCard.shortName} yükleniyor ($attempt/6)..."
            }

            if (tableNumbers.size < 3) {
                appendLog("${targetCard.shortName}: şerit okunamadı, çıkılıyor")
                tableCooldownMap[targetCard.tableKey] = System.currentTimeMillis() + cooldownMs
                exitTableToLobby(s)
                continue
            }

            // Masa içi kesin doğrulama
            var confirmedSignal = StreakAnalyzer.findBestSignal(tableNumbers, s, s.tableConfirmStreak)

            // Eşik - 1 ise 1 el içeride bekleme kuralı
            if (confirmedSignal == null && s.waitOneIfMinusOne && s.tableConfirmStreak >= 2) {
                val nearSignal = StreakAnalyzer.findBestSignal(tableNumbers, s, s.tableConfirmStreak - 1)
                if (nearSignal != null) {
                    statusText.text = "${targetCard.shortName}: ${nearSignal.streakLength}/${s.tableConfirmStreak} — 1 el bekleniyor..."
                    appendLog("1 el bekleniyor: ${nearSignal.description}")
                    val initialHead = tableNumbers.take(4)
                    for (w in 1..11) {
                        if (!isRunning) return
                        delay(3000L)
                        val updatedNums = readCurrentTableHistory()
                        if (updatedNums.size >= 4 && updatedNums.take(4) != initialHead) {
                            tableNumbers = updatedNums
                            confirmedSignal = StreakAnalyzer.findBestSignal(tableNumbers, s, s.tableConfirmStreak)
                            break
                        }
                    }
                }
            }

            if (confirmedSignal == null) {
                val top5 = tableNumbers.take(5).joinToString(",")
                statusText.text = "${targetCard.shortName}: eşik tutmadı ($top5) -> Lobiye dön"
                appendLog("İptal (${targetCard.shortName}): $top5")
                tableCooldownMap[targetCard.tableKey] = System.currentTimeMillis() + cooldownMs
                exitTableToLobby(s)
                continue
            }

            // Eşik doğrulandı! Masa koordinatlarını otomatik kalibre et
            statusText.text = "ONAYLANDI: ${confirmedSignal.description} | Masa taranıyor..."
            appendLog("ONAY: ${targetCard.shortName} ${confirmedSignal.description}")
            vibrateShort(100L)

            val tableBmp = captureFullScreen(hidePanel = true)
            if (tableBmp != null) {
                try {
                    UniversalTableScanner.scanAndSave(this@RouletteBotService, tableBmp, recognizer, s)
                } finally {
                    if (!tableBmp.isRecycled) tableBmp.recycle()
                }
            }

            // Hibrit mod ise bu masada kal ve seçili stratejiyi uygula
            if (s.botMode == BotMode.HYBRID_FIND_AND_STAY) {
                statusText.text = "Hibrit: ${targetCard.shortName} masasında kalınıyor..."
                runSingleTableLoop()
                return
            }

            // Lobi Avcısı: Karşı bahis + Martingale (galibiyette veya maks katlamada çık)
            val shouldStopAll = executeSniperMartingaleOnTable(targetCard, confirmedSignal)
            tableCooldownMap[targetCard.tableKey] = System.currentTimeMillis() + cooldownMs

            if (shouldStopAll || !isRunning) return

            exitTableToLobby(s)
            delay(1800L)
        }
    }

    /**
     * Masa içinde onaylanan seri için karşı bahis + 2x Martingale uygular.
     * Risk limiti tetiklenirse true döndürür (bot tamamen durur).
     */
    private suspend fun executeSniperMartingaleOnTable(
        card: LobbyScanner.LobbyCard,
        signal: StreakSignal
    ): Boolean {
        StrategyEngine.liveState.sniperStep = 0
        var suspiciousBalance: Double? = null

        while (scope.isActive && isRunning) {
            val s = currentSettings()
            if (StrategyEngine.liveState.sniperStep >= s.maxMartingaleSteps) {
                appendLog("${card.shortName}: Maks katlama (${s.maxMartingaleSteps}) doldu, çıkılıyor")
                return false
            }

            val screenData = readBalanceAndState(s)
            if (screenData.connectionError) {
                stopBot("Bağlantı/Oturum uyarısı algılandı")
                return true
            }
            if (screenData.bettingClosed) {
                statusText.text = "${card.shortName}: Bahisler kapalı, bekleniyor..."
                delay(2500L)
                continue
            }

            val balance = screenData.balance
            if (balance == null) {
                statusText.text = "${card.shortName}: Bakiye bekleniyor..."
                delay(2200L)
                continue
            }

            if (isSuspiciousBalance(balance, s)) {
                val prev = suspiciousBalance
                if (prev == null || abs(prev - balance) > 0.01) {
                    suspiciousBalance = balance
                    delay(2000L)
                    continue
                }
            }
            suspiciousBalance = null

            if (StrategyEngine.startBalance <= 0.0) {
                StrategyEngine.resetSession(balance)
            }
            updateStatsUi(balance)

            val decision = StrategyEngine.nextSniperMove(balance, s, signal)
            if (decision.shouldStop) {
                stopBot(decision.reason)
                return true
            }

            statusText.text = "${card.shortName} | ${decision.reason}"
            val preBetBal = balance
            placeOrdersOnTable(decision.orders, s)

            // Tur sonucunu bekle
            delay(jitterDelay(s.roundDelaySec * 1000L, s.naturalTapEnabled))

            var settled = false
            for (check in 1..5) {
                if (!isRunning) return true
                val after = readBalanceAndState(s).balance
                if (after != null && !isSuspiciousBalance(after, s)) {
                    val diff = after - preBetBal
                    if (abs(diff) > 0.001) {
                        val netUnits = (diff / s.baseChipValue).roundToInt()
                        val won = diff > 0.0
                        StrategyEngine.recordOutcome(won = won, netProfitUnits = netUnits, settings = s)
                        updateStatsUi(after)
                        settled = true

                        StrategyEngine.checkRiskLimits(after, s)?.let { limitStop ->
                            stopBot(limitStop.reason)
                            return true
                        }

                        if (won) {
                            appendLog("GALİBİYET (${card.shortName}): +%.2f -> Lobiye dön".format(diff))
                            statusText.text = "Kazandı (+%.2f)! Lobiye dönülüyor...".format(diff)
                            vibrateShort(120L)
                            return false
                        } else {
                            appendLog("Kayıp Adım ${StrategyEngine.liveState.sniperStep}: %.2f -> 2x".format(diff))
                        }
                        break
                    }
                }
                statusText.text = "${card.shortName}: Sonuç bekleniyor ($check/5)..."
                delay(2800L)
            }

            if (!settled) {
                appendLog("${card.shortName}: Bakiye değişmedi, lobiye dönülüyor")
                return false
            }
        }
        return false
    }

    private suspend fun exitTableToLobby(s: BotSettings) {
        statusText.text = "Lobiye dönülüyor..."
        if (BotPrefs.hasPoint(this, s.profileId, "EXIT_BTN")) {
            val pt = BotPrefs.getPoint(this, s.profileId, "EXIT_BTN", 80f, 140f)
            performSafeTap(pt.x, pt.y, s.naturalTapEnabled)
            delay(2500L)
        } else {
            performGlobalAction(GLOBAL_ACTION_BACK)
            delay(2800L)
            // Hâlâ lobi kartı yoksa bir kez daha geri tuşu gönder (bazı masalar onay/iki geri ister)
            val checkBmp = captureFullScreen(hidePanel = true)
            val hasLobby = if (checkBmp != null) {
                try {
                    LobbyScanner.scanLobby(checkBmp, recognizer).isNotEmpty()
                } finally {
                    if (!checkBmp.isRecycled) checkBmp.recycle()
                }
            } else true
            if (!hasLobby && isRunning) {
                performGlobalAction(GLOBAL_ACTION_BACK)
                delay(2500L)
            }
        }
    }

    private fun isSuspiciousBalance(balance: Double, s: BotSettings): Boolean {
        if (lastKnownBalance <= 5.0) return false
        val jump = abs(balance - lastKnownBalance)
        val maxExpectedJump = max(lastKnownBalance * 0.45, s.baseChipValue * s.maxUnitsCap * 36.0)
        return (balance <= 0.001 && lastKnownBalance > 10.0) || jump > maxExpectedJump
    }

    private suspend fun placeOrdersOnTable(orders: List<BetOrder>, s: BotSettings) {
        if (s.tapChipEveryRound || !chipSelectedOnCurrentTable) {
            if (BotPrefs.hasPoint(this, s.profileId, "chip05")) {
                val chip = BotPrefs.getPoint(this, s.profileId, "chip05", 980f, 1180f)
                performSafeTap(chip.x, chip.y, s.naturalTapEnabled)
                chipSelectedOnCurrentTable = true
                delay(jitterDelay(250L, s.naturalTapEnabled))
            }
        }

        for (order in orders) {
            val pt = resolveBetPoint(s.profileId, order.betType)
            repeat(order.chipTaps) {
                if (!isRunning) return
                performSafeTap(pt.x, pt.y, s.naturalTapEnabled)
                delay(jitterDelay(165L, s.naturalTapEnabled))
            }
        }

        if (s.autoSpinEnabled && BotPrefs.hasPoint(this, s.profileId, "SPIN_BTN")) {
            delay(jitterDelay(320L, s.naturalTapEnabled))
            val spinPt = BotPrefs.getPoint(this, s.profileId, "SPIN_BTN", 940f, 1750f)
            performSafeTap(spinPt.x, spinPt.y, s.naturalTapEnabled)
        }
    }

    private fun resolveBetPoint(profileId: String, betType: BetType): PointF {
        if (BotPrefs.hasPoint(this, profileId, betType.name)) {
            return BotPrefs.getPoint(this, profileId, betType.name, 540f, 920f)
        }
        if (betType == BetType.RED && BotPrefs.hasPoint(this, profileId, "EVEN")) {
            return BotPrefs.getPoint(this, profileId, "EVEN", 200f, 1200f)
        }
        if (betType == BetType.EVEN && BotPrefs.hasPoint(this, profileId, "RED")) {
            return BotPrefs.getPoint(this, profileId, "RED", 200f, 1200f)
        }
        return BotPrefs.getPoint(this, profileId, betType.name, 540f, 920f)
    }

    private suspend fun readCurrentTableHistory(): List<Int> {
        val fullBmp = captureFullScreen(hidePanel = false) ?: return emptyList()
        return try {
            UniversalTableScanner.readTableHistoryStrip(fullBmp, recognizer)
        } finally {
            if (!fullBmp.isRecycled) fullBmp.recycle()
        }
    }

    private fun jitterDelay(baseMs: Long, enabled: Boolean): Long {
        if (!enabled) return baseMs
        val delta = (baseMs * 0.14).toLong().coerceIn(25L, 550L)
        return (baseMs + Random.nextLong(-delta, delta + 1)).coerceAtLeast(80L)
    }

    private fun isPointInsideOverlay(x: Float, y: Float): Boolean {
        val v = overlayView ?: return false
        if (v.visibility != View.VISIBLE || v.width <= 0 || v.height <= 0) return false
        val loc = IntArray(2)
        v.getLocationOnScreen(loc)
        val margin = 20
        return x >= (loc[0] - margin) && x <= (loc[0] + v.width + margin) &&
                y >= (loc[1] - margin) && y <= (loc[1] + v.height + margin)
    }

    private suspend fun performSafeTap(x: Float, y: Float, natural: Boolean) {
        val hideForTap = isPointInsideOverlay(x, y)
        if (hideForTap) {
            overlayView?.visibility = View.INVISIBLE
            delay(90L)
        }

        val fx = if (natural) (x + Random.nextInt(-4, 5)).coerceAtLeast(2f) else x
        val fy = if (natural) (y + Random.nextInt(-4, 5)).coerceAtLeast(2f) else y
        val duration = if (natural) Random.nextLong(45L, 90L) else 60L
        val path = Path().apply { moveTo(fx, fy) }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, duration))
            .build()
        dispatchGesture(gesture, null, null)
        delay(duration + 50L)

        if (hideForTap) {
            overlayView?.visibility = View.VISIBLE
        }
    }

    private suspend fun performLobbySwipe(scrollDown: Boolean) {
        val dm = resources.displayMetrics
        val cx = dm.widthPixels * 0.50f
        val startY = if (scrollDown) dm.heightPixels * 0.78f else dm.heightPixels * 0.28f
        val endY = if (scrollDown) dm.heightPixels * 0.26f else dm.heightPixels * 0.78f
        val duration = 460L
        val path = Path().apply {
            moveTo(cx, startY)
            lineTo(cx, endY)
        }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, duration))
            .build()
        dispatchGesture(gesture, null, null)
        delay(duration + 180L)
    }

    private data class ScreenReadResult(
        val balance: Double?,
        val bettingClosed: Boolean = false,
        val connectionError: Boolean = false
    )

    private suspend fun readBalanceAndState(settings: BotSettings): ScreenReadResult {
        val fullBmp = captureFullScreen(hidePanel = false) ?: return ScreenReadResult(null)
        try {
            val balCenter = BotPrefs.getPoint(this, settings.profileId, "BAL_CENTER", 160f, fullBmp.height * 0.96f)
            val left = (balCenter.x.toInt() - 200).coerceIn(0, fullBmp.width - 1)
            val top = (balCenter.y.toInt() - 55).coerceIn(0, fullBmp.height - 1)
            val width = 400.coerceAtMost(fullBmp.width - left).coerceAtLeast(1)
            val height = 110.coerceAtMost(fullBmp.height - top).coerceAtLeast(1)

            val balCrop = Bitmap.createBitmap(fullBmp, left, top, width, height)
            val visionText = recognizeText(balCrop)
            balCrop.recycle()

            val targetLocalX = balCenter.x - left
            val targetLocalY = balCenter.y - top
            val parsedBalance = extractClosestBalance(visionText, targetLocalX, targetLocalY)

            // Orta bantta bahis kapalı veya bağlantı kesildi uyarısı kontrolü
            val midTop = (fullBmp.height * 0.34f).toInt().coerceIn(0, fullBmp.height - 1)
            val midHeight = (fullBmp.height * 0.28f).toInt().coerceAtMost(fullBmp.height - midTop).coerceAtLeast(1)
            val midCrop = Bitmap.createBitmap(fullBmp, 0, midTop, fullBmp.width, midHeight)
            val midText = (recognizeText(midCrop)?.text ?: "").uppercase()
            midCrop.recycle()

            val connErr = midText.contains("DISCONNECT") ||
                    midText.contains("CONNECTION LOST") ||
                    midText.contains("BAĞLANTI") ||
                    midText.contains("BAGLANTI") ||
                    midText.contains("SESSION EXPIRED") ||
                    midText.contains("OTURUM") ||
                    midText.contains("DECONECTAT")

            val closed = midText.contains("NO MORE BET") ||
                    midText.contains("BAHİSLER KAP") ||
                    midText.contains("BAHISLER KAP") ||
                    midText.contains("PARIURI INCHISE") ||
                    midText.contains("PARIURI ÎNCHISE")

            return ScreenReadResult(
                balance = parsedBalance,
                bettingClosed = closed,
                connectionError = connErr
            )
        } catch (_: Exception) {
            return ScreenReadResult(null)
        } finally {
            if (!fullBmp.isRecycled) fullBmp.recycle()
        }
    }

    private fun extractClosestBalance(visionText: Text?, targetX: Float, targetY: Float): Double? {
        if (visionText == null) return null
        val candidates = mutableListOf<Pair<Float, Double>>()
        for (block in visionText.textBlocks) {
            for (line in block.lines) {
                val parsed = UniversalTableScanner.parseSingleLineBalance(line.text) ?: continue
                val box = line.boundingBox
                val dist = if (box != null) {
                    hypot(box.exactCenterX() - targetX, box.exactCenterY() - targetY)
                } else {
                    9999f
                }
                candidates.add(Pair(dist, parsed))
            }
        }
        return candidates.minByOrNull { it.first }?.second
    }

    private suspend fun captureFullScreen(hidePanel: Boolean): Bitmap? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return null

        val elapsed = System.currentTimeMillis() - lastScreenshotAt
        if (elapsed < 1120L) {
            delay(1120L - elapsed)
        }

        if (hidePanel) {
            overlayView?.visibility = View.INVISIBLE
            delay(260L)
        }

        val result = suspendCancellableCoroutine<Bitmap?> { cont ->
            lastScreenshotAt = System.currentTimeMillis()
            takeScreenshot(
                Display.DEFAULT_DISPLAY,
                mainExecutor,
                object : TakeScreenshotCallback {
                    override fun onSuccess(screenshot: ScreenshotResult) {
                        var swBitmap: Bitmap? = null
                        try {
                            val hw = Bitmap.wrapHardwareBuffer(
                                screenshot.hardwareBuffer,
                                screenshot.colorSpace
                            )
                            swBitmap = hw?.copy(Bitmap.Config.ARGB_8888, false)
                            hw?.recycle()
                        } catch (_: Exception) {
                            swBitmap = null
                        } finally {
                            runCatching { screenshot.hardwareBuffer.close() }
                        }
                        if (cont.isActive) cont.resume(swBitmap)
                    }

                    override fun onFailure(errorCode: Int) {
                        if (cont.isActive) cont.resume(null)
                    }
                }
            )
        }

        if (hidePanel) {
            overlayView?.visibility = View.VISIBLE
        }
        return result
    }

    private suspend fun recognizeText(bitmap: Bitmap): Text? =
        suspendCancellableCoroutine { cont ->
            val image = InputImage.fromBitmap(bitmap, 0)
            recognizer.process(image)
                .addOnSuccessListener { result ->
                    if (cont.isActive) cont.resume(result)
                }
                .addOnFailureListener {
                    if (cont.isActive) cont.resume(null)
                }
        }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {}
    override fun onInterrupt() { stopBot("Sistem servisi kesti") }

    override fun onDestroy() {
        super.onDestroy()
        stopBot()
        scope.cancel()
        overlayView?.let { runCatching { windowManager?.removeView(it) } }
        calibView?.let { runCatching { windowManager?.removeView(it) } }
        previewView?.let { runCatching { windowManager?.removeView(it) } }
    }
}

// =============================================================================
// LOBİ KARTI VE ÇİFT GEÇİŞLİ SAYI ŞERİDİ TARAYICISI
// =============================================================================
object LobbyScanner {

    data class LobbyCard(
        val tableName: String,
        val shortName: String,
        val tableKey: String,
        val minBet: Double?,
        val numbers: List<Int>,
        val tapX: Float,
        val tapY: Float,
        val isFastTable: Boolean
    )

    private data class LineToken(
        val text: String,
        val cx: Float,
        val cy: Float,
        val box: Rect
    )

    private val minBetRegex = Regex("""(\d+(?:[.,]\d{1,2})?)\s*(?:RON|LEI|TL|TRY|EUR|USD|FUN)""", RegexOption.IGNORE_CASE)

    suspend fun scanLobby(fullBmp: Bitmap, recognizer: TextRecognizer): List<LobbyCard> {
        val w = fullBmp.width.toFloat()
        val h = fullBmp.height.toFloat()
        val vision = UniversalTableScanner.runOcr(recognizer, fullBmp) ?: return emptyList()

        val allLines = mutableListOf<LineToken>()
        for (block in vision.textBlocks) {
            for (line in block.lines) {
                val b = line.boundingBox ?: continue
                allLines.add(LineToken(line.text.trim(), b.exactCenterX(), b.exactCenterY(), b))
            }
        }

        // Kartları "Live" / "Exclusiv" rozetleri veya "0,50 RON" alt limit etiketlerinden tespit et
        val anchors = allLines.filter { t ->
            val u = t.text.uppercase()
            t.cy in (h * 0.10f)..(h * 0.88f) && (
                u == "LIVE" || u == "EXCLUSIV" || u == "EXCLUSIVE" || minBetRegex.containsMatchIn(t.text)
            )
        }

        if (anchors.isEmpty()) return emptyList()

        // Sol ve sağ sütundaki aynı karta ait rozetleri (sol üst minBet + sağ üst Live) tek kart olarak grupla
        val cardSlots = mutableListOf<Pair<Int, Float>>() // (col 0=left 1=right, topAnchorY)
        for (a in anchors.sortedBy { it.cy }) {
            val col = if (a.cx < w * 0.50f) 0 else 1
            val exists = cardSlots.any { (c, y) -> c == col && abs(y - a.cy) < h * 0.11f }
            if (!exists) {
                cardSlots.add(Pair(col, a.cy))
            }
        }

        val results = mutableListOf<LobbyCard>()
        val cardWidth = (w * 0.45f).toInt()
        val stripOffsetFromTop = (h * 0.115f).toInt()
        val stripHeight = (h * 0.055f).toInt()

        for ((col, topY) in cardSlots) {
            val cardLeft = if (col == 0) (w * 0.03f).toInt() else (w * 0.51f).toInt()
            val cardRight = (cardLeft + cardWidth).coerceAtMost(fullBmp.width)
            val cardCenterX = (cardLeft + cardRight) * 0.5f

            // Kart içindeki min bahis etiketini oku
            val minBetToken = allLines.firstOrNull { t ->
                t.cx in cardLeft.toFloat()..cardRight.toFloat() &&
                        abs(t.cy - topY) < h * 0.045f &&
                        minBetRegex.containsMatchIn(t.text)
            }
            val minBetVal = minBetToken?.let { t ->
                minBetRegex.find(t.text)?.groupValues?.getOrNull(1)
                    ?.replace(",", ".")?.toDoubleOrNull()
            }

            // Kartın altındaki masa adını bul
            val titleCandidates = allLines.filter { t ->
                t.cx in cardLeft.toFloat()..cardRight.toFloat() &&
                        t.cy in (topY + h * 0.15f)..(topY + h * 0.25f) &&
                        t.text.length >= 4 &&
                        !t.text.uppercase().contains("PRAGMATIC") &&
                        !t.text.uppercase().contains("EVOLUTION") &&
                        !t.text.all { ch -> ch.isDigit() || ch == ' ' }
            }.sortedBy { it.cy }

            val title = titleCandidates.firstOrNull()?.text ?: "Masa_${col}_${topY.toInt()}"
            val shortName = title.take(14)
            val key = title.uppercase().replace(Regex("[^A-Z0-9]"), "")
            val isFast = title.contains("Speed", ignoreCase = true) ||
                    title.contains("Auto", ignoreCase = true) ||
                    title.contains("Mega", ignoreCase = true)

            // Kartın altındaki koyu sayı şeridini kırp ve çift geçişli OCR ile oku
            val stripTop = (topY.toInt() + stripOffsetFromTop).coerceIn(0, fullBmp.height - 10)
            val safeW = (cardRight - cardLeft).coerceAtLeast(10)
            val safeH = stripHeight.coerceAtMost(fullBmp.height - stripTop).coerceAtLeast(10)
            if (safeW < 40 || safeH < 18) continue

            val stripCrop = Bitmap.createBitmap(fullBmp, cardLeft, stripTop, safeW, safeH)
            val numbers = try {
                UniversalTableScanner.readDualPassStripNumbers(stripCrop, recognizer)
            } finally {
                if (!stripCrop.isRecycled) stripCrop.recycle()
            }

            val tapY = (topY + h * 0.08f).coerceIn(h * 0.12f, h * 0.86f)
            results.add(
                LobbyCard(
                    tableName = title,
                    shortName = shortName,
                    tableKey = key.ifEmpty { "M_${col}_${topY.toInt()}" },
                    minBet = minBetVal,
                    numbers = numbers,
                    tapX = cardCenterX,
                    tapY = tapY,
                    isFastTable = isFast
                )
            )
        }

        return results
    }
}

// =============================================================================
// EVRENSEL MASA TARAYICISI, SATIR BAZLI BAKİYE & KOYU KIRMIZI OCR GÜÇLENDİRİCİ
// =============================================================================
object UniversalTableScanner {

    data class ScanReport(
        val foundCount: Int,
        val detectedBalance: Double?,
        val summary: String
    )

    private data class DetectedToken(
        val raw: String,
        val centerX: Float,
        val centerY: Float,
        val box: Rect
    )

    private val timeRegex = Regex("""\b\d{1,2}:\d{2}(?::\d{2})?\b""")
    private val longIdRegex = Regex("""\b\d{9,}\b""")
    private val moneyRegex = Regex(
        """\d{1,3}(?:[ .,]\d{3})+[.,]\d{1,2}|\d+[.,]\d{1,2}|\d{1,3}(?:[ .,]\d{3})+|\d+"""
    )

    /**
     * Koyu zemindeki koyu kırmızı ve yeşil sayıları beyazlaştırıp 2x büyüterek
     * hem orijinal 2x hem de güçlendirilmiş 2x OCR sonuçlarını X konumuna göre birleştirir.
     */
    suspend fun readDualPassStripNumbers(stripBmp: Bitmap, recognizer: TextRecognizer): List<Int> {
        val scaledOrig = Bitmap.createScaledBitmap(
            stripBmp,
            (stripBmp.width * 2).coerceAtLeast(2),
            (stripBmp.height * 2).coerceAtLeast(2),
            true
        )
        val boosted = withContext(Dispatchers.Default) {
            createColorBoostedStrip(scaledOrig)
        }

        val found = mutableListOf<Pair<Float, Int>>()
        try {
            val v1 = runOcr(recognizer, scaledOrig)
            collectRouletteNumbers(v1, found)

            val v2 = runOcr(recognizer, boosted)
            val pass2 = mutableListOf<Pair<Float, Int>>()
            collectRouletteNumbers(v2, pass2)

            // Pass 2'den gelen ve Pass 1'de eksik olan (özellikle koyu kırmızı) sayıları ekle
            for ((x2, n2) in pass2) {
                val alreadyClose = found.any { (x1, _) -> abs(x1 - x2) < 26f }
                if (!alreadyClose) {
                    found.add(Pair(x2, n2))
                }
            }
        } finally {
            if (!scaledOrig.isRecycled) scaledOrig.recycle()
            if (!boosted.isRecycled) boosted.recycle()
        }

        return found.sortedBy { it.first }.map { it.second }
    }

    private fun createColorBoostedStrip(src: Bitmap): Bitmap {
        val w = src.width
        val h = src.height
        val pixels = IntArray(w * h)
        src.getPixels(pixels, 0, w, 0, 0, w, h)

        for (i in pixels.indices) {
            val px = pixels[i]
            val r = Color.red(px)
            val g = Color.green(px)
            val b = Color.blue(px)

            val isWhite = r > 145 && g > 145 && b > 145
            val isDarkRedDigit = r in 65..210 && r > (g * 1.55f) && r > (b * 1.55f)
            val isGreenDigit = g in 75..220 && g > (r * 1.35f) && g > (b * 1.35f)

            pixels[i] = if (isWhite || isDarkRedDigit || isGreenDigit) {
                Color.WHITE
            } else {
                Color.BLACK
            }
        }
        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        out.setPixels(pixels, 0, w, 0, 0, w, h)
        return out
    }

    private fun collectRouletteNumbers(vision: Text?, out: MutableList<Pair<Float, Int>>) {
        if (vision == null) return
        for (block in vision.textBlocks) {
            for (line in block.lines) {
                for (el in line.elements) {
                    val b = el.boundingBox ?: continue
                    val digits = el.text.replace(Regex("[^0-9]"), "")
                    if (digits.isEmpty() || digits.length > 2) continue
                    val num = digits.toIntOrNull() ?: continue
                    if (num in 0..36) {
                        out.add(Pair(b.exactCenterX(), num))
                    }
                }
            }
        }
    }

    /**
     * Açık rulet masasının üst kısmındaki uzun geçmiş sayı şeridini okur.
     */
    suspend fun readTableHistoryStrip(fullBmp: Bitmap, recognizer: TextRecognizer): List<Int> {
        val h = fullBmp.height
        val w = fullBmp.width
        // Üst %2 ile %19 arasındaki bantta geçmiş şeridini tara (farklı sağlayıcı yerleşimleri için)
        val top = (h * 0.025f).toInt().coerceIn(0, h - 20)
        val stripH = (h * 0.145f).toInt().coerceAtMost(h - top).coerceAtLeast(20)
        val crop = Bitmap.createBitmap(fullBmp, 0, top, w, stripH)
        try {
            // En çok 0..36 sayısının yan yana dizildiği yatay satırı bul
            val scaled = Bitmap.createScaledBitmap(crop, w, stripH, true)
            val v1 = runOcr(recognizer, scaled)
            val rows = mutableMapOf<Int, MutableList<Pair<Float, Int>>>()
            if (v1 != null) {
                for (block in v1.textBlocks) {
                    for (line in block.lines) {
                        val lb = line.boundingBox ?: continue
                        val bucket = (lb.exactCenterY() / 36f).toInt()
                        for (el in line.elements) {
                            val eb = el.boundingBox ?: continue
                            val digits = el.text.replace(Regex("[^0-9]"), "")
                            val num = if (digits.length in 1..2) digits.toIntOrNull() else null
                            if (num != null && num in 0..36) {
                                val list = rows.getOrPut(bucket) { mutableListOf() }
                                list.add(Pair(eb.exactCenterX(), num))
                            }
                        }
                    }
                }
            }
            if (!scaled.isRecycled) scaled.recycle()

            val bestRow = rows.entries.maxByOrNull { it.value.size }
            if (bestRow != null && bestRow.value.size >= 3) {
                // O satırı daraltıp çift geçişli OCR ile koyu kırmızı sayıları da yakala
                val rowCenterY = bestRow.key * 36 + 18
                val rTop = (rowCenterY - 28).coerceIn(0, crop.height - 10)
                val rH = 56.coerceAtMost(crop.height - rTop).coerceAtLeast(10)
                val tightRow = Bitmap.createBitmap(crop, 0, rTop, crop.width, rH)
                return try {
                    val dual = readDualPassStripNumbers(tightRow, recognizer)
                    if (dual.size >= bestRow.value.size) dual
                    else bestRow.value.sortedBy { it.first }.map { it.second }
                } finally {
                    if (!tightRow.isRecycled) tightRow.recycle()
                }
            }
            return readDualPassStripNumbers(crop, recognizer)
        } finally {
            if (!crop.isRecycled) crop.recycle()
        }
    }

    suspend fun scanAndSave(
        context: Context,
        bitmap: Bitmap,
        recognizer: TextRecognizer,
        settings: BotSettings
    ): ScanReport {
        val w = bitmap.width.toFloat()
        val h = bitmap.height.toFloat()
        val profile = settings.profileId

        val fullVision = runOcr(recognizer, bitmap) ?: return ScanReport(
            0, null, "OCR başarısız oldu, tekrar dene"
        )

        val elements = mutableListOf<DetectedToken>()
        val lines = mutableListOf<DetectedToken>()
        for (block in fullVision.textBlocks) {
            for (line in block.lines) {
                line.boundingBox?.let { b ->
                    lines.add(DetectedToken(line.text.trim(), b.exactCenterX(), b.exactCenterY(), b))
                }
                for (el in line.elements) {
                    el.boundingBox?.let { b ->
                        elements.add(DetectedToken(el.text.trim(), b.exactCenterX(), b.exactCenterY(), b))
                    }
                }
            }
        }

        var foundCount = 0

        // 1) 1..36 sayı ızgarasını tespit et
        val gridNumbers = mutableMapOf<Int, DetectedToken>()
        for (el in elements) {
            if (el.centerY < h * 0.16f || el.centerY > h * 0.90f) continue
            val clean = el.raw.replace(Regex("[^0-9]"), "")
            val num = clean.toIntOrNull() ?: continue
            if (num in 1..36) {
                val existing = gridNumbers[num]
                if (existing == null || el.box.height() > existing.box.height()) {
                    gridNumbers[num] = el
                }
            }
        }

        var gridLeft = w * 0.30f
        var gridRight = w * 0.80f
        var gridTop = h * 0.28f
        var gridBottom = h * 0.84f
        var cellW = w * 0.14f
        var cellH = h * 0.045f
        var originX = gridLeft + cellW * 0.5f
        var originY = gridTop + cellH * 0.5f
        var gridFound = false

        if (gridNumbers.size >= 4) {
            val horizStepsX = mutableListOf<Float>()
            val vertStepsY = mutableListOf<Float>()
            val entries = gridNumbers.entries.toList()

            for (i in entries.indices) {
                for (j in i + 1 until entries.size) {
                    val n1 = entries[i].key
                    val p1 = entries[i].value
                    val n2 = entries[j].key
                    val p2 = entries[j].value

                    val r1 = (n1 - 1) / 3
                    val c1 = (n1 - 1) % 3
                    val r2 = (n2 - 1) / 3
                    val c2 = (n2 - 1) % 3

                    if (r1 == r2 && c1 != c2) {
                        val dx = (p2.centerX - p1.centerX) / (c2 - c1)
                        if (dx > 15f) horizStepsX.add(dx)
                    }
                    if (c1 == c2 && r1 != r2) {
                        val dy = (p2.centerY - p1.centerY) / (r2 - r1)
                        if (dy > 15f) vertStepsY.add(dy)
                    }
                }
            }

            if (horizStepsX.isNotEmpty() && vertStepsY.isNotEmpty()) {
                cellW = median(horizStepsX)
                cellH = median(vertStepsY)
                originX = median(entries.map { (n, p) -> p.centerX - ((n - 1) % 3) * cellW })
                originY = median(entries.map { (n, p) -> p.centerY - ((n - 1) / 3) * cellH })

                gridLeft = originX - cellW * 0.5f
                gridRight = originX + cellW * 2.5f
                gridTop = originY - cellH * 0.5f
                gridBottom = originY + cellH * 11.5f
                gridFound = true
            }
        }

        // 2) İç bahis koordinatlarını kaydet
        if (gridFound) {
            fun cellPt(row: Float, col: Float) = PointF(originX + col * cellW, originY + row * cellH)

            val zeroToken = elements.firstOrNull {
                it.raw == "0" && it.centerY in (gridTop - cellH * 1.8f)..(gridTop + cellH * 0.3f) &&
                        it.centerX in (gridLeft - cellW * 0.3f)..(gridRight + cellW * 0.3f)
            }
            val zeroPt = if (zeroToken != null) PointF(zeroToken.centerX, zeroToken.centerY)
            else cellPt(-0.9f, 1f)
            BotPrefs.savePoint(context, profile, "ZERO", zeroPt.x, zeroPt.y)

            BotPrefs.savePoint(context, profile, "STRAIGHT", cellPt(5f, 1f).x, cellPt(5f, 1f).y)
            BotPrefs.savePoint(context, profile, "SPLIT", cellPt(4f, 1.5f).x, cellPt(4f, 1.5f).y)
            BotPrefs.savePoint(context, profile, "CORNER", cellPt(8.5f, 0.5f).x, cellPt(8.5f, 0.5f).y)

            val streetX = if (gridRight < w * 0.90f) originX + 2.48f * cellW else originX - 0.48f * cellW
            BotPrefs.savePoint(context, profile, "STREET", streetX, originY + 6f * cellH)
            BotPrefs.savePoint(context, profile, "SIX_LINE", streetX, originY + 4.5f * cellH)

            foundCount += 6
        }

        // 3) Dış bahisler (Kırmızı, Siyah, 1-18, 19-36, Tek, Çift, 1.-2.-3. Düzine)
        val outsideMap = mutableMapOf<String, PointF>()
        extractOutsideLabels(lines, outsideMap, gridTop - cellH, gridBottom + cellH)

        if (!outsideMap.containsKey("DOZEN") || !outsideMap.containsKey("DOZEN_2") || !outsideMap.containsKey("HIGH_19_36")) {
            val leftW = (gridLeft - 2f).toInt().coerceIn(0, bitmap.width)
            if (leftW > 40) {
                scanRotatedStrip(bitmap, recognizer, 0, gridTop.toInt(), leftW, (gridBottom - gridTop).toInt(), 270f, outsideMap)
            }
            val rightX = gridRight.toInt().coerceIn(0, bitmap.width - 1)
            val rightW = (bitmap.width - rightX).coerceAtLeast(0)
            if (rightW > 40) {
                scanRotatedStrip(bitmap, recognizer, rightX, gridTop.toInt(), rightW, (gridBottom - gridTop).toInt(), 270f, outsideMap)
            }
        }

        val redPoint = withContext(Dispatchers.Default) {
            findRedDiamondPoint(bitmap, gridLeft, gridTop, gridBottom, cellW, cellH)
        }
        if (redPoint != null) {
            outsideMap["RED"] = redPoint
            outsideMap["EVEN"] = redPoint
        }

        if (gridFound) {
            val outerColX = outsideMap["RED"]?.x
                ?: outsideMap["LOW_1_18"]?.x
                ?: outsideMap["HIGH_19_36"]?.x
                ?: (gridLeft - cellW * 0.85f).coerceAtLeast(w * 0.08f)

            val dozenColX = outsideMap["DOZEN"]?.x
                ?: outsideMap["DOZEN_2"]?.x
                ?: outsideMap["DOZEN_3"]?.x
                ?: if (w - gridRight > cellW * 0.8f) gridRight + cellW * 0.55f else (gridLeft - cellW * 0.55f)

            if ("LOW_1_18" !in outsideMap) outsideMap["LOW_1_18"] = PointF(outerColX, originY + 0.5f * cellH)
            if ("EVEN_NUM" !in outsideMap) outsideMap["EVEN_NUM"] = PointF(outerColX, originY + 2.5f * cellH)
            if ("RED" !in outsideMap) outsideMap["RED"] = PointF(outerColX, originY + 4.5f * cellH)
            if ("EVEN" !in outsideMap) outsideMap["EVEN"] = outsideMap["RED"]!!
            if ("BLACK" !in outsideMap) {
                val redY = outsideMap["RED"]!!.y
                outsideMap["BLACK"] = PointF(outerColX, (redY + 2.0f * cellH).coerceAtMost(gridBottom - cellH))
            }
            if ("ODD_NUM" !in outsideMap) outsideMap["ODD_NUM"] = PointF(outerColX, originY + 8.5f * cellH)
            if ("HIGH_19_36" !in outsideMap) outsideMap["HIGH_19_36"] = PointF(outerColX, originY + 10.5f * cellH)

            if ("DOZEN" !in outsideMap) outsideMap["DOZEN"] = PointF(dozenColX, originY + 1.5f * cellH)
            if ("DOZEN_2" !in outsideMap) outsideMap["DOZEN_2"] = PointF(dozenColX, originY + 5.5f * cellH)
            if ("DOZEN_3" !in outsideMap) outsideMap["DOZEN_3"] = PointF(dozenColX, originY + 9.5f * cellH)
        }

        for ((k, pt) in outsideMap) {
            BotPrefs.savePoint(context, profile, k, pt.x, pt.y)
            foundCount++
        }

        // 4) Bakiye konumu (BAL_CENTER) bul
        val balResult = findBalancePoint(lines, w, h)
        if (balResult != null) {
            BotPrefs.savePoint(context, profile, "BAL_CENTER", balResult.first.x, balResult.first.y)
            foundCount++
        }

        // 5) Taban Fiş (chip05) bul
        val chipPt = findChipPoint(elements, settings.baseChipValue, gridLeft, gridRight, gridTop, gridBottom, h)
        if (chipPt != null) {
            BotPrefs.savePoint(context, profile, "chip05", chipPt.x, chipPt.y)
            foundCount++
        }

        // 6) Demo/RNG Spin tuşu metinliyse kaydet
        val spinToken = lines.firstOrNull { l ->
            val u = l.raw.uppercase()
            (u == "SPIN" || u == "DÖNDÜR" || u == "DONDUR" || u.contains("TEKRARLA VE DÖNDÜR")) &&
                    l.centerY > h * 0.55f
        }
        if (spinToken != null) {
            BotPrefs.savePoint(context, profile, "SPIN_BTN", spinToken.centerX, spinToken.centerY)
        }

        val balStr = balResult?.second?.let { "%.2f".format(it) } ?: "bulunamadı"
        val gridMsg = if (gridFound) "Izgara OK" else "Izgara eksik"
        val chipMsg = if (chipPt != null) "Fiş OK" else "Fiş yok"
        return ScanReport(
            foundCount = foundCount,
            detectedBalance = balResult?.second,
            summary = "Oto: $gridMsg | $chipMsg | Bal: $balStr"
        )
    }

    private fun extractOutsideLabels(
        tokens: List<DetectedToken>,
        out: MutableMap<String, PointF>,
        minY: Float,
        maxY: Float
    ) {
        for (t in tokens) {
            if (t.centerY < minY || t.centerY > maxY) continue
            val u = t.raw.uppercase().replace(" ", "")
            when {
                u.contains("1ST12") || u == "1-12" || u == "P12" ->
                    if ("DOZEN" !in out) out["DOZEN"] = PointF(t.centerX, t.centerY)
                u.contains("2ND12") || u == "13-24" || u == "M12" ->
                    if ("DOZEN_2" !in out) out["DOZEN_2"] = PointF(t.centerX, t.centerY)
                u.contains("3RD12") || u == "25-36" || u == "D12" ->
                    if ("DOZEN_3" !in out) out["DOZEN_3"] = PointF(t.centerX, t.centerY)
                u.contains("1-18") || u.contains("1TO18") ->
                    if ("LOW_1_18" !in out) out["LOW_1_18"] = PointF(t.centerX, t.centerY)
                u.contains("19-36") || u.contains("19TO36") ->
                    if ("HIGH_19_36" !in out) out["HIGH_19_36"] = PointF(t.centerX, t.centerY)
                u == "EVEN" || u == "ÇİFT" || u == "CIFT" || u == "PAR" ->
                    if ("EVEN_NUM" !in out) out["EVEN_NUM"] = PointF(t.centerX, t.centerY)
                u == "ODD" || u == "TEK" || u == "IMPAR" ->
                    if ("ODD_NUM" !in out) out["ODD_NUM"] = PointF(t.centerX, t.centerY)
            }
        }
    }

    private suspend fun scanRotatedStrip(
        fullBmp: Bitmap,
        recognizer: TextRecognizer,
        cropX: Int,
        cropY: Int,
        cropW: Int,
        cropH: Int,
        degrees: Float,
        out: MutableMap<String, PointF>
    ) {
        val safeX = cropX.coerceIn(0, fullBmp.width - 1)
        val safeY = cropY.coerceIn(0, fullBmp.height - 1)
        val safeW = cropW.coerceAtMost(fullBmp.width - safeX).coerceAtLeast(1)
        val safeH = cropH.coerceAtMost(fullBmp.height - safeY).coerceAtLeast(1)
        if (safeW < 20 || safeH < 40) return

        val sub = Bitmap.createBitmap(fullBmp, safeX, safeY, safeW, safeH)
        val matrix = Matrix().apply { postRotate(degrees) }
        val rotated = Bitmap.createBitmap(sub, 0, 0, sub.width, sub.height, matrix, true)
        sub.recycle()

        try {
            val vision = runOcr(recognizer, rotated) ?: return
            for (block in vision.textBlocks) {
                for (line in block.lines) {
                    val b = line.boundingBox ?: continue
                    val rx = b.exactCenterX()
                    val ry = b.exactCenterY()
                    val origX = safeX + (safeW - 1f - ry)
                    val origY = safeY + rx
                    val u = line.text.uppercase().replace(" ", "")
                    when {
                        u.contains("1ST") || u.contains("1-12") ->
                            if ("DOZEN" !in out) out["DOZEN"] = PointF(origX, origY)
                        u.contains("2ND") || u.contains("13-24") ->
                            if ("DOZEN_2" !in out) out["DOZEN_2"] = PointF(origX, origY)
                        u.contains("3RD") || u.contains("25-36") ->
                            if ("DOZEN_3" !in out) out["DOZEN_3"] = PointF(origX, origY)
                        u.contains("1-18") || u == "118" ->
                            if ("LOW_1_18" !in out) out["LOW_1_18"] = PointF(origX, origY)
                        u.contains("19-36") || u.contains("1936") ->
                            if ("HIGH_19_36" !in out) out["HIGH_19_36"] = PointF(origX, origY)
                        u.contains("EVEN") || u.contains("PAR") ->
                            if ("EVEN_NUM" !in out) out["EVEN_NUM"] = PointF(origX, origY)
                        u.contains("ODD") || u.contains("IMPAR") ->
                            if ("ODD_NUM" !in out) out["ODD_NUM"] = PointF(origX, origY)
                    }
                }
            }
        } finally {
            if (!rotated.isRecycled) rotated.recycle()
        }
    }

    private fun findRedDiamondPoint(
        bmp: Bitmap,
        gridLeft: Float,
        gridTop: Float,
        gridBottom: Float,
        cellW: Float,
        cellH: Float
    ): PointF? {
        val scanLeft = (gridLeft - cellW * 2.4f).toInt().coerceIn(0, bmp.width - 1)
        val scanRight = (gridLeft - cellW * 0.15f).toInt().coerceIn(scanLeft, bmp.width - 1)
        val scanTop = (gridTop + cellH * 3.0f).toInt().coerceIn(0, bmp.height - 1)
        val scanBottom = (gridTop + cellH * 7.5f).toInt().coerceIn(scanTop, minOf(bmp.height - 1, gridBottom.toInt()))

        if (scanRight - scanLeft < 15 || scanBottom - scanTop < 20) return null

        val hsv = FloatArray(3)
        var sumX = 0L
        var sumY = 0L
        var count = 0

        var y = scanTop
        while (y < scanBottom) {
            var x = scanLeft
            while (x < scanRight) {
                val px = bmp.getPixel(x, y)
                Color.RGBToHSV(Color.red(px), Color.green(px), Color.blue(px), hsv)
                val isRed = (hsv[0] <= 16f || hsv[0] >= 344f) && hsv[1] >= 0.48f && hsv[2] >= 0.32f
                if (isRed) {
                    sumX += x
                    sumY += y
                    count++
                }
                x += 3
            }
            y += 3
        }

        return if (count >= 25) PointF(sumX.toFloat() / count, sumY.toFloat() / count) else null
    }

    private fun findBalancePoint(
        lines: List<DetectedToken>,
        w: Float,
        h: Float
    ): Pair<PointF, Double>? {
        val labelTokens = lines.filter { t ->
            val u = t.raw.uppercase()
            (t.centerY > h * 0.80f || t.centerY < h * 0.12f) && (
                u.contains("BAKİYE") || u.contains("BAKIYE") || u.contains("BALANCE") ||
                u.contains("SOLD") || u.contains("CREDIT") || u.contains("CASH")
            )
        }

        for (lbl in labelTokens) {
            val sameLineVal = parseSingleLineBalance(lbl.raw)
            if (sameLineVal != null) {
                return Pair(PointF(lbl.centerX, lbl.centerY), sameLineVal)
            }
            val nearby = lines
                .filter {
                    it !== lbl &&
                    abs(it.centerX - lbl.centerX) < w * 0.25f &&
                    it.centerY in (lbl.centerY - h * 0.03f)..(lbl.centerY + h * 0.08f)
                }
                .sortedBy { hypot(it.centerX - lbl.centerX, it.centerY - lbl.centerY) }

            for (cand in nearby) {
                val parsed = parseSingleLineBalance(cand.raw)
                if (parsed != null) {
                    return Pair(PointF(cand.centerX, cand.centerY), parsed)
                }
            }
        }

        val bottomMoney = lines
            .filter { it.centerY > h * 0.86f && it.centerX < w * 0.42f }
            .sortedBy { it.centerX }
        for (cand in bottomMoney) {
            val parsed = parseSingleLineBalance(cand.raw)
            if (parsed != null) {
                return Pair(PointF(cand.centerX, cand.centerY), parsed)
            }
        }
        return null
    }

    private fun findChipPoint(
        elements: List<DetectedToken>,
        targetChipVal: Double,
        gridLeft: Float,
        gridRight: Float,
        gridTop: Float,
        gridBottom: Float,
        h: Float
    ): PointF? {
        val candidates = mutableListOf<Pair<Double, DetectedToken>>()
        val allowedChips = listOf(0.1, 0.2, 0.25, 0.5, 1.0, 2.0, 5.0, 10.0, 25.0, 50.0, 100.0)

        for (el in elements) {
            val inGrid = el.centerX in gridLeft..gridRight && el.centerY in gridTop..gridBottom
            if (inGrid || el.centerY < h * 0.35f || el.centerY > h * 0.91f) continue

            val cleaned = el.raw.replace(",", ".").replace(" ", "")
            val value = cleaned.toDoubleOrNull() ?: continue
            if (allowedChips.any { abs(it - value) < 0.001 }) {
                candidates.add(Pair(value, el))
            }
        }

        if (candidates.isEmpty()) return null
        val exact = candidates.minByOrNull { abs(it.first - targetChipVal) }
        return exact?.second?.let { PointF(it.centerX, it.centerY) }
    }

    /**
     * Satır bazlı bakiye ayrıştırıcı: saat (01:59), oturum ID'si (925900...),
     * masa limiti (0.10 / 3 000.00) ve WIN/BET satırlarını kesin olarak eler.
     */
    fun parseSingleLineBalance(rawLine: String): Double? {
        if (rawLine.isBlank()) return null
        val trimmed = rawLine.trim()
        val upper = trimmed.uppercase()

        if (trimmed.contains("/")) return null
        if (timeRegex.containsMatchIn(trimmed)) return null

        val hasBalanceLabel = upper.contains("BALANCE") || upper.contains("BAKİYE") ||
                upper.contains("BAKIYE") || upper.contains("SOLD") || upper.contains("CREDIT")
        val hasOtherLabel = upper.contains("WIN") || upper.contains("BET") ||
                upper.contains("BAHİS") || upper.contains("BAHIS") ||
                upper.contains("KAZAN") || upper.contains("PARIU")
        if (hasOtherLabel && !hasBalanceLabel) return null

        val cleaned = trimmed
            .replace(longIdRegex, " ")
            .replace("€", " ")
            .replace("₺", " ")
            .replace("$", " ")
            .replace("£", " ")
            .replace(Regex("(?i)(FUN|LEI|RON|EUR|USD|TRY|TL|BAKİYEN|BAKİYE|BAKIYE|BALANCE|SOLD|CREDIT|CASH|WIN|BET)"), " ")

        val matches = moneyRegex.findAll(cleaned).map { it.value.trim() }.toList()
        if (matches.isEmpty()) return null

        val bestCandidate = matches.maxByOrNull { cand ->
            val hasDecimal = cand.contains('.') || cand.contains(',')
            (if (hasDecimal) 100 else 0) + cand.count { it.isDigit() }
        } ?: return null

        val noSpaces = bestCandidate.replace(" ", "")
        val lastDot = noSpaces.lastIndexOf('.')
        val lastComma = noSpaces.lastIndexOf(',')

        val normalized = when {
            lastDot != -1 && lastComma != -1 -> {
                if (lastDot > lastComma) noSpaces.replace(",", "")
                else noSpaces.replace(".", "").replace(",", ".")
            }
            lastComma != -1 -> {
                val decimals = noSpaces.length - lastComma - 1
                if (decimals in 1..2 && noSpaces.count { it == ',' } == 1) {
                    noSpaces.replace(",", ".")
                } else {
                    noSpaces.replace(",", "")
                }
            }
            lastDot != -1 -> {
                val decimals = noSpaces.length - lastDot - 1
                if (decimals in 1..2 && noSpaces.count { it == '.' } == 1) {
                    noSpaces
                } else if (decimals == 3 && noSpaces.length > 4) {
                    noSpaces.replace(".", "")
                } else {
                    noSpaces
                }
            }
            else -> noSpaces
        }

        return normalized.toDoubleOrNull()
    }

    private fun median(values: List<Float>): Float {
        val sorted = values.sorted()
        val mid = sorted.size / 2
        return if (sorted.size % 2 == 1) sorted[mid] else (sorted[mid - 1] + sorted[mid]) / 2f
    }

    suspend fun runOcr(recognizer: TextRecognizer, bmp: Bitmap): Text? =
        suspendCancellableCoroutine { cont ->
            recognizer.process(InputImage.fromBitmap(bmp, 0))
                .addOnSuccessListener { if (cont.isActive) cont.resume(it) }
                .addOnFailureListener { if (cont.isActive) cont.resume(null) }
        }
}
