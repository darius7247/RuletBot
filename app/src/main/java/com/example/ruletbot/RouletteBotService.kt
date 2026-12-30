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

    // =========================================================================
    // ÖZEL 9 TURLUK SONSUZ DÜZİNE DÖNGÜSÜ DURUMU
    // =========================================================================
    private var isDozenCycleMode = false
    private var dozenStep = 0
    private var dozenMultiplier = 1
    private var sawBettingCloseSinceBet = false
    private var betPlacedAtMs = 0L
    private val dozenCyclePairs = listOf(
        Pair("DOZEN", "DOZEN_2"),   // Tur 1: 1. + 2. Düzine
        Pair("DOZEN", "DOZEN_3"),   // Tur 2: 1. + 3. Düzine
        Pair("DOZEN", "DOZEN_2"),   // Tur 3: 1. + 2. Düzine
        Pair("DOZEN_2", "DOZEN"),   // Tur 4: 2. + 1. Düzine
        Pair("DOZEN_2", "DOZEN_3"), // Tur 5: 2. + 3. Düzine
        Pair("DOZEN_2", "DOZEN"),   // Tur 6: 2. + 1. Düzine
        Pair("DOZEN_3", "DOZEN"),   // Tur 7: 3. + 1. Düzine
        Pair("DOZEN_3", "DOZEN_2"), // Tur 8: 3. + 2. Düzine
        Pair("DOZEN_3", "DOZEN")    // Tur 9: 3. + 1. Düzine
    )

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
    private lateinit var dozenModeBtn: Button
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
        isDozenCycleMode = getSharedPreferences("dozen_cycle_prefs", Context.MODE_PRIVATE)
            .getBoolean("enabled", false)
        showOverlay()
    }

    private fun saveDozenModePref(enabled: Boolean) {
        getSharedPreferences("dozen_cycle_prefs", Context.MODE_PRIVATE)
            .edit().putBoolean("enabled", enabled).apply()
    }

    private fun dozenLabel(key: String): String = when (key) {
        "DOZEN" -> "1.Düz"
        "DOZEN_2" -> "2.Düz"
        "DOZEN_3" -> "3.Düz"
        else -> key
    }

    private fun isNumberInDozen(num: Int, key: String): Boolean = when (key) {
        "DOZEN" -> num in 1..12
        "DOZEN_2" -> num in 13..24
        "DOZEN_3" -> num in 25..36
        else -> false
    }

    private fun updateDozenBtnUi() {
        if (!::dozenModeBtn.isInitialized) return
        if (isDozenCycleMode) {
            dozenModeBtn.text = "★ 9-TUR DÜZİNE: AÇIK (Diğerleri Kapalı)"
            dozenModeBtn.setBackgroundColor(Color.parseColor("#D97706"))
            dozenModeBtn.setTextColor(Color.WHITE)
        } else {
            dozenModeBtn.text = "9-Tur Düzine Taktiği: KAPALI"
            dozenModeBtn.setBackgroundColor(Color.parseColor("#334155"))
            dozenModeBtn.setTextColor(Color.parseColor("#E2E8F0"))
        }
        updateHeaderSummary()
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

        var ix = 0
        var iy = 0
        var tx = 0f
        var ty = 0f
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
            text = "≡ v5.0 FİZİK"
            setTextColor(Color.parseColor("#38BDF8"))
            textSize = 12f
            setTypeface(null, Typeface.BOLD)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }

        modeSwitchChip = TextView(this).apply {
            val sigOnly = currentPhysicsCfg().signalOnlyMode
            text = if (sigOnly) " SİNYAL " else " OTO "
            setTextColor(Color.WHITE)
            textSize = 10.5f
            setTypeface(null, Typeface.BOLD)
            setBackgroundColor(Color.parseColor(if (sigOnly) "#7C3AED" else "#0284C7"))
            setPadding(8, 5, 8, 5)
            setOnClickListener {
                val cur = currentPhysicsCfg()
                val next = !cur.signalOnlyMode
                PhysicsPrefs.save(this@RouletteBotService, cur.copy(signalOnlyMode = next))
                text = if (next) " SİNYAL " else " OTO "
                setBackgroundColor(Color.parseColor(if (next) "#7C3AED" else "#0284C7"))
                appendLog(if (next) "SİNYAL Modu (tıklama kapalı)" else "OTO Modu (otomatik bahis)")
            }
        }

        miniToggleBtn = TextView(this).apply {
            text = " ▶ "
            setTextColor(Color.WHITE)
            textSize = 13f
            setTypeface(null, Typeface.BOLD)
            setBackgroundColor(Color.parseColor("#16A34A"))
            setPadding(10, 4, 10, 4)
            setOnClickListener { if (isRunning) stopBot("Kullanıcı durdurdu") else startBot() }
        }

        curtainBtn = TextView(this).apply {
            text = " ☾ "
            setTextColor(Color.WHITE)
            textSize = 13f
            setBackgroundColor(Color.parseColor("#334155"))
            setPadding(8, 4, 8, 4)
            setOnClickListener { toggleStealthCurtain() }
        }

        val collapseBtn = TextView(this).apply {
            text = " − "
            setTextColor(Color.WHITE)
            textSize = 13f
            setTypeface(null, Typeface.BOLD)
            setBackgroundColor(Color.parseColor("#334155"))
            setPadding(10, 4, 10, 4)
            setOnClickListener {
                isCollapsed = !isCollapsed
                bodyContainer.visibility = if (isCollapsed) View.GONE else View.VISIBLE
                text = if (isCollapsed) " + " else " − "
                updateHeaderSummary()
            }
        }

        headerRow.addView(headerTitle)
        headerRow.addView(modeSwitchChip)
        headerRow.addView(View(this).apply { layoutParams = LinearLayout.LayoutParams(5, 1) })
        headerRow.addView(miniToggleBtn)
        headerRow.addView(View(this).apply { layoutParams = LinearLayout.LayoutParams(5, 1) })
        headerRow.addView(curtainBtn)
        headerRow.addView(View(this).apply { layoutParams = LinearLayout.LayoutParams(5, 1) })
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
            text = "v5.0 Hazır — 9-Tur Düzine veya Radar açabilirsin"
            setTextColor(Color.WHITE)
            textSize = 11.5f
        }
        statsText = TextView(this).apply {
            text = "Bal: - | K/Z: 0.00 | Fizik: Hazır"
            setTextColor(Color.parseColor("#CBD5E1"))
            textSize = 11f
            setPadding(0, 3, 0, 4)
        }
        logText = TextView(this).apply {
            text = "• v5.0 + 9-Tur Düzine Döngüsü hazır"
            setTextColor(Color.parseColor("#94A3B8"))
            textSize = 10f
            setPadding(0, 2, 0, 6)
        }

        dozenModeBtn = Button(this).apply {
            textSize = 11f
            minHeight = 0
            minimumHeight = 76
            setPadding(8, 6, 8, 6)
            setOnClickListener {
                isDozenCycleMode = !isDozenCycleMode
                saveDozenModePref(isDozenCycleMode)
                if (isDozenCycleMode) {
                    dozenStep = 0
                    dozenMultiplier = 1
                    sawBettingCloseSinceBet = false
                    appendLog("9-Tur Düzine AÇILDI (Diğer taktikler kapalı)")
                    statusText.text = "9-Tur Düzine Aktif — Tur 1/9 (1.+2. Düz) | 1x"
                } else {
                    appendLog("9-Tur Düzine KAPATILDI (Normal mod)")
                    statusText.text = "Normal v5.0 modu aktif"
                }
                updateDozenBtnUi()
            }
        }
        updateDozenBtnUi()

        toggleBtn = Button(this).apply {
            text = "Başlat"
            textSize = 12f
            setOnClickListener { if (isRunning) stopBot("Kullanıcı durdurdu") else startBot() }
        }

        val physicsRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        physicsRow.addView(smallBtn("◎ Radar") { toggleWheelRadar() })
        physicsRow.addView(smallBtn("◯ Elips") { stopBot(); openEllipseCalibrator() })
        physicsRow.addView(smallBtn("Kara Kutu") { showBlackBoxDialog() })

        val scanRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        scanRow.addView(smallBtn("Oto Kalibre") { stopBot(); runAutoCalibration() })
        scanRow.addView(smallBtn("2 Nokta 1-36") { stopBot(); startTwoPointCalibration() })
        scanRow.addView(smallBtn("Noktalar") { showCalibrationPreview() })

        val quickRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        quickRow.addView(smallBtn("Bakiye") { stopBot(); startManualSteps(listOf("BAL_CENTER" to "Bakiye sayısının ortasına dokun")) })
        quickRow.addView(smallBtn("Fiş") { stopBot(); startManualSteps(listOf("chip05" to "Taban fişine dokun")) })
        quickRow.addView(smallBtn("Düzine Seç") {
            stopBot()
            startManualSteps(
                listOf(
                    "DOZEN" to "1. Düzine (PRIMUL 12 / 1st 12) ortasına dokun",
                    "DOZEN_2" to "2. Düzine (AL 2-LEA 12 / 2nd 12) ortasına dokun",
                    "DOZEN_3" to "3. Düzine (AL 3-LEA 12 / 3rd 12) ortasına dokun"
                )
            )
        })
        quickRow.addView(smallBtn("Sıfırla") {
            stopBot()
            StrategyEngine.resetSession(0.0)
            PhysicsHub.resetAll()
            dozenStep = 0; dozenMultiplier = 1
            sawBettingCloseSinceBet = false
            virtualBalance = 500.0; lastKnownBalance = 0.0
            hasPendingBet = false; chipSelectedOnCurrentTable = false
            tableCooldownMap.clear(); recentLogs.clear()
            statsText.text = "Bal: - | K/Z: 0.00 | El: 0"
            statusText.text = "Oturum, düzine sırası ve fizik sıfırlandı"
            updateHeaderSummary()
        })

        bodyContainer.addView(statusText)
        bodyContainer.addView(statsText)
        bodyContainer.addView(logText)
        bodyContainer.addView(dozenModeBtn)
        bodyContainer.addView(toggleBtn)
        bodyContainer.addView(physicsRow)
        bodyContainer.addView(scanRow)
        bodyContainer.addView(quickRow)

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
            x = savedPos.first; y = savedPos.second
        }
        windowManager?.addView(overlayView, overlayParams)
        updateHeaderSummary()
    }

    private fun smallBtn(label: String, onClick: () -> Unit): Button = Button(this).apply {
        text = label
        textSize = 10f
        setPadding(5, 4, 5, 4)
        minHeight = 0
        minimumHeight = 72
        layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        setOnClickListener { onClick() }
    }

    private fun updateHeaderSummary() {
        val s = currentSettings()
        val tag = when {
            isDozenCycleMode -> "DÜZİNE T${dozenStep + 1}/9"
            PhysicsHub.isCaptureRunning -> "60FPS"
            else -> "v5.0"
        }
        headerTitle.text = if (isCollapsed) {
            val balStr = if (lastKnownBalance > 0.0) "%.2f".format(lastKnownBalance) else "-"
            "≡ $tag | $balStr"
        } else {
            "≡ $tag • ${s.profileId}"
        }
        if (::miniToggleBtn.isInitialized) {
            miniToggleBtn.text = if (isRunning) " ■ " else " ▶ "
            miniToggleBtn.setBackgroundColor(Color.parseColor(if (isRunning) "#DC2626" else "#16A34A"))
        }
    }

    private fun updateStatsUi(currentBal: Double) {
        lastKnownBalance = currentBal
        val net = if (StrategyEngine.startBalance > 0.0) currentBal - StrategyEngine.startBalance else 0.0
        val sign = if (net >= 0.0) "+" else ""
        if (isDozenCycleMode) {
            val pair = dozenCyclePairs[dozenStep]
            statsText.text = "Bal: %.2f | K/Z: %s%.2f | T%d/9 (%s+%s) %dx".format(
                currentBal, sign, net, dozenStep + 1, dozenLabel(pair.first), dozenLabel(pair.second), dozenMultiplier
            )
        } else {
            val t = PhysicsHub.telemetry
            statsText.text = "Bal: %.2f | K/Z: %s%.2f | R:%.2f | %s".format(
                currentBal, sign, net, t.signature.rayleighR, StrategyEngine.liveState.activeBrainTag
            )
        }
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
            statusText.text = "Kayıtlı nokta yok — Düzine Seç veya Oto Kalibre yap"
            return
        }
        previewView?.let { runCatching { windowManager?.removeView(it) } }

        val markerView = object : View(this) {
            private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
            private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 4f; color = Color.WHITE }
            private val txtPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; textSize = 24f; typeface = Typeface.DEFAULT_BOLD }
            private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#CC0F172A") }
            private val loc = IntArray(2)

            override fun onDraw(canvas: Canvas) {
                super.onDraw(canvas)
                getLocationOnScreen(loc)
                for ((key, pt) in pts) {
                    val dx = pt.x - loc[0]; val dy = pt.y - loc[1]
                    dotPaint.color = when (key) {
                        "BAL_CENTER" -> Color.parseColor("#22C55E")
                        "chip05" -> Color.parseColor("#F59E0B")
                        "DOZEN", "DOZEN_2", "DOZEN_3" -> Color.parseColor("#A855F7")
                        "RED" -> Color.parseColor("#EF4444")
                        "BLACK" -> Color.parseColor("#64748B")
                        else -> Color.parseColor("#38BDF8")
                    }
                    canvas.drawCircle(dx, dy, 14f, dotPaint)
                    canvas.drawCircle(dx, dy, 14f, ringPaint)
                    val tw = txtPaint.measureText(key)
                    val rx = (dx - tw / 2f - 6f).coerceAtLeast(4f)
                    val ry = (dy - 24f).coerceAtLeast(30f)
                    canvas.drawRoundRect(rx, ry - 24f, rx + tw + 12f, ry + 6f, 6f, 6f, bgPaint)
                    canvas.drawText(key, rx + 6f, ry, txtPaint)
                }
            }
        }
        previewView = markerView
        runCatching { windowManager?.addView(markerView, fullScreenOverlayParams(touchable = false)) }
        scope.launch {
            delay(3200L)
            previewView?.let { runCatching { windowManager?.removeView(it) } }
            previewView = null
        }
    }

    private fun startTwoPointCalibration() {
        val s = currentSettings()
        var pt1: PointF? = null
        statusText.text = "1/2: '1' kutusunun ortasına dokun"
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            setBackgroundColor(Color.parseColor("#2400E5FF"))
            setPadding(0, 0, 0, 110)
        }
        val hintTxt = TextView(this).apply {
            text = "1/2: '1' KUTUSUNUN ORTASINA DOKUN"
            setTextColor(Color.WHITE); setBackgroundColor(Color.parseColor("#EE0F172A"))
            textSize = 14f; setTypeface(null, Typeface.BOLD); setPadding(28, 18, 28, 18)
        }
        container.addView(hintTxt)
        container.addView(Button(this).apply {
            text = "İptal"; setOnClickListener {
                calibView?.let { runCatching { windowManager?.removeView(it) } }; calibView = null
            }
        })
        container.setOnTouchListener { _, ev ->
            if (ev.action == MotionEvent.ACTION_DOWN) {
                if (pt1 == null) {
                    pt1 = PointF(ev.rawX, ev.rawY)
                    hintTxt.text = "2/2: '36' KUTUSUNUN ORTASINA DOKUN"
                } else {
                    BotPrefs.saveTwoPointGrid(this, s.profileId, pt1!!, PointF(ev.rawX, ev.rawY), resources.displayMetrics.widthPixels.toFloat())
                    calibView?.let { runCatching { windowManager?.removeView(it) } }; calibView = null
                    appendLog("2 Nokta 1-36 kaydedildi")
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
        statusText.text = "Masa taranıyor..."
        scope.launch {
            val bmp = captureFullScreen(hidePanel = true) ?: return@launch
            try {
                val report = UniversalTableScanner.scanAndSave(this@RouletteBotService, bmp, recognizer, s)
                statusText.text = report.summary
                appendLog(report.summary)
                report.detectedBalance?.let { updateStatsUi(it) }
                showCalibrationPreview()
            } finally {
                if (!bmp.isRecycled) bmp.recycle()
            }
        }
    }

    private fun startManualSteps(steps: List<Pair<String, String>>) {
        val s = currentSettings()
        activeManualSteps = steps; calibIndex = 0
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            setBackgroundColor(Color.parseColor("#2600E5FF"))
            setPadding(0, 0, 0, 110)
        }
        val hintTxt = TextView(this).apply {
            text = steps[0].second; setTextColor(Color.WHITE)
            setBackgroundColor(Color.parseColor("#EE0F172A"))
            textSize = 14f; setTypeface(null, Typeface.BOLD); setPadding(28, 18, 28, 18)
        }
        container.addView(hintTxt)
        container.addView(Button(this).apply {
            text = "İptal"; setOnClickListener {
                calibView?.let { runCatching { windowManager?.removeView(it) } }; calibView = null
            }
        })
        container.setOnTouchListener { _, ev ->
            if (ev.action == MotionEvent.ACTION_DOWN) {
                val key = activeManualSteps[calibIndex].first
                BotPrefs.savePoint(this, s.profileId, key, ev.rawX, ev.rawY)
                if (key == "RED") BotPrefs.savePoint(this, s.profileId, "EVEN", ev.rawX, ev.rawY)
                if (key == "chip05") BotPrefs.saveChipDenom(this, s.profileId, s.baseChipValue, ev.rawX, ev.rawY)
                calibIndex++
                if (calibIndex >= activeManualSteps.size) {
                    calibView?.let { runCatching { windowManager?.removeView(it) } }; calibView = null
                    appendLog("Manuel nokta kaydedildi: $key")
                    showCalibrationPreview()
                } else {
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
        val s = currentSettings()
        isRunning = true
        toggleBtn.text = "Durdur"
        hasPendingBet = false
        sawBettingCloseSinceBet = false
        betPlacedAtMs = 0L
        chipSelectedOnCurrentTable = false
        updateKeepScreenOn(true)
        updateHeaderSummary()
        val modeLabel = when {
            isDozenCycleMode -> "9-TUR DÜZİNE"
            currentPhysicsCfg().signalOnlyMode -> "SİNYAL"
            else -> "OTO"
        }
        appendLog("Başladı ($modeLabel)")

        botJob = scope.launch {
            if (s.dryRunMode) runDryRunLoop()
            else runTablePhysicsAndBrainLoop()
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
            if (wasRunning && reason != "Kullanıcı durdurdu") vibrateShort(240L)
        }
        updateHeaderSummary()
    }

    private suspend fun runDryRunLoop() {
        val simHist = ArrayDeque<Int>()
        repeat(10) { simHist.addFirst(Random.nextInt(0, 37)) }
        while (scope.isActive && isRunning) {
            val s = currentSettings()
            if (StrategyEngine.startBalance <= 0.0) {
                virtualBalance = 500.0; StrategyEngine.resetSession(virtualBalance)
            }
            val rolled = Random.nextInt(0, 37)
            simHist.addFirst(rolled); if (simHist.size > 20) simHist.removeLast()
            PhysicsHub.onNewSpinResult(rolled)

            if (isDozenCycleMode) {
                val pair = dozenCyclePairs[dozenStep]
                val hit = isNumberInDozen(rolled, pair.first) || isNumberInDozen(rolled, pair.second)
                val stakePerDozen = dozenMultiplier * s.baseChipValue
                val delta = if (hit) stakePerDozen else -(2.0 * stakePerDozen)
                virtualBalance = (virtualBalance + delta).coerceAtLeast(0.0)
                val turnNum = dozenStep + 1
                val usedMult = dozenMultiplier
                if (hit) {
                    dozenMultiplier = 1
                } else {
                    dozenMultiplier = (dozenMultiplier * 3).coerceAtMost(243)
                }
                dozenStep = (dozenStep + 1) % dozenCyclePairs.size
                updateStatsUi(virtualBalance)
                statusText.text = "[TEST DÜZİNE T$turnNum/9] #$rolled | ${dozenLabel(pair.first)}+${dozenLabel(pair.second)} (${usedMult}x) -> ${if (hit) "KAZANDI" else "KAYIP (3x)"}"
                delay(2200L)
                continue
            }

            val nums = simHist.toList()
            val decision = StrategyEngine.nextAutonomousMove(virtualBalance, s, nums, nums.map { RouletteMath.colorChar(it) })
            if (decision.shouldStop) { stopBot("[TEST] ${decision.reason}"); return }
            if (!decision.skipRound && !decision.isVirtual) {
                val net = StrategyEngine.evaluateDryRun(decision.orders, rolled)
                virtualBalance = (virtualBalance + net * s.baseChipValue).coerceAtLeast(0.0)
                StrategyEngine.recordOutcome(won = net > 0, netProfitUnits = net, settings = s)
            }
            updateStatsUi(virtualBalance)
            statusText.text = "[TEST] #$rolled | ${decision.summaryLabel()}"
            delay(2500L)
        }
    }

    private suspend fun runTablePhysicsAndBrainLoop() {
        var readFailures = 0
        var pendingWaitCount = 0
        var wasBettingClosed = false

        while (scope.isActive && isRunning) {
            val s = currentSettings()
            val pCfg = currentPhysicsCfg()
            val screenData = readBalanceAndState(s)

            if (screenData.connectionError) {
                stopBot("Bağlantı/Oturum uyarısı")
                return
            }

            if (screenData.bettingClosed) {
                if (!wasBettingClosed) {
                    PhysicsHub.onBettingClosedObserved()
                    wasBettingClosed = true
                }
                if (hasPendingBet) {
                    sawBettingCloseSinceBet = true
                }
                statusText.text = if (isDozenCycleMode) {
                    "Çark dönüyor... | 9-Tur Düzine T${dozenStep + 1}/9 (${dozenMultiplier}x)"
                } else {
                    "Bahisler kapalı | ${PhysicsHub.telemetry.statusNote}"
                }
                delay(2000L)
                continue
            }
            wasBettingClosed = false

            // =================================================================
            // ÖZEL 9 TURLUK DÜZİNE DÖNGÜSÜ (AÇIKKEN SADECE BU ÇALIŞIR)
            // =================================================================
            if (isDozenCycleMode) {
                val balance = screenData.balance
                if (balance == null) {
                    readFailures++
                    statusText.text = "DÜZİNE: Bakiye okunamadı ($readFailures)..."
                    delay(2200L)
                    continue
                }
                readFailures = 0
                if (StrategyEngine.startBalance <= 0.0) StrategyEngine.resetSession(balance)

                if (hasPendingBet) {
                    val elapsedSec = (System.currentTimeMillis() - betPlacedAtMs) / 1000L
                    val wonEarly = balance > balanceBeforeBet + 0.001
                    val spinFinished = sawBettingCloseSinceBet || wonEarly || elapsedSec >= 45L

                    if (!spinFinished) {
                        statusText.text = "DÜZİNE: Bahis oynandı, turun bitmesi bekleniyor (${elapsedSec}sn)..."
                        delay(2000L)
                        continue
                    }

                    // Çark yeni bittiyse ödeme animasyonunun bakiyeye yansıması için kısa bekleme
                    if (sawBettingCloseSinceBet && !wonEarly) {
                        delay(1800L)
                    }
                    val freshBal = readBalanceAndState(s).balance ?: balance
                    val diff = freshBal - balanceBeforeBet

                    when {
                        diff > 0.001 -> {
                            dozenMultiplier = 1
                            dozenStep = (dozenStep + 1) % dozenCyclePairs.size
                            appendLog("Kazanç: +%.2f -> 1x (Sonraki T%d/9)".format(diff, dozenStep + 1))
                        }
                        diff < -0.001 -> {
                            dozenMultiplier = (dozenMultiplier * 3).coerceAtMost(243)
                            dozenStep = (dozenStep + 1) % dozenCyclePairs.size
                            appendLog("Kayıp: %.2f -> %dx (Sonraki T%d/9)".format(diff, dozenMultiplier, dozenStep + 1))
                        }
                        else -> {
                            // Bakiye hiç değişmediyse bahis kabul edilmemiş demektir; katlamadan aynı turu tekrar dene
                            appendLog("Bahis masaya işlenmedi, T%d/9 tekrar deneniyor".format(dozenStep + 1))
                        }
                    }

                    hasPendingBet = false
                    sawBettingCloseSinceBet = false
                    updateStatsUi(freshBal)
                    delay(1200L)
                    continue
                }

                updateStatsUi(balance)

                val neededBalance = 2.0 * dozenMultiplier * s.baseChipValue
                if (balance + 0.001 < neededBalance) {
                    stopBot("Yetersiz bakiye (Gerekli: %.2f, Mevcut: %.2f)".format(neededBalance, balance))
                    return
                }

                val pair = dozenCyclePairs[dozenStep]
                val msg = "T${dozenStep + 1}/9: ${dozenLabel(pair.first)} + ${dozenLabel(pair.second)} (${dozenMultiplier}x)"
                statusText.text = "DÜZİNE $msg"
                appendLog("DÜZİNE $msg")

                balanceBeforeBet = balance
                placeDozenPairOnTable(pair.first, pair.second, dozenMultiplier, s)
                hasPendingBet = true
                sawBettingCloseSinceBet = false
                betPlacedAtMs = System.currentTimeMillis()
                delay(2500L)
                continue
            }

            // =================================================================
            // NORMAL v5.0 FİZİK & OTONOM BEYİN DÖNGÜSÜ
            // =================================================================
            val history = readCurrentTableHistory()
            val head4 = history.numbers.take(4)
            if (head4.isNotEmpty() && head4 != lastRecordedStripHead) {
                if (lastRecordedStripHead.isNotEmpty()) {
                    PhysicsHub.onNewSpinResult(head4.first())
                    appendLog("Sonuç #${head4.first()} -> İkiz (${PhysicsHub.telemetry.twin.recordedSpins} tur)")
                }
                lastRecordedStripHead = head4
            }

            if (pCfg.signalOnlyMode) {
                val t = PhysicsHub.telemetry
                val bal = screenData.balance ?: lastKnownBalance
                if (bal > 0.0) updateStatsUi(bal)
                statusText.text = when {
                    t.doubleLockConfluence -> {
                        vibrateShort(140L)
                        "★ ÇİFT KİLİT: #${t.ballisticCenterNumber} ±3 komşu!"
                    }
                    t.isLocked && t.ballisticCenterNumber != null ->
                        "SİNYAL [Balistik]: #${t.ballisticCenterNumber} (±${"%.1f".format(t.uncertaintyPockets)} cep)"
                    t.signature.predictedCenterNumber != null ->
                        "SİNYAL [İmza ${t.signature.activeDirection}]: #${t.signature.predictedCenterNumber} (R=${"%.2f".format(t.signature.rayleighR)})"
                    else -> "SİNYAL İZLEME | ${t.twin.verdict}"
                }
                delay(1800L)
                continue
            }

            val balance = screenData.balance
            if (balance == null) {
                readFailures++
                statusText.text = "Bakiye okunamadı ($readFailures/3)..."
                delay(2600L)
                continue
            }
            readFailures = 0

            if (StrategyEngine.startBalance <= 0.0) StrategyEngine.resetSession(balance)

            if (hasPendingBet) {
                val diff = balance - balanceBeforeBet
                if (abs(diff) > 0.001) {
                    val netUnits = (diff / s.baseChipValue).roundToInt()
                    StrategyEngine.recordOutcome(won = diff > 0.0, netProfitUnits = netUnits, settings = s)
                    appendLog(if (diff > 0) "Kazanç: +%.2f".format(diff) else "Kayıp: %.2f".format(diff))
                    hasPendingBet = false; pendingWaitCount = 0
                } else {
                    pendingWaitCount++
                    if (pendingWaitCount >= 4) { hasPendingBet = false; pendingWaitCount = 0 }
                    else { statusText.text = "Sonuç bekleniyor ($pendingWaitCount/4)..."; delay(2600L); continue }
                }
            }

            updateStatsUi(balance)

            val decision = if (s.botMode == BotMode.AUTONOMOUS_BRAIN || s.botMode == BotMode.HYBRID_FIND_AND_STAY) {
                StrategyEngine.nextAutonomousMove(balance, s, history.numbers, history.colors)
            } else {
                StrategyEngine.nextMove(balance, s, history.numbers.firstOrNull())
            }

            if (decision.shouldStop) { stopBot(decision.reason); return }
            if (decision.skipRound) {
                statusText.text = decision.reason
                delay(s.roundDelaySec * 1000L)
                continue
            }

            statusText.text = decision.reason.ifEmpty { decision.summaryLabel() }
            appendLog("${StrategyEngine.liveState.activeBrainTag}: ${decision.summaryLabel()}")
            balanceBeforeBet = balance
            placeOrdersOnTable(decision.orders, s)
            hasPendingBet = true; pendingWaitCount = 0
            delay(jitterDelay(s.roundDelaySec * 1000L, s.naturalTapEnabled))
        }
    }

    private suspend fun placeDozenPairOnTable(d1Key: String, d2Key: String, chipTaps: Int, s: BotSettings) {
        val baseChipPt = BotPrefs.getPoint(this, s.profileId, "chip05", 980f, 1180f)
        val savedDenoms = if (s.autoMultiChip) BotPrefs.getSavedChipDenoms(this, s.profileId) else emptyList()

        for (key in listOf(d1Key, d2Key)) {
            if (!isRunning) return
            val targetPt = BotPrefs.getPoint(this, s.profileId, key, 280f, 920f)
            if (s.autoMultiChip && savedDenoms.size >= 2 && chipTaps >= 3) {
                val plan = StrategyEngine.decomposeAmountToChips(chipTaps * s.baseChipValue, savedDenoms, baseChipPt, s.baseChipValue)
                for ((chipPt, tapCount) in plan) {
                    if (!isRunning) return
                    performSafeTap(chipPt.x, chipPt.y, s.naturalTapEnabled)
                    delay(jitterDelay(200L, s.naturalTapEnabled))
                    repeat(tapCount) {
                        if (!isRunning) return
                        performSafeTap(targetPt.x, targetPt.y, s.naturalTapEnabled)
                        delay(jitterDelay(150L, s.naturalTapEnabled))
                    }
                }
            } else {
                if (s.tapChipEveryRound || !chipSelectedOnCurrentTable) {
                    if (BotPrefs.hasPoint(this, s.profileId, "chip05")) {
                        performSafeTap(baseChipPt.x, baseChipPt.y, s.naturalTapEnabled)
                        chipSelectedOnCurrentTable = true
                        delay(jitterDelay(210L, s.naturalTapEnabled))
                    }
                }
                repeat(chipTaps) {
                    if (!isRunning) return
                    performSafeTap(targetPt.x, targetPt.y, s.naturalTapEnabled)
                    delay(jitterDelay(150L, s.naturalTapEnabled))
                }
            }
        }
        if (s.autoSpinEnabled && BotPrefs.hasPoint(this, s.profileId, "SPIN_BTN")) {
            delay(jitterDelay(300L, s.naturalTapEnabled))
            val sp = BotPrefs.getPoint(this, s.profileId, "SPIN_BTN", 940f, 1750f)
            performSafeTap(sp.x, sp.y, s.naturalTapEnabled)
        }
    }

    private suspend fun placeOrdersOnTable(orders: List<BetOrder>, s: BotSettings) {
        val baseChipPt = BotPrefs.getPoint(this, s.profileId, "chip05", 980f, 1180f)
        val savedDenoms = if (s.autoMultiChip) BotPrefs.getSavedChipDenoms(this, s.profileId) else emptyList()

        for (order in orders) {
            val targetPt = BotPrefs.getPoint(this, s.profileId, order.betType.name, 540f, 920f)
            if (s.autoMultiChip && savedDenoms.size >= 2 && order.chipTaps >= 3) {
                val plan = StrategyEngine.decomposeAmountToChips(order.chipTaps * s.baseChipValue, savedDenoms, baseChipPt, s.baseChipValue)
                for ((chipPt, tapCount) in plan) {
                    if (!isRunning) return
                    performSafeTap(chipPt.x, chipPt.y, s.naturalTapEnabled)
                    delay(jitterDelay(200L, s.naturalTapEnabled))
                    repeat(tapCount) {
                        if (!isRunning) return
                        performSafeTap(targetPt.x, targetPt.y, s.naturalTapEnabled)
                        delay(jitterDelay(150L, s.naturalTapEnabled))
                    }
                }
            } else {
                if (s.tapChipEveryRound || !chipSelectedOnCurrentTable) {
                    if (BotPrefs.hasPoint(this, s.profileId, "chip05")) {
                        performSafeTap(baseChipPt.x, baseChipPt.y, s.naturalTapEnabled)
                        chipSelectedOnCurrentTable = true
                        delay(jitterDelay(210L, s.naturalTapEnabled))
                    }
                }
                repeat(order.chipTaps) {
                    if (!isRunning) return
                    performSafeTap(targetPt.x, targetPt.y, s.naturalTapEnabled)
                    delay(jitterDelay(150L, s.naturalTapEnabled))
                }
            }
        }
        if (s.autoSpinEnabled && BotPrefs.hasPoint(this, s.profileId, "SPIN_BTN")) {
            delay(jitterDelay(300L, s.naturalTapEnabled))
            val sp = BotPrefs.getPoint(this, s.profileId, "SPIN_BTN", 940f, 1750f)
            performSafeTap(sp.x, sp.y, s.naturalTapEnabled)
        }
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
        val d = (baseMs * 0.14).toLong().coerceIn(25L, 500L)
        return (baseMs + Random.nextLong(-d, d + 1)).coerceAtLeast(80L)
    }

    private suspend fun performSafeTap(x: Float, y: Float, natural: Boolean) {
        val fx = if (natural) (x + Random.nextInt(-4, 5)).coerceAtLeast(2f) else x
        val fy = if (natural) (y + Random.nextInt(-4, 5)).coerceAtLeast(2f) else y
        val dur = if (natural) Random.nextLong(45L, 85L) else 60L
        val path = Path().apply { moveTo(fx, fy) }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, dur))
            .build()
        dispatchGesture(gesture, null, null)
        delay(dur + 45L)
    }

    private data class ScreenReadResult(
        val balance: Double?,
        val bettingClosed: Boolean = false,
        val connectionError: Boolean = false
    )

    private fun normalizeAsciiUpper(raw: String): String = raw.uppercase(Locale.ROOT)
        .replace('Î', 'I').replace('İ', 'I').replace('Ă', 'A').replace('Â', 'A')
        .replace('Ş', 'S').replace('Ș', 'S').replace('Ţ', 'T').replace('Ț', 'T')
        .replace('Ğ', 'G').replace('Ü', 'U').replace('Ö', 'O').replace('Ç', 'C')

    private suspend fun readBalanceAndState(settings: BotSettings): ScreenReadResult {
        val fullBmp = captureFullScreen(hidePanel = false) ?: return ScreenReadResult(null)
        try {
            val balCenter = BotPrefs.getPoint(this, settings.profileId, "BAL_CENTER", 160f, fullBmp.height * 0.96f)
            val left = (balCenter.x.toInt() - 200).coerceIn(0, fullBmp.width - 1)
            val top = (balCenter.y.toInt() - 55).coerceIn(0, fullBmp.height - 1)
            val width = 400.coerceAtMost(fullBmp.width - left).coerceAtLeast(1)
            val height = 110.coerceAtMost(fullBmp.height - top).coerceAtLeast(1)
            val balCrop = Bitmap.createBitmap(fullBmp, left, top, width, height)
            val vt = recognizeText(balCrop); balCrop.recycle()

            val parsedBal = extractClosestBalance(vt, balCenter.x - left, balCenter.y - top)

            val midTop = (fullBmp.height * 0.20f).toInt().coerceIn(0, fullBmp.height - 1)
            val midH = (fullBmp.height * 0.45f).toInt().coerceAtMost(fullBmp.height - midTop).coerceAtLeast(1)
            val midCrop = Bitmap.createBitmap(fullBmp, 0, midTop, fullBmp.width, midH)
            val midTxt = normalizeAsciiUpper(recognizeText(midCrop)?.text ?: ""); midCrop.recycle()

            val connErr = midTxt.contains("DISCONNECT") || midTxt.contains("CONNECTION LOST") || midTxt.contains("BAGLANTI")
            val isExplicitOpen = midTxt.contains("PLASATI") || midTxt.contains("PLACE YOUR BET") || midTxt.contains("BAHIS YAP")
            val isExplicitClosed = midTxt.contains("NO MORE BET") ||
                    midTxt.contains("BAHISLER KAP") ||
                    midTxt.contains("PARIURI INCHIS") ||
                    midTxt.contains("PARIURILE INCHIS") ||
                    midTxt.contains("NU MAI SUNT PARIURI") ||
                    midTxt.contains("BETS CLOSED")
            val closed = isExplicitClosed && !isExplicitOpen
            return ScreenReadResult(parsedBal, closed, connErr)
        } catch (_: Exception) {
            return ScreenReadResult(null)
        } finally {
            if (!fullBmp.isRecycled) fullBmp.recycle()
        }
    }

    private fun extractClosestBalance(visionText: Text?, targetX: Float, targetY: Float): Double? {
        if (visionText == null) return null
        val list = mutableListOf<Pair<Float, Double>>()
        for (b in visionText.textBlocks) for (l in b.lines) {
            val v = UniversalTableScanner.parseSingleLineBalance(l.text) ?: continue
            val box = l.boundingBox
            val dist = if (box != null) hypot(box.exactCenterX() - targetX, box.exactCenterY() - targetY) else 9999f
            list.add(Pair(dist, v))
        }
        return list.minByOrNull { it.first }?.second
    }

    private suspend fun captureFullScreen(hidePanel: Boolean): Bitmap? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return null
        val elapsed = System.currentTimeMillis() - lastScreenshotAt
        if (elapsed < 1120L) delay(1120L - elapsed)
        val hadCurtain = curtainView?.visibility == View.VISIBLE
        if (hadCurtain) curtainView?.visibility = View.INVISIBLE
        if (hidePanel) overlayView?.visibility = View.INVISIBLE
        if (hadCurtain || hidePanel) delay(220L)

        val result = suspendCancellableCoroutine<Bitmap?> { cont ->
            lastScreenshotAt = System.currentTimeMillis()
            takeScreenshot(Display.DEFAULT_DISPLAY, mainExecutor, object : TakeScreenshotCallback {
                override fun onSuccess(s: ScreenshotResult) {
                    var sw: Bitmap? = null
                    try {
                        val hw = Bitmap.wrapHardwareBuffer(s.hardwareBuffer, s.colorSpace)
                        sw = hw?.copy(Bitmap.Config.ARGB_8888, false)
                        hw?.recycle()
                    } catch (_: Exception) { sw = null }
                    finally { runCatching { s.hardwareBuffer.close() } }
                    if (cont.isActive) cont.resume(sw)
                }
                override fun onFailure(errorCode: Int) { if (cont.isActive) cont.resume(null) }
            })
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
    override fun onInterrupt() { stopBot("Servis kesildi") }

    override fun onDestroy() {
        super.onDestroy()
        stopBot()
        radarRefreshJob?.cancel()
        scope.cancel()
        listOf(overlayView, calibView, previewView, curtainView, blackBoxView, radarOverlayView, ellipseCalibView)
            .forEach { v -> v?.let { runCatching { windowManager?.removeView(it) } } }
    }
}

// =============================================================================
// 37 CEPLİ CANLI AVRUPA ÇARKI RADARI (CANVAS HUD)
// =============================================================================
class WheelRadarView(context: Context) : View(context) {
    private var telemetry: PhysicsTelemetry = PhysicsTelemetry()

    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#FF0F172A") }
    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 3f; color = Color.parseColor("#334155") }
    private val pocketPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val highlightPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 10f; color = Color.parseColor("#FACC15") }
    private val sigPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 6f; color = Color.parseColor("#38BDF8") }
    private val ballPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL; color = Color.WHITE }
    private val txtPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE; textSize = 16f; textAlign = Paint.Align.CENTER; typeface = Typeface.DEFAULT_BOLD
    }
    private val centerTxt = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#4ADE80"); textSize = 26f; textAlign = Paint.Align.CENTER; typeface = Typeface.DEFAULT_BOLD
    }

    fun update(t: PhysicsTelemetry) {
        telemetry = t
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val cx = width / 2f
        val cy = height / 2f
        val outerR = min(cx, cy) - 14f
        val pocketR = outerR * 0.78f

        canvas.drawCircle(cx, cy, outerR, bgPaint)
        canvas.drawCircle(cx, cy, outerR, ringPaint)

        val arcSet = telemetry.ballisticArcNumbers.toSet()
        val sigCenter = telemetry.signature.predictedCenterNumber
        val sigSet = sigCenter?.let { EuroWheelMap.neighbors(it, 2).toSet() } ?: emptySet()

        val sweep = 360f / 37f
        for (i in 0 until 37) {
            val num = EuroWheelMap.ORDER[i]
            val angDeg = i * sweep - 90f
            val angRad = Math.toRadians(angDeg.toDouble())
            val px = cx + (pocketR * cos(angRad)).toFloat()
            val py = cy + (pocketR * sin(angRad)).toFloat()

            pocketPaint.color = when {
                num == 0 -> Color.parseColor("#16A34A")
                RouletteMath.isRed(num) -> Color.parseColor("#DC2626")
                else -> Color.parseColor("#1E293B")
            }
            canvas.drawCircle(px, py, 11f, pocketPaint)

            if (num in arcSet) {
                highlightPaint.color = if (telemetry.doubleLockConfluence) Color.parseColor("#22C55E") else Color.parseColor("#FACC15")
                canvas.drawArc(cx - outerR + 6, cy - outerR + 6, cx + outerR - 6, cy + outerR - 6, angDeg - sweep / 2f, sweep, false, highlightPaint)
            }
            if (num in sigSet) {
                canvas.drawArc(cx - pocketR + 18, cy - pocketR + 18, cx + pocketR - 18, cy + pocketR - 18, angDeg - sweep / 2f, sweep, false, sigPaint)
            }
            if (i % 3 == 0 || num == 0 || num == telemetry.ballisticCenterNumber) {
                canvas.drawText(num.toString(), px, py + 5f, txtPaint)
            }
        }

        telemetry.ballAngleRad?.let { bAng ->
            val bx = cx + ((outerR - 6f) * cos(bAng)).toFloat()
            val by = cy + ((outerR - 6f) * sin(bAng)).toFloat()
            canvas.drawCircle(bx, by, 7f, ballPaint)
        }

        val mainNum = telemetry.ballisticCenterNumber ?: telemetry.signature.predictedCenterNumber
        centerTxt.color = when {
            telemetry.doubleLockConfluence -> Color.parseColor("#4ADE80")
            telemetry.isLocked -> Color.parseColor("#FACC15")
            else -> Color.parseColor("#94A3B8")
        }
        canvas.drawText(mainNum?.let { "#$it" } ?: "—", cx, cy + 6f, centerTxt)

        val subPaint = Paint(txtPaint).apply { textSize = 15f; color = if (telemetry.audioImpactFlash) Color.parseColor("#F87171") else Color.parseColor("#CBD5E1") }
        val sub = if (telemetry.isLocked) "±${"%.1f".format(telemetry.uncertaintyPockets)} cep"
        else if (telemetry.audioImpactFlash) "SES DARBE!"
        else "${telemetry.twin.recordedSpins}/20 tur"
        canvas.drawText(sub, cx, cy + 28f, subPaint)
    }
}

