package com.example.ruletbot

import android.content.Context
import android.content.Intent
import kotlin.math.*

object EuroWheelMap {
    val ORDER = intArrayOf(
        0, 32, 15, 19, 4, 21, 2, 25, 17, 34, 6, 27, 13, 36, 11, 30, 8, 23, 10,
        5, 24, 16, 33, 1, 20, 14, 31, 9, 22, 18, 29, 7, 28, 12, 35, 3, 26
    )
    private val indexMap = IntArray(37).apply { for (i in ORDER.indices) this[ORDER[i]] = i }

    fun indexOf(n: Int): Int = if (n in 0..36) indexMap[n] else 0
    fun numberAt(raw: Int): Int = ORDER[((raw % 37) + 37) % 37]
    fun signedJump(from: Int, to: Int): Int {
        var d = indexOf(to) - indexOf(from)
        if (d > 18) d -= 37
        if (d < -18) d += 37
        return d
    }
    fun neighbors(center: Int, radius: Int = 3): List<Int> {
        val idx = indexOf(center)
        return (-radius..radius).map { numberAt(idx + it) }
    }
}

data class WheelEllipseConfig(
    val cxNorm: Float = 0.50f, val cyNorm: Float = 0.30f,
    val rxNorm: Float = 0.34f, val ryNorm: Float = 0.14f,
    val tiltDeg: Float = 0f, val innerRatio: Float = 0.64f,
    val dropOmegaRadPerSec: Double = 4.2,
    val signalOnlyMode: Boolean = true, val audioPhysicsEnabled: Boolean = true
)

object PhysicsPrefs {
    private const val PREF = "rulet_physics_v5"
    fun save(ctx: Context, c: WheelEllipseConfig) {
        ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE).edit()
            .putFloat("cx", c.cxNorm).putFloat("cy", c.cyNorm)
            .putFloat("rx", c.rxNorm).putFloat("ry", c.ryNorm)
            .putFloat("tilt", c.tiltDeg).putFloat("inner", c.innerRatio)
            .putFloat("dropW", c.dropOmegaRadPerSec.toFloat())
            .putBoolean("sigOnly", c.signalOnlyMode).putBoolean("audioOn", c.audioPhysicsEnabled)
            .apply()
    }
    fun load(ctx: Context): WheelEllipseConfig {
        val p = ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE)
        return WheelEllipseConfig(
            cxNorm = p.getFloat("cx", 0.50f).coerceIn(0.10f, 0.90f),
            cyNorm = p.getFloat("cy", 0.30f).coerceIn(0.08f, 0.85f),
            rxNorm = p.getFloat("rx", 0.34f).coerceIn(0.08f, 0.48f),
            ryNorm = p.getFloat("ry", 0.14f).coerceIn(0.04f, 0.35f),
            tiltDeg = p.getFloat("tilt", 0f).coerceIn(-45f, 45f),
            innerRatio = p.getFloat("inner", 0.64f).coerceIn(0.35f, 0.88f),
            dropOmegaRadPerSec = p.getFloat("dropW", 4.2f).toDouble().coerceIn(2.0, 8.0),
            signalOnlyMode = p.getBoolean("sigOnly", true),
            audioPhysicsEnabled = p.getBoolean("audioOn", true)
        )
    }
}

object FftPhaseCorrelator {
    private fun fft(re: DoubleArray, im: DoubleArray, invert: Boolean) {
        val n = re.size
        var j = 0
        for (i in 1 until n) {
            var bit = n shr 1
            while ((j and bit) != 0) { j = j xor bit; bit = bit shr 1 }
            j = j xor bit
            if (i < j) {
                val tr = re[i]; re[i] = re[j]; re[j] = tr
                val ti = im[i]; im[i] = im[j]; im[j] = ti
            }
        }
        var len = 2
        while (len <= n) {
            val ang = 2.0 * PI / len * if (invert) -1.0 else 1.0
            val wlenRe = cos(ang); val wlenIm = sin(ang)
            var i = 0
            while (i < n) {
                var wRe = 1.0; var wIm = 0.0
                for (k in 0 until len / 2) {
                    val uRe = re[i + k]; val uIm = im[i + k]
                    val vRe = re[i + k + len / 2] * wRe - im[i + k + len / 2] * wIm
                    val vIm = re[i + k + len / 2] * wIm + im[i + k + len / 2] * wRe
                    re[i + k] = uRe + vRe; im[i + k] = uIm + vIm
                    re[i + k + len / 2] = uRe - vRe; im[i + k + len / 2] = uIm - vIm
                    val nw = wRe * wlenRe - wIm * wlenIm
                    wIm = wRe * wlenIm + wIm * wlenRe; wRe = nw
                }
                i += len
            }
            len = len shl 1
        }
        if (invert) {
            val invN = 1.0 / n.toDouble()
            for (i in 0 until n) {
                re[i] = re[i] * invN
                im[i] = im[i] * invN
            }
        }
    }

