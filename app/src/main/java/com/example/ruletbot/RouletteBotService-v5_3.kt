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

enum class BetBoxState { UNKNOWN, ACTIVE_BET, LAST_WIN }
data class BetBoxRead(val state: BetBoxState, val amount: Double? = null)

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
    private var tapChipInDozenMode = false
    private var sawActiveBetOnTable = false
    private var lastPlacedTotalBet = 0.0
    private var consecutiveMissedDozens = 0
    private var isExternalPendingBet = false
    private var betRetriedThisRound = false
    private var consecutiveRejectedBets = 0
    private var pendingSuspiciousBal: Double? = null
    private var lastAcceptedBalance: Double = 0.0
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
    private lateinit var dozenChipBtn: Button
    private lateinit var miniToggleBtn: TextView
    private lateinit var curtainBtn: TextView
    private lateinit var collapseBtn: TextView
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
        "EVEN_NUM" to "EVEN / PAR (Çift) kutusuna dokun",
        "ODD_NUM" to "ODD / IMPAR (Tek) kutusuna dokun",
        "DOZEN" to "1. Düzine (PRIMUL 12 / 1st 12) ortasına dokun",
        "DOZEN_2" to "2. Düzine (AL 2-LEA 12 / 2nd 12) ortasına dokun",
        "DOZEN_3" to "3. Düzine (AL 3-LEA 12 / 3rd 12) ortasına dokun",
        "ZERO" to "0 (Sıfır) kutusuna dokun",
        "STRAIGHT" to "Tek Sayı (örn. 17) ortasına dokun",
        "SIX_LINE" to "Altılı (13-18) dış köşesine dokun"
    )
    private var activeManualSteps: List<Pair<String, String>> = fullManualSteps
    private var calibIndex = 0

    override fun onServiceConnected() {
        super.onServiceConnected()
        val dPrefs = getSharedPreferences("dozen_cycle_prefs", Context.MODE_PRIVATE)
        isDozenCycleMode = dPrefs.getBoolean("enabled", false)
        tapChipInDozenMode = dPrefs.getBoolean("tap_chip", false)
        showOverlay()
    }

    private fun saveDozenModePref(enabled: Boolean) {
        getSharedPreferences("dozen_cycle_prefs", Context.MODE_PRIVATE)
            .edit().putBoolean("enabled", enabled).apply()
    }

    private fun saveDozenTapChipPref(enabled: Boolean) {
        getSharedPreferences("dozen_cycle_prefs", Context.MODE_PRIVATE)
            .edit().putBoolean("tap_chip", enabled).apply()
    }

    private fun closeWheelRadarIfOpen() {
        if (!isRadarVisible) return
        isRadarVisible = false
        radarRefreshJob?.cancel()
        radarOverlayView?.let { runCatching { windowManager?.removeView(it) } }
        radarOverlayView = null
        radarCanvasView = null
    }

    private fun setPanelCollapsed(collapsed: Boolean) {
        isCollapsed = collapsed
        if (::bodyContainer.isInitialized) {
            bodyContainer.visibility = if (collapsed) View.GONE else View.VISIBLE
        }
        if (::collapseBtn.isInitialized) {
            collapseBtn.text = if (collapsed) " + " else " − "
        }
        updateHeaderSummary()
    }

    private fun dockOverlayToSafeTop() {
        val p = overlayParams ?: return
        val ov = overlayView ?: return
        val sh = resources.displayMetrics.heightPixels
        val safeY = (sh * 0.088f).toInt().coerceAtLeast(16)
        if (p.y > (sh * 0.14f).toInt()) {
            p.x = 12
            p.y = safeY
            runCatching { windowManager?.updateViewLayout(ov, p) }
            BotPrefs.savePanelPos(this, p.x, p.y)
        }
    }

    private fun pointOverlapsOverlay(x: Float, y: Float): Boolean {
        val ov = overlayView ?: return false
        if (ov.visibility != View.VISIBLE || ov.width <= 0 || ov.height <= 0) return false
        val loc = IntArray(2)
        ov.getLocationOnScreen(loc)
        val pad = 16
        return x >= (loc[0] - pad) && x <= (loc[0] + ov.width + pad) &&
                y >= (loc[1] - pad) && y <= (loc[1] + ov.height + pad)
    }

    private fun dozenLabel(key: String): String = when (key) {
        "DOZEN" -> "1.Düz"
        "DOZEN_2" -> "2.Düz"
        "DOZEN_3" -> "3.Düz"
        else -> key
    }

    private fun displayPointLabel(key: String): String = when (key) {
        "BAL_CENTER" -> "BAKİYE"
        "chip05" -> "FİŞ"
        "DOZEN" -> "1.DÜZ"
        "DOZEN_2" -> "2.DÜZ"
        "DOZEN_3" -> "3.DÜZ"
        "LOW_1_18" -> "1-18"
        "HIGH_19_36" -> "19-36"
        "EVEN_NUM" -> "ÇİFT"
        "ODD_NUM" -> "TEK"
        "RED" -> "KIRM"
        "BLACK" -> "SİY"
        "ZERO" -> "0"
        "PARIU_CENTER" -> "BAHİS"
        else -> key
    }

    private fun isNumberInDozen(num: Int, key: String): Boolean = when (key) {
        "DOZEN" -> num in 1..12
        "DOZEN_2" -> num in 13..24
        "DOZEN_3" -> num in 25..36
        else -> false
    }

    private fun updateDozenBtnUi() {
        if (::dozenModeBtn.isInitialized) {
            if (isDozenCycleMode) {
                dozenModeBtn.text = "★ 9-TUR DÜZİNE: AÇIK (Diğerleri Kapalı)"
                dozenModeBtn.setBackgroundColor(Color.parseColor("#D97706"))
                dozenModeBtn.setTextColor(Color.WHITE)
            } else {
                dozenModeBtn.text = "9-Tur Düzine Taktiği: KAPALI"
                dozenModeBtn.setBackgroundColor(Color.parseColor("#334155"))
                dozenModeBtn.setTextColor(Color.parseColor("#E2E8F0"))
            }
        }
        if (::dozenChipBtn.isInitialized) {
            dozenChipBtn.text = if (tapChipInDozenMode) "Fiş Tıkla: AÇIK" else "Fiş Tıkla: KAPALI (Önerilen)"
            dozenChipBtn.setBackgroundColor(Color.parseColor(if (tapChipInDozenMode) "#0284C7" else "#475569"))
            dozenChipBtn.setTextColor(Color.WHITE)
        }
        if (::modeSwitchChip.isInitialized) {
            modeSwitchChip.visibility = if (isDozenCycleMode) View.GONE else View.VISIBLE
        }
        updateHeaderSummary()
    }

    private fun currentSettings(): BotSettings = BotPrefs.loadSettings(this)
    private fun currentPhysicsCfg(): WheelEllipseConfig = PhysicsPrefs.load(this)

    private fun appendLog(msg: String) {
        val stamped = "[${timeFmt.format(Date())}] $msg"
        if (blackBoxLogs.size >= 40) blackBoxLogs.removeFirst()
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
    // AKILLI BAKİYE DOĞRULAMA (Tek karelik OCR sıçramasını filtreler)
    // =========================================================================
    private fun acceptSanityCheckedBalance(rawBal: Double?, expectedStake: Double): Double? {
        if (rawBal == null) return null
        if (rawBal < 0.0 || rawBal > 1_000_000.0) return null
        val prev = lastAcceptedBalance
        if (prev <= 0.0) {
            lastAcceptedBalance = rawBal
            pendingSuspiciousBal = null
            return rawBal
        }
        val maxReasonableJump = max(50.0, expectedStake * 25.0)
        val delta = abs(rawBal - prev)
        val looksExtreme = delta > maxReasonableJump || (prev >= 5.0 && rawBal > prev * 10.0)
        if (!looksExtreme) {
            lastAcceptedBalance = rawBal
            pendingSuspiciousBal = null
            return rawBal
        }
        val pending = pendingSuspiciousBal
        if (pending != null && abs(pending - rawBal) <= max(1.0, pending * 0.02)) {
            // İki ardışık okuma aynı değeri verdi -> gerçek değişim (yatırım/büyük kazanç)
            lastAcceptedBalance = rawBal
            pendingSuspiciousBal = null
            return rawBal
        }
        pendingSuspiciousBal = rawBal
        appendLog("Şüpheli OCR atlandı: %.2f (beklenen ~%.2f)".format(rawBal, prev))
        return null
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
        val band = UniversalTableScanner.getCachedBandLabel()
        box.addView(TextView(this).apply {
            text = "Kara Kutu & Oto Kalibre Raporu (v5.1)"
            setTextColor(Color.parseColor("#38BDF8"))
            textSize = 15f
            setTypeface(null, Typeface.BOLD)
            setPadding(0, 0, 0, 10)
        })
        box.addView(TextView(this).apply {
            text = "Şerit: $band | İkiz: ${t.twin.verdict} | Tur:${t.twin.recordedSpins}\n" +
                    "İmza CW:${t.signature.cwCount} / CCW:${t.signature.ccwCount} | R=%.2f".format(t.signature.rayleighR)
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
            text = "≡ v5.3 DÜZİNE"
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
            visibility = if (isDozenCycleMode) View.GONE else View.VISIBLE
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

        collapseBtn = TextView(this).apply {
            text = " − "
            setTextColor(Color.WHITE)
            textSize = 13f
            setTypeface(null, Typeface.BOLD)
            setBackgroundColor(Color.parseColor("#334155"))
            setPadding(10, 4, 10, 4)
            setOnClickListener { setPanelCollapsed(!isCollapsed) }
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
            text = "v5.3 Hazır — Fişini seç, 9-Tur Düzine + Başlat"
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
            text = "• ULTIMUL CASTIG ayrımı + oto küçültme aktif"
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
                    closeWheelRadarIfOpen()
                    dozenStep = 0
                    dozenMultiplier = 1
                    sawBettingCloseSinceBet = false
                    sawActiveBetOnTable = false
                    lastPlacedTotalBet = 0.0
                    consecutiveMissedDozens = 0
                    isExternalPendingBet = false
                    betRetriedThisRound = false
                    consecutiveRejectedBets = 0
                    appendLog("9-Tur Düzine AÇILDI (Radar kapatıldı)")
                    statusText.text = "9-Tur Düzine Aktif — T1/9 (1.+2. Düz) | 1x"
                } else {
                    appendLog("9-Tur Düzine KAPATILDI (Normal mod)")
                    statusText.text = "Normal v5.3 modu aktif"
                }
                updateDozenBtnUi()
            }
        }

        dozenChipBtn = Button(this).apply {
            textSize = 10f
            minHeight = 0
            minimumHeight = 68
            setPadding(6, 4, 6, 4)
            setOnClickListener {
                tapChipInDozenMode = !tapChipInDozenMode
                saveDozenTapChipPref(tapChipInDozenMode)
                appendLog(if (tapChipInDozenMode) "Her el fişe tıklanacak" else "Fiş tıklama KAPALI (mevcut fiş kullanılır)")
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
            sawActiveBetOnTable = false
            lastPlacedTotalBet = 0.0
            consecutiveMissedDozens = 0
            isExternalPendingBet = false
            betRetriedThisRound = false
            consecutiveRejectedBets = 0
            pendingSuspiciousBal = null
            lastAcceptedBalance = 0.0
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
        bodyContainer.addView(dozenChipBtn)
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
            isDozenCycleMode -> "DÜZ T${dozenStep + 1}/9 ${dozenMultiplier}x"
            PhysicsHub.isCaptureRunning -> "60FPS"
            else -> "v5.3"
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
        val pts = BotPrefs.getAllSavedPoints(this, s.profileId).toMutableMap()
        UniversalTableScanner.getSavedPariuPoint(this, s.profileId)?.let { pts["PARIU_CENTER"] = it }
        if (pts.isEmpty()) {
            statusText.text = "Kayıtlı nokta yok — Oto Kalibre veya Düzine Seç yap"
            return
        }
        previewView?.let { runCatching { windowManager?.removeView(it) } }

        val markerView = object : View(this) {
            private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
            private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 4f; color = Color.WHITE }
            private val txtPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; textSize = 22f; typeface = Typeface.DEFAULT_BOLD }
            private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#CC0F172A") }
            private val loc = IntArray(2)

            override fun onDraw(canvas: Canvas) {
                super.onDraw(canvas)
                getLocationOnScreen(loc)
                for ((key, pt) in pts) {
                    if (key == "EVEN") continue
                    val dx = pt.x - loc[0]; val dy = pt.y - loc[1]
                    dotPaint.color = when (key) {
                        "BAL_CENTER" -> Color.parseColor("#22C55E")
                        "PARIU_CENTER" -> Color.parseColor("#10B981")
                        "chip05" -> Color.parseColor("#F59E0B")
                        "DOZEN", "DOZEN_2", "DOZEN_3" -> Color.parseColor("#A855F7")
                        "RED" -> Color.parseColor("#EF4444")
                        "BLACK" -> Color.parseColor("#64748B")
                        "ZERO" -> Color.parseColor("#16A34A")
                        else -> Color.parseColor("#38BDF8")
                    }
                    canvas.drawCircle(dx, dy, 13f, dotPaint)
                    canvas.drawCircle(dx, dy, 13f, ringPaint)
                    val label = displayPointLabel(key)
                    val tw = txtPaint.measureText(label)
                    val rx = (dx - tw / 2f - 6f).coerceAtLeast(4f)
                    val ry = (dy - 22f).coerceAtLeast(28f)
                    canvas.drawRoundRect(rx, ry - 22f, rx + tw + 12f, ry + 6f, 6f, 6f, bgPaint)
                    canvas.drawText(label, rx + 6f, ry, txtPaint)
                }
            }
        }
        previewView = markerView
        runCatching { windowManager?.addView(markerView, fullScreenOverlayParams(touchable = false)) }
        scope.launch {
            delay(3800L)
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
                    // Dikey Mega Roulette oranıyla düzine X merkezini hemen iyileştir
                    val cw = (ev.rawX - pt1!!.x) / 2f
                    val ch = (ev.rawY - pt1!!.y) / 11f
                    if (cw > 20f && ch > 20f) {
                        val gridLeft = pt1!!.x - 0.5f * cw
                        val dozenX = gridLeft - 0.40f * cw
                        BotPrefs.savePoint(this, s.profileId, "DOZEN", dozenX, pt1!!.y + 1.5f * ch)
                        BotPrefs.savePoint(this, s.profileId, "DOZEN_2", dozenX, pt1!!.y + 5.5f * ch)
                        BotPrefs.savePoint(this, s.profileId, "DOZEN_3", dozenX, pt1!!.y + 9.5f * ch)
                    }
                    calibView?.let { runCatching { windowManager?.removeView(it) } }; calibView = null
                    appendLog("2 Nokta 1-36 + dikey düzineler kaydedildi")
                    showCalibrationPreview()
                }
                true
            } else false
        }
        calibView?.let { runCatching { windowManager?.removeView(it) } }
        calibView = container
        windowManager?.addView(container, fullScreenOverlayParams(touchable = true))
    }

    private suspend fun performSilentAutoCalibrate(s: BotSettings, showMarkers: Boolean = true): UniversalTableScanner.ScanReport? {
        val bmp = captureFullScreen(hidePanel = true) ?: return null
        return try {
            val report = UniversalTableScanner.scanAndSave(this@RouletteBotService, bmp, recognizer, s)
            statusText.text = report.summary
            appendLog(report.summary)
            report.detectedBalance?.let {
                lastAcceptedBalance = it
                pendingSuspiciousBal = null
                updateStatsUi(it)
            }
            if (showMarkers && report.foundCount > 0) showCalibrationPreview()
            report
        } finally {
            if (!bmp.isRecycled) bmp.recycle()
        }
    }

    private fun runAutoCalibration() {
        val s = currentSettings()
        statusText.text = "Akıllı masa taraması yapılıyor..."
        scope.launch {
            performSilentAutoCalibrate(s, showMarkers = true)
        }
    }

    private fun missingDozenCriticalKeys(s: BotSettings): List<String> {
        val required = mutableListOf("BAL_CENTER", "DOZEN", "DOZEN_2", "DOZEN_3")
        if (tapChipInDozenMode) required.add("chip05")
        return required.filter { !BotPrefs.hasPoint(this, s.profileId, it) }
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
                    appendLog("Manuel nokta kaydedildi: ${displayPointLabel(key)}")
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
        if (isDozenCycleMode) {
            closeWheelRadarIfOpen()
            setPanelCollapsed(true)
            dockOverlayToSafeTop()
        }
        isRunning = true
        toggleBtn.text = "Durdur"
        hasPendingBet = false
        isExternalPendingBet = false
        sawBettingCloseSinceBet = false
        sawActiveBetOnTable = false
        lastPlacedTotalBet = 0.0
        consecutiveMissedDozens = 0
        betRetriedThisRound = false
        consecutiveRejectedBets = 0
        pendingSuspiciousBal = null
        lastAcceptedBalance = 0.0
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

        // Eksik kritik nokta varsa başlamadan önce otomatik kalibre et
        val initSettings = currentSettings()
        if (isDozenCycleMode) {
            val missingBefore = missingDozenCriticalKeys(initSettings)
            if (missingBefore.isNotEmpty()) {
                statusText.text = "Eksik noktalar bulundu, masa otomatik kalibre ediliyor..."
                appendLog("Oto ilk kalibrasyon: ${missingBefore.joinToString(",") { displayPointLabel(it) }}")
                performSilentAutoCalibrate(initSettings, showMarkers = true)
                val missingAfter = missingDozenCriticalKeys(initSettings)
                if (missingAfter.isNotEmpty()) {
                    val missNames = missingAfter.joinToString(", ") { displayPointLabel(it) }
                    stopBot("Kalibrasyon eksik: $missNames")
                    return
                }
            }
        }

        while (scope.isActive && isRunning) {
            val s = currentSettings()
            val pCfg = currentPhysicsCfg()
            val expectedStake = 2.0 * dozenMultiplier * s.baseChipValue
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
                val safeBal = acceptSanityCheckedBalance(screenData.balance, expectedStake)
                if (safeBal == null) {
                    readFailures++
                    statusText.text = "DÜZİNE: Bakiye doğrulanıyor ($readFailures)..."
                    delay(1600L)
                    continue
                }
                readFailures = 0
                if (StrategyEngine.startBalance <= 0.0 && !isExternalPendingBet) {
                    StrategyEngine.resetSession(safeBal)
                }

                val betBox = screenData.betBox
                val confirmedActiveBet = if (betBox.state == BetBoxState.ACTIVE_BET) betBox.amount else null

                if (hasPendingBet) {
                    val elapsedSec = (System.currentTimeMillis() - betPlacedAtMs) / 1000L
                    if (confirmedActiveBet != null && confirmedActiveBet >= 0.09) {
                        sawActiveBetOnTable = true
                    }
                    val betCleared = elapsedSec >= 7L &&
                            (sawActiveBetOnTable || sawBettingCloseSinceBet) &&
                            (betBox.state == BetBoxState.LAST_WIN ||
                                    (betBox.state == BetBoxState.ACTIVE_BET && (betBox.amount ?: 0.0) <= 0.01))
                    val wonEarly = elapsedSec >= 7L &&
                            (betBox.state != BetBoxState.ACTIVE_BET || (betBox.amount ?: 0.0) <= 0.01) &&
                            !isExternalPendingBet &&
                            safeBal > balanceBeforeBet + 0.05
                    val closedThenOpened = sawBettingCloseSinceBet && elapsedSec >= 5L
                    val maxWaitSec = if (confirmedActiveBet != null && confirmedActiveBet >= 0.09) 65L else 42L
                    val spinFinished = closedThenOpened || betCleared || wonEarly || elapsedSec >= maxWaitSec

                    if (!spinFinished) {
                        val tag = if (isExternalPendingBet) "Dış bahis" else "Bahis"
                        val bInfo = if (lastPlacedTotalBet > 0.0) " | $tag: %.2f".format(lastPlacedTotalBet) else ""
                        statusText.text = "DÜZİNE T${dozenStep + 1}/9: Tur bekleniyor (${elapsedSec}sn)$bInfo"
                        delay(1800L)
                        continue
                    }

                    // Dışarıdan (elle) konmuş bir bahis bittiyse 9-tur döngüsünü veya çarpanı hiç bozma!
                    if (isExternalPendingBet) {
                        delay(1200L)
                        val afterExt = readBalanceAndState(s)
                        if (afterExt.bettingClosed ||
                            (afterExt.betBox.state == BetBoxState.ACTIVE_BET && (afterExt.betBox.amount ?: 0.0) >= 0.09)
                        ) {
                            sawBettingCloseSinceBet = afterExt.bettingClosed
                            delay(1500L)
                            continue
                        }
                        val extBal = acceptSanityCheckedBalance(afterExt.balance, expectedStake) ?: safeBal
                        appendLog("Dış bahis bitti -> T${dozenStep + 1}/9 (${dozenMultiplier}x) başlıyor")
                        hasPendingBet = false
                        isExternalPendingBet = false
                        sawBettingCloseSinceBet = false
                        sawActiveBetOnTable = false
                        lastPlacedTotalBet = 0.0
                        betRetriedThisRound = false
                        updateStatsUi(extBal)
                        delay(800L)
                        continue
                    }

                    // Ödeme animasyonunun SOLD bakiyesine oturması için bekle
                    if (!wonEarly) {
                        delay(1800L)
                    }
                    var secondRead = readBalanceAndState(s)
                    if (secondRead.bettingClosed) {
                        sawBettingCloseSinceBet = true
                        delay(1500L)
                        continue
                    }
                    var freshBal = acceptSanityCheckedBalance(secondRead.balance, expectedStake) ?: safeBal
                    var diff = freshBal - balanceBeforeBet

                    // Kazanç yazısı (ULTIMUL CASTIG) çıktıysa ama SOLD henüz güncellenmediyse 1 kez daha doğrula
                    if (diff < -0.001 && secondRead.betBox.state == BetBoxState.LAST_WIN && elapsedSec < 32L) {
                        delay(1600L)
                        val confirmRead = readBalanceAndState(s)
                        if (!confirmRead.bettingClosed) {
                            secondRead = confirmRead
                            freshBal = acceptSanityCheckedBalance(confirmRead.balance, expectedStake) ?: freshBal
                            diff = freshBal - balanceBeforeBet
                        }
                    }

                    when {
                        diff > 0.001 -> {
                            val finishedTurn = dozenStep + 1
                            dozenMultiplier = 1
                            dozenStep = (dozenStep + 1) % dozenCyclePairs.size
                            consecutiveRejectedBets = 0
                            consecutiveMissedDozens = 0
                            appendLog("T$finishedTurn KAZANÇ +%.2f -> 1x | Sıra T%d/9".format(diff, dozenStep + 1))
                        }
                        diff < -0.001 -> {
                            val finishedTurn = dozenStep + 1
                            dozenMultiplier = (dozenMultiplier * 3).coerceAtMost(243)
                            dozenStep = (dozenStep + 1) % dozenCyclePairs.size
                            consecutiveRejectedBets = 0
                            consecutiveMissedDozens = 0
                            appendLog("T$finishedTurn KAYIP %.2f -> %dx | Sıra T%d/9".format(diff, dozenMultiplier, dozenStep + 1))
                        }
                        else -> {
                            consecutiveRejectedBets++
                            chipSelectedOnCurrentTable = false
                            appendLog("Bahis değişmedi ($consecutiveRejectedBets/2), T${dozenStep + 1}/9 tekrar")
                            if (consecutiveRejectedBets >= 2) {
                                consecutiveRejectedBets = 0
                                appendLog("Oto yeniden kalibrasyon yapılıyor...")
                                statusText.text = "Masa yeniden kalibre ediliyor..."
                                performSilentAutoCalibrate(s, showMarkers = true)
                            }
                        }
                    }

                    hasPendingBet = false
                    isExternalPendingBet = false
                    sawBettingCloseSinceBet = false
                    sawActiveBetOnTable = false
                    lastPlacedTotalBet = 0.0
                    betRetriedThisRound = false
                    updateStatsUi(freshBal)
                    delay(900L)
                    continue
                }

                // SADECE etiketi 'PARIU TOTAL' olduğu doğrulanmış aktif bahis varsa bekle (ULTIMUL CASTIG ASLA sayılmaz!)
                if (betBox.state == BetBoxState.ACTIVE_BET &&
                    confirmedActiveBet != null &&
                    confirmedActiveBet in 0.09..(safeBal * 5.0 + 100.0)
                ) {
                    appendLog("Aktif PARIU TOTAL (%.2f) bekleniyor (döngü korunacak)".format(confirmedActiveBet))
                    isExternalPendingBet = true
                    lastPlacedTotalBet = confirmedActiveBet
                    hasPendingBet = true
                    sawActiveBetOnTable = true
                    sawBettingCloseSinceBet = false
                    betPlacedAtMs = System.currentTimeMillis()
                    statusText.text = "DÜZİNE: Dış bahis (%.2f) bekleniyor...".format(confirmedActiveBet)
                    delay(1800L)
                    continue
                }

                updateStatsUi(safeBal)

                val neededBalance = 2.0 * dozenMultiplier * s.baseChipValue
                if (safeBal + 0.001 < neededBalance) {
                    stopBot("Yetersiz bakiye (Gerekli: %.2f, Mevcut: %.2f)".format(neededBalance, safeBal))
                    return
                }

                val pair = dozenCyclePairs[dozenStep]
                val msg = "T${dozenStep + 1}/9: ${dozenLabel(pair.first)} + ${dozenLabel(pair.second)} (${dozenMultiplier}x)"
                statusText.text = "DÜZİNE basılıyor -> $msg"
                appendLog("Başlıyor $msg")

                val betStartForVerify = if (betBox.state == BetBoxState.ACTIVE_BET) {
                    (betBox.amount ?: 0.0).coerceAtLeast(0.0)
                } else 0.0

                val placement = placeDozenPairVerified(
                    d1Key = pair.first,
                    d2Key = pair.second,
                    chipTaps = dozenMultiplier,
                    s = s,
                    balStart = safeBal,
                    betStart = betStartForVerify
                )

                if (placement.totalPlaced > 0.001 || placement.bettingClosed) {
                    balanceBeforeBet = safeBal
                    lastPlacedTotalBet = placement.totalPlaced
                    isExternalPendingBet = false
                    hasPendingBet = true
                    sawActiveBetOnTable = placement.totalPlaced >= 0.09
                    sawBettingCloseSinceBet = placement.bettingClosed
                    betPlacedAtMs = System.currentTimeMillis()
                    betRetriedThisRound = false
                    consecutiveMissedDozens = 0
                    val statusTag = when {
                        placement.d1Ok && placement.d2Ok -> "2 DÜZİNE TAMAM (%.2f)".format(placement.totalPlaced)
                        placement.d1Ok && !placement.d2Ok -> "SADECE ${dozenLabel(pair.first)} BASILDI (%.2f)".format(placement.totalPlaced)
                        else -> "Bahisler kapandı (%.2f)".format(placement.totalPlaced)
                    }
                    statusText.text = "DÜZİNE T${dozenStep + 1}/9: $statusTag"
                    appendLog(statusTag)
                } else {
                    consecutiveMissedDozens++
                    appendLog("Bahis masaya düşmedi ($consecutiveMissedDozens/3) — T${dozenStep + 1}/9")
                    statusText.text = "DÜZİNE: Dokunuş algılanmadı, tekrar deneniyor..."
                    if (consecutiveMissedDozens >= 3) {
                        consecutiveMissedDozens = 0
                        appendLog("3 deneme başarısız -> Oto yeniden kalibre")
                        performSilentAutoCalibrate(s, showMarkers = true)
                    }
                }
                delay(1200L)
                continue
            }

            // =================================================================
            // NORMAL v5.1 FİZİK & OTONOM BEYİN DÖNGÜSÜ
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

            val balance = acceptSanityCheckedBalance(screenData.balance, s.baseChipValue * 2.0)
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

    private data class DozenPlacementResult(
        val d1Ok: Boolean,
        val d2Ok: Boolean,
        val totalPlaced: Double,
        val bettingClosed: Boolean
    )

    private suspend fun tapDozenRepeated(
        targetPt: PointF,
        count: Int,
        s: BotSettings,
        selectChipFirst: Boolean
    ) {
        val baseChipPt = BotPrefs.getPoint(this, s.profileId, "chip05", 980f, 1180f)
        val shouldHideForChip = selectChipFirst && tapChipInDozenMode &&
                BotPrefs.hasPoint(this, s.profileId, "chip05") &&
                pointOverlapsOverlay(baseChipPt.x, baseChipPt.y)
        val shouldHideForTarget = pointOverlapsOverlay(targetPt.x, targetPt.y)
        val needHide = (shouldHideForChip || shouldHideForTarget) && overlayView?.visibility == View.VISIBLE

        if (needHide) {
            overlayView?.visibility = View.INVISIBLE
            delay(55L)
        }
        try {
            if (selectChipFirst && tapChipInDozenMode && BotPrefs.hasPoint(this, s.profileId, "chip05")) {
                performSafeTap(baseChipPt.x, baseChipPt.y, natural = false, holdMs = 90L)
                delay(350L)
            }
            val gapMs = if (count >= 5) 210L else 280L
            repeat(count) { idx ->
                if (!isRunning) return
                val ok = performSafeTap(targetPt.x, targetPt.y, natural = false, holdMs = 90L)
                if (!ok && isRunning) {
                    delay(160L)
                    performSafeTap(targetPt.x, targetPt.y, natural = false, holdMs = 100L)
                }
                if (idx < count - 1) delay(gapMs)
            }
        } finally {
            if (needHide) {
                overlayView?.visibility = View.VISIBLE
            }
        }
    }

    private suspend fun placeDozenPairVerified(
        d1Key: String,
        d2Key: String,
        chipTaps: Int,
        s: BotSettings,
        balStart: Double,
        betStart: Double
    ): DozenPlacementResult {
        val pt1 = BotPrefs.getPoint(this, s.profileId, d1Key, 280f, 920f)
        val pt2 = BotPrefs.getPoint(this, s.profileId, d2Key, 280f, 1180f)
        val expectedPerDozen = chipTaps * s.baseChipValue

        val maxReasonableDelta = max(expectedPerDozen * 4.0, 20.0)
        fun deltaPlaced(read: ScreenReadResult, refBet: Double, refBal: Double): Double {
            val activeAmt = if (read.betBox.state == BetBoxState.ACTIVE_BET) read.betBox.amount else null
            val rawBetDiff = if (activeAmt != null) (activeAmt - refBet).coerceAtLeast(0.0) else 0.0
            val byBet = if (rawBetDiff <= maxReasonableDelta) rawBetDiff else 0.0
            val rawBalDiff = if (read.balance != null && read.balance <= refBal + 0.001) (refBal - read.balance).coerceAtLeast(0.0) else 0.0
            val byBal = if (rawBalDiff <= maxReasonableDelta) rawBalDiff else 0.0
            return max(byBet, byBal)
        }

        // 1. ADIM: İlk düzine (Fiş Tıkla açıksa sadece burada 1 kez fiş seçilir)
        tapDozenRepeated(pt1, chipTaps, s, selectChipFirst = true)
        delay(650L)
        var r1 = readBalanceAndState(s)
        var d1Placed = deltaPlaced(r1, betStart, balStart)
        if (r1.bettingClosed) {
            return DozenPlacementResult(d1Placed >= 0.05, false, d1Placed, true)
        }
        if (d1Placed < 0.05 && isRunning) {
            appendLog("${dozenLabel(d1Key)} algılanmadı -> fişle 1 kez tekrar")
            delay(250L)
            tapDozenRepeated(pt1, chipTaps, s, selectChipFirst = true)
            delay(700L)
            r1 = readBalanceAndState(s)
            d1Placed = deltaPlaced(r1, betStart, balStart)
            if (r1.bettingClosed) {
                return DozenPlacementResult(d1Placed >= 0.05, false, d1Placed, true)
            }
        }
        if (d1Placed < 0.05) {
            return DozenPlacementResult(false, false, 0.0, false)
        }
        if (chipTaps >= 2 && s.baseChipValue > 0.0 && d1Placed < expectedPerDozen * 0.80 && isRunning) {
            val missing = ((expectedPerDozen - d1Placed) / s.baseChipValue).roundToInt().coerceIn(1, chipTaps - 1)
            appendLog("${dozenLabel(d1Key)} tamamlanıyor (+$missing fiş)")
            tapDozenRepeated(pt1, missing, s, selectChipFirst = false)
            delay(650L)
            r1 = readBalanceAndState(s)
            d1Placed = deltaPlaced(r1, betStart, balStart)
            if (r1.bettingClosed) {
                return DozenPlacementResult(true, false, d1Placed, true)
            }
        }

        val r1ActiveBet = if (r1.betBox.state == BetBoxState.ACTIVE_BET) (r1.betBox.amount ?: 0.0) else 0.0
        val betAfterD1 = max(betStart + d1Placed, r1ActiveBet)
        val balAfterD1 = r1.balance?.takeIf { abs(it - balStart) <= maxReasonableDelta } ?: (balStart - d1Placed).coerceAtLeast(0.0)

        // 2. ADIM: İkinci düzine (fiş zaten seçili, tekrar menüye dokunma)
        delay(350L)
        if (!isRunning) return DozenPlacementResult(true, false, d1Placed, false)
        tapDozenRepeated(pt2, chipTaps, s, selectChipFirst = false)
        delay(650L)
        var r2 = readBalanceAndState(s)
        var d2Placed = deltaPlaced(r2, betAfterD1, balAfterD1)
        if (r2.bettingClosed) {
            return DozenPlacementResult(true, d2Placed >= 0.05, d1Placed + d2Placed, true)
        }
        if (d2Placed < 0.05 && isRunning) {
            appendLog("${dozenLabel(d2Key)} algılanmadı -> fişle 1 kez tekrar")
            delay(250L)
            tapDozenRepeated(pt2, chipTaps, s, selectChipFirst = true)
            delay(700L)
            r2 = readBalanceAndState(s)
            d2Placed = deltaPlaced(r2, betAfterD1, balAfterD1)
            if (r2.bettingClosed) {
                return DozenPlacementResult(true, d2Placed >= 0.05, d1Placed + d2Placed, true)
            }
        }
        if (chipTaps >= 2 && s.baseChipValue > 0.0 && d2Placed >= 0.05 && d2Placed < expectedPerDozen * 0.80 && isRunning) {
            val missing = ((expectedPerDozen - d2Placed) / s.baseChipValue).roundToInt().coerceIn(1, chipTaps - 1)
            appendLog("${dozenLabel(d2Key)} tamamlanıyor (+$missing fiş)")
            tapDozenRepeated(pt2, missing, s, selectChipFirst = false)
            delay(650L)
            r2 = readBalanceAndState(s)
            d2Placed = deltaPlaced(r2, betAfterD1, balAfterD1)
        }

        val totalPlaced = max(deltaPlaced(r2, betStart, balStart), d1Placed + d2Placed)
        if (s.autoSpinEnabled && BotPrefs.hasPoint(this, s.profileId, "SPIN_BTN") && isRunning) {
            delay(320L)
            val sp = BotPrefs.getPoint(this, s.profileId, "SPIN_BTN", 940f, 1750f)
            performSafeTap(sp.x, sp.y, natural = false, holdMs = 90L)
        }
        return DozenPlacementResult(true, d2Placed >= 0.05, totalPlaced, r2.bettingClosed)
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

    private suspend fun performSafeTap(x: Float, y: Float, natural: Boolean, holdMs: Long = 75L): Boolean {
        val fx = if (natural) (x + Random.nextInt(-4, 5)).coerceAtLeast(2f) else x
        val fy = if (natural) (y + Random.nextInt(-4, 5)).coerceAtLeast(2f) else y
        val dur = if (natural) Random.nextLong(55L, 95L) else holdMs
        val path = Path().apply { moveTo(fx, fy) }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, dur))
            .build()
        val ok = withTimeoutOrNull(dur + 650L) {
            suspendCancellableCoroutine<Boolean> { cont ->
                val dispatched = dispatchGesture(gesture, object : GestureResultCallback() {
                    override fun onCompleted(gestureDescription: GestureDescription?) {
                        if (cont.isActive) cont.resume(true)
                    }
                    override fun onCancelled(gestureDescription: GestureDescription?) {
                        if (cont.isActive) cont.resume(false)
                    }
                }, null)
                if (!dispatched && cont.isActive) cont.resume(false)
            }
        } ?: false
        delay(65L)
        return ok
    }

    private data class ScreenReadResult(
        val balance: Double?,
        val betTotal: Double? = null,
        val betBox: BetBoxRead = BetBoxRead(BetBoxState.UNKNOWN, null),
        val bettingClosed: Boolean = false,
        val connectionError: Boolean = false
    )

    private suspend fun readBalanceAndState(settings: BotSettings): ScreenReadResult {
        val fullBmp = captureFullScreen(hidePanel = false) ?: return ScreenReadResult(null)
        try {
            val balCenter = BotPrefs.getPoint(this, settings.profileId, "BAL_CENTER", fullBmp.width * 0.10f, fullBmp.height * 0.84f)
            val parsedBal = readMoneyAtPoint(fullBmp, balCenter, preferBal = true)

            val pariuCenter = UniversalTableScanner.getSavedPariuPoint(this, settings.profileId)
                ?: PointF(fullBmp.width * 0.90f, fullBmp.height * 0.845f)
            val betBoxRead = readBetAreaWithLabel(fullBmp, pariuCenter)
            val parsedBetTotal = when (betBoxRead.state) {
                BetBoxState.ACTIVE_BET -> betBoxRead.amount
                BetBoxState.LAST_WIN -> 0.0
                BetBoxState.UNKNOWN -> null
            }

            val midTop = (fullBmp.height * 0.16f).toInt().coerceIn(0, fullBmp.height - 1)
            val midH = (fullBmp.height * 0.50f).toInt().coerceAtMost(fullBmp.height - midTop).coerceAtLeast(1)
            val midCrop = Bitmap.createBitmap(fullBmp, 0, midTop, fullBmp.width, midH)
            val midTxt = UniversalTableScanner.normalizeAsciiUpper(recognizeText(midCrop)?.text ?: "")
            midCrop.recycle()

            val connErr = midTxt.contains("DISCONNECT") ||
                    midTxt.contains("CONNECTION LOST") ||
                    midTxt.contains("BAGLANTI") ||
                    midTxt.contains("DECONECTAT")

            val isExplicitOpen = midTxt.contains("PLASATI") ||
                    midTxt.contains("PLACE YOUR BET") ||
                    midTxt.contains("BAHIS YAP")

            val isExplicitClosed = midTxt.contains("NO MORE BET") ||
                    midTxt.contains("BAHISLER KAP") ||
                    midTxt.contains("PARIURI INCHIS") ||
                    midTxt.contains("PARIURILE INCHIS") ||
                    midTxt.contains("NU MAI SUNT PARIURI") ||
                    midTxt.contains("BETS CLOSED") ||
                    midTxt.contains("ASTEPTATI URMATORUL") ||
                    midTxt.contains("WAIT FOR NEXT")

            val closed = isExplicitClosed && !isExplicitOpen
            return ScreenReadResult(parsedBal, parsedBetTotal, betBoxRead, closed, connErr)
        } catch (_: Exception) {
            return ScreenReadResult(null)
        } finally {
            if (!fullBmp.isRecycled) fullBmp.recycle()
        }
    }

    private suspend fun readMoneyAtPoint(fullBmp: Bitmap, center: PointF, preferBal: Boolean): Double? {
        val left = (center.x.toInt() - 185).coerceIn(0, fullBmp.width - 1)
        val top = (center.y.toInt() - 46).coerceIn(0, fullBmp.height - 1)
        val width = 370.coerceAtMost(fullBmp.width - left).coerceAtLeast(1)
        val height = 92.coerceAtMost(fullBmp.height - top).coerceAtLeast(1)
        val rawCrop = Bitmap.createBitmap(fullBmp, left, top, width, height)
        val scaled = Bitmap.createScaledBitmap(rawCrop, width * 2, height * 2, true)
        rawCrop.recycle()
        val enhanced = UniversalTableScanner.enhanceContrastPublic(scaled)
        scaled.recycle()
        val vt = try {
            recognizeText(enhanced)
        } finally {
            if (!enhanced.isRecycled) enhanced.recycle()
        }
        return extractClosestAmount(vt, (center.x - left) * 2f, (center.y - top) * 2f, preferBal)
    }

    // Sağ alt kutuyu BAŞLIĞIYLA birlikte okur: PARIU TOTAL (aktif bahis) vs ULTIMUL CASTIG (son kazanç)!
    private suspend fun classifyBetBox(
        bmp: Bitmap,
        targetX: Float,
        targetY: Float
    ): BetBoxRead {
        val vt = recognizeText(bmp) ?: return BetBoxRead(BetBoxState.UNKNOWN, null)
        val scaledH = bmp.height.toFloat()

        val labelBuf = StringBuilder()
        val amountCandidates = mutableListOf<Pair<Float, Double>>()

        for (b in vt.textBlocks) for (l in b.lines) {
            val box = l.boundingBox ?: continue
            val norm = UniversalTableScanner.normalizeAsciiUpper(l.text)
            // Üstteki kazananlar şeridini ("161 AU CASTIGAT ...") her durumda yok say
            if (norm.contains("AU CASTIG") || norm.contains("CASTIGAT") || norm.contains("MUST WIN")) continue

            val cy = box.exactCenterY()
            if (cy < scaledH * 0.49f) {
                labelBuf.append(' ').append(norm)
            } else {
                val v = UniversalTableScanner.parseRawAmount(l.text)
                if (v != null) {
                    val dist = hypot(box.exactCenterX() - targetX, cy - targetY)
                    amountCandidates.add(Pair(dist, v))
                }
            }
        }

        val labelTxt = labelBuf.toString()
        val isLastWin = labelTxt.contains("ULTIMUL") ||
                labelTxt.contains("CASTIG") ||
                labelTxt.contains("GASTIG") ||
                labelTxt.contains("LAST WIN") ||
                labelTxt.contains("LAST") ||
                labelTxt.contains("WIN") ||
                labelTxt.contains("KAZAN")
        if (isLastWin) {
            return BetBoxRead(BetBoxState.LAST_WIN, 0.0)
        }

        val isActiveBetLabel = labelTxt.contains("PARIU") ||
                labelTxt.contains("TOTAL") ||
                labelTxt.contains("TOTAI") ||
                labelTxt.contains("BET") ||
                labelTxt.contains("BAHIS")
        if (isActiveBetLabel) {
            val bestAmt = amountCandidates.minByOrNull { it.first }?.second
            return BetBoxRead(BetBoxState.ACTIVE_BET, bestAmt)
        }

        return BetBoxRead(BetBoxState.UNKNOWN, null)
    }

    private suspend fun readBetAreaWithLabel(fullBmp: Bitmap, center: PointF): BetBoxRead {
        val w = fullBmp.width
        val h = fullBmp.height
        val left = (w * 0.56f).toInt().coerceIn(0, w - 40)
        val width = (w - left).coerceAtLeast(40)

        val isStandardBottomBar = center.y in (h * 0.80f)..(h * 0.87f)
        val top = if (isStandardBottomBar) {
            max((h * 0.810f).toInt(), center.y.toInt() - (h * 0.042f).toInt())
        } else {
            (center.y.toInt() - (h * 0.042f).toInt())
        }.coerceIn(0, h - 40)
        val bottom = if (isStandardBottomBar) {
            min((h * 0.862f).toInt(), center.y.toInt() + (h * 0.022f).toInt())
        } else {
            (center.y.toInt() + (h * 0.024f).toInt())
        }.coerceIn(top + 40, h)
        val height = (bottom - top).coerceAtLeast(40)

        val rawCrop = Bitmap.createBitmap(fullBmp, left, top, width, height)
        val scaled = Bitmap.createScaledBitmap(rawCrop, width * 2, height * 2, true)
        rawCrop.recycle()

        val targetX = (center.x - left) * 2f
        val targetY = (center.y - top) * 2f

        val enhanced = UniversalTableScanner.enhanceContrastPublic(scaled)
        val firstTry = try {
            classifyBetBox(enhanced, targetX, targetY)
        } finally {
            if (!enhanced.isRecycled) enhanced.recycle()
        }
        val finalRead = if (firstTry.state != BetBoxState.UNKNOWN) {
            firstTry
        } else {
            classifyBetBox(scaled, targetX, targetY)
        }
        if (!scaled.isRecycled) scaled.recycle()
        return finalRead
    }

    private fun extractClosestAmount(visionText: Text?, targetX: Float, targetY: Float, preferBal: Boolean): Double? {
        if (visionText == null) return null
        val list = mutableListOf<Pair<Float, Double>>()
        for (b in visionText.textBlocks) for (l in b.lines) {
            val v = if (preferBal) UniversalTableScanner.parseSingleLineBalance(l.text)
            else UniversalTableScanner.parseRawAmount(l.text)
            if (v == null) continue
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
// AKILLI EVRENSEL MASA TARAYICISI (v5.1)
// - RANSAC kümelemeli 1..36 ızgara kilidi
// - Dikey sol sütun için -90°/+90° döndürülmüş OCR (PRIMUL 12 / AL 2-LEA / PAR...)
// - Renk tabanlı 0 (yeşil) & Kırmızı/Siyah elmas tespiti
// - Etiket kilitli SOLD / PARIU TOTAL (alt promosyon banner'ını yok sayar)
// - Sağ dikey şeritte akıllı Fiş (0,5) bulucu + kontrast artırmalı 2. geçiş
// - Çift bantlı (üst + alt) geçmiş sayı şeridi okuyucu
// =============================================================================
object UniversalTableScanner {

    data class ScanReport(
        val foundCount: Int,
        val detectedBalance: Double?,
        val detectedBetTotal: Double?,
        val summary: String
    )
    data class HistoryRead(val numbers: List<Int>, val colors: List<Char>)
    private data class DetectedToken(val raw: String, val centerX: Float, val centerY: Float, val box: Rect)
    private data class GridNumberToken(val num: Int, val cx: Float, val cy: Float, val h: Float)
    private data class GridFit(val ox: Float, val oy: Float, val cw: Float, val ch: Float, val inliers: Int)

    private enum class HistoryBand { UNKNOWN, TOP, BOTTOM }
    private var cachedHistoryBand: HistoryBand = HistoryBand.UNKNOWN

    private val timeRegex = Regex("""\b\d{1,2}:\d{2}(?::\d{2})?\b""")
    private val longIdRegex = Regex("""\b\d{9,}\b""")
    private val multiplierRegex = Regex("""\d+\s*[xX]\b""")
    private val moneyRegex = Regex("""\d{1,3}(?:[ .,]\d{3})+[.,]\d{1,2}|\d+[.,]\d{1,2}|\d{1,3}(?:[ .,]\d{3})+|\d+""")

    fun getCachedBandLabel(): String = when (cachedHistoryBand) {
        HistoryBand.TOP -> "ÜST"
        HistoryBand.BOTTOM -> "ALT"
        HistoryBand.UNKNOWN -> "OTO"
    }

    fun normalizeAsciiUpper(raw: String): String = raw.uppercase(Locale.ROOT)
        .replace('Î', 'I').replace('İ', 'I').replace('Ă', 'A').replace('Â', 'A')
        .replace('Ş', 'S').replace('Ș', 'S').replace('Ţ', 'T').replace('Ț', 'T')
        .replace('Ğ', 'G').replace('Ü', 'U').replace('Ö', 'O').replace('Ç', 'C')

    private fun savePariuPoint(context: Context, profileId: String, x: Float, y: Float) {
        context.getSharedPreferences("smart_calib_prefs", Context.MODE_PRIVATE).edit()
            .putFloat("pariu_x_$profileId", x)
            .putFloat("pariu_y_$profileId", y)
            .apply()
    }

    fun getSavedPariuPoint(context: Context, profileId: String): PointF? {
        val sp = context.getSharedPreferences("smart_calib_prefs", Context.MODE_PRIVATE)
        if (!sp.contains("pariu_x_$profileId")) return null
        return PointF(sp.getFloat("pariu_x_$profileId", 0f), sp.getFloat("pariu_y_$profileId", 0f))
    }

    private fun rotateBitmap(src: Bitmap, degrees: Float): Bitmap {
        val m = Matrix().apply { postRotate(degrees) }
        return Bitmap.createBitmap(src, 0, 0, src.width, src.height, m, true)
    }

    fun enhanceContrastPublic(src: Bitmap): Bitmap = enhanceContrast(src)

    private fun enhanceContrast(src: Bitmap): Bitmap {
        val out = Bitmap.createBitmap(src.width, src.height, Bitmap.Config.ARGB_8888)
        val c = Canvas(out)
        val contrast = 1.65f
        val translate = (-0.5f * contrast + 0.5f) * 255f
        val cm = ColorMatrix(
            floatArrayOf(
                contrast, 0f, 0f, 0f, translate,
                0f, contrast, 0f, 0f, translate,
                0f, 0f, contrast, 0f, translate,
                0f, 0f, 0f, 1f, 0f
            )
        )
        val p = Paint().apply { colorFilter = ColorMatrixColorFilter(cm) }
        c.drawBitmap(src, 0f, 0f, p)
        return out
    }

    // =========================================================================
    // ÇİFT BANTLI (ÜST + ALT) GEÇMİŞ ŞERİT OKUYUCU
    // =========================================================================
    suspend fun readTableHistoryStrip(fullBmp: Bitmap, recognizer: TextRecognizer): HistoryRead {
        if (cachedHistoryBand == HistoryBand.BOTTOM) {
            val res = readHistoryBand(fullBmp, recognizer, 0.70f, 0.12f)
            if (res.numbers.size >= 3) return res
        } else if (cachedHistoryBand == HistoryBand.TOP) {
            val res = readHistoryBand(fullBmp, recognizer, 0.025f, 0.15f)
            if (res.numbers.size >= 3) return res
        }

        val topRes = readHistoryBand(fullBmp, recognizer, 0.025f, 0.15f)
        val botRes = readHistoryBand(fullBmp, recognizer, 0.70f, 0.12f)
        return when {
            botRes.numbers.size >= topRes.numbers.size && botRes.numbers.size >= 3 -> {
                cachedHistoryBand = HistoryBand.BOTTOM; botRes
            }
            topRes.numbers.size >= 3 -> {
                cachedHistoryBand = HistoryBand.TOP; topRes
            }
            botRes.numbers.size >= topRes.numbers.size -> botRes
            else -> topRes
        }
    }

    private suspend fun readHistoryBand(
        fullBmp: Bitmap, recognizer: TextRecognizer, startFrac: Float, heightFrac: Float
    ): HistoryRead {
        val h = fullBmp.height; val w = fullBmp.width
        val top = (h * startFrac).toInt().coerceIn(0, h - 20)
        val stripH = (h * heightFrac).toInt().coerceAtMost(h - top).coerceAtLeast(20)
        val crop = Bitmap.createBitmap(fullBmp, 0, top, w, stripH)
        try {
            val v = runOcr(recognizer, crop)
            val rows = mutableMapOf<Int, MutableList<Pair<Float, Int>>>()
            if (v != null) {
                for (b in v.textBlocks) for (l in b.lines) {
                    val lineNorm = normalizeAsciiUpper(l.text)
                    if (lineNorm.contains("SOLD") || lineNorm.contains("LEI") ||
                        lineNorm.contains("RON") || lineNorm.contains("PARIU") ||
                        lineNorm.contains("BALANCE") || lineNorm.contains("TOTAL")
                    ) continue
                    val lb = l.boundingBox ?: continue
                    val bucket = (lb.exactCenterY() / 36f).toInt()
                    for (el in l.elements) {
                        val rawEl = el.text.trim()
                        if (rawEl.contains('x', ignoreCase = true) || rawEl.contains(':')) continue
                        val eb = el.boundingBox ?: continue
                        val d = rawEl.replace(Regex("[^0-9]"), "")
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

    // =========================================================================
    // ANA AKILLI KALİBRASYON (MASA + DÜZİNELER + 0 + FİŞ + BAKİYE + PARIU)
    // =========================================================================
    suspend fun scanAndSave(
        context: Context, bitmap: Bitmap, recognizer: TextRecognizer, settings: BotSettings
    ): ScanReport {
        val w = bitmap.width.toFloat(); val h = bitmap.height.toFloat()
        val profile = settings.profileId
        val fullVision = runOcr(recognizer, bitmap) ?: return ScanReport(0, null, null, "OCR başarısız")

        val elements = mutableListOf<DetectedToken>()
        val lines = mutableListOf<DetectedToken>()
        val fullUpperBuf = StringBuilder()
        for (b in fullVision.textBlocks) for (l in b.lines) {
            val lt = l.text.trim()
            fullUpperBuf.append(' ').append(normalizeAsciiUpper(lt))
            l.boundingBox?.let { lines.add(DetectedToken(lt, it.exactCenterX(), it.exactCenterY(), it)) }
            for (el in l.elements) {
                el.boundingBox?.let { elements.add(DetectedToken(el.text.trim(), it.exactCenterX(), it.exactCenterY(), it)) }
            }
        }
        val fullTxtNorm = fullUpperBuf.toString()

        // 1) 1..36 Izgara Kilidi (RANSAC kümeleme)
        val gridTokens = mutableListOf<GridNumberToken>()
        for (el in elements) {
            if (el.centerY < h * 0.14f || el.centerY > h * 0.78f) continue
            if (el.raw.contains('x', ignoreCase = true) || el.raw.contains(':') || el.raw.contains('/')) continue
            val digits = el.raw.replace(Regex("[^0-9]"), "")
            if (digits.length !in 1..2) continue
            val num = digits.toIntOrNull() ?: continue
            if (num in 1..36) {
                gridTokens.add(GridNumberToken(num, el.centerX, el.centerY, el.box.height().toFloat()))
            }
        }

        val gridFit = fitPortraitGrid(gridTokens, w, h)
        var foundCount = 0
        val foundTags = mutableListOf<String>()

        if (gridFit == null) {
            val looksClosed = fullTxtNorm.contains("PARIURI INCHIS") ||
                    fullTxtNorm.contains("NU MAI SUNT PARIURI") ||
                    fullTxtNorm.contains("NO MORE BET") ||
                    fullTxtNorm.contains("BAHISLER KAP")
            if (looksClosed) {
                return ScanReport(0, null, null, "Bahisler kapalı — masa açıkken Oto Kalibre bas")
            }
        } else {
            val ox = gridFit.ox; val oy = gridFit.oy
            val cw = gridFit.cw; val ch = gridFit.ch
            BotPrefs.saveTwoPointGrid(
                context, profile,
                PointF(ox, oy),
                PointF(ox + 2f * cw, oy + 11f * ch),
                w
            )
            foundCount += 3
            val gridLeft = ox - 0.5f * cw
            val gridRight = ox + 2.5f * cw
            val gridTop = oy - 0.5f * ch
            val gridBottom = oy + 11.5f * ch

            // 2) Sol Dikey Sütunlar (Döndürülmüş OCR: -90° ve gerekirse +90°)
            val leftPoints = scanVerticalSideStrip(bitmap, recognizer, gridLeft, gridTop, gridBottom, ox, oy, cw, ch)
            for ((k, pt) in leftPoints) {
                BotPrefs.savePoint(context, profile, k, pt.x, pt.y)
                if (k == "RED") BotPrefs.savePoint(context, profile, "EVEN", pt.x, pt.y)
                foundCount++
            }
            foundTags.add("3 Düzine")

            // 3) 0 (ZERO) Yeşil Kutu Tespiti
            val zeroPt = detectZeroPoint(bitmap, gridLeft, gridRight, gridTop, ch, elements)
                ?: PointF(ox + cw, (gridTop - 0.48f * ch).coerceAtLeast(h * 0.08f))
            BotPrefs.savePoint(context, profile, "ZERO", zeroPt.x, zeroPt.y)
            foundCount++
            foundTags.add("0")
        }

        // 4) Etiket Kilitli Bakiye (SOLD / BALANCE / BAKİYE) & PARIU TOTAL
        val balCand = findLabeledMoney(lines, w, h, leftSide = true)
        if (balCand != null) {
            BotPrefs.savePoint(context, profile, "BAL_CENTER", balCand.first.x, balCand.first.y)
            foundCount++
            foundTags.add("Bal")
        }

        val pariuCand = findLabeledMoney(lines, w, h, leftSide = false)
        if (pariuCand != null) {
            savePariuPoint(context, profile, pariuCand.first.x, pariuCand.first.y)
            foundCount++
            foundTags.add("Bahis")
        }

        // 5) Akıllı Fiş Bulucu (Sağ dikey araç çubuğu + kontrastlı 2. geçiş + alt şerit)
        val chipHit = findBaseChipButton(bitmap, recognizer, lines, elements, settings.baseChipValue, w, h)
        var chipNote = ""
        if (chipHit != null) {
            BotPrefs.savePoint(context, profile, "chip05", chipHit.pt.x, chipHit.pt.y)
            BotPrefs.saveChipDenom(context, profile, chipHit.value, chipHit.pt.x, chipHit.pt.y)
            foundCount++
            foundTags.add("Fiş")
            if (abs(chipHit.value - settings.baseChipValue) > 0.05) {
                chipNote = " [Fiş=${chipHit.value}!]"
            }
        }

        // 6) Geçmiş Şeridini Isıt
        readTableHistoryStrip(bitmap, recognizer)

        val okText = if (foundTags.isEmpty()) "Hiçbir öğe bulunamadı" else foundTags.joinToString("+")
        val balStr = balCand?.second?.let { "%.2f".format(it) } ?: "-"
        val summary = "Oto: $okText | Bal: $balStr$chipNote"
        return ScanReport(foundCount, balCand?.second, pariuCand?.second, summary)
    }

    private fun dominantClusterMedian(values: List<Float>, tolRatio: Float): Float? {
        if (values.isEmpty()) return null
        val sorted = values.sorted()
        var bestCluster = emptyList<Float>()
        for (v in sorted) {
            val tol = max(4f, abs(v) * tolRatio)
            val cl = sorted.filter { abs(it - v) <= tol }
            if (cl.size > bestCluster.size) bestCluster = cl
        }
        return if (bestCluster.isEmpty()) null else median(bestCluster)
    }

    private fun fitPortraitGrid(tokens: List<GridNumberToken>, w: Float, h: Float): GridFit? {
        if (tokens.size < 6) return null
        val dxList = mutableListOf<Float>()
        val dyList = mutableListOf<Float>()
        val minCw = w * 0.06f; val maxCw = w * 0.30f
        val minCh = h * 0.020f; val maxCh = h * 0.095f

        for (i in tokens.indices) {
            val p1 = tokens[i]
            val r1 = (p1.num - 1) / 3; val c1 = (p1.num - 1) % 3
            for (j in i + 1 until tokens.size) {
                val p2 = tokens[j]
                if (p1.num == p2.num) continue
                val r2 = (p2.num - 1) / 3; val c2 = (p2.num - 1) % 3
                if (r1 == r2 && c1 != c2 && abs(p2.cy - p1.cy) < max(22f, h * 0.02f)) {
                    val step = (p2.cx - p1.cx) / (c2 - c1)
                    if (step in minCw..maxCw) dxList.add(step)
                }
                if (c1 == c2 && r1 != r2 && abs(p2.cx - p1.cx) < max(24f, w * 0.025f)) {
                    val step = (p2.cy - p1.cy) / (r2 - r1)
                    if (step in minCh..maxCh) dyList.add(step)
                }
            }
        }

        val cw = dominantClusterMedian(dxList, 0.12f) ?: return null
        val ch = dominantClusterMedian(dyList, 0.12f) ?: return null

        val oxCandidates = tokens.map { it.cx - ((it.num - 1) % 3) * cw }
        val oyCandidates = tokens.map { it.cy - ((it.num - 1) / 3) * ch }

        var bestInliers = emptyList<GridNumberToken>()
        for (i in tokens.indices) {
            val testOx = oxCandidates[i]
            val testOy = oyCandidates[i]
            val matched = tokens.filter { t ->
                val ex = testOx + ((t.num - 1) % 3) * cw
                val ey = testOy + ((t.num - 1) / 3) * ch
                abs(t.cx - ex) <= cw * 0.28f && abs(t.cy - ey) <= ch * 0.28f
            }.distinctBy { it.num }
            if (matched.size > bestInliers.size) bestInliers = matched
        }

        if (bestInliers.size < 6) return null
        val ox = median(bestInliers.map { it.cx - ((it.num - 1) % 3) * cw })
        val oy = median(bestInliers.map { it.cy - ((it.num - 1) / 3) * ch })
        return GridFit(ox, oy, cw, ch, bestInliers.size)
    }

    private suspend fun scanVerticalSideStrip(
        fullBmp: Bitmap,
        recognizer: TextRecognizer,
        gridLeft: Float,
        gridTop: Float,
        gridBottom: Float,
        ox: Float,
        oy: Float,
        cw: Float,
        ch: Float
    ): Map<String, PointF> {
        val result = mutableMapOf<String, PointF>()
        val stripLeft = (gridLeft - 1.95f * cw).toInt().coerceIn(0, fullBmp.width - 10)
        val stripRight = gridLeft.toInt().coerceIn(stripLeft + 10, fullBmp.width)
        val stripTop = gridTop.toInt().coerceIn(0, fullBmp.height - 10)
        val stripBot = gridBottom.toInt().coerceIn(stripTop + 10, fullBmp.height)
        val stripW = stripRight - stripLeft
        val stripH = stripBot - stripTop

        val foundLabels = mutableMapOf<String, PointF>()
        val dozenXVotes = mutableListOf<Float>()
        val outerXVotes = mutableListOf<Float>()

        val crop = Bitmap.createBitmap(fullBmp, stripLeft, stripTop, stripW, stripH)
        try {
            // İlk önce -90° (Pragmatic Play yukarıdan aşağıya okunan dikey metin), gerekirse +90°
            for (angle in listOf(-90f, 90f)) {
                val rot = rotateBitmap(crop, angle)
                val v = try {
                    runOcr(recognizer, rot)
                } finally {
                    if (!rot.isRecycled) rot.recycle()
                }
                if (v == null) continue

                for (b in v.textBlocks) for (l in b.lines) {
                    val lb = l.boundingBox ?: continue
                    val rx = lb.exactCenterX()
                    val ry = lb.exactCenterY()
                    val origX: Float
                    val origY: Float
                    if (angle < 0f) {
                        origX = stripLeft + (stripW - 1f - ry)
                        origY = stripTop + rx
                    } else {
                        origX = stripLeft + ry
                        origY = stripTop + (stripH - 1f - rx)
                    }
                    val txt = normalizeAsciiUpper(l.text)
                    val rowIdx = (origY - oy) / ch

                    val matchedKey: String? = when {
                        txt.contains("PRIMUL") || txt.contains("1ST") || txt.contains("1-12") ||
                                txt.contains("1 12") || txt.contains("FIRST") -> "DOZEN"
                        txt.contains("2-LEA") || txt.contains("2LEA") || txt.contains("2ND") ||
                                txt.contains("13-24") || txt.contains("13 24") || txt.contains("SECOND") ||
                                txt.contains("AL 2") -> "DOZEN_2"
                        txt.contains("3-LEA") || txt.contains("3LEA") || txt.contains("3RD") ||
                                txt.contains("25-36") || txt.contains("25 36") || txt.contains("THIRD") ||
                                txt.contains("AL 3") -> "DOZEN_3"
                        txt.contains("12") -> when {
                            rowIdx in -0.5f..3.8f -> "DOZEN"
                            rowIdx in 3.8f..7.8f -> "DOZEN_2"
                            rowIdx in 7.8f..12.2f -> "DOZEN_3"
                            else -> null
                        }
                        txt.contains("1-18") || txt.contains("1 18") -> "LOW_1_18"
                        txt.contains("19-36") || txt.contains("19 36") -> "HIGH_19_36"
                        txt.contains("IMPAR") || txt.contains("ODD") || txt.contains("TEK") -> "ODD_NUM"
                        txt.contains("PAR") || txt.contains("EVEN") || txt.contains("CIFT") -> "EVEN_NUM"
                        else -> null
                    }
                    if (matchedKey != null) {
                        foundLabels.putIfAbsent(matchedKey, PointF(origX, origY))
                        if (matchedKey.startsWith("DOZEN")) dozenXVotes.add(origX)
                        else outerXVotes.add(origX)
                    }
                }
                if (dozenXVotes.isNotEmpty() || outerXVotes.isNotEmpty()) break
            }
        } finally {
            if (!crop.isRecycled) crop.recycle()
        }

        // Kırmızı elmas centroid'i (dış sütun X merkezini bulmak için çok güvenilir)
        val redPt = detectRedDiamondInLeftStrip(fullBmp, stripLeft, gridLeft.toInt(), oy, ch, cw)

        val dozenX = when {
            dozenXVotes.isNotEmpty() -> median(dozenXVotes)
            redPt != null -> (redPt.x + gridLeft) * 0.52f
            else -> gridLeft - 0.40f * cw
        }.coerceIn(stripLeft + 8f, gridLeft - 8f)

        val outerX = when {
            outerXVotes.isNotEmpty() -> median(outerXVotes)
            redPt != null -> redPt.x
            else -> gridLeft - 1.05f * cw
        }.coerceIn(stripLeft + 8f, dozenX - 10f)

        // Düzineler: OCR X/Y bulunduysa onu kullan, yoksa ızgaraya göre tam merkezle
        result["DOZEN"] = foundLabels["DOZEN"]?.let { PointF(dozenX, (it.y + (oy + 1.5f * ch)) * 0.5f) }
            ?: PointF(dozenX, oy + 1.5f * ch)
        result["DOZEN_2"] = foundLabels["DOZEN_2"]?.let { PointF(dozenX, (it.y + (oy + 5.5f * ch)) * 0.5f) }
            ?: PointF(dozenX, oy + 5.5f * ch)
        result["DOZEN_3"] = foundLabels["DOZEN_3"]?.let { PointF(dozenX, (it.y + (oy + 9.5f * ch)) * 0.5f) }
            ?: PointF(dozenX, oy + 9.5f * ch)

        // Dış bahisler
        result["LOW_1_18"] = foundLabels["LOW_1_18"]?.let { PointF(outerX, it.y) }
            ?: PointF(outerX, oy + 0.5f * ch)
        result["EVEN_NUM"] = foundLabels["EVEN_NUM"]?.let { PointF(outerX, it.y) }
            ?: PointF(outerX, oy + 2.5f * ch)
        result["RED"] = redPt?.let { PointF(outerX, it.y) }
            ?: PointF(outerX, oy + 4.5f * ch)
        result["BLACK"] = PointF(outerX, oy + 6.5f * ch)
        result["ODD_NUM"] = foundLabels["ODD_NUM"]?.let { PointF(outerX, it.y) }
            ?: PointF(outerX, oy + 8.5f * ch)
        result["HIGH_19_36"] = foundLabels["HIGH_19_36"]?.let { PointF(outerX, it.y) }
            ?: PointF(outerX, oy + 10.5f * ch)

        return result
    }

    private fun detectRedDiamondInLeftStrip(
        bmp: Bitmap, stripLeft: Int, gridLeft: Int, oy: Float, ch: Float, cw: Float
    ): PointF? {
        val xStart = stripLeft.coerceIn(0, bmp.width - 1)
        val xEnd = (gridLeft - (0.70f * cw).toInt()).coerceIn(xStart + 1, bmp.width)
        val yStart = (oy + 3.7f * ch).toInt().coerceIn(0, bmp.height - 1)
        val yEnd = (oy + 5.4f * ch).toInt().coerceIn(yStart + 1, bmp.height)
        val xs = mutableListOf<Float>()
        val ys = mutableListOf<Float>()
        var y = yStart
        while (y < yEnd) {
            var x = xStart
            while (x < xEnd) {
                val p = bmp.getPixel(x, y)
                val r = Color.red(p); val g = Color.green(p); val b = Color.blue(p)
                if (r > 155 && r - g > 60 && r - b > 60) {
                    xs.add(x.toFloat()); ys.add(y.toFloat())
                }
                x += 3
            }
            y += 3
        }
        if (xs.size < 25) return null
        return PointF(median(xs), median(ys))
    }

    private fun detectZeroPoint(
        bmp: Bitmap,
        gridLeft: Float,
        gridRight: Float,
        gridTop: Float,
        ch: Float,
        elements: List<DetectedToken>
    ): PointF? {
        val xStart = gridLeft.toInt().coerceIn(0, bmp.width - 1)
        val xEnd = gridRight.toInt().coerceIn(xStart + 1, bmp.width)
        val yStart = (gridTop - 1.6f * ch).toInt().coerceIn(0, bmp.height - 1)
        val yEnd = gridTop.toInt().coerceIn(yStart + 1, bmp.height)
        var sumX = 0.0; var sumY = 0.0; var count = 0
        var y = yStart
        while (y < yEnd) {
            var x = xStart
            while (x < xEnd) {
                val p = bmp.getPixel(x, y)
                val r = Color.red(p); val g = Color.green(p); val b = Color.blue(p)
                if (g > 115 && g - r > 45 && g - b > 25) {
                    sumX += x; sumY += y; count++
                }
                x += 4
            }
            y += 4
        }
        if (count >= 80) return PointF((sumX / count).toFloat(), (sumY / count).toFloat())

        return elements.firstOrNull { el ->
            el.raw.trim() == "0" &&
                    el.centerX in gridLeft..gridRight &&
                    el.centerY in (gridTop - 1.6f * ch)..gridTop
        }?.let { PointF(it.centerX, it.centerY) }
    }

    // =========================================================================
    // ETİKET KİLİTLİ BAKİYE (SOLD) VE PARIU TOTAL BULUCU (Promo banner korumalı)
    // =========================================================================
    private fun findLabeledMoney(
        lines: List<DetectedToken>, w: Float, h: Float, leftSide: Boolean
    ): Pair<PointF, Double>? {
        val isLastWinLabel: (String) -> Boolean = { u ->
            u.contains("ULTIMUL") || u.contains("CASTIG") || u.contains("LAST WIN") || u.contains("SON KAZAN")
        }
        val labelMatch: (String) -> Boolean = if (leftSide) {
            { u -> u == "SOLD" || u.contains("SOLD") || u.contains("BALANCE") || u.contains("BAKIYE") || u.contains("CREDIT") || u.contains("CASH") }
        } else {
            { u ->
                !u.contains("AU CASTIG") && (
                        u.contains("PARIU TOTAL") || u.contains("TOTAL BET") || u.contains("TOPLAM BAHIS") ||
                                u == "PARIU" || isLastWinLabel(u)
                        )
            }
        }
        val sideOk: (Float) -> Boolean = if (leftSide) { { x -> x < w * 0.55f } } else { { x -> x > w * 0.45f } }

        val labels = lines.filter { l ->
            l.centerY > h * 0.68f && sideOk(l.centerX) && labelMatch(normalizeAsciiUpper(l.raw))
        }

        for (lbl in labels) {
            val lblNorm = normalizeAsciiUpper(lbl.raw)
            val lblIsLastWin = !leftSide && isLastWinLabel(lblNorm)
            // Aynı satırda sayı varsa onu al
            val sameLineVal = if (leftSide) parseSingleLineBalance(lbl.raw) else parseRawAmount(lbl.raw)
            if (sameLineVal != null) {
                return Pair(PointF(lbl.centerX, lbl.centerY), if (lblIsLastWin) 0.0 else sameLineVal)
            }
            // Etiketin hemen altında sayı ara (Pragmatic Play düzeni: üstte SOLD, altta 75,15 lei)
            val below = lines.filter { l ->
                val dy = l.centerY - lbl.centerY
                val dx = abs(l.centerX - lbl.centerX)
                dy in 10f..145f && dx < w * 0.28f && !isPromoBannerLine(l.raw)
            }.sortedBy { abs(it.centerY - lbl.centerY) }
            for (cand in below) {
                val valNum = if (leftSide) parseSingleLineBalance(cand.raw) else parseRawAmount(cand.raw)
                if (valNum != null) {
                    // Sağ alt kutu ULTIMUL CASTIG gösteriyorsa koordinatı kaydet ama aktif bahsi 0.0 say
                    return Pair(PointF(cand.centerX, cand.centerY), if (lblIsLastWin) 0.0 else valNum)
                }
            }
        }

        // Yedek: Etiket bulunamadıysa promo banner hariç lei içeren alt-sol satırı al
        if (leftSide) {
            return lines.filter { l ->
                l.centerY in (h * 0.78f)..(h * 0.875f) && l.centerX < w * 0.45f && !isPromoBannerLine(l.raw)
            }.firstNotNullOfOrNull { l ->
                parseSingleLineBalance(l.raw)?.let { Pair(PointF(l.centerX, l.centerY), it) }
            }
        }
        return null
    }

    private fun isPromoBannerLine(raw: String): Boolean {
        val u = normalizeAsciiUpper(raw)
        return u.contains("MUST WIN") || u.contains("JACKPOT") || u.contains("PANA LA") ||
                u.contains("TURNEU") || u.contains("BONUS") || u.contains("MEGA") || u.contains("JOACA")
    }

    // =========================================================================
    // AKILLI FİŞ BULUCU (0,5 / 0.5 / 1 / 2 / 5 / 10 ...)
    // =========================================================================
    private data class ChipHit(val value: Double, val pt: PointF)

    private suspend fun findBaseChipButton(
        fullBmp: Bitmap,
        recognizer: TextRecognizer,
        fullLines: List<DetectedToken>,
        fullElements: List<DetectedToken>,
        targetChip: Double,
        w: Float,
        h: Float
    ): ChipHit? {
        val candidates = mutableListOf<ChipHit>()

        fun collect(tokens: List<DetectedToken>, offX: Float, offY: Float, inRail: Boolean) {
            for (t in tokens) {
                val cx = t.centerX + offX
                val cy = t.centerY + offY
                val railOk = inRail || (cx > w * 0.80f && cy in (h * 0.24f)..(h * 0.76f))
                if (!railOk) continue
                val chipVal = parseChipValue(t.raw) ?: continue
                candidates.add(ChipHit(chipVal, PointF(cx, cy)))
            }
        }

        collect(fullLines, 0f, 0f, false)
        collect(fullElements, 0f, 0f, false)

        val exact = candidates.firstOrNull { abs(it.value - targetChip) <= 0.05 }
        if (exact != null) return exact

        // 2. geçiş: sağ dikey araç çubuğunu kırpıp kontrast artırarak tekrar oku
        val rx = (w * 0.82f).toInt().coerceIn(0, fullBmp.width - 20)
        val ry = (h * 0.28f).toInt().coerceIn(0, fullBmp.height - 20)
        val rw = (fullBmp.width - rx).coerceAtLeast(20)
        val rh = (h * 0.40f).toInt().coerceAtMost(fullBmp.height - ry).coerceAtLeast(20)
        val rawCrop = Bitmap.createBitmap(fullBmp, rx, ry, rw, rh)
        val enhCrop = enhanceContrast(rawCrop)
        rawCrop.recycle()
        try {
            val v = runOcr(recognizer, enhCrop)
            if (v != null) {
                val railTokens = mutableListOf<DetectedToken>()
                for (b in v.textBlocks) for (l in b.lines) {
                    l.boundingBox?.let { railTokens.add(DetectedToken(l.text.trim(), it.exactCenterX(), it.exactCenterY(), it)) }
                    for (el in l.elements) el.boundingBox?.let { railTokens.add(DetectedToken(el.text.trim(), it.exactCenterX(), it.exactCenterY(), it)) }
                }
                collect(railTokens, rx.toFloat(), ry.toFloat(), true)
            }
        } finally {
            if (!enhCrop.isRecycled) enhCrop.recycle()
        }

        val exact2 = candidates.firstOrNull { abs(it.value - targetChip) <= 0.05 }
        if (exact2 != null) return exact2

        // Yedek: hedef değere en yakın geçerli fiş adayı
        return candidates.minByOrNull { abs(it.value - targetChip) }
    }

    private fun parseChipValue(raw: String): Double? {
        if (raw.isBlank()) return null
        val u = normalizeAsciiUpper(raw).trim()
        if (u.contains("LEI") || u.contains("RON") || u.contains("EUR") || u.contains("USD") ||
            u.contains("TRY") || u.contains("X") || u.contains(":") || u.contains("/") || u.contains("ID")
        ) return null
        var cleaned = u.replace('O', '0').replace(" ", "")
        var mult = 1.0
        if (cleaned.endsWith("K")) {
            mult = 1000.0
            cleaned = cleaned.dropLast(1)
        }
        cleaned = cleaned.replace(',', '.')
        if (!cleaned.matches(Regex("""^\d+(?:\.\d{1,2})?$"""))) return null
        val v = (cleaned.toDoubleOrNull() ?: return null) * mult
        val standardChips = listOf(0.1, 0.2, 0.25, 0.5, 1.0, 2.0, 2.5, 5.0, 10.0, 20.0, 25.0, 50.0, 100.0, 200.0, 250.0, 500.0, 1000.0, 2000.0, 5000.0)
        return standardChips.firstOrNull { abs(it - v) <= 0.02 }
    }

    fun parseSingleLineBalance(rawLine: String): Double? {
        if (rawLine.isBlank()) return null
        if (isPromoBannerLine(rawLine)) return null
        val t = rawLine.trim(); val u = normalizeAsciiUpper(t)
        if (t.contains("/") || timeRegex.containsMatchIn(t)) return null
        val hasOther = u.contains("WIN") || u.contains("BET") || u.contains("BAHIS") || u.contains("PARIU TOTAL")
        val hasBal = u.contains("BALANCE") || u.contains("BAKIYE") || u.contains("SOLD")
        if (hasOther && !hasBal) return null
        if (u.contains("RON") && !hasBal) return null
        return parseRawAmount(t)
    }

    fun parseRawAmount(rawLine: String): Double? {
        if (rawLine.isBlank()) return null
        val t = rawLine.trim()
        if (t.contains("/") || timeRegex.containsMatchIn(t)) return null
        val cleaned = t.replace(longIdRegex, " ")
            .replace(multiplierRegex, " ")
            .replace(Regex("(?i)(FUN|LEI|RON|EUR|USD|TRY|TL|BALANCE|BAKİYE|BAKIYE|SOLD|PARIU|TOTAL|CREDIT|CASH|WIN|BET|€|₺|\\$|£)"), " ")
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