// =============================================================================
// EVRENSEL MASA TARAYICISI & ŞERİT OKUYUCU
// =============================================================================
object UniversalTableScanner {

    data class ScanReport(val foundCount: Int, val detectedBalance: Double?, val summary: String)
    data class HistoryRead(val numbers: List<Int>, val colors: List<Char>)
    private data class DetectedToken(val raw: String, val centerX: Float, val centerY: Float, val box: Rect)

    private val timeRegex = Regex("""\b\d{1,2}:\d{2}(?::\d{2})?\b""")
    private val longIdRegex = Regex("""\b\d{9,}\b""")
    private val moneyRegex = Regex("""\d{1,3}(?:[ .,]\d{3})+[.,]\d{1,2}|\d+[.,]\d{1,2}|\d{1,3}(?:[ .,]\d{3})+|\d+""")

    suspend fun readTableHistoryStrip(fullBmp: Bitmap, recognizer: TextRecognizer): HistoryRead {
        val h = fullBmp.height; val w = fullBmp.width
        val top = (h * 0.025f).toInt().coerceIn(0, h - 20)
        val stripH = (h * 0.145f).toInt().coerceAtMost(h - top).coerceAtLeast(20)
        val crop = Bitmap.createBitmap(fullBmp, 0, top, w, stripH)
        try {
            val v1 = runOcr(recognizer, crop)
            val rows = mutableMapOf<Int, MutableList<Pair<Float, Int>>>()
            if (v1 != null) {
                for (b in v1.textBlocks) for (l in b.lines) {
                    val lb = l.boundingBox ?: continue
                    val bucket = (lb.exactCenterY() / 36f).toInt()
                    for (el in l.elements) {
                        val eb = el.boundingBox ?: continue
                        val d = el.text.replace(Regex("[^0-9]"), "")
                        val num = if (d.length in 1..2) d.toIntOrNull() else null
                        if (num != null && num in 0..36) {
                            rows.getOrPut(bucket) { mutableListOf() }.add(Pair(eb.exactCenterX(), num))
                        }
                    }
                }
            }
            val bestRow = rows.entries.maxByOrNull { it.value.size }
            val nums = bestRow?.value?.sortedBy { it.first }?.map { it.second } ?: emptyList()
            return HistoryRead(nums, nums.map { RouletteMath.colorChar(it) })
        } finally {
            if (!crop.isRecycled) crop.recycle()
        }
    }