    fun estimateAngularShift(prevRing: DoubleArray, currRing: DoubleArray): Pair<Double, Double> {
        val n = prevRing.size
        if (n != currRing.size || (n and (n - 1)) != 0 || n < 32) return Pair(0.0, 0.0)
        val m1 = prevRing.average(); val m2 = currRing.average()
        val r1 = DoubleArray(n) { prevRing[it] - m1 }; val i1 = DoubleArray(n)
        val r2 = DoubleArray(n) { currRing[it] - m2 }; val i2 = DoubleArray(n)
        fft(r1, i1, false); fft(r2, i2, false)
        val cr = DoubleArray(n); val ci = DoubleArray(n)
        for (k in 0 until n) {
            val pr = r2[k] * r1[k] + i2[k] * i1[k]
            val pi = i2[k] * r1[k] - r2[k] * i1[k]
            val mag = hypot(pr, pi) + 1e-6
            cr[k] = pr / mag; ci[k] = pi / mag
        }
        fft(cr, ci, true)
        var bestIdx = 0; var bestVal = Double.NEGATIVE_INFINITY; var sumAbs = 0.0
        for (k in 0 until n) {
            sumAbs += abs(cr[k])
            if (cr[k] > bestVal) { bestVal = cr[k]; bestIdx = k }
        }
        val pv = cr[(bestIdx - 1 + n) % n]; val nv = cr[(bestIdx + 1) % n]
        val den = 2.0 * (pv - 2.0 * bestVal + nv)
        val sub = if (abs(den) > 1e-7) ((pv - nv) / den).coerceIn(-0.5, 0.5) else 0.0
        var shift = bestIdx + sub
        if (shift > n / 2.0) shift -= n
        val conf = if (sumAbs > 1e-6) (bestVal / (sumAbs / n) / 10.0).coerceIn(0.0, 1.0) else 0.0
        return Pair(shift * (2.0 * PI / n), conf)
    }
}

class BallisticEkf {
    private val x = doubleArrayOf(0.0, 0.0, 0.018, 0.35)
    private val p = Array(4) { DoubleArray(4) }
    var initialized = false; private set
    var sampleCount = 0; private set
    private var lastTimeSec = 0.0; private var lastUnwrapped = 0.0

    init { reset() }

    fun reset(defaultC1: Double = 0.018, defaultC2: Double = 0.35) {
        x[0] = 0.0; x[1] = 0.0; x[2] = defaultC1; x[3] = defaultC2
        for (i in 0..3) for (j in 0..3) p[i][j] = 0.0
        p[0][0] = 1.0; p[1][1] = 40.0; p[2][2] = 0.01; p[3][3] = 0.25
        initialized = false; sampleCount = 0; lastTimeSec = 0.0; lastUnwrapped = 0.0
    }

