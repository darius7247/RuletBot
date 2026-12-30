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
import android.widget.ScrollView
import android.widget.TextView
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.Text
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.TextRecognizer
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import kotlinx.coroutines.*
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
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
    private var isCurtainOn = false

    private var windowManager: WindowManager? = null
    private var overlayView: View? = null
    private var overlayParams: WindowManager.LayoutParams? = null
    private var calibView: View? = null
    private var previewView: View? = null
    private var curtainView: View? = null
    private var blackBoxView: View? = null

    private lateinit var headerTitle: TextView
    private lateinit var miniToggleBtn: TextView
    private lateinit var curtainBtn: TextView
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
    private val blackBoxLogs = ArrayDeque<String>()
    private val tableCooldownMap = mutableMapOf<String, Long>()
    private val timeFmt = SimpleDateFormat("HH:mm:ss", Locale.getDefault())

    private val fullManualSteps = listOf(
        "chip05" to "Taban fişine dokun (örn. 0.50)",
        "BAL_CENTER" to "Bakiye sayısının tam ortasına dokun",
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
        val stamped = "[${timeFmt.format(Date())}] $msg"
        if (blackBoxLogs.size >= 25) blackBoxLogs.removeFirst()
        blackBoxLogs.addLast(stamped)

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

    private fun fullScreenOverlayParams(touchable: Boolean): WindowManager.LayoutParams {
        val baseFlags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
        val flags = if (touchable) baseFlags else (baseFlags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE)
        return WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            flags,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }
    }

    private fun toggleStealthCurtain() {
        isCurtainOn = !isCurtainOn
        if (isCurtainOn) {
            val cv = View(this).apply {
                setBackgroundColor(Color.parseColor("#E6000000"))
            }
            curtainView?.let { runCatching { windowManager?.removeView(it) } }
            curtainView = cv
            runCatching { windowManager?.addView(cv, fullScreenOverlayParams(touchable = false)) }
            // Kontrol paneli perdenin üstünde kalsın diye yeniden üste al
            overlayView?.let { ov ->
                overlayParams?.let { op ->
                    runCatching {
                        windowManager?.removeView(ov)
                        windowManager?.addView(ov, op)
                    }
                }
            }
            curtainBtn.setBackgroundColor(Color.parseColor("#0284C7"))
            appendLog("AMOLED Gizli Perde açıldı")
        } else {
            curtainView?.let { runCatching { windowManager?.removeView(it) } }
            curtainView = null
            curtainBtn.setBackgroundColor(Color.parseColor("#334155"))
            appendLog("Gizli Perde kapatıldı")
        }
    }

    private fun showBlackBoxDialog() {
        blackBoxView?.let { runCatching { windowManager?.removeView(it) } }

        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#F20F172A"))
            setPadding(32, 36, 32, 36)
        }
        box.addView(TextView(this).apply {
            text = "Kara Kutu — Son Teşhis Kayıtları"
            setTextColor(Color.parseColor("#38BDF8"))
            textSize = 15f
            setTypeface(null, Typeface.BOLD)
            setPadding(0, 0, 0, 14)
        })
        val scroll = ScrollView(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 620
            )
        }
        val tv = TextView(this).apply {
            text = if (blackBoxLogs.isEmpty()) "Henüz kayıt yok." else blackBoxLogs.joinToString("\n")
            setTextColor(Color.parseColor("#E2E8F0"))
            textSize = 11.5f
        }
        scroll.addView(tv)
        box.addView(scroll)

        box.addView(Button(this).apply {
            text = "Kapat"
            setOnClickListener {
                blackBoxView?.let { runCatching { windowManager?.removeView(it) } }
                blackBoxView = null
            }
        })

        val params = WindowManager.LayoutParams(
            (resources.displayMetrics.widthPixels * 0.90f).toInt(),
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply { gravity = Gravity.CENTER }

        blackBoxView = box
        runCatching { windowManager?.addView(box, params) }
    }

    private fun showOverlay() {
        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#E60F172A"))
            setPadding(16, 10, 16, 12)
        }

        val headerRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(Color.parseColor("#FF1E293B"))
            setPadding(10, 8, 8, 8)
        }

        headerTitle = TextView(this).apply {
            text = "≡ v4.0 OTONOM"
            setTextColor(Color.parseColor("#38BDF8"))
            textSize = 12f
            setTypeface(null, Typeface.BOLD)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }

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

        curtainBtn = TextView(this).apply {
            text = " ☾ "
            setTextColor(Color.WHITE)
            textSize = 14f
            setBackgroundColor(Color.parseColor("#334155"))
            setPadding(8, 4, 8, 4)
            setOnClickListener { toggleStealthCurtain() }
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
        headerRow.addView(View(this).apply { layoutParams = LinearLayout.LayoutParams(6, 1) })
        headerRow.addView(curtainBtn)
        headerRow.addView(View(this).apply { layoutParams = LinearLayout.LayoutParams(6, 1) })
        headerRow.addView(collapseBtn)

        var initX = 0; var initY = 0; var touchX = 0f; var touchY = 0f
        headerRow.setOnTouchListener { _, event ->
            val p = overlayParams ?: return@setOnTouchListener false
            when (event.action) {
                MotionEvent.ACTION_DOWN -> { initX = p.x; initY = p.y; touchX = event.rawX; touchY = event.rawY; true }
                MotionEvent.ACTION_MOVE -> {
                    p.x = (initX + (event.rawX - touchX).toInt()).coerceAtLeast(0)
                    p.y = (initY + (event.rawY - touchY).toInt()).coerceAtLeast(0)
                    runCatching { windowManager?.updateViewLayout(overlayView, p) }
                    true
                }
                MotionEvent.ACTION_UP -> { BotPrefs.savePanelPos(this, p.x, p.y); true }
                else -> false
            }
        }

        bodyContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, 8, 0, 0)
        }

        statusText = TextView(this).apply {
            text = "Hazır — 2 Nokta (1-36) veya Oto Kalibre yap"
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
            text = "• v4.0 Otonom Beyin hazır"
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
        scanRow.addView(smallBtn("Oto Kalibre") { stopBot(); runAutoCalibration() })
        scanRow.addView(smallBtn("2 Nokta (1-36)") { stopBot(); startTwoPointCalibration() })
        scanRow.addView(smallBtn("Noktalar") { showCalibrationPreview() })

        val quickCalibRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        quickCalibRow.addView(smallBtn("Bakiye") {
            stopBot()
            startManualSteps(listOf("BAL_CENTER" to "Bakiye sayısının tam ortasına dokun"))
        })
        quickCalibRow.addView(smallBtn("Fiş") {
            stopBot()
            startManualSteps(listOf("chip05" to "Taban fişine (örn. 0.5) tam ortadan dokun"))
        })
        quickCalibRow.addView(smallBtn("Spin ▶") {
            stopBot()
            startManualSteps(listOf("SPIN_BTN" to "Oyunun Döndür/Spin tuşuna dokun"))
        })
        quickCalibRow.addView(smallBtn("Çıkış ←") {
            stopBot()
            startManualSteps(listOf("EXIT_BTN" to "Lobiye çıkış (←/X) tuşuna dokun"))
        })

        val bottomRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        bottomRow.addView(smallBtn("Tam Manuel") { stopBot(); startManualSteps(fullManualSteps) })
        bottomRow.addView(smallBtn("Kara Kutu") { showBlackBoxDialog() })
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
        textSize = 10f
        setPadding(6, 4, 6, 4)
        minHeight = 0
        minimumHeight = 74
        layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        setOnClickListener { onClick() }
    }

    private fun updateHeaderSummary() {
        val s = currentSettings()
        val modeTag = when {
            s.dryRunMode -> "TEST"
            s.botMode == BotMode.AUTONOMOUS_BRAIN -> "OTONOM"
            s.botMode == BotMode.LOBBY_SNIPER -> "AVCI"
            s.botMode == BotMode.HYBRID_FIND_AND_STAY -> "HİBRİT"
            else -> "MASA"
        }
        headerTitle.text = if (isCollapsed) {
            val balStr = if (lastKnownBalance > 0.0) "%.2f".format(lastKnownBalance) else "-"
            "≡ $modeTag | $balStr"
        } else {
            "≡ v4.0 ($modeTag • ${s.profileId})"
        }
        if (::miniToggleBtn.isInitialized) {
            miniToggleBtn.text = if (isRunning) "  ■  " else "  ▶  "
            miniToggleBtn.setBackgroundColor(Color.parseColor(if (isRunning) "#DC2626" else "#16A34A"))
        }
    }

    private fun updateStatsUi(currentBal: Double) {
        lastKnownBalance = currentBal
        val net = if (StrategyEngine.startBalance > 0.0) currentBal - StrategyEngine.startBalance else 0.0
        val sign = if (net >= 0.0) "+" else ""
        val brainTag = StrategyEngine.liveState.activeBrainTag
        statsText.text = "Bal: %.2f | K/Z: %s%.2f | %dG/%dK | %s".format(
            currentBal, sign, net, StrategyEngine.totalWins, StrategyEngine.totalLosses, brainTag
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

    /**
     * Çentik/durum çubuğu kayması SIFIRLANMIŞ nokta önizlemesi.
     */
    private fun showCalibrationPreview() {
        val s = currentSettings()
        val pts = BotPrefs.getAllSavedPoints(this, s.profileId)
        if (pts.isEmpty()) {
            statusText.text = "Kayıtlı nokta yok — 2 Nokta (1-36) veya Oto Kalibre yap"
            return
        }
        previewView?.let { runCatching { windowManager?.removeView(it) } }

        val markerView = object : View(this) {
            private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
            private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE; strokeWidth = 4f; color = Color.WHITE
            }
            private val txtPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.WHITE; textSize = 24f; typeface = Typeface.DEFAULT_BOLD
            }
            private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.parseColor("#CC0F172A")
            }
            private val loc = IntArray(2)

            override fun onDraw(canvas: Canvas) {
                super.onDraw(canvas)
                getLocationOnScreen(loc)
                val ox = loc[0].toFloat()
                val oy = loc[1].toFloat()

                for ((key, pt) in pts) {
                    val dx = pt.x - ox
                    val dy = pt.y - oy
                    dotPaint.color = when (key) {
                        "BAL_CENTER" -> Color.parseColor("#22C55E")
                        "chip05" -> Color.parseColor("#F59E0B")
                        "SPIN_BTN", "EXIT_BTN" -> Color.parseColor("#A855F7")
                        "RED" -> Color.parseColor("#EF4444")
                        "BLACK" -> Color.parseColor("#64748B")
                        else -> Color.parseColor("#38BDF8")
                    }
                    canvas.drawCircle(dx, dy, 14f, dotPaint)
                    canvas.drawCircle(dx, dy, 14f, ringPaint)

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
                    val rx = (dx - tw / 2f - 6f).coerceAtLeast(4f)
                    val ry = (dy - 24f).coerceAtLeast(30f)
                    canvas.drawRoundRect(rx, ry - 24f, rx + tw + 12f, ry + 6f, 6f, 6f, bgPaint)
                    canvas.drawText(tag, rx + 6f, ry, txtPaint)
                }
            }
        }

        previewView = markerView
        runCatching { windowManager?.addView(markerView, fullScreenOverlayParams(touchable = false)) }
        statusText.text = "${pts.size} nokta gösteriliyor (profil: ${s.profileId})"

        scope.launch {
            delay(3500L)
            previewView?.let { runCatching { windowManager?.removeView(it) } }
            previewView = null
        }
    }

    /**
     * 2 Dokunuşla (1 ve 36 kutuları) tüm rulet tablosunu kusursuz kalibre eder.
     */
    private fun startTwoPointCalibration() {
        val s = currentSettings()
        var pt1: PointF? = null
        statusText.text = "1/2: Masadaki '1' kutusunun tam ortasına dokun"

        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            setBackgroundColor(Color.parseColor("#2400E5FF"))
            setPadding(0, 0, 0, 110)
        }
        val hintTxt = TextView(this).apply {
            text = "1/2: '1' KUTUSUNUN ORTASINA DOKUN"
            setTextColor(Color.WHITE)
            setBackgroundColor(Color.parseColor("#EE0F172A"))
            textSize = 14f
            setTypeface(null, Typeface.BOLD)
            setPadding(28, 18, 28, 18)
        }
        val cancelBtn = Button(this).apply {
            text = "İptal Et"
            setOnClickListener {
                calibView?.let { runCatching { windowManager?.removeView(it) } }
                calibView = null
                statusText.text = "2 Nokta kalibrasyon iptal edildi"
            }
        }
        container.addView(hintTxt)
        container.addView(cancelBtn)

        container.setOnTouchListener { _, event ->
            if (event.action == MotionEvent.ACTION_DOWN) {
                if (pt1 == null) {
                    pt1 = PointF(event.rawX, event.rawY)
                    hintTxt.text = "2/2: '36' KUTUSUNUN ORTASINA DOKUN"
                    statusText.text = "2/2: Masadaki '36' kutusunun tam ortasına dokun"
                } else {
                    val pt36 = PointF(event.rawX, event.rawY)
                    val screenW = resources.displayMetrics.widthPixels.toFloat()
                    BotPrefs.saveTwoPointGrid(this, s.profileId, pt1!!, pt36, screenW)
                    calibView?.let { runCatching { windowManager?.removeView(it) } }
                    calibView = null
                    statusText.text = "2 Nokta masa kalibrasyonu tamam!"
                    appendLog("2 Nokta (1-36) kaydedildi [${s.profileId}]")
                    showCalibrationPreview()
                }
                true
            } else false
        }

        calibView?.let { runCatching { windowManager?.removeView(it) } }
        calibView = container
        windowManager?.addView(container, fullScreenOverlayParams(touchable = true))
    }

    private fun runAutoCalibration() {
        val s = currentSettings()
        statusText.text = "Masa ve fişler taranıyor..."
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
            setBackgroundColor(Color.parseColor("#2600E5FF"))
            setPadding(0, 0, 0, 110)
        }
        val hintTxt = TextView(this).apply {
            text = steps[0].second
            setTextColor(Color.WHITE)
            setBackgroundColor(Color.parseColor("#EE0F172A"))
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
                if (key == "chip05") {
                    BotPrefs.saveChipDenom(this, s.profileId, s.baseChipValue, event.rawX, event.rawY)
                }
                calibIndex++
                if (calibIndex >= activeManualSteps.size) {
                    statusText.text = "Kalibrasyon kaydedildi!"
                    appendLog("Manuel nokta: $key")
                    calibView?.let { runCatching { windowManager?.removeView(it) } }
                    calibView = null
                    showCalibrationPreview()
                } else {
                    statusText.text = "${calibIndex + 1}/${activeManualSteps.size}: ${activeManualSteps[calibIndex].second}"
                    hintTxt.text = activeManualSteps[calibIndex].second
                }
                true
            } else false
        }

        calibView?.let { runCatching { windowManager?.removeView(it) } }
        calibView = container
        windowManager?.addView(container, fullScreenOverlayParams(touchable = true))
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
                settings.botMode == BotMode.AUTONOMOUS_BRAIN || settings.botMode == BotMode.SINGLE_TABLE ->
                    runTableBrainOrClassicLoop()
                else -> runLobbySniperLoop()
            }
        }
    }

    private fun stopBot(reason: String? = null) {
        val wasRunning = isRunning
        isRunning = false
        botJob?.cancel()
        updateKeepScreenOn(false)
        if (::toggleBtn.isInitialized) toggleBtn.text = "Başlat"
        if (reason != null && ::statusText.isInitialized) {
            statusText.text = "Durdu: $reason"
            appendLog("Durdu: $reason")
            if (wasRunning && reason != "Kullanıcı durdurdu") vibrateShort(260L)
        }
        updateHeaderSummary()
    }

    // =========================================================================
    // 1) SANAL TEST DÖNGÜSÜ (DRY-RUN)
    // =========================================================================
    private suspend fun runDryRunLoop() {
        val simHist = ArrayDeque<Int>()
        repeat(10) { simHist.addFirst(Random.nextInt(0, 37)) }

        while (scope.isActive && isRunning) {
            val s = currentSettings()
            if (StrategyEngine.startBalance <= 0.0) {
                virtualBalance = readBalanceAndState(s).balance ?: 500.0
                StrategyEngine.resetSession(virtualBalance)
            }
            updateStatsUi(virtualBalance)

            val nums = simHist.toList()
            val decision = if (s.botMode == BotMode.AUTONOMOUS_BRAIN || s.botMode == BotMode.HYBRID_FIND_AND_STAY) {
                StrategyEngine.nextAutonomousMove(virtualBalance, s, nums, nums.map { RouletteMath.colorChar(it) })
            } else {
                StrategyEngine.nextMove(virtualBalance, s, nums.firstOrNull())
            }

            if (decision.shouldStop) {
                stopBot("[TEST] ${decision.reason}")
                return
            }
            val rolled = Random.nextInt(0, 37)
            simHist.addFirst(rolled)
            if (simHist.size > 20) simHist.removeLast()

            if (decision.skipRound) {
                statusText.text = "[TEST] ${decision.reason}"
                delay(2000L)
                continue
            }

            val netUnits = StrategyEngine.evaluateDryRun(decision.orders, rolled)
            if (decision.isVirtual) {
                StrategyEngine.recordShadowOutcome(won = netUnits > 0)
                statusText.text = "[TEST-GÖLGE] Geldi:$rolled | ${decision.reason}"
            } else {
                virtualBalance = (virtualBalance + netUnits * s.baseChipValue).coerceAtLeast(0.0)
                StrategyEngine.recordOutcome(won = netUnits > 0, netProfitUnits = netUnits, settings = s)
                statusText.text = "[TEST] Geldi:$rolled | ${decision.summaryLabel()}"
            }
            updateStatsUi(virtualBalance)
            delay(3000L)
        }
    }

    // =========================================================================
    // 2) OTONOM BEYİN & KLASİK TEK MASA DÖNGÜSÜ
    // =========================================================================
    private suspend fun runTableBrainOrClassicLoop() {
        var readFailures = 0
        var pendingWaitCount = 0
        var suspiciousBalance: Double? = null
        var pendingShadowOrders: List<BetOrder>? = null
        var shadowHeadSnapshot: List<Int> = emptyList()

        while (scope.isActive && isRunning) {
            val s = currentSettings()
            val screenData = readBalanceAndState(s)

            if (screenData.connectionError) {
                stopBot("Bağlantı/Oturum uyarısı algılandı")
                return
            }
            if (screenData.bettingClosed) {
                statusText.text = "Bahisler kapalı, çark bekleniyor..."
                delay(2300L)
                continue
            }

            val balance = screenData.balance
            if (balance == null) {
                readFailures++
                statusText.text = "Bakiye okunamadı ($readFailures/3)..."
                if (s.autoRescanOnFail && readFailures >= 3) {
                    readFailures = 0
                    val bmp = captureFullScreen(hidePanel = true)
                    if (bmp != null) {
                        try {
                            UniversalTableScanner.scanAndSave(this@RouletteBotService, bmp, recognizer, s)
                        } finally {
                            if (!bmp.isRecycled) bmp.recycle()
                        }
                    }
                }
                delay(2800L)
                continue
            }
            readFailures = 0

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

            // Gerçek bahis sonucunu kontrol et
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
                        delay(2800L)
                        continue
                    }
                }
            }

            updateStatsUi(balance)

            val history = readCurrentTableHistory()

            // Gölge Martingale sanal sonucunu şeritten değerlendir
            if (pendingShadowOrders != null) {
                val curHead = history.numbers.take(4)
                if (curHead.isNotEmpty() && curHead != shadowHeadSnapshot) {
                    val rolled = history.numbers.first()
                    val net = StrategyEngine.evaluateDryRun(pendingShadowOrders, rolled)
                    StrategyEngine.recordShadowOutcome(won = net > 0)
                    appendLog("Gölge sonuç ($rolled): ${if (net > 0) "Kazandı (Sıfırla)" else "Kayıp (${StrategyEngine.liveState.shadowLossCount}/${s.shadowLossSteps})"}")
                    pendingShadowOrders = null
                } else {
                    statusText.text = "Gölge tur sonucu bekleniyor..."
                    delay(3000L)
                    continue
                }
            }

            val decision = if (s.botMode == BotMode.AUTONOMOUS_BRAIN || s.botMode == BotMode.HYBRID_FIND_AND_STAY) {
                StrategyEngine.nextAutonomousMove(balance, s, history.numbers, history.colors)
            } else {
                if (s.singleTableWaitTrigger && StrategyEngine.liveState.stepIndex == 0) {
                    val sig = StreakAnalyzer.findBestSignal(history.numbers, s, s.tableConfirmStreak, history.colors)
                    if (sig == null) {
                        statusText.text = "Seri bekleniyor (Eşik:${s.tableConfirmStreak}) | Son:${history.numbers.take(5).joinToString(",")}"
                        delay(3800L)
                        continue
                    }
                }
                StrategyEngine.nextMove(balance, s, history.numbers.firstOrNull())
            }

            if (decision.shouldStop) {
                stopBot(decision.reason)
                return
            }
            if (decision.skipRound) {
                statusText.text = decision.reason
                appendLog(decision.reason)
                delay(s.roundDelaySec * 1000L)
                continue
            }

            // Gölge adımsa tıklama yapmadan sanal olarak izle
            if (decision.isVirtual) {
                pendingShadowOrders = decision.orders
                shadowHeadSnapshot = history.numbers.take(4)
                statusText.text = decision.reason
                appendLog(decision.reason)
                delay(jitterDelay(s.roundDelaySec * 1000L, s.naturalTapEnabled))
                continue
            }

            statusText.text = decision.reason.ifEmpty { decision.summaryLabel() }
            appendLog("${StrategyEngine.liveState.activeBrainTag}: ${decision.summaryLabel()}")
            balanceBeforeBet = balance

            placeOrdersOnTable(decision.orders, s)

            hasPendingBet = true
            pendingWaitCount = 0
            delay(jitterDelay(s.roundDelaySec * 1000L, s.naturalTapEnabled))
        }
    }

    // =========================================================================
    // 3) LOBİ AVCISI (SNIPER + HİBRİT)
    // =========================================================================
    private suspend fun runLobbySniperLoop() {
        var scrollDepth = 0
        var lastSignature = ""
        val maxScrollDepth = 5

        while (scope.isActive && isRunning) {
            val s = currentSettings()
            statusText.text = "Lobi taranıyor (Lobi:${s.lobbyPreFilterStreak} / Masa:${s.tableConfirmStreak})..."

            val lobbyBmp = captureFullScreen(hidePanel = true)
            if (lobbyBmp == null) {
                delay(2000L)
                continue
            }

            val cards = try {
                LobbyScanner.scanLobby(lobbyBmp, recognizer)
            } finally {
                if (!lobbyBmp.isRecycled) lobbyBmp.recycle()
            }

            if (cards.isEmpty()) {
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
                    val enoughData = max(card.numbers.size, card.colors.size) >= s.lobbyPreFilterStreak
                    notCooling && limitOk && enoughData
                }
                .mapNotNull { card ->
                    val sig = StreakAnalyzer.findBestSignal(card.numbers, s, s.lobbyPreFilterStreak, card.colors)
                    if (sig != null) Pair(card, sig) else null
                }
                .sortedWith(
                    compareByDescending<Pair<LobbyScanner.LobbyCard, StreakSignal>> { (card, _) ->
                        if (s.preferFastTables && card.isFastTable) 1 else 0
                    }.thenByDescending { (_, sig) -> sig.streakLength }
                )

            if (candidates.isEmpty()) {
                val bestSeen = cards.mapNotNull { c ->
                    StreakAnalyzer.findBestSignal(c.numbers, s, 2, c.colors)?.let { "${c.shortName}:${it.streakLength}" }
                }.take(2).joinToString(" ")
                statusText.text = "Tarandı: ${cards.size} masa | En iyi: ${bestSeen.ifEmpty { "yok" }}"

                if (screenSig == lastSignature || scrollDepth >= maxScrollDepth) {
                    statusText.text = "Lobi başına dönülüyor..."
                    repeat(scrollDepth.coerceAtLeast(3)) {
                        if (!isRunning) return
                        performLobbySwipe(scrollDown = false)
                        delay(700L)
                    }
                    scrollDepth = 0
                    lastSignature = ""
                    delay(1100L)
                } else {
                    lastSignature = screenSig
                    performLobbySwipe(scrollDown = true)
                    scrollDepth++
                    delay(1050L)
                }
                continue
            }

            val (targetCard, lobbySignal) = candidates.first()
            statusText.text = "Aday: ${targetCard.shortName} (${lobbySignal.description}) -> Giriliyor..."
            appendLog("Giriş: ${targetCard.shortName} (${lobbySignal.description})")

            performSafeTap(targetCard.tapX, targetCard.tapY, s.naturalTapEnabled)
            chipSelectedOnCurrentTable = false

            var tableHist = UniversalTableScanner.HistoryRead(emptyList(), emptyList())
            for (attempt in 1..6) {
                if (!isRunning) return
                delay(2200L)
                tableHist = readCurrentTableHistory()
                if (max(tableHist.numbers.size, tableHist.colors.size) >= 4) break
                statusText.text = "${targetCard.shortName} yükleniyor ($attempt/6)..."
            }

            if (max(tableHist.numbers.size, tableHist.colors.size) < 3) {
                appendLog("${targetCard.shortName}: şerit okunamadı, çıkılıyor")
                tableCooldownMap[targetCard.tableKey] = System.currentTimeMillis() + cooldownMs
                exitTableToLobby(s)
                continue
            }

            var confirmedSignal = StreakAnalyzer.findBestSignal(tableHist.numbers, s, s.tableConfirmStreak, tableHist.colors)

            if (confirmedSignal == null && s.waitOneIfMinusOne && s.tableConfirmStreak >= 2) {
                val nearSignal = StreakAnalyzer.findBestSignal(tableHist.numbers, s, s.tableConfirmStreak - 1, tableHist.colors)
                if (nearSignal != null) {
                    statusText.text = "${targetCard.shortName}: ${nearSignal.streakLength}/${s.tableConfirmStreak} — 1 el bekleniyor..."
                    appendLog("1 el bekleniyor: ${nearSignal.description}")
                    val initialHead = tableHist.numbers.take(4)
                    for (w in 1..11) {
                        if (!isRunning) return
                        delay(3000L)
                        val upd = readCurrentTableHistory()
                        if (upd.numbers.size >= 4 && upd.numbers.take(4) != initialHead) {
                            tableHist = upd
                            confirmedSignal = StreakAnalyzer.findBestSignal(tableHist.numbers, s, s.tableConfirmStreak, tableHist.colors)
                            break
                        }
                    }
                }
            }

            if (confirmedSignal == null) {
                val top5 = tableHist.numbers.take(5).joinToString(",")
                statusText.text = "${targetCard.shortName}: eşik tutmadı ($top5) -> Lobi"
                appendLog("İptal (${targetCard.shortName}): $top5")
                tableCooldownMap[targetCard.tableKey] = System.currentTimeMillis() + cooldownMs
                exitTableToLobby(s)
                continue
            }

            statusText.text = "ONAYLANDI: ${confirmedSignal.description}"
            appendLog("ONAY: ${targetCard.shortName} ${confirmedSignal.description}")
            vibrateShort(100L)

            // Kayıtlı sağlam kalibrasyon koruması açık değilse veya henüz kalibrasyon yoksa otomatik tara
            if (!s.protectSavedCoords || !BotPrefs.hasCoreTableCalibration(this, s.profileId)) {
                val tableBmp = captureFullScreen(hidePanel = true)
                if (tableBmp != null) {
                    try {
                        UniversalTableScanner.scanAndSave(this@RouletteBotService, tableBmp, recognizer, s)
                    } finally {
                        if (!tableBmp.isRecycled) tableBmp.recycle()
                    }
                }
            }

            if (s.botMode == BotMode.HYBRID_FIND_AND_STAY) {
                statusText.text = "Hibrit: ${targetCard.shortName} masasında Otonom Beyin devrede..."
                runTableBrainOrClassicLoop()
                return
            }

            val shouldStopAll = executeSniperMartingaleOnTable(targetCard, confirmedSignal)
            tableCooldownMap[targetCard.tableKey] = System.currentTimeMillis() + cooldownMs
            if (shouldStopAll || !isRunning) return

            exitTableToLobby(s)
            delay(1800L)
        }
    }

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
                delay(2400L)
                continue
            }

            val balance = screenData.balance ?: run {
                statusText.text = "${card.shortName}: Bakiye bekleniyor..."
                delay(2200L)
                return@run null
            } ?: continue

            if (isSuspiciousBalance(balance, s)) {
                val prev = suspiciousBalance
                if (prev == null || abs(prev - balance) > 0.01) {
                    suspiciousBalance = balance
                    delay(2000L)
                    continue
                }
            }
            suspiciousBalance = null

            if (StrategyEngine.startBalance <= 0.0) StrategyEngine.resetSession(balance)
            updateStatsUi(balance)

            val decision = StrategyEngine.nextSniperMove(balance, s, signal)
            if (decision.shouldStop) {
                stopBot(decision.reason)
                return true
            }

            statusText.text = "${card.shortName} | ${decision.reason}"
            val preBetBal = balance
            placeOrdersOnTable(decision.orders, s)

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
                            appendLog("GALİBİYET (${card.shortName}): +%.2f -> Lobi".format(diff))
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
                appendLog("${card.shortName}: Bakiye değişmedi, çıkılıyor")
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
            delay(2400L)
        } else {
            performGlobalAction(GLOBAL_ACTION_BACK)
            delay(2600L)
            val checkBmp = captureFullScreen(hidePanel = true)
            val hasLobby = if (checkBmp != null) {
                try { LobbyScanner.scanLobby(checkBmp, recognizer).isNotEmpty() }
                finally { if (!checkBmp.isRecycled) checkBmp.recycle() }
            } else true
            if (!hasLobby && isRunning) {
                performGlobalAction(GLOBAL_ACTION_BACK)
                delay(2400L)
            }
        }
    }

    private fun isSuspiciousBalance(balance: Double, s: BotSettings): Boolean {
        if (lastKnownBalance <= 5.0) return false
        val jump = abs(balance - lastKnownBalance)
        val maxExpectedJump = max(lastKnownBalance * 0.45, s.baseChipValue * s.maxUnitsCap * 36.0)
        return (balance <= 0.001 && lastKnownBalance > 10.0) || jump > maxExpectedJump
    }

    /**
     * Çoklu fiş kombinasyonu destekli hızlı bahis yerleştirici.
     */
    private suspend fun placeOrdersOnTable(orders: List<BetOrder>, s: BotSettings) {
        val baseChipPt = BotPrefs.getPoint(this, s.profileId, "chip05", 980f, 1180f)
        val savedDenoms = if (s.autoMultiChip) BotPrefs.getSavedChipDenoms(this, s.profileId) else emptyList()

        for (order in orders) {
            val targetPt = resolveBetPoint(s.profileId, order.betType)
            val moneyNeeded = order.chipTaps * s.baseChipValue

            if (s.autoMultiChip && savedDenoms.size >= 2 && order.chipTaps >= 3) {
                val plan = StrategyEngine.decomposeAmountToChips(moneyNeeded, savedDenoms, baseChipPt, s.baseChipValue)
                for ((chipPt, tapCount) in plan) {
                    if (!isRunning) return
                    performSafeTap(chipPt.x, chipPt.y, s.naturalTapEnabled)
                    delay(jitterDelay(210L, s.naturalTapEnabled))
                    repeat(tapCount) {
                        if (!isRunning) return
                        performSafeTap(targetPt.x, targetPt.y, s.naturalTapEnabled)
                        delay(jitterDelay(155L, s.naturalTapEnabled))
                    }
                }
                chipSelectedOnCurrentTable = false
            } else {
                if (s.tapChipEveryRound || !chipSelectedOnCurrentTable) {
                    if (BotPrefs.hasPoint(this, s.profileId, "chip05")) {
                        performSafeTap(baseChipPt.x, baseChipPt.y, s.naturalTapEnabled)
                        chipSelectedOnCurrentTable = true
                        delay(jitterDelay(230L, s.naturalTapEnabled))
                    }
                }
                repeat(order.chipTaps) {
                    if (!isRunning) return
                    performSafeTap(targetPt.x, targetPt.y, s.naturalTapEnabled)
                    delay(jitterDelay(155L, s.naturalTapEnabled))
                }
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

    private suspend fun readCurrentTableHistory(): UniversalTableScanner.HistoryRead {
        val fullBmp = captureFullScreen(hidePanel = false)
            ?: return UniversalTableScanner.HistoryRead(emptyList(), emptyList())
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
            delay(85L)
        }
        val fx = if (natural) (x + Random.nextInt(-4, 5)).coerceAtLeast(2f) else x
        val fy = if (natural) (y + Random.nextInt(-4, 5)).coerceAtLeast(2f) else y
        val duration = if (natural) Random.nextLong(45L, 88L) else 60L
        val path = Path().apply { moveTo(fx, fy) }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, duration))
            .build()
        dispatchGesture(gesture, null, null)
        delay(duration + 45L)
        if (hideForTap) overlayView?.visibility = View.VISIBLE
    }

    private suspend fun performLobbySwipe(scrollDown: Boolean) {
        val dm = resources.displayMetrics
        val cx = dm.widthPixels * 0.50f
        val startY = if (scrollDown) dm.heightPixels * 0.78f else dm.heightPixels * 0.28f
        val endY = if (scrollDown) dm.heightPixels * 0.26f else dm.heightPixels * 0.78f
        val duration = 460L
        val path = Path().apply { moveTo(cx, startY); lineTo(cx, endY) }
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

            val parsedBalance = extractClosestBalance(visionText, balCenter.x - left, balCenter.y - top)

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
                    midText.contains("DECONECTAT")

            val closed = midText.contains("NO MORE BET") ||
                    midText.contains("BAHİSLER KAP") ||
                    midText.contains("BAHISLER KAP") ||
                    midText.contains("PARIURI INCHISE") ||
                    midText.contains("PARIURI ÎNCHISE")

            return ScreenReadResult(parsedBalance, closed, connErr)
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
                val dist = if (box != null) hypot(box.exactCenterX() - targetX, box.exactCenterY() - targetY) else 9999f
                candidates.add(Pair(dist, parsed))
            }
        }
        return candidates.minByOrNull { it.first }?.second
    }

    private suspend fun captureFullScreen(hidePanel: Boolean): Bitmap? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return null

        val elapsed = System.currentTimeMillis() - lastScreenshotAt
        if (elapsed < 1120L) delay(1120L - elapsed)

        val hadCurtain = curtainView?.visibility == View.VISIBLE
        if (hadCurtain) curtainView?.visibility = View.INVISIBLE
        if (hidePanel) overlayView?.visibility = View.INVISIBLE
        if (hadCurtain || hidePanel) delay(240L)

        val result = suspendCancellableCoroutine<Bitmap?> { cont ->
            lastScreenshotAt = System.currentTimeMillis()
            takeScreenshot(
                Display.DEFAULT_DISPLAY,
                mainExecutor,
                object : TakeScreenshotCallback {
                    override fun onSuccess(screenshot: ScreenshotResult) {
                        var swBitmap: Bitmap? = null
                        try {
                            val hw = Bitmap.wrapHardwareBuffer(screenshot.hardwareBuffer, screenshot.colorSpace)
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

        if (hidePanel) overlayView?.visibility = View.VISIBLE
        if (hadCurtain) curtainView?.visibility = View.VISIBLE
        return result
    }

    private suspend fun recognizeText(bitmap: Bitmap): Text? =
        suspendCancellableCoroutine { cont ->
            recognizer.process(InputImage.fromBitmap(bitmap, 0))
                .addOnSuccessListener { if (cont.isActive) cont.resume(it) }
                .addOnFailureListener { if (cont.isActive) cont.resume(null) }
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
        curtainView?.let { runCatching { windowManager?.removeView(it) } }
        blackBoxView?.let { runCatching { windowManager?.removeView(it) } }
    }
}

// =============================================================================
// LOBİ KARTI TARAYICISI (OCR + PİKSEL RENGİ YEDEĞİ)
// =============================================================================
object LobbyScanner {

    data class LobbyCard(
        val tableName: String,
        val shortName: String,
        val tableKey: String,
        val minBet: Double?,
        val numbers: List<Int>,
        val colors: List<Char>,
        val tapX: Float,
        val tapY: Float,
        val isFastTable: Boolean
    )

    private data class LineToken(val text: String, val cx: Float, val cy: Float, val box: Rect)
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

        val anchors = allLines.filter { t ->
            val u = t.text.uppercase()
            t.cy in (h * 0.10f)..(h * 0.88f) && (
                u == "LIVE" || u == "EXCLUSIV" || u == "EXCLUSIVE" || minBetRegex.containsMatchIn(t.text)
            )
        }
        if (anchors.isEmpty()) return emptyList()

        val cardSlots = mutableListOf<Pair<Int, Float>>()
        for (a in anchors.sortedBy { it.cy }) {
            val col = if (a.cx < w * 0.50f) 0 else 1
            if (cardSlots.none { (c, y) -> c == col && abs(y - a.cy) < h * 0.11f }) {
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

            val minBetToken = allLines.firstOrNull { t ->
                t.cx in cardLeft.toFloat()..cardRight.toFloat() &&
                        abs(t.cy - topY) < h * 0.045f &&
                        minBetRegex.containsMatchIn(t.text)
            }
            val minBetVal = minBetToken?.let { t ->
                minBetRegex.find(t.text)?.groupValues?.getOrNull(1)?.replace(",", ".")?.toDoubleOrNull()
            }

            val title = allLines.filter { t ->
                t.cx in cardLeft.toFloat()..cardRight.toFloat() &&
                        t.cy in (topY + h * 0.15f)..(topY + h * 0.25f) &&
                        t.text.length >= 4 &&
                        !t.text.uppercase().contains("PRAGMATIC") &&
                        !t.text.uppercase().contains("EVOLUTION") &&
                        !t.text.all { ch -> ch.isDigit() || ch == ' ' }
            }.minByOrNull { it.cy }?.text ?: "Masa_${col}_${topY.toInt()}"

            val stripTop = (topY.toInt() + stripOffsetFromTop).coerceIn(0, fullBmp.height - 10)
            val safeW = (cardRight - cardLeft).coerceAtLeast(10)
            val safeH = stripHeight.coerceAtMost(fullBmp.height - stripTop).coerceAtLeast(10)
            if (safeW < 40 || safeH < 18) continue

            val stripCrop = Bitmap.createBitmap(fullBmp, cardLeft, stripTop, safeW, safeH)
            val hist = try {
                UniversalTableScanner.readHistoryFromStripCrop(stripCrop, recognizer)
            } finally {
                if (!stripCrop.isRecycled) stripCrop.recycle()
            }

            results.add(
                LobbyCard(
                    tableName = title,
                    shortName = title.take(14),
                    tableKey = title.uppercase().replace(Regex("[^A-Z0-9]"), "").ifEmpty { "M_${col}_${topY.toInt()}" },
                    minBet = minBetVal,
                    numbers = hist.numbers,
                    colors = hist.colors,
                    tapX = cardCenterX,
                    tapY = (topY + h * 0.08f).coerceIn(h * 0.12f, h * 0.86f),
                    isFastTable = title.contains("Speed", true) || title.contains("Auto", true) || title.contains("Mega", true)
                )
            )
        }
        return results
    }
}

// =============================================================================
// EVRENSEL MASA TARAYICISI, ÇOKLU FİŞ BULUCU & PİKSEL RENK YEDEKLİ ŞERİT OKUYUCU
// =============================================================================
object UniversalTableScanner {

    data class ScanReport(
        val foundCount: Int,
        val detectedBalance: Double?,
        val summary: String
    )

    data class HistoryRead(
        val numbers: List<Int>,
        val colors: List<Char>
    )

    private data class DetectedToken(val raw: String, val centerX: Float, val centerY: Float, val box: Rect)

    private val timeRegex = Regex("""\b\d{1,2}:\d{2}(?::\d{2})?\b""")
    private val longIdRegex = Regex("""\b\d{9,}\b""")
    private val moneyRegex = Regex("""\d{1,3}(?:[ .,]\d{3})+[.,]\d{1,2}|\d+[.,]\d{1,2}|\d{1,3}(?:[ .,]\d{3})+|\d+""")

    suspend fun readHistoryFromStripCrop(stripBmp: Bitmap, recognizer: TextRecognizer): HistoryRead {
        val nums = readDualPassStripNumbers(stripBmp, recognizer)
        val colors = if (nums.size >= 4) {
            nums.map { RouletteMath.colorChar(it) }
        } else {
            withContext(Dispatchers.Default) { sampleStripPillColors(stripBmp) }
        }
        return HistoryRead(nums, colors)
    }

    /**
     * OCR sayı okumakta zorlanırsa şeritteki kutuların piksel renginden (Kırmızı / Yeşil / Siyah) seri okur.
     */
    private fun sampleStripPillColors(bmp: Bitmap): List<Char> {
        val w = bmp.width
        val h = bmp.height
        if (w < 40 || h < 12) return emptyList()

        val slots = 6
        val slotW = w / slots
        val yStart = (h * 0.25f).toInt()
        val yEnd = (h * 0.75f).toInt()
        val hsv = FloatArray(3)
        val out = mutableListOf<Char>()

        for (i in 0 until slots) {
            val xStart = i * slotW + slotW / 5
            val xEnd = ((i + 1) * slotW - slotW / 5).coerceAtMost(w - 1)
            var redPx = 0; var greenPx = 0; var whitePx = 0; var darkPx = 0

            var y = yStart
            while (y < yEnd) {
                var x = xStart
                while (x < xEnd) {
                    val px = bmp.getPixel(x, y)
                    val r = Color.red(px); val g = Color.green(px); val b = Color.blue(px)
                    Color.RGBToHSV(r, g, b, hsv)
                    when {
                        (hsv[0] <= 18f || hsv[0] >= 342f) && hsv[1] >= 0.42f && hsv[2] >= 0.26f -> redPx++
                        hsv[0] in 80f..165f && hsv[1] >= 0.40f && hsv[2] >= 0.26f -> greenPx++
                        r > 175 && g > 175 && b > 175 -> whitePx++
                        r < 75 && g < 75 && b < 75 -> darkPx++
                    }
                    x += 2
                }
                y += 2
            }

            when {
                greenPx >= 12 && greenPx > redPx -> out.add('G')
                redPx >= 12 -> out.add('R')
                whitePx >= 6 && darkPx >= 15 -> out.add('B')
            }
        }
        return out
    }

    suspend fun readDualPassStripNumbers(stripBmp: Bitmap, recognizer: TextRecognizer): List<Int> {
        val scaledOrig = Bitmap.createScaledBitmap(
            stripBmp, (stripBmp.width * 2).coerceAtLeast(2), (stripBmp.height * 2).coerceAtLeast(2), true
        )
        val boosted = withContext(Dispatchers.Default) { createColorBoostedStrip(scaledOrig) }

        val found = mutableListOf<Pair<Float, Int>>()
        try {
            collectRouletteNumbers(runOcr(recognizer, scaledOrig), found)
            val pass2 = mutableListOf<Pair<Float, Int>>()
            collectRouletteNumbers(runOcr(recognizer, boosted), pass2)
            for ((x2, n2) in pass2) {
                if (found.none { (x1, _) -> abs(x1 - x2) < 26f }) found.add(Pair(x2, n2))
            }
        } finally {
            if (!scaledOrig.isRecycled) scaledOrig.recycle()
            if (!boosted.isRecycled) boosted.recycle()
        }
        return found.sortedBy { it.first }.map { it.second }
    }

    private fun createColorBoostedStrip(src: Bitmap): Bitmap {
        val w = src.width; val h = src.height
        val pixels = IntArray(w * h)
        src.getPixels(pixels, 0, w, 0, 0, w, h)
        for (i in pixels.indices) {
            val px = pixels[i]
            val r = Color.red(px); val g = Color.green(px); val b = Color.blue(px)
            val isWhite = r > 145 && g > 145 && b > 145
            val isDarkRedDigit = r in 65..215 && r > (g * 1.55f) && r > (b * 1.55f)
            val isGreenDigit = g in 75..220 && g > (r * 1.35f) && g > (b * 1.35f)
            pixels[i] = if (isWhite || isDarkRedDigit || isGreenDigit) Color.WHITE else Color.BLACK
        }
        return Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).apply { setPixels(pixels, 0, w, 0, 0, w, h) }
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
                    if (num in 0..36) out.add(Pair(b.exactCenterX(), num))
                }
            }
        }
    }

    suspend fun readTableHistoryStrip(fullBmp: Bitmap, recognizer: TextRecognizer): HistoryRead {
        val h = fullBmp.height; val w = fullBmp.width
        val top = (h * 0.025f).toInt().coerceIn(0, h - 20)
        val stripH = (h * 0.145f).toInt().coerceAtMost(h - top).coerceAtLeast(20)
        val crop = Bitmap.createBitmap(fullBmp, 0, top, w, stripH)
        try {
            val v1 = runOcr(recognizer, crop)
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
                                rows.getOrPut(bucket) { mutableListOf() }.add(Pair(eb.exactCenterX(), num))
                            }
                        }
                    }
                }
            }
            val bestRow = rows.entries.maxByOrNull { it.value.size }
            if (bestRow != null && bestRow.value.size >= 3) {
                val rowCenterY = bestRow.key * 36 + 18
                val rTop = (rowCenterY - 28).coerceIn(0, crop.height - 10)
                val rH = 56.coerceAtMost(crop.height - rTop).coerceAtLeast(10)
                val tightRow = Bitmap.createBitmap(crop, 0, rTop, crop.width, rH)
                return try {
                    val dual = readDualPassStripNumbers(tightRow, recognizer)
                    val finalNums = if (dual.size >= bestRow.value.size) dual else bestRow.value.sortedBy { it.first }.map { it.second }
                    HistoryRead(finalNums, finalNums.map { RouletteMath.colorChar(it) })
                } finally {
                    if (!tightRow.isRecycled) tightRow.recycle()
                }
            }
            return readHistoryFromStripCrop(crop, recognizer)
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

        val fullVision = runOcr(recognizer, bitmap) ?: return ScanReport(0, null, "OCR başarısız, tekrar dene")

        val elements = mutableListOf<DetectedToken>()
        val lines = mutableListOf<DetectedToken>()
        for (block in fullVision.textBlocks) {
            for (line in block.lines) {
                line.boundingBox?.let { b -> lines.add(DetectedToken(line.text.trim(), b.exactCenterX(), b.exactCenterY(), b)) }
                for (el in line.elements) {
                    el.boundingBox?.let { b -> elements.add(DetectedToken(el.text.trim(), b.exactCenterX(), b.exactCenterY(), b)) }
                }
            }
        }

        var foundCount = 0

        // 1) 1..36 ızgarasını bul (koyu kırmızı sayılar eksik kalırsa kontrast destekli ek tarama yap)
        val gridNumbers = mutableMapOf<Int, DetectedToken>()
        for (el in elements) {
            if (el.centerY < h * 0.14f || el.centerY > h * 0.90f) continue
            val clean = el.raw.replace(Regex("[^0-9]"), "")
            val num = clean.toIntOrNull() ?: continue
            if (num in 1..36) {
                val existing = gridNumbers[num]
                if (existing == null || el.box.height() > existing.box.height()) gridNumbers[num] = el
            }
        }

        var gridLeft = w * 0.30f; var gridRight = w * 0.80f
        var gridTop = h * 0.25f; var gridBottom = h * 0.84f
        var cellW = w * 0.14f; var cellH = h * 0.045f
        var originX = gridLeft + cellW * 0.5f; var originY = gridTop + cellH * 0.5f
        var gridFound = false

        if (gridNumbers.size >= 4) {
            val horizStepsX = mutableListOf<Float>()
            val vertStepsY = mutableListOf<Float>()
            val entries = gridNumbers.entries.toList()
            for (i in entries.indices) {
                for (j in i + 1 until entries.size) {
                    val n1 = entries[i].key; val p1 = entries[i].value
                    val n2 = entries[j].key; val p2 = entries[j].value
                    val r1 = (n1 - 1) / 3; val c1 = (n1 - 1) % 3
                    val r2 = (n2 - 1) / 3; val c2 = (n2 - 1) % 3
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

        if (gridFound) {
            BotPrefs.saveTwoPointGrid(
                context, profile,
                PointF(originX, originY),
                PointF(originX + 2f * cellW, originY + 11f * cellH),
                w
            )
            val redPoint = withContext(Dispatchers.Default) {
                findRedDiamondPoint(bitmap, gridLeft, gridTop, gridBottom, cellW, cellH)
            }
            if (redPoint != null) {
                BotPrefs.savePoint(context, profile, "RED", redPoint.x, redPoint.y)
                BotPrefs.savePoint(context, profile, "EVEN", redPoint.x, redPoint.y)
                BotPrefs.savePoint(context, profile, "BLACK", redPoint.x, (redPoint.y + 2.0f * cellH).coerceAtMost(gridBottom - cellH * 0.5f))
            }
            foundCount += 15
        }

        // 2) Bakiye konumu
        val balResult = findBalancePoint(lines, w, h)
        if (balResult != null) {
            BotPrefs.savePoint(context, profile, "BAL_CENTER", balResult.first.x, balResult.first.y)
            foundCount++
        }

        // 3) Gelişmiş Çoklu Fiş Taraması (0.5 fişi dahil sağ ve alt bantta 2x yüksek kontrastlı tarama)
        val detectedChips = scanAllChipsEnhanced(bitmap, recognizer, elements, gridLeft, gridRight, gridTop, gridBottom, w, h)
        if (detectedChips.isNotEmpty()) {
            BotPrefs.clearChipDenoms(context, profile)
            for ((denom, pt) in detectedChips) {
                BotPrefs.saveChipDenom(context, profile, denom, pt.x, pt.y)
            }
            val bestBase = detectedChips.minByOrNull { abs(it.first - settings.baseChipValue) }!!
            BotPrefs.savePoint(context, profile, "chip05", bestBase.second.x, bestBase.second.y)
            foundCount += detectedChips.size
        }

        // 4) Spin tuşu
        val spinToken = lines.firstOrNull { l ->
            val u = l.raw.uppercase()
            (u == "SPIN" || u == "DÖNDÜR" || u == "DONDUR" || u.contains("TEKRARLA VE DÖNDÜR")) && l.centerY > h * 0.55f
        }
        if (spinToken != null) {
            BotPrefs.savePoint(context, profile, "SPIN_BTN", spinToken.centerX, spinToken.centerY)
        }

        val balStr = balResult?.second?.let { "%.2f".format(it) } ?: "yok"
        val chipStr = if (detectedChips.isEmpty()) "Fiş yok" else "${detectedChips.size} fiş OK"
        return ScanReport(
            foundCount = foundCount,
            detectedBalance = balResult?.second,
            summary = "Oto: ${if (gridFound) "Izgara OK" else "Izgara eksik"} | $chipStr | Bal: $balStr"
        )
    }

    private suspend fun scanAllChipsEnhanced(
        fullBmp: Bitmap,
        recognizer: TextRecognizer,
        fullElements: List<DetectedToken>,
        gridLeft: Float,
        gridRight: Float,
        gridTop: Float,
        gridBottom: Float,
        w: Float,
        h: Float
    ): List<Pair<Double, PointF>> {
        val found = mutableMapOf<Double, PointF>()

        fun parseChipNumber(raw: String): Double? {
            val cleaned = raw.trim()
                .uppercase()
                .replace("O", "0")
                .replace(",", ".")
                .replace(" ", "")
            val direct = when (cleaned) {
                ".5", "05", "0.5", "0.50" -> 0.5
                ".2", "02", "0.2", "0.20" -> 0.2
                ".25", "0.25" -> 0.25
                ".1", "01", "0.1", "0.10" -> 0.1
                else -> cleaned.toDoubleOrNull()
            } ?: return null
            return BotPrefs.supportedChipDenoms.firstOrNull { abs(it - direct) < 0.001 }
        }

        // Geçiş 1: Tam ekran OCR sonuçlarından ızgara dışındaki fişler
        for (el in fullElements) {
            val inGrid = el.centerX in gridLeft..gridRight && el.centerY in gridTop..gridBottom
            if (inGrid || el.centerY < h * 0.35f || el.centerY > h * 0.92f) continue
            val denom = parseChipNumber(el.raw) ?: continue
            found.putIfAbsent(denom, PointF(el.centerX, el.centerY))
        }

        // Geçiş 2: Sağ fiş sütununu (gridRight -> w) 2x büyütüp yüksek kontrastla tekrar tara (0.5 fişi için kritik!)
        val rx = gridRight.toInt().coerceIn(0, fullBmp.width - 20)
        val ry = (h * 0.36f).toInt().coerceIn(0, fullBmp.height - 20)
        val rw = (fullBmp.width - rx).coerceAtLeast(1)
        val rh = ((h * 0.90f).toInt() - ry).coerceAtMost(fullBmp.height - ry).coerceAtLeast(1)

        if (rw >= 60 && rh >= 120) {
            val rightCrop = Bitmap.createBitmap(fullBmp, rx, ry, rw, rh)
            val scaled = Bitmap.createScaledBitmap(rightCrop, rw * 2, rh * 2, true)
            rightCrop.recycle()
            val whiteIsolated = withContext(Dispatchers.Default) { isolateBrightText(scaled) }
            try {
                for (bmpPass in listOf(scaled, whiteIsolated)) {
                    val v = runOcr(recognizer, bmpPass) ?: continue
                    for (b in v.textBlocks) {
                        for (line in b.lines) {
                            for (el in line.elements) {
                                val box = el.boundingBox ?: continue
                                val denom = parseChipNumber(el.text) ?: continue
                                val realX = rx + box.exactCenterX() / 2f
                                val realY = ry + box.exactCenterY() / 2f
                                found.putIfAbsent(denom, PointF(realX, realY))
                            }
                        }
                    }
                }
            } finally {
                if (!scaled.isRecycled) scaled.recycle()
                if (!whiteIsolated.isRecycled) whiteIsolated.recycle()
            }
        }

        return found.entries.map { Pair(it.key, it.value) }
    }

    private fun isolateBrightText(src: Bitmap): Bitmap {
        val w = src.width; val h = src.height
        val px = IntArray(w * h)
        src.getPixels(px, 0, w, 0, 0, w, h)
        for (i in px.indices) {
            val c = px[i]
            val luma = (Color.red(c) * 299 + Color.green(c) * 587 + Color.blue(c) * 114) / 1000
            px[i] = if (luma > 168) Color.BLACK else Color.WHITE
        }
        return Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).apply { setPixels(px, 0, w, 0, 0, w, h) }
    }

    private fun findRedDiamondPoint(
        bmp: Bitmap, gridLeft: Float, gridTop: Float, gridBottom: Float, cellW: Float, cellH: Float
    ): PointF? {
        val scanLeft = (gridLeft - cellW * 2.4f).toInt().coerceIn(0, bmp.width - 1)
        val scanRight = (gridLeft - cellW * 0.15f).toInt().coerceIn(scanLeft, bmp.width - 1)
        val scanTop = (gridTop + cellH * 3.0f).toInt().coerceIn(0, bmp.height - 1)
        val scanBottom = (gridTop + cellH * 7.5f).toInt().coerceIn(scanTop, minOf(bmp.height - 1, gridBottom.toInt()))
        if (scanRight - scanLeft < 15 || scanBottom - scanTop < 20) return null

        val hsv = FloatArray(3)
        var sumX = 0L; var sumY = 0L; var count = 0
        var y = scanTop
        while (y < scanBottom) {
            var x = scanLeft
            while (x < scanRight) {
                val px = bmp.getPixel(x, y)
                Color.RGBToHSV(Color.red(px), Color.green(px), Color.blue(px), hsv)
                if ((hsv[0] <= 16f || hsv[0] >= 344f) && hsv[1] >= 0.48f && hsv[2] >= 0.32f) {
                    sumX += x; sumY += y; count++
                }
                x += 3
            }
            y += 3
        }
        return if (count >= 25) PointF(sumX.toFloat() / count, sumY.toFloat() / count) else null
    }

    private fun findBalancePoint(lines: List<DetectedToken>, w: Float, h: Float): Pair<PointF, Double>? {
        val labelTokens = lines.filter { t ->
            val u = t.raw.uppercase()
            (t.centerY > h * 0.80f || t.centerY < h * 0.12f) && (
                u.contains("BAKİYE") || u.contains("BAKIYE") || u.contains("BALANCE") ||
                u.contains("SOLD") || u.contains("CREDIT") || u.contains("CASH")
            )
        }
        for (lbl in labelTokens) {
            parseSingleLineBalance(lbl.raw)?.let { return Pair(PointF(lbl.centerX, lbl.centerY), it) }
            val nearby = lines.filter {
                it !== lbl && abs(it.centerX - lbl.centerX) < w * 0.25f &&
                        it.centerY in (lbl.centerY - h * 0.03f)..(lbl.centerY + h * 0.08f)
            }.sortedBy { hypot(it.centerX - lbl.centerX, it.centerY - lbl.centerY) }
            for (cand in nearby) {
                parseSingleLineBalance(cand.raw)?.let { return Pair(PointF(cand.centerX, cand.centerY), it) }
            }
        }
        for (cand in lines.filter { it.centerY > h * 0.86f && it.centerX < w * 0.45f }.sortedBy { it.centerX }) {
            parseSingleLineBalance(cand.raw)?.let { return Pair(PointF(cand.centerX, cand.centerY), it) }
        }
        return null
    }

    fun parseSingleLineBalance(rawLine: String): Double? {
        if (rawLine.isBlank()) return null
        val trimmed = rawLine.trim()
        val upper = trimmed.uppercase()
        if (trimmed.contains("/") || timeRegex.containsMatchIn(trimmed)) return null

        val hasBalanceLabel = upper.contains("BALANCE") || upper.contains("BAKİYE") ||
                upper.contains("BAKIYE") || upper.contains("SOLD") || upper.contains("CREDIT")
        val hasOtherLabel = upper.contains("WIN") || upper.contains("BET") ||
                upper.contains("BAHİS") || upper.contains("BAHIS") || upper.contains("KAZAN") || upper.contains("PARIU")
        if (hasOtherLabel && !hasBalanceLabel) return null

        val cleaned = trimmed
            .replace(longIdRegex, " ")
            .replace("€", " ").replace("₺", " ").replace("$", " ").replace("£", " ")
            .replace(Regex("(?i)(FUN|LEI|RON|EUR|USD|TRY|TL|BAKİYEN|BAKİYE|BAKIYE|BALANCE|SOLD|CREDIT|CASH|WIN|BET)"), " ")

        val matches = moneyRegex.findAll(cleaned).map { it.value.trim() }.toList()
        if (matches.isEmpty()) return null

        val bestCandidate = matches.maxByOrNull { cand ->
            (if (cand.contains('.') || cand.contains(',')) 100 else 0) + cand.count { it.isDigit() }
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
                if (decimals in 1..2 && noSpaces.count { it == ',' } == 1) noSpaces.replace(",", ".")
                else noSpaces.replace(",", "")
            }
            lastDot != -1 -> {
                val decimals = noSpaces.length - lastDot - 1
                if (decimals in 1..2 && noSpaces.count { it == '.' } == 1) noSpaces
                else if (decimals == 3 && noSpaces.length > 4) noSpaces.replace(".", "")
                else noSpaces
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