    suspend fun scanAndSave(
        context: Context, bitmap: Bitmap, recognizer: TextRecognizer, settings: BotSettings
    ): ScanReport {
        val w = bitmap.width.toFloat(); val h = bitmap.height.toFloat()
        val profile = settings.profileId
        val fullVision = runOcr(recognizer, bitmap) ?: return ScanReport(0, null, "OCR başarısız")

        val elements = mutableListOf<DetectedToken>()
        val lines = mutableListOf<DetectedToken>()
        for (b in fullVision.textBlocks) for (l in b.lines) {
            l.boundingBox?.let { lines.add(DetectedToken(l.text.trim(), it.exactCenterX(), it.exactCenterY(), it)) }
            for (el in l.elements) el.boundingBox?.let { elements.add(DetectedToken(el.text.trim(), it.exactCenterX(), it.exactCenterY(), it)) }
        }

        val gridNumbers = mutableMapOf<Int, DetectedToken>()
        for (el in elements) {
            if (el.centerY < h * 0.14f || el.centerY > h * 0.90f) continue
            val num = el.raw.replace(Regex("[^0-9]"), "").toIntOrNull() ?: continue
            if (num in 1..36) gridNumbers.putIfAbsent(num, el)
        }

        var foundCount = 0
        if (gridNumbers.size >= 4) {
            val hSteps = mutableListOf<Float>(); val vSteps = mutableListOf<Float>()
            val list = gridNumbers.entries.toList()
            for (i in list.indices) for (j in i + 1 until list.size) {
                val (n1, p1) = list[i]; val (n2, p2) = list[j]
                val r1 = (n1 - 1) / 3; val c1 = (n1 - 1) % 3
                val r2 = (n2 - 1) / 3; val c2 = (n2 - 1) % 3
                if (r1 == r2 && c1 != c2) ((p2.centerX - p1.centerX) / (c2 - c1)).takeIf { it > 15f }?.let { hSteps.add(it) }
                if (c1 == c2 && r1 != r2) ((p2.centerY - p1.centerY) / (r2 - r1)).takeIf { it > 15f }?.let { vSteps.add(it) }
            }
            if (hSteps.isNotEmpty() && vSteps.isNotEmpty()) {
                val cw = median(hSteps); val ch = median(vSteps)
                val ox = median(list.map { (n, p) -> p.centerX - ((n - 1) % 3) * cw })
                val oy = median(list.map { (n, p) -> p.centerY - ((n - 1) / 3) * ch })
                BotPrefs.saveTwoPointGrid(context, profile, PointF(ox, oy), PointF(ox + 2f * cw, oy + 11f * ch), w)
                foundCount += 15
            }
        }

        val balCand = lines.filter { it.centerY > h * 0.84f && it.centerX < w * 0.45f }
            .firstNotNullOfOrNull { l -> parseSingleLineBalance(l.raw)?.let { Pair(PointF(l.centerX, l.centerY), it) } }
        if (balCand != null) {
            BotPrefs.savePoint(context, profile, "BAL_CENTER", balCand.first.x, balCand.first.y)
            foundCount++
        }

        return ScanReport(foundCount, balCand?.second, "Oto Tarama: $foundCount nokta | Bal: ${balCand?.second ?: "-"}")
    }