    fun updateMeasurement(measuredTheta: Double, tsSec: Double) {
        if (!initialized) {
            x[0] = measuredTheta; lastUnwrapped = measuredTheta; lastTimeSec = tsSec
            initialized = true; sampleCount = 1; return
        }
        val dt = (tsSec - lastTimeSec).coerceIn(0.004, 0.25); lastTimeSec = tsSec
        var dTh = measuredTheta - wrap(lastUnwrapped)
        while (dTh > PI) dTh -= 2.0 * PI
        while (dTh < -PI) dTh += 2.0 * PI
        val z = lastUnwrapped + dTh; lastUnwrapped = z
        if (sampleCount == 1) { x[0] = z; x[1] = (dTh / dt).coerceIn(-35.0, 35.0); sampleCount++; return }

        val w = x[1]; val sgn = if (w >= 0.0) 1.0 else -1.0
        val c1 = x[2].coerceIn(0.002, 0.12); val c2 = x[3].coerceIn(0.05, 3.5)
        val alpha = -sgn * (c1 * w * w + c2)
        x[0] += w * dt + 0.5 * alpha * dt * dt; x[1] += alpha * dt; x[2] = c1; x[3] = c2

        val f = Array(4) { DoubleArray(4) }
        for (i in 0..3) f[i][i] = 1.0
        f[0][1] = dt; f[1][1] = 1.0 - 2.0 * c1 * abs(w) * dt; f[1][2] = -sgn * w * w * dt; f[1][3] = -sgn * dt

        val np = mul4T(mul4(f, p), f)
        val q = doubleArrayOf(0.004, 0.35 * dt, 0.0002 * dt, 0.004 * dt)
        for (i in 0..3) np[i][i] += q[i]
        val innov = z - x[0]; val sVal = np[0][0] + 0.045
        val k = DoubleArray(4) { np[it][0] / sVal }
        for (i in 0..3) x[i] += k[i] * innov
        x[2] = x[2].coerceIn(0.002, 0.12); x[3] = x[3].coerceIn(0.05, 3.5)
        for (i in 0..3) for (j in 0..3) p[i][j] = np[i][j] - k[i] * np[0][j]
        sampleCount++
    }

    data class DropForecast(val timeToDropSec: Double, val dropAngleRad: Double, val uncertaintyPockets: Double, val ballOmega: Double, val c1: Double, val c2: Double)

    fun predictDrop(dropOmega: Double): DropForecast? {
        if (!initialized || sampleCount < 8) return null
        var th = x[0]; var w = x[1]
        if (abs(w) <= dropOmega * 0.9 || abs(w) > 40.0) return null
        val sgn = if (w >= 0.0) 1.0 else -1.0
        val c1 = x[2].coerceIn(0.002, 0.12); val c2 = x[3].coerceIn(0.05, 3.5)
        var t = 0.0; val step = 0.01
        while (abs(w) > dropOmega && t < 16.0) {
            val acc = -sgn * (c1 * w * w + c2)
            th += w * step + 0.5 * acc * step * step; w += acc * step; t += step
        }
        val errRad = sqrt(max(0.001, p[0][0])) + sqrt(max(0.01, p[1][1])) * min(t, 4.0) * 0.35
        return DropForecast(t, wrap(th), (errRad / (2.0 * PI) * 37.0).coerceIn(1.0, 18.0), x[1], c1, c2)
    }

    private fun wrap(a: Double): Double { var r = a % (2.0 * PI); if (r < 0.0) r += 2.0 * PI; return r }
    private fun mul4(a: Array<DoubleArray>, b: Array<DoubleArray>) = Array(4) { i -> DoubleArray(4) { j -> (0..3).sumOf { k -> a[i][k] * b[k][j] } } }
    private fun mul4T(a: Array<DoubleArray>, b: Array<DoubleArray>) = Array(4) { i -> DoubleArray(4) { j -> (0..3).sumOf { k -> a[i][k] * b[j][k] } } }
}

class AudioImpactAnalyzer {
    private var floor = 180.0; private var lastMs = 0L; private var firstMs = 0L
    @Volatile var lastImpactTimeMs = 0L; private set
    @Volatile var lastHighFreqEnergy = 0.0; private set
    @Volatile var lastBounceDurationMs = 0L; private set
    @Volatile var impactFlashActive = false; private set

    fun resetSpin() { firstMs = 0L; lastBounceDurationMs = 0L }

