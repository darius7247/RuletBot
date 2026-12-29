package com.example.ruletbot

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Context
import android.graphics.*
import android.os.Build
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

    private lateinit var headerTitle: TextView
    private lateinit var statusText: TextView
    private lateinit var statsText: TextView
    private lateinit var toggleBtn: Button
    private lateinit var bodyContainer: LinearLayout

    private val recognizer: TextRecognizer =
        TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)

    private var lastScreenshotAt = 0L
    private var virtualBalance = 1000.0
    private var lastKnownBalance = 0.0
    private var hasPendingBet = false
    private var balanceBeforeBet = 0.0

    private val manualCalibSteps = listOf(
        "chip05" to "Taban fişine dokun (örn. 0.5)",
        "ZERO" to "0 (Sıfır) kutusunun ortasına dokun",
        "STRAIGHT" to "Tek Sayı (35:1) ortasına dokun (örn. 17)",
        "SPLIT" to "İkili (17:1) iki sayı çizgisine dokun",
        "STREET" to "Üçlü (11:1) dış kenar çizgisine dokun",
        "CORNER" to "Dörtlü (8:1) '+' köşesine dokun",
        "SIX_LINE" to "Altılı (5:1) 13-18 dış köşesine dokun",
        "DOZEN" to "1. Düzine (1st 12) ortasına dokun",
        "DOZEN_2" to "2. Düzine (2nd 12) ortasına dokun",
        "HIGH_19_36" to "19-36 kutusunun ortasına dokun",
        "EVEN" to "Kırmızı / Siyah (1:1) kutusuna dokun",
        "BAL_CENTER" to "Bakiye yazısının tam ortasına dokun"
    )
    private var calibIndex = 0

    override fun onServiceConnected() {
        super.onServiceConnected()
        showOverlay()
    }

    private fun currentSettings(): BotSettings = BotPrefs.loadSettings(this)

    private fun showOverlay() {
        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#E60F172A"))
            setPadding(20, 14, 20, 16)
        }

        // Sürüklenebilir üst çubuk + küçültme butonu
        val headerRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(Color.parseColor("#FF1E293B"))
            setPadding(14, 8, 10, 8)
        }

        headerTitle = TextView(this).apply {
            text = "≡ RuletBot v2.0"
            setTextColor(Color.parseColor("#38BDF8"))
            textSize = 13f
            setTypeface(null, Typeface.BOLD)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }

        val collapseBtn = TextView(this).apply {
            text = "  −  "
            setTextColor(Color.WHITE)
            textSize = 15f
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
        headerRow.addView(collapseBtn)

        // Sürükleme dinleyicisi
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
            setPadding(0, 10, 0, 0)
        }

        statusText = TextView(this).apply {
            text = "Hazır — Oto Kalibre ile tara"
            setTextColor(Color.WHITE)
            textSize = 12f
        }

        statsText = TextView(this).apply {
            text = "Bakiye: - | K/Z: 0.00 | El: 0"
            setTextColor(Color.parseColor("#CBD5E1"))
            textSize = 11f
            setPadding(0, 4, 0, 8)
        }

        toggleBtn = Button(this).apply {
            text = "Başlat"
            textSize = 12f
            setOnClickListener {
                if (isRunning) {
                    stopBot()
                } else {
                    startBot()
                }
            }
        }

        val autoCalibBtn = Button(this).apply {
            text = "Oto Kalibre (Tara)"
            textSize = 12f
            setOnClickListener {
                stopBot()
                runAutoCalibration()
            }
        }

        val rowSmall = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
        }

        val manualCalibBtn = Button(this).apply {
            text = "Manuel"
            textSize = 11f
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            setOnClickListener {
                stopBot()
                startManualCalibration()
            }
        }

        val resetBtn = Button(this).apply {
            text = "Sıfırla"
            textSize = 11f
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            setOnClickListener {
                stopBot()
                StrategyEngine.resetSession(0.0)
                virtualBalance = 1000.0
                hasPendingBet = false
                statsText.text = "Bakiye: - | K/Z: 0.00 | El: 0"
                statusText.text = "Oturum sıfırlandı"
                updateHeaderSummary()
            }
        }

        rowSmall.addView(manualCalibBtn)
        rowSmall.addView(resetBtn)

        bodyContainer.addView(statusText)
        bodyContainer.addView(statsText)
        bodyContainer.addView(toggleBtn)
        bodyContainer.addView(autoCalibBtn)
        bodyContainer.addView(rowSmall)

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
    }

    private fun updateHeaderSummary() {
        val s = currentSettings()
        val modeTag = if (s.dryRunMode) "TEST" else "CANLI"
        headerTitle.text = if (isCollapsed) {
            val balStr = if (lastKnownBalance > 0.0) "%.1f".format(lastKnownBalance) else "-"
            "≡ $modeTag | $balStr"
        } else {
            "≡ RuletBot v2 ($modeTag)"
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

    private fun runAutoCalibration() {
        val s = currentSettings()
        statusText.text = "Ekran taranıyor..."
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
                if (report.detectedBalance != null) {
                    updateStatsUi(report.detectedBalance)
                }
            } finally {
                if (!bmp.isRecycled) bmp.recycle()
            }
        }
    }

    private fun startManualCalibration() {
        val s = currentSettings()
        calibIndex = 0
        statusText.text = "1/${manualCalibSteps.size}: ${manualCalibSteps[0].second}"

        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            setBackgroundColor(Color.parseColor("#2A00E5FF"))
            setPadding(0, 0, 0, 90)
        }

        val cancelBtn = Button(this).apply {
            text = "Kalibrasyonu İptal Et"
            setOnClickListener {
                calibView?.let { runCatching { windowManager?.removeView(it) } }
                calibView = null
                statusText.text = "Manuel kalibrasyon iptal edildi"
            }
        }
        container.addView(cancelBtn)

        container.setOnTouchListener { _, event ->
            if (event.action == MotionEvent.ACTION_DOWN) {
                val key = manualCalibSteps[calibIndex].first
                BotPrefs.savePoint(this, s.profileId, key, event.rawX, event.rawY)
                calibIndex++
                if (calibIndex >= manualCalibSteps.size) {
                    statusText.text = "Manuel kalibrasyon tamamlandı!"
                    calibView?.let { runCatching { windowManager?.removeView(it) } }
                    calibView = null
                } else {
                    statusText.text = "${calibIndex + 1}/${manualCalibSteps.size}: ${manualCalibSteps[calibIndex].second}"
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

        calibView = container
        windowManager?.addView(container, params)
    }

    private fun startBot() {
        val settings = currentSettings()
        isRunning = true
        toggleBtn.text = "Durdur"
        hasPendingBet = false
        updateHeaderSummary()
        statusText.text = "Başlatılıyor (${settings.strategy.displayName})..."

        botJob = scope.launch {
            var readFailures = 0

            while (isActive && isRunning) {
                val s = currentSettings()

                if (s.dryRunMode) {
                    runDryRunStep(s)
                    delay(4000L)
                    continue
                }

                // 1. Ekranı oku: bakiye ve bahis durumu kontrolü
                val screenData = readBalanceAndState(s)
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
                        statusText.text = "Bakiye konumu yeniden taranıyor..."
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

                // İlk turda başlangıç bakiyesini kaydet
                if (StrategyEngine.startBalance <= 0.0) {
                    StrategyEngine.resetSession(balance)
                }

                // Önceki elde bahis konulduysa sonucu değerlendir
                if (hasPendingBet) {
                    val diff = balance - balanceBeforeBet
                    if (abs(diff) > 0.001) {
                        val netUnits = (diff / s.baseChipValue).roundToInt()
                        StrategyEngine.recordOutcome(won = diff > 0.0, netProfitUnits = netUnits, settings = s)
                        hasPendingBet = false
                    } else {
                        // Bakiye henüz güncellenmemiş olabilir, kısa süre daha bekle
                        statusText.text = "Sonuç bekleniyor (Bakiye: %.2f)...".format(balance)
                        delay(3000L)
                        continue
                    }
                }

                updateStatsUi(balance)

                // 2. Stratejiden sonraki hamleyi al
                val decision = StrategyEngine.nextMove(balance, s)
                if (decision.shouldStop) {
                    statusText.text = "Durdu: ${decision.reason}"
                    stopBot()
                    break
                }

                statusText.text = "${s.strategy.displayName} | ${decision.summaryLabel()}"
                balanceBeforeBet = balance

                // 3. Fişi seç ve bahisleri yerleştir
                val chip = BotPrefs.getPoint(this@RouletteBotService, s.profileId, "chip05", 980f, 1180f)
                performTap(chip.x, chip.y, s.naturalTapEnabled)
                delay(jitterDelay(260L, s.naturalTapEnabled))

                for (order in decision.orders) {
                    val pt = BotPrefs.getPoint(this@RouletteBotService, s.profileId, order.betType.name, 540f, 920f)
                    repeat(order.chipTaps) {
                        if (!isRunning) return@launch
                        performTap(pt.x, pt.y, s.naturalTapEnabled)
                        delay(jitterDelay(170L, s.naturalTapEnabled))
                    }
                }

                // Demo/RNG masalarda Spin/Döndür tuşu aktifse bas
                if (s.autoSpinEnabled && BotPrefs.hasPoint(this@RouletteBotService, s.profileId, "SPIN_BTN")) {
                    delay(jitterDelay(320L, s.naturalTapEnabled))
                    val spinPt = BotPrefs.getPoint(this@RouletteBotService, s.profileId, "SPIN_BTN", 940f, 1750f)
                    performTap(spinPt.x, spinPt.y, s.naturalTapEnabled)
                }

                hasPendingBet = true
                delay(jitterDelay(s.roundDelaySec * 1000L, s.naturalTapEnabled))
            }
        }
    }

    private suspend fun runDryRunStep(s: BotSettings) {
        if (StrategyEngine.startBalance <= 0.0) {
            val screenBal = readBalanceAndState(s).balance
            virtualBalance = screenBal ?: 1000.0
            StrategyEngine.resetSession(virtualBalance)
        }
        updateStatsUi(virtualBalance)

        val decision = StrategyEngine.nextMove(virtualBalance, s)
        if (decision.shouldStop) {
            statusText.text = "[TEST] Durdu: ${decision.reason}"
            stopBot()
            return
        }

        val rolled = Random.nextInt(0, 37)
        val netUnits = StrategyEngine.evaluateDryRun(decision.orders, rolled)
        virtualBalance += netUnits * s.baseChipValue
        StrategyEngine.recordOutcome(won = netUnits > 0, netProfitUnits = netUnits, settings = s)

        statusText.text = "[TEST] Geldi:$rolled | ${decision.summaryLabel()}"
        updateStatsUi(virtualBalance)
    }

    private fun stopBot() {
        isRunning = false
        botJob?.cancel()
        if (::toggleBtn.isInitialized) {
            toggleBtn.text = "Başlat"
        }
        updateHeaderSummary()
    }

    private fun jitterDelay(baseMs: Long, enabled: Boolean): Long {
        if (!enabled) return baseMs
        val delta = (baseMs * 0.15).toLong().coerceIn(25L, 600L)
        return (baseMs + Random.nextLong(-delta, delta + 1)).coerceAtLeast(80L)
    }

    private fun performTap(x: Float, y: Float, natural: Boolean) {
        val fx = if (natural) (x + Random.nextInt(-4, 5)).coerceAtLeast(1f) else x
        val fy = if (natural) (y + Random.nextInt(-4, 5)).coerceAtLeast(1f) else y
        val duration = if (natural) Random.nextLong(45L, 95L) else 60L
        val path = Path().apply { moveTo(fx, fy) }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, duration))
            .build()
        dispatchGesture(gesture, null, null)
    }

    private data class ScreenReadResult(
        val balance: Double?,
        val bettingClosed: Boolean = false
    )

    private suspend fun readBalanceAndState(settings: BotSettings): ScreenReadResult {
        val fullBmp = captureFullScreen(hidePanel = false) ?: return ScreenReadResult(null)
        try {
            val balCenter = BotPrefs.getPoint(this, settings.profileId, "BAL_CENTER", 220f, fullBmp.height * 0.94f)
            val left = (balCenter.x.toInt() - 260).coerceIn(0, fullBmp.width - 1)
            val top = (balCenter.y.toInt() - 90).coerceIn(0, fullBmp.height - 1)
            val width = 520.coerceAtMost(fullBmp.width - left).coerceAtLeast(1)
            val height = 180.coerceAtMost(fullBmp.height - top).coerceAtLeast(1)

            val balCrop = Bitmap.createBitmap(fullBmp, left, top, width, height)
            val balText = recognizeText(balCrop)?.text ?: ""
            balCrop.recycle()

            val parsedBalance = UniversalTableScanner.parseBalanceText(balText)

            // Bahis kapalı yazısı kontrolü (ekranın orta bandı)
            val midTop = (fullBmp.height * 0.35f).toInt().coerceIn(0, fullBmp.height - 1)
            val midHeight = (fullBmp.height * 0.25f).toInt().coerceAtMost(fullBmp.height - midTop).coerceAtLeast(1)
            val midCrop = Bitmap.createBitmap(fullBmp, 0, midTop, fullBmp.width, midHeight)
            val midText = (recognizeText(midCrop)?.text ?: "").uppercase()
            midCrop.recycle()

            val closed = midText.contains("NO MORE BET") ||
                    midText.contains("BAHİSLER KAP") ||
                    midText.contains("BAHISLER KAP") ||
                    midText.contains("PARIURI INCHISE") ||
                    midText.contains("PARIURI ÎNCHISE")

            return ScreenReadResult(balance = parsedBalance, bettingClosed = closed)
        } catch (_: Exception) {
            return ScreenReadResult(null)
        } finally {
            if (!fullBmp.isRecycled) fullBmp.recycle()
        }
    }

    private suspend fun captureFullScreen(hidePanel: Boolean): Bitmap? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return null

        // Android takeScreenshot hız sınırını (1 sn) aşmamak için koruma
        val elapsed = System.currentTimeMillis() - lastScreenshotAt
        if (elapsed < 1150L) {
            delay(1150L - elapsed)
        }

        if (hidePanel) {
            overlayView?.visibility = View.INVISIBLE
            delay(280L)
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
    override fun onInterrupt() { stopBot() }

    override fun onDestroy() {
        super.onDestroy()
        stopBot()
        scope.cancel()
        overlayView?.let { runCatching { windowManager?.removeView(it) } }
        calibView?.let { runCatching { windowManager?.removeView(it) } }
    }
}

