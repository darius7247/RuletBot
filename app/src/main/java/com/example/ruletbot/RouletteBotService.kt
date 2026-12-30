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
import kotlin.math.*
import kotlin.random.Random

class RouletteBotService : AccessibilityService() {

    private val scope = CoroutineScope(Dispatchers.Main + SupervisorJob())
    private var botJob: Job? = null
    private var radarRefreshJob: Job? = null

    private var isRunning = false
    private var isCollapsed = false
    private var isCurtainOn = false
    private var isRadarVisible = false

    private var windowManager: WindowManager? = null
    private var overlayView: View? = null
    private var overlayParams: WindowManager.LayoutParams? = null
    private var calibView: View? = null
    private var previewView: View? = null
    private var curtainView: View? = null
    private var blackBoxView: View? = null
    private var radarOverlayView: View? = null
    private var radarParams: WindowManager.LayoutParams? = null
    private var radarCanvasView: WheelRadarView? = null
    private var radarInfoText: TextView? = null
    private var ellipseCalibView: View? = null

    private lateinit var headerTitle: TextView
    private lateinit var modeSwitchChip: TextView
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
    private var lastRecordedStripHead: List<Int> = emptyList()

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
    private fun currentPhysicsCfg(): WheelEllipseConfig = PhysicsPrefs.load(this)

    private fun appendLog(msg: String) {
        val stamped = "[${timeFmt.format(Date())}] $msg"
        if (blackBoxLogs.size >= 30) blackBoxLogs.removeFirst()
        blackBoxLogs.addLast(stamped)
        if (recentLogs.size >= 3) recentLogs.removeFirst()
        recentLogs.addLast("• $msg")
        if (::logText.isInitialized) logText.text = recentLogs.joinToString("\n")
    }