    fun processPcmFrame(samples: ShortArray, count: Int, nowMs: Long) {
        if (count < 64) return
        var e = 0.0; var prev = samples[0].toDouble()
        for (i in 1 until count) { val c = samples[i].toDouble(); val hp = c - prev; e += hp * hp; prev = c }
        val rms = sqrt(e / count); lastHighFreqEnergy = rms
        if (rms > floor * 3.1 && rms > 450.0 && (nowMs - lastMs) > 130L) {
            lastMs = nowMs; lastImpactTimeMs = nowMs; impactFlashActive = true
            if (firstMs == 0L) firstMs = nowMs else (nowMs - firstMs).takeIf { it in 200L..4500L }?.let { lastBounceDurationMs = it }
        } else {
            floor = floor * 0.96 + rms * 0.04
            if (nowMs - lastMs > 320L) impactFlashActive = false
        }
    }
}

data class SignatureSummary(
    val cwCount: Int = 0, val ccwCount: Int = 0, val activeDirection: String = "CW",
    val rayleighR: Double = 0.0, val pValue: Double = 1.0, val meanJumpPockets: Int = 0,
    val predictedCenterNumber: Int? = null, val dealerChangedWarning: Boolean = false
)

class DealerSignatureAnalyzer {
    private val cw = ArrayDeque<Int>(); private val ccw = ArrayDeque<Int>()
    private var lastNum: Int? = null; private var nextCw = true; private var changed = false

    fun reset() { cw.clear(); ccw.clear(); lastNum = null; nextCw = true; changed = false }

    fun recordSpin(number: Int, detectedCw: Boolean? = null) {
        val prev = lastNum; lastNum = number; if (prev == null) return
        val isCw = detectedCw ?: nextCw; nextCw = !isCw
        val jump = EuroWheelMap.signedJump(prev, number)
        val b = if (isCw) cw else ccw
        if (b.size >= 10) {
            val pm = stats(b.take(b.size - 1)).second
            var err = abs(jump - pm); if (err > 18.5) err = 37.0 - err
            changed = err > 12.0 && b.takeLast(3).count { var e = abs(it - pm); if (e > 18.5) e = 37.0 - e; e > 11.0 } >= 2
        }
        b.addLast(jump); if (b.size > 24) b.removeFirst()
    }

    fun getSummary(): SignatureSummary {
        val b = if (nextCw) cw else ccw; val dir = if (nextCw) "CW" else "CCW"
        if (b.size < 4) return SignatureSummary(cw.size, ccw.size, dir)
        val (r, mj) = stats(b)
        val pv = exp(-b.size * r * r).coerceIn(0.0, 1.0)
        val pred = lastNum?.let { EuroWheelMap.numberAt(EuroWheelMap.indexOf(it) + mj.roundToInt()) }
        return SignatureSummary(cw.size, ccw.size, dir, r, pv, mj.roundToInt(), if (pv < 0.12) pred else null, changed)
    }

    private fun stats(list: Collection<Int>): Pair<Double, Double> {
        var sx = 0.0; var sy = 0.0
        for (j in list) { val th = j * (2.0 * PI / 37.0); sx += cos(th); sy += sin(th) }
        return Pair(hypot(sx, sy) / list.size, atan2(sy, sx) * (37.0 / (2.0 * PI)))
    }
}

data class DigitalTwinReport(
    val recordedSpins: Int = 0, val learnedScatterOffset: Int = 0, val scatterTightnessR: Double = 0.0,
    val dominantDiamondSlot: Int = -1, val dominantDiamondPct: Int = 0,
    val avgBetWindowSec: Double = 0.0, val avgBounceMs: Long = 0L,
    val playabilityScore: Int = 0, val verdict: String = "ÖĞRENİYOR (0/20 tur)"
)

class WheelDigitalTwin {
    private val scatters = ArrayDeque<Int>(); private val diamonds = IntArray(8)
    private val wins = ArrayDeque<Double>(); private val bounces = ArrayDeque<Long>()
    private val c1s = ArrayDeque<Double>(); private val c2s = ArrayDeque<Double>()
    var totalSpins = 0; private set

    fun reset() { scatters.clear(); diamonds.fill(0); wins.clear(); bounces.clear(); c1s.clear(); c2s.clear(); totalSpins = 0 }

