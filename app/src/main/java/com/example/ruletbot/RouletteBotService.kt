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
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import kotlinx.coroutines.*
import kotlin.math.roundToInt

class RouletteBotService : AccessibilityService() {

    private val scope = CoroutineScope(Dispatchers.Main + SupervisorJob())
    private var botJob: Job? = null
    private var isRunning = false

    private var windowManager: WindowManager? = null
    private var overlayView: View? = null
    private var calibView: View? = null
    private lateinit var statusText: TextView

    private val recognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)

    private val targetUnits = 400 // 200 lei
    private val roundDelayMs = 22_000L

    private val calibSteps = listOf(
        "chip05" to "0,5 lei fişine dokun",
        "STRAIGHT" to "Tek Sayı (35:1) noktasına dokun",
        "SPLIT" to "İkili (17:1) çizgisine dokun",
        "STREET" to "Üçlü (11:1) kenarına dokun",
        "CORNER" to "Dörtlü (8:1) köşesine dokun",
        "SIX_LINE" to "Altılı (5:1) köşesine dokun",
        "DOZEN" to "Düzine (2:1) alanına dokun",
        "EVEN" to "1:1 (Kırmızı/Siyah) alanına dokun",
        "BAL_CENTER" to "SOLD (Bakiye) yazısının ortasına dokun"
    )
    private var calibIndex = 0

    override fun onServiceConnected() {
        super.onServiceConnected()
        showOverlay()
    }

    private fun prefs() = getSharedPreferences("ruletbot_coords", Context.MODE_PRIVATE)

    private fun getPoint(key: String, defaultX: Float, defaultY: Float): PointF {
        val p = prefs()
        return PointF(p.getFloat("${key}_x", defaultX), p.getFloat("${key}_y", defaultY))
    }

    private fun savePoint(key: String, x: Float, y: Float) {
        prefs().edit().putFloat("${key}_x", x).putFloat("${key}_y", y).apply()
    }

    private fun showOverlay() {
        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager

        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#DD111827"))
            setPadding(24, 20, 24, 20)
        }

        statusText = TextView(this).apply {
            text = "Hazır (Redmi Note 14 Pro)"
            setTextColor(Color.WHITE)
            textSize = 13f
        }

        val toggleBtn = Button(this).apply {
            text = "Başlat"
            setOnClickListener {
                if (isRunning) {
                    stopBot()
                    text = "Başlat"
                } else {
                    startBot()
                    text = "Durdur"
                }
            }
        }

        val calibBtn = Button(this).apply {
            text = "Kalibre Et"
            setOnClickListener {
                stopBot()
                startCalibration()
            }
        }

        layout.addView(statusText)
        layout.addView(toggleBtn)
        layout.addView(calibBtn)
        overlayView = layout

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = 20
            y = 140
        }

        windowManager?.addView(overlayView, params)
    }

    private fun startCalibration() {
        calibIndex = 0
        statusText.text = "1/${calibSteps.size}: ${calibSteps[0].second}"

        val touchOverlay = View(this).apply {
            setBackgroundColor(Color.parseColor("#3300E5FF"))
            setOnTouchListener { _, event ->
                if (event.action == MotionEvent.ACTION_DOWN) {
                    val key = calibSteps[calibIndex].first
                    savePoint(key, event.rawX, event.rawY)
                    calibIndex++
                    if (calibIndex >= calibSteps.size) {
                        statusText.text = "Kalibrasyon tamamlandı!"
                        windowManager?.removeView(this)
                        calibView = null
                    } else {
                        statusText.text = "${calibIndex + 1}/${calibSteps.size}: ${calibSteps[calibIndex].second}"
                    }
                    true
                } else {
                    false
                }
            }
        }

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        )

        calibView = touchOverlay
        windowManager?.addView(touchOverlay, params)
    }

    private fun startBot() {
        isRunning = true
        statusText.text = "Çalışıyor..."
        botJob = scope.launch {
            while (isActive && isRunning) {
                val balanceLei = readBalanceFromScreen()
                if (balanceLei == null) {
                    statusText.text = "Bakiye okunamadı, bekleniyor..."
                    delay(3000)
                    continue
                }

                val balanceUnits = (balanceLei * 2.0).roundToInt()
                val decision = StrategyEngine.nextMove(balanceUnits, targetUnits)

                if (decision.shouldStop) {
                    statusText.text = "Durdu: ${decision.reason} ($balanceLei lei)"
                    stopBot()
                    break
                }

                statusText.text = "Bakiye: $balanceLei | ${decision.betType.label} x${decision.chipTaps}"

                val chip = getPoint("chip05", 980f, 1180f)
                performTap(chip.x, chip.y)
                delay(250)

                val targetPoint = getPoint(decision.betType.name, 540f, 920f)
                repeat(decision.chipTaps) {
                    performTap(targetPoint.x, targetPoint.y)
                    delay(180)
                }

                delay(roundDelayMs)
            }
        }
    }

    private fun stopBot() {
        isRunning = false
        botJob?.cancel()
    }

    private fun performTap(x: Float, y: Float) {
        val path = Path().apply { moveTo(x, y) }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, 60))
            .build()
        dispatchGesture(gesture, null, null)
    }

    private suspend fun readBalanceFromScreen(): Double? = suspendCancellableCoroutine { cont ->
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            cont.resume(null) {}
            return@suspendCancellableCoroutine
        }

        takeScreenshot(
            Display.DEFAULT_DISPLAY,
            mainExecutor,
            object : TakeScreenshotCallback {
                override fun onSuccess(screenshot: ScreenshotResult) {
                    try {
                        val hwBitmap = Bitmap.wrapHardwareBuffer(
                            screenshot.hardwareBuffer, screenshot.colorSpace
                        )
                        val swBitmap = hwBitmap?.copy(Bitmap.Config.ARGB_8888, false)
                        screenshot.hardwareBuffer.close()

                        if (swBitmap == null) {
                            cont.resume(null) {}
                            return
                        }

                        val balCenter = getPoint("BAL_CENTER", 220f, 2020f)
                        val left = (balCenter.x.toInt() - 220).coerceIn(0, swBitmap.width - 1)
                        val top = (balCenter.y.toInt() - 80).coerceIn(0, swBitmap.height - 1)
                        val width = 440.coerceAtMost(swBitmap.width - left)
                        val height = 160.coerceAtMost(swBitmap.height - top)

                        val cropped = Bitmap.createBitmap(swBitmap, left, top, width, height)
                        val image = InputImage.fromBitmap(cropped, 0)

                        recognizer.process(image)
                            .addOnSuccessListener { visionText ->
                                val regex = Regex("(\\d+[.,]\\d{1,2})")
                                val match = regex.find(visionText.text)
                                val value = match?.value?.replace(",", ".")?.toDoubleOrNull()
                                cont.resume(value) {}
                            }
                            .addOnFailureListener {
                                cont.resume(null) {}
                            }
                    } catch (e: Exception) {
                        cont.resume(null) {}
                    }
                }

                override fun onFailure(errorCode: Int) {
                    cont.resume(null) {}
                }
            }
        )
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {}
    override fun onInterrupt() { stopBot() }

    override fun onDestroy() {
        super.onDestroy()
        stopBot()
        overlayView?.let { windowManager?.removeView(it) }
        calibView?.let { windowManager?.removeView(it) }
    }
}