    fun parseSingleLineBalance(rawLine: String): Double? {
        if (rawLine.isBlank()) return null
        val t = rawLine.trim(); val u = t.uppercase()
        if (t.contains("/") || timeRegex.containsMatchIn(t)) return null
        val hasOther = u.contains("WIN") || u.contains("BET") || u.contains("BAHİS")
        val hasBal = u.contains("BALANCE") || u.contains("BAKİYE") || u.contains("SOLD")
        if (hasOther && !hasBal) return null

        val cleaned = t.replace(longIdRegex, " ")
            .replace(Regex("(?i)(FUN|LEI|RON|EUR|USD|TRY|TL|BALANCE|BAKİYE|SOLD|CREDIT|CASH|WIN|BET|€|₺|\\$|£)"), " ")
        val best = moneyRegex.findAll(cleaned).map { it.value.trim() }.maxByOrNull {
            (if (it.contains('.') || it.contains(',')) 100 else 0) + it.count { c -> c.isDigit() }
        } ?: return null

        val ns = best.replace(" ", "")
        val ld = ns.lastIndexOf('.'); val lc = ns.lastIndexOf(',')
        val norm = when {
            ld != -1 && lc != -1 -> if (ld > lc) ns.replace(",", "") else ns.replace(".", "").replace(",", ".")
            lc != -1 -> if (ns.length - lc - 1 in 1..2 && ns.count { it == ',' } == 1) ns.replace(",", ".") else ns.replace(",", "")
            ld != -1 -> if (ns.length - ld - 1 == 3 && ns.length > 4) ns.replace(".", "") else ns
            else -> ns
        }
        return norm.toDoubleOrNull()
    }

    private fun median(v: List<Float>): Float {
        val s = v.sorted(); val m = s.size / 2
        return if (s.size % 2 == 1) s[m] else (s[m - 1] + s[m]) / 2f
    }

    suspend fun runOcr(recognizer: TextRecognizer, bmp: Bitmap): Text? =
        suspendCancellableCoroutine { cont ->
            recognizer.process(InputImage.fromBitmap(bmp, 0))
                .addOnSuccessListener { if (cont.isActive) cont.resume(it) }
                .addOnFailureListener { if (cont.isActive) cont.resume(null) }
        }
}