/**
 * Evrensel Masa Adaptasyon Motoru:
 * Farklı rulet sağlayıcılarında (Playtech, Evoplay, Evolution, Pragmatic vb.)
 * 1-36 ızgara geometrisi, 90°/270° döndürülmüş metinler, HSV renk taraması ve çoklu bakiye
 * biçimlerini kullanarak tüm kalibrasyon noktalarını otomatik bulur.
 */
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

        // 1) 1..36 sayı ızgarasını tespit et (üst %14 geçmiş şeridi ve alt %10 bakiye çubuğu hariç)
        val gridNumbers = mutableMapOf<Int, DetectedToken>()
        for (el in elements) {
            if (el.centerY < h * 0.14f || el.centerY > h * 0.90f) continue
            val clean = el.raw.replace(Regex("[^0-9]"), "")
            val num = clean.toIntOrNull() ?: continue
            if (num in 1..36) {
                // Aynı sayı birden fazla göründüyse daha ortadaki / makul boyutlu olanı al
                val existing = gridNumbers[num]
                if (existing == null || el.box.height() > existing.box.height()) {
                    gridNumbers[num] = el
                }
            }
        }

        var gridLeft = w * 0.30f
        var gridRight = w * 0.80f
        var gridTop = h * 0.25f
        var gridBottom = h * 0.82f
        var cellW = w * 0.14f
        var cellH = h * 0.045f
        var originX = gridLeft + cellW * 0.5f
        var originY = gridTop + cellH * 0.5f
        var isVertical = true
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
                isVertical = true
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

        // 2) İç bahis koordinatlarını matematiksel olarak kaydet
        if (gridFound && isVertical) {
            fun cellPt(row: Float, col: Float) = PointF(originX + col * cellW, originY + row * cellH)

            // ZERO (0)
            val zeroToken = elements.firstOrNull {
                it.raw == "0" && it.centerY in (gridTop - cellH * 1.8f)..(gridTop + cellH * 0.3f) &&
                        it.centerX in (gridLeft - cellW * 0.3f)..(gridRight + cellW * 0.3f)
            }
            val zeroPt = if (zeroToken != null) PointF(zeroToken.centerX, zeroToken.centerY)
            else cellPt(-0.9f, 1f)
            BotPrefs.savePoint(context, profile, "ZERO", zeroPt.x, zeroPt.y)

            // STRAIGHT (17 - orta kutu)
            val straightPt = cellPt(5f, 1f)
            BotPrefs.savePoint(context, profile, "STRAIGHT", straightPt.x, straightPt.y)

            // SPLIT (14 ile 15 arası çizgi)
            val splitPt = cellPt(4f, 1.5f)
            BotPrefs.savePoint(context, profile, "SPLIT", splitPt.x, splitPt.y)

            // CORNER (25, 26, 28, 29 kesişim '+' köşesi)
            val cornerPt = cellPt(8.5f, 0.5f)
            BotPrefs.savePoint(context, profile, "CORNER", cornerPt.x, cornerPt.y)

            // STREET (19-20-21 dış kenarı) & SIX_LINE (13-18 dış köşesi)
            val streetX = if (gridRight < w * 0.90f) originX + 2.48f * cellW else originX - 0.48f * cellW
            BotPrefs.savePoint(context, profile, "STREET", streetX, originY + 6f * cellH)
            BotPrefs.savePoint(context, profile, "SIX_LINE", streetX, originY + 4.5f * cellH)

            foundCount += 6
        }

        // 3) Dış bahisler: Önce normal (0°), eksik varsa yan sütunları 270° çevirip OCR yap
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

        // Kırmızı baklava (EVEN 1:1) için HSV renk taraması
        val redPoint = findRedDiamondPoint(bitmap, gridLeft, gridTop, gridBottom, cellW, cellH)
        if (redPoint != null) {
            outsideMap["EVEN"] = redPoint
        }

        // Eksik dış bahisler için geometrik yedek
        if (gridFound) {
            val redColX = outsideMap["EVEN"]?.x ?: (gridLeft - cellW * 1.15f).coerceAtLeast(w * 0.08f)
            val dozenColX = outsideMap["DOZEN"]?.x
                ?: outsideMap["DOZEN_2"]?.x
                ?: outsideMap["DOZEN_3"]?.x
                ?: if (gridLeft > cellW * 1.3f) gridLeft - cellW * 0.55f else gridRight + cellW * 0.55f

            outsideMap.putIfAbsent("EVEN", PointF(redColX, originY + 4.5f * cellH))
            outsideMap.putIfAbsent("DOZEN", PointF(dozenColX, originY + 1.5f * cellH))
            outsideMap.putIfAbsent("DOZEN_2", PointF(dozenColX, originY + 5.5f * cellH))
            outsideMap.putIfAbsent("DOZEN_3", PointF(dozenColX, originY + 9.5f * cellH))
            outsideMap.putIfAbsent("HIGH_19_36", PointF(redColX, originY + 10.5f * cellH))
        }

        for ((k, pt) in outsideMap) {
            BotPrefs.savePoint(context, profile, k, pt.x, pt.y)
            foundCount++
        }

        // 4) Bakiye konumu (BAL_CENTER) bul
        val balResult = findBalancePoint(lines, elements, w, h)
        if (balResult != null) {
            BotPrefs.savePoint(context, profile, "BAL_CENTER", balResult.first.x, balResult.first.y)
            foundCount++
        }

        // 5) Taban Fiş (chip05) bul
        val chipPt = findChipPoint(elements, settings.baseChipValue, gridLeft, gridRight, gridTop, gridBottom, w, h)
        if (chipPt != null) {
            BotPrefs.savePoint(context, profile, "chip05", chipPt.x, chipPt.y)
            foundCount++
        }

        // 6) Demo/RNG Spin tuşu varsa kaydet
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
                    out.putIfAbsent("DOZEN", PointF(t.centerX, t.centerY))
                u.contains("2ND12") || u == "13-24" || u == "M12" ->
                    out.putIfAbsent("DOZEN_2", PointF(t.centerX, t.centerY))
                u.contains("3RD12") || u == "25-36" || u == "D12" ->
                    out.putIfAbsent("DOZEN_3", PointF(t.centerX, t.centerY))
                u.contains("19-36") || u.contains("19TO36") ->
                    out.putIfAbsent("HIGH_19_36", PointF(t.centerX, t.centerY))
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
                    // 270° CW (90° CCW) ters dönüşümü
                    val origX = safeX + (safeW - 1f - ry)
                    val origY = safeY + rx
                    val u = line.text.uppercase().replace(" ", "")
                    when {
                        u.contains("1ST") || u.contains("1-12") ->
                            out.putIfAbsent("DOZEN", PointF(origX, origY))
                        u.contains("2ND") || u.contains("13-24") ->
                            out.putIfAbsent("DOZEN_2", PointF(origX, origY))
                        u.contains("3RD") || u.contains("25-36") ->
                            out.putIfAbsent("DOZEN_3", PointF(origX, origY))
                        u.contains("19-36") || u.contains("1936") ->
                            out.putIfAbsent("HIGH_19_36", PointF(origX, origY))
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

        return if (count >= 25) {
            PointF(sumX.toFloat() / count, sumY.toFloat() / count)
        } else {
            null
        }
    }

    private fun findBalancePoint(
        lines: List<DetectedToken>,
        elements: List<DetectedToken>,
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

        // Bakiye etiketine en yakın sayısal değeri bul
        for (lbl in labelTokens) {
            val sameLineVal = parseBalanceText(lbl.raw)
            if (sameLineVal != null) {
                return Pair(PointF(lbl.centerX, lbl.centerY), sameLineVal)
            }
            val nearby = lines
                .filter { it !== lbl && abs(it.centerX - lbl.centerX) < w * 0.28f && abs(it.centerY - lbl.centerY) < h * 0.10f }
                .sortedBy { hypot(it.centerX - lbl.centerX, it.centerY - lbl.centerY) }
            for (cand in nearby) {
                val parsed = parseBalanceText(cand.raw)
                if (parsed != null) {
                    return Pair(PointF(cand.centerX, cand.centerY), parsed)
                }
            }
        }

        // Etiket bulunamazsa ekranın en alt sol/orta kısmındaki ilk para birimli/ondalıklı tutarı al
        val bottomMoney = lines
            .filter { it.centerY > h * 0.86f && it.centerX < w * 0.55f }
            .sortedBy { it.centerX }
        for (cand in bottomMoney) {
            val parsed = parseBalanceText(cand.raw)
            if (parsed != null) {
                return Pair(PointF(cand.centerX, cand.centerY), parsed)
            }
        }

        // Son çare: tüm elementlerde alt kısımdaki ilk sayı
        val fallbackEl = elements.firstOrNull { it.centerY > h * 0.88f && parseBalanceText(it.raw) != null }
        if (fallbackEl != null) {
            val v = parseBalanceText(fallbackEl.raw)
            if (v != null) return Pair(PointF(fallbackEl.centerX, fallbackEl.centerY), v)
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
        w: Float,
        h: Float
    ): PointF? {
        val candidates = mutableListOf<Pair<Double, DetectedToken>>()
        val allowedChips = listOf(0.1, 0.2, 0.25, 0.5, 1.0, 2.0, 5.0, 10.0, 25.0, 50.0, 100.0)

        for (el in elements) {
            // Sayı ızgarasının içi, üst geçmiş şeridi ve alt bakiye satırını hariç tut
            val inGrid = el.centerX in gridLeft..gridRight && el.centerY in gridTop..gridBottom
            if (inGrid || el.centerY < h * 0.35f || el.centerY > h * 0.91f) continue

            val cleaned = el.raw.replace(",", ".").replace(" ", "")
            val value = cleaned.toDoubleOrNull() ?: continue
            if (allowedChips.any { abs(it - value) < 0.001 }) {
                candidates.add(Pair(value, el))
            }
        }

        if (candidates.isEmpty()) return null

        // Önce kullanıcının seçtiği taban fişe en yakın olanı seç
        val exact = candidates.minByOrNull { abs(it.first - targetChipVal) }
        return exact?.second?.let { PointF(it.centerX, it.centerY) }
    }

    /**
     * Evrensel Bakiye Ayrıştırıcı:
     * "9,999.50 €", "50 000.00 FUN", "1.250,50 ₺", "200,50 LEI", "1000" gibi tüm formatları doğru okur.
     */
    fun parseBalanceText(rawText: String): Double? {
        if (rawText.isBlank()) return null

        val cleaned = rawText
            .replace("€", " ")
            .replace("₺", " ")
            .replace("$", " ")
            .replace("£", " ")
            .replace(Regex("(?i)(FUN|LEI|RON|EUR|USD|TRY|TL|BAKİYEN|BAKİYE|BAKIYE|BALANCE|SOLD|WIN|BET)"), " ")

        val matches = Regex("\\d[\\d\\s.,]*\\d|\\d+").findAll(cleaned).toList()
        if (matches.isEmpty()) return null

        // En anlamlı (ondalıklı veya en uzun) bakiye adayını seç
        val bestCandidate = matches
            .map { it.value.trim() }
            .filter { it.isNotEmpty() && it.length <= 16 }
            .maxByOrNull { cand ->
                val hasSep = cand.contains('.') || cand.contains(',')
                (if (hasSep) 100 else 0) + cand.count { it.isDigit() }
            } ?: return null

        val noSpaces = bestCandidate.replace(Regex("\\s+"), "")
        val lastDot = noSpaces.lastIndexOf('.')
        val lastComma = noSpaces.lastIndexOf(',')

        val normalized = when {
            lastDot != -1 && lastComma != -1 -> {
                if (lastDot > lastComma) {
                    // Örn: 9,999.50
                    noSpaces.replace(",", "")
                } else {
                    // Örn: 1.250,50
                    noSpaces.replace(".", "").replace(",", ".")
                }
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

    private suspend fun runOcr(recognizer: TextRecognizer, bmp: Bitmap): Text? =
        suspendCancellableCoroutine { cont ->
            recognizer.process(InputImage.fromBitmap(bmp, 0))
                .addOnSuccessListener { if (cont.isActive) cont.resume(it) }
                .addOnFailureListener { if (cont.isActive) cont.resume(null) }
        }
}