    fun recordCompletedSpin(rawPred: Int?, actual: Int, dropAng: Double?, betWinSec: Double?, bounceMs: Long?, c1: Double?, c2: Double?) {
        totalSpins++
        if (rawPred != null) { scatters.addLast(EuroWheelMap.signedJump(rawPred, actual)); if (scatters.size > 40) scatters.removeFirst() }
        if (dropAng != null) diamonds[(((dropAng / (2.0 * PI)) * 8.0).toInt() % 8 + 8) % 8]++
        if (betWinSec != null && betWinSec in 0.0..25.0) { wins.addLast(betWinSec); if (wins.size > 30) wins.removeFirst() }
        if (bounceMs != null && bounceMs in 200L..5000L) { bounces.addLast(bounceMs); if (bounces.size > 30) bounces.removeFirst() }
        if (c1 != null) { c1s.addLast(c1); if (c1s.size > 20) c1s.removeFirst() }
        if (c2 != null) { c2s.addLast(c2); if (c2s.size > 20) c2s.removeFirst() }
    }

    fun learnedC1() = if (c1s.isEmpty()) 0.018 else c1s.average()
    fun learnedC2() = if (c2s.isEmpty()) 0.35 else c2s.average()
    fun learnedScatterOffset(): Int {
        if (scatters.size < 4) return 0
        var sx = 0.0; var sy = 0.0
        for (e in scatters) { val th = e * (2.0 * PI / 37.0); sx += cos(th); sy += sin(th) }
        return (atan2(sy, sx) * (37.0 / (2.0 * PI))).roundToInt()
    }

    fun getReport(): DigitalTwinReport {
        var sx = 0.0; var sy = 0.0
        for (e in scatters) { val th = e * (2.0 * PI / 37.0); sx += cos(th); sy += sin(th) }
        val r = if (scatters.isNotEmpty()) hypot(sx, sy) / scatters.size else 0.0
        val off = if (scatters.size >= 4) (atan2(sy, sx) * (37.0 / (2.0 * PI))).roundToInt() else 0
        val totD = diamonds.sum()
        val dom = if (totD > 0) diamonds.indices.maxByOrNull { diamonds[it] } ?: -1 else -1
        val domPct = if (dom >= 0 && totD > 0) ((diamonds[dom] * 100.0) / totD).roundToInt() else 0
        val avgW = if (wins.isNotEmpty()) wins.average() else 0.0
        val avgB = if (bounces.isNotEmpty()) bounces.average().toLong() else 0L
        var sc = if (totalSpins < 10) totalSpins * 4 else (r * 70.0).toInt() + (if (domPct >= 26) 20 else 0) + (if (avgW >= 2.0) 20 else if (wins.isNotEmpty() && avgW < 0.8) -25 else 0)
        sc = sc.coerceIn(0, 100)
        val v = when {
            totalSpins < 20 -> "ÖĞRENİYOR ($totalSpins/20 tur)"
            wins.isNotEmpty() && avgW < 0.8 -> "ERKEN KAPANIŞ — BALİSTİK YETİŞMEZ"
            r >= 0.30 || domPct >= 28 -> "OYNANABİLİR (Sapma: %$sc)"
            else -> "KAOTİK SEKME — BAŞKA STÜDYO DENE"
        }
        return DigitalTwinReport(totalSpins, off, r, dom, domPct, avgW, avgB, sc, v)
    }
}

data class PhysicsTelemetry(
    val captureActive: Boolean = false, val fps: Int = 0,
    val rotorOmegaRadSec: Double = 0.0, val rotorRpm: Double = 0.0,
    val zeroAnchorRad: Double? = null, val ballAngleRad: Double? = null,
    val ballOmegaRadSec: Double = 0.0, val timeToDropSec: Double? = null,
    val uncertaintyPockets: Double = 18.0, val ballisticCenterNumber: Int? = null,
    val ballisticArcNumbers: List<Int> = emptyList(), val isLocked: Boolean = false,
    val doubleLockConfluence: Boolean = false, val audioImpactFlash: Boolean = false,
    val audioEnergy: Double = 0.0, val signature: SignatureSummary = SignatureSummary(),
    val twin: DigitalTwinReport = DigitalTwinReport(), val statusNote: String = "Video Fiziği Pasif"
)

object PhysicsHub {
    const val RING_SAMPLES = 128
    @Volatile var pendingResultCode = 0
    @Volatile var pendingResultData: Intent? = null
    @Volatile var isCaptureRunning = false