    private fun vibrateShort(ms: Long = 160L) {
        if (!currentSettings().vibrateOnAlert) return
        runCatching {
            @Suppress("DEPRECATION")
            val v = getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator ?: return
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                v.vibrate(VibrationEffect.createOneShot(ms, VibrationEffect.DEFAULT_AMPLITUDE))
            } else {
                @Suppress("DEPRECATION")
                v.vibrate(ms)
            }
        }
    }

    private fun updateKeepScreenOn(enable: Boolean) {
        val p = overlayParams ?: return
        val want = enable && currentSettings().keepScreenOn
        val newFlags = if (want) p.flags or WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
        else p.flags and WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON.inv()
        if (newFlags != p.flags) {
            p.flags = newFlags
            runCatching { windowManager?.updateViewLayout(overlayView, p) }
        }
    }

    private fun fullScreenOverlayParams(touchable: Boolean): WindowManager.LayoutParams {
        val base = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
        val flags = if (touchable) base else (base or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE)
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

    // =========================================================================
    // v5.0 CANLI ÇARK RADARI HUD + 2-DOKUNUŞ BALİSTİK KRONOMETRE
    // =========================================================================
    private fun toggleWheelRadar() {
        isRadarVisible = !isRadarVisible
        if (!isRadarVisible) {
            radarRefreshJob?.cancel()
            radarOverlayView?.let { runCatching { windowManager?.removeView(it) } }
            radarOverlayView = null
            radarCanvasView = null
            return
        }

        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#E80B1220"))
            setPadding(14, 10, 14, 10)
        }

        val titleBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val titleTv = TextView(this).apply {
            text = "◎ v5.0 ÇARK RADARI (FFT+EKF)"
            setTextColor(Color.parseColor("#38BDF8"))
            textSize = 11f
            setTypeface(null, Typeface.BOLD)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        val closeTv = TextView(this).apply {
            text = " ✕ "
            setTextColor(Color.WHITE)
            setBackgroundColor(Color.parseColor("#991B1B"))
            textSize = 12f
            setPadding(8, 2, 8, 2)
            setOnClickListener { toggleWheelRadar() }
        }
        titleBar.addView(titleTv)
        titleBar.addView(closeTv)

        val radarView = WheelRadarView(this).apply {
            layoutParams = LinearLayout.LayoutParams(340, 340).apply {
                gravity = Gravity.CENTER_HORIZONTAL
                setMargins(0, 6, 0, 6)
            }
        }
        radarCanvasView = radarView

        val infoTv = TextView(this).apply {
            text = "Fizik bekleniyor..."
            setTextColor(Color.parseColor("#E2E8F0"))
            textSize = 10.5f
        }
        radarInfoText = infoTv

        // Yedek 2-Dokunuş Balistik Kronometre Tuşları (Kamera açısı değişirse)
        val tapRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        tapRow.addView(smallBtn("0 Geçti") { PhysicsHub.onManualZeroTap() })
        tapRow.addView(smallBtn("TOP Geçti") { PhysicsHub.onManualBallTap(currentPhysicsCfg().dropOmegaRadPerSec) })
        tapRow.addView(smallBtn("İkiz Sıfırla") {
            PhysicsHub.resetAll()
            appendLog("Fizik + Dijital İkiz sıfırlandı")
        })

        card.addView(titleBar)
        card.addView(radarView)
        card.addView(infoTv)
        card.addView(tapRow)

        val rp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.END
            x = 18
            y = 190
        }

        // Sürüklenebilir başlık
        var ix = 0; var iy = 0; var tx = 0f; var ty = 0f
        titleBar.setOnTouchListener { _, ev ->
            when (ev.action) {
                MotionEvent.ACTION_DOWN -> { ix = rp.x; iy = rp.y; tx = ev.rawX; ty = ev.rawY; true }
                MotionEvent.ACTION_MOVE -> {
                    rp.x = (ix - (ev.rawX - tx).toInt()).coerceAtLeast(0)
                    rp.y = (iy + (ev.rawY - ty).toInt()).coerceAtLeast(0)
                    runCatching { windowManager?.updateViewLayout(card, rp) }
                    true
                }
                else -> false
            }
        }

        radarParams = rp
        radarOverlayView = card
        runCatching { windowManager?.addView(card, rp) }

        radarRefreshJob?.cancel()
        radarRefreshJob = scope.launch {
            while (isActive && isRadarVisible) {
                val t = PhysicsHub.telemetry
                radarCanvasView?.update(t)
                val targetStr = if (t.ballisticCenterNumber != null) {
                    val badge = if (t.doubleLockConfluence) "★ ÇİFT KİLİT" else if (t.isLocked) "● KİLİT" else "○"
                    "$badge #${t.ballisticCenterNumber} (±3: ${t.ballisticArcNumbers.joinToString(",")})"
                } else if (t.signature.predictedCenterNumber != null) {
                    "İmza (${t.signature.activeDirection}): #${t.signature.predictedCenterNumber}"
                } else {
                    "Hedef bekleniyor"
                }

                radarInfoText?.text =
                    "FPS:${t.fps} | Çark:%.1f RPM | Ses:${if (t.audioImpactFlash) "DARBE!" else "%.0f".format(t.audioEnergy)}\n".format(t.rotorRpm) +
                    "$targetStr\n" +
                    "İmza(${t.signature.activeDirection}): R=%.2f (p=%.2f)%s\n".format(
                        t.signature.rayleighR, t.signature.pValue,
                        if (t.signature.dealerChangedWarning) " [KRUPİYE DEĞİŞTİ!]" else ""
                    ) +
                    "İkiz: ${t.twin.verdict} | Sekme:${t.twin.learnedScatterOffset} | Elmas:#${t.twin.dominantDiamondSlot}(%${t.twin.dominantDiamondPct})"
                delay(120L)
            }
        }
    }

    // =========================================================================
    // v5.0 PERSPEKTİF ELİPS KALİBRATÖRÜ (SÜRÜKLE + YARIÇAP + AÇI)
    // =========================================================================
    private fun openEllipseCalibrator() {
        ellipseCalibView?.let { runCatching { windowManager?.removeView(it) } }
        var cfg = currentPhysicsCfg()

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#22000000"))
        }

        val drawLayer = object : View(this) {
            private val outerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE; strokeWidth = 5f; color = Color.parseColor("#38BDF8")
            }
            private val innerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE; strokeWidth = 4f; color = Color.parseColor("#4ADE80")
            }
            private val centerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.FILL; color = Color.parseColor("#F59E0B")
            }
            private val loc = IntArray(2)

            override fun onDraw(canvas: Canvas) {
                super.onDraw(canvas)
                getLocationOnScreen(loc)
                val sw = resources.displayMetrics.widthPixels.toFloat()
                val sh = resources.displayMetrics.heightPixels.toFloat()
                val cx = cfg.cxNorm * sw - loc[0]
                val cy = cfg.cyNorm * sh - loc[1]
                val rx = cfg.rxNorm * sw
                val ry = cfg.ryNorm * sh

                canvas.save()
                canvas.rotate(cfg.tiltDeg, cx, cy)
                canvas.drawOval(cx - rx, cy - ry, cx + rx, cy + ry, outerPaint)
                canvas.drawOval(
                    cx - rx * cfg.innerRatio, cy - ry * cfg.innerRatio,
                    cx + rx * cfg.innerRatio, cy + ry * cfg.innerRatio, innerPaint
                )
                canvas.drawCircle(cx, cy, 10f, centerPaint)
                canvas.restore()
            }
        }.apply {
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f)
            setOnTouchListener { v, ev ->
                if (ev.action == MotionEvent.ACTION_DOWN || ev.action == MotionEvent.ACTION_MOVE) {
                    val sw = resources.displayMetrics.widthPixels.toFloat()
                    val sh = resources.displayMetrics.heightPixels.toFloat()
                    cfg = cfg.copy(
                        cxNorm = (ev.rawX / sw).coerceIn(0.10f, 0.90f),
                        cyNorm = (ev.rawY / sh).coerceIn(0.08f, 0.85f)
                    )
                    v.invalidate()
                    true
                } else false
            }
        }

        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#EE0F172A"))
            setPadding(16, 12, 16, 28)
        }
        bar.addView(TextView(this).apply {
            text = "MAVİ = Top Rayı | YEŞİL = Cep Halkası (Ekrana dokunup merkezi kaydır)"
            setTextColor(Color.WHITE)
            textSize = 11.5f
            setPadding(0, 0, 0, 8)
        })

        val row1 = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        row1.addView(smallBtn("Geniş -") { cfg = cfg.copy(rxNorm = (cfg.rxNorm - 0.015f).coerceAtLeast(0.08f)); drawLayer.invalidate() })
        row1.addView(smallBtn("Geniş +") { cfg = cfg.copy(rxNorm = (cfg.rxNorm + 0.015f).coerceAtMost(0.48f)); drawLayer.invalidate() })
        row1.addView(smallBtn("Yüks -") { cfg = cfg.copy(ryNorm = (cfg.ryNorm - 0.012f).coerceAtLeast(0.04f)); drawLayer.invalidate() })
        row1.addView(smallBtn("Yüks +") { cfg = cfg.copy(ryNorm = (cfg.ryNorm + 0.012f).coerceAtMost(0.35f)); drawLayer.invalidate() })

        val row2 = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        row2.addView(smallBtn("İç -") { cfg = cfg.copy(innerRatio = (cfg.innerRatio - 0.03f).coerceAtLeast(0.35f)); drawLayer.invalidate() })
        row2.addView(smallBtn("İç +") { cfg = cfg.copy(innerRatio = (cfg.innerRatio + 0.03f).coerceAtMost(0.88f)); drawLayer.invalidate() })
        row2.addView(smallBtn("Açı ↺") { cfg = cfg.copy(tiltDeg = (cfg.tiltDeg - 3f).coerceAtLeast(-45f)); drawLayer.invalidate() })
        row2.addView(smallBtn("Açı ↻") { cfg = cfg.copy(tiltDeg = (cfg.tiltDeg + 3f).coerceAtMost(45f)); drawLayer.invalidate() })

        val row3 = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        row3.addView(smallBtn("KAYDET") {
            PhysicsPrefs.save(this, cfg)
            ellipseCalibView?.let { runCatching { windowManager?.removeView(it) } }
            ellipseCalibView = null
            appendLog("Çark elipsi kaydedildi")
            statusText.text = "Çark elipsi kaydedildi — Radar'ı açabilirsin"
        })
        row3.addView(smallBtn("İPTAL") {
            ellipseCalibView?.let { runCatching { windowManager?.removeView(it) } }
            ellipseCalibView = null
        })

        bar.addView(row1); bar.addView(row2); bar.addView(row3)
        root.addView(drawLayer); root.addView(bar)

        ellipseCalibView = root
        runCatching { windowManager?.addView(root, fullScreenOverlayParams(touchable = true)) }
    }

    private fun toggleStealthCurtain() {
        isCurtainOn = !isCurtainOn
        if (isCurtainOn) {
            val cv = View(this).apply { setBackgroundColor(Color.parseColor("#E6000000")) }
            curtainView?.let { runCatching { windowManager?.removeView(it) } }
            curtainView = cv
            runCatching { windowManager?.addView(cv, fullScreenOverlayParams(touchable = false)) }
            overlayView?.let { ov ->
                overlayParams?.let { op ->
                    runCatching { windowManager?.removeView(ov); windowManager?.addView(ov, op) }
                }
            }
            curtainBtn.setBackgroundColor(Color.parseColor("#0284C7"))
        } else {
            curtainView?.let { runCatching { windowManager?.removeView(it) } }
            curtainView = null
            curtainBtn.setBackgroundColor(Color.parseColor("#334155"))
        }
    }

    private fun showBlackBoxDialog() {
        blackBoxView?.let { runCatching { windowManager?.removeView(it) } }
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#F20F172A"))
            setPadding(32, 36, 32, 36)
        }
        val t = PhysicsHub.telemetry
        box.addView(TextView(this).apply {
            text = "Kara Kutu & Dijital İkiz Raporu (v5.0)"
            setTextColor(Color.parseColor("#38BDF8"))
            textSize = 15f
            setTypeface(null, Typeface.BOLD)
            setPadding(0, 0, 0, 10)
        })
        box.addView(TextView(this).apply {
            text = "İkiz: ${t.twin.verdict} | Tur:${t.twin.recordedSpins} | Sekme:${t.twin.learnedScatterOffset} | Pencere:%.1fs\n".format(t.twin.avgBetWindowSec) +
                    "İmza CW:${t.signature.cwCount} / CCW:${t.signature.ccwCount} | R=%.2f (p=%.2f)".format(t.signature.rayleighR, t.signature.pValue)
            setTextColor(Color.parseColor("#4ADE80"))
            textSize = 11.5f
            setPadding(0, 0, 0, 12)
        })
        val scroll = ScrollView(this).apply {
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 560)
        }
        scroll.addView(TextView(this).apply {
            text = if (blackBoxLogs.isEmpty()) "Henüz kayıt yok." else blackBoxLogs.joinToString("\n")
            setTextColor(Color.parseColor("#E2E8F0"))
            textSize = 11f
        })
        box.addView(scroll)
        box.addView(Button(this).apply {
            text = "Kapat"
            setOnClickListener {
                blackBoxView?.let { runCatching { windowManager?.removeView(it) } }
                blackBoxView = null
            }
        })
        val params = Window