    val ekf = BallisticEkf()
    val audioAnalyzer = AudioImpactAnalyzer()
    val signatureAnalyzer = DealerSignatureAnalyzer()
    val digitalTwin = WheelDigitalTwin()
    @Volatile var telemetry = PhysicsTelemetry(); private set

    private var prevIn = DoubleArray(RING_SAMPLES); private var prevOut = DoubleArray(RING_SAMPLES)
    private var hasPrev = false; private var lastT = 0.0; private var rotorW = 0.0
    private var zeroRad: Double? = null; private var lastBallT = 0.0
    private var lastRawPred: Int? = null; private var lastDropAng: Double? = null; private var lockTs: Double? = null
    private var fpsC = 0; private var fpsStart = 0L; private var curFps = 0
    private val zTaps = ArrayDeque<Double>(); private val bTaps = ArrayDeque<Double>()

    fun resetAll() {
        ekf.reset(digitalTwin.learnedC1(), digitalTwin.learnedC2())
        audioAnalyzer.resetSpin(); signatureAnalyzer.reset(); digitalTwin.reset()
        hasPrev = false; rotorW = 0.0; zeroRad = null; zTaps.clear(); bTaps.clear()
        publish("Fizik & İkiz sıfırlandı")
    }

    fun onNewSpinResult(num: Int) {
        if (num !in 0..36) return
        signatureAnalyzer.recordSpin(num, if (abs(rotorW) > 0.2) rotorW > 0.0 else null)
        val fc = if (ekf.sampleCount >= 10) ekf.predictDrop(4.2) else null
        digitalTwin.recordCompletedSpin(lastRawPred, num, lastDropAng, null, audioAnalyzer.lastBounceDurationMs.takeIf { it > 0L }, fc?.c1, fc?.c2)
        ekf.reset(digitalTwin.learnedC1(), digitalTwin.learnedC2()); audioAnalyzer.resetSpin()
        lastRawPred = null; lockTs = null; publish("Sonuç #$num işlendi")
    }

    fun onBettingClosedObserved() {
        val lk = lockTs ?: return
        val w = (System.nanoTime() / 1_000_000_000.0 - lk).coerceIn(0.0, 20.0)
        digitalTwin.recordCompletedSpin(null, 0, null, w, null, null, null)
        lockTs = null
    }

    fun onManualZeroTap() {
        val now = System.nanoTime() / 1_000_000_000.0
        zTaps.addLast(now); if (zTaps.size > 3) zTaps.removeFirst()
        if (zTaps.size >= 2) {
            val per = zTaps.last() - zTaps[zTaps.size - 2]
            if (per in 0.8..12.0) { rotorW = (2.0 * PI) / per; zeroRad = 0.0 }
        }
        publish("Manuel 0: %.1f RPM".format(abs(rotorW) * 60.0 / (2.0 * PI)))
    }

    fun onManualBallTap(dropOmega: Double) {
        val now = System.nanoTime() / 1_000_000_000.0
        bTaps.addLast(now); if (bTaps.size > 4) bTaps.removeFirst()
        if (bTaps.size >= 2) {
            val dt = bTaps.last() - bTaps[bTaps.size - 2]
            if (dt in 0.25..4.0) {
                val om = (2.0 * PI) / dt
                val dropT = ((om - dropOmega) / max(0.3, digitalTwin.learnedC2())).coerceIn(0.5, 10.0)
                val pred = targetNum(0.0, dropT); lastRawPred = pred
                publish("Manuel Balistik: #$pred (%.1fs)".format(dropT), pred = pred, dropT = dropT, unc = 3.5)
            }
        }
    }

    fun processRingFrame(inLuma: DoubleArray, inGreen: DoubleArray, outLuma: DoubleArray, ts: Double, cfg: WheelEllipseConfig) {
        val ms = System.currentTimeMillis(); fpsC++
        if (fpsStart == 0L) fpsStart = ms
        if (ms - fpsStart >= 1000L) { curFps = fpsC; fpsC = 0; fpsStart = ms }
        val dt = (ts - lastT).coerceIn(0.005, 0.        val dt = (ts - lastT).coerceIn(0.005, 0.25); lastT = ts

        var maxG = 0.0; var gIdx = -1
        for (i in 0 until RING_SAMPLES) if (inGreen[i] > maxG) { maxG = inGreen[i]; gIdx = i }
        if (gIdx >= 0 && maxG > 0.42) zeroRad = gIdx * (2.0 * PI / RING_SAMPLES)
        else if (zeroRad != null) zeroRad = (zeroRad!! + rotorW * dt + 2.0 * PI) % (2.0 * PI)

        if (!hasPrev) { inLuma.copyInto(prevIn); outLuma.copyInto(prevOut); hasPrev = true; return }

        val (sh, conf) = FftPhaseCorrelator.estimateAngularShift(prevIn, inLuma)
        if (conf > 0.16 && abs(sh) < 0.75) {
            val iw = sh / dt
            if (abs(iw) in 0.15..12.0) rotorW = if (rotorW == 0.0) iw else rotorW * 0.80 + iw * 0.20
        }

        var bScore = 0.0; var bIdx = -1
        for (i in 0 until RING_SAMPLES) {
            val d = outLuma[i] - prevOut[i]
            val sc = if (d > 18.0 && outLuma[i] > 145.0) d * (outLuma[i] / 255.0) else 0.0
            if (sc > bScore) { bScore = sc; bIdx = i }
        }
        var bAng: Double? = null
        if (bIdx >= 0 && bScore > 16.0) {
            bAng = bIdx * (2.0 * PI / RING_SAMPLES)
            if (ts - lastBallT > 2.2) { ekf.reset(digitalTwin.learnedC1(), digitalTwin.learnedC2()); lockTs = null }
            lastBallT = ts; ekf.updateMeasurement(bAng, ts)
        }
        inLuma.copyInto(prevIn); outLuma.copyInto(prevOut)

        val fc = ekf.predictDrop(cfg.dropOmegaRadPerSec)
        var pred: Int? = null
        if (fc != null) {
            lastDropAng = fc.dropAngleRad; pred = targetNum(fc.dropAngleRad, fc.timeToDropSec)
            if (fc.uncertaintyPockets <= 4.5 && lockTs == null) { lockTs = ts; lastRawPred = pred }
        }
        val note = when {
            fc != null && fc.uncertaintyPockets <= 4.5 -> "KİLİTLENDİ (±%.1f cep) | %.1fs".format(fc.uncertaintyPockets, fc.timeToDropSec)
            fc != null -> "Top İzleniyor (±%.1f cep)".format(fc.uncertaintyPockets)
            abs(rotorW) > 0.2 -> "Çark: %.1f RPM | Top bekleniyor".format(abs(rotorW) * 60.0 / (2.0 * PI))
            else -> "Elipsi çarkın üzerine oturt"
        }
        publish(note, bAng, pred, fc?.timeToDropSec, fc?.uncertaintyPockets ?: 18.0, fc?.ballOmega ?: 0.0)
    }

    private fun targetNum(dropAng: Double, dropT: Double): Int {
        var rel = (dropAng - ((zeroRad ?: 0.0) + rotorW * dropT)) % (2.0 * PI)
        if (rel < 0.0) rel += 2.0 * PI
        return EuroWheelMap.numberAt(((rel / (2.0 * PI)) * 37.0).roundToInt() + digitalTwin.learnedScatterOffset())
    }

    private fun publish(note: String, bAng: Double? = null, pred: Int? = null, dropT: Double? = null, unc: Double = 18.0, bw: Double = 0.0) {
        val sig = signatureAnalyzer.getSummary(); val twin = digitalTwin.getReport()
        val arc = pred?.let { EuroWheelMap.neighbors(it, 3) } ?: emptyList()
        val locked = pred != null && unc <= 4.5
        telemetry = PhysicsTelemetry(
            isCaptureRunning, curFps, rotorW, abs(rotorW) * 60.0 / (2.0 * PI), zeroRad, bAng, bw, dropT, unc,
            pred, arc, locked, locked && sig.predictedCenterNumber != null && sig.predictedCenterNumber in arc,
            audioAnalyzer.impactFlashActive, audioAnalyzer.lastHighFreqEnergy, sig, twin, note
        )
    }
}
// BITTI
