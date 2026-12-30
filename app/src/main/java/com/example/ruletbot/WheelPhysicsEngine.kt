package com.example.ruletbot

import android.content.Context
import android.content.Intent
import kotlin.math.*

/**
 * Avrupa Ruleti fiziksel çark dizilimi (saat yönünde 37 cep).
 */
object EuroWheelMap {
    val ORDER = intArrayOf(
        0, 32, 15, 19, 4, 21, 2, 25, 17, 34, 6, 27, 13, 36, 11, 30, 8, 23, 10,
        5, 24, 16, 33, 1, 20, 14, 31, 9, 22, 18, 29, 7, 28, 12, 35, 3, 26
    )

    private val indexMap = IntArray(37).apply {
        for (i in ORDER.indices) this[ORDER[i]] = i
    }

    fun indexOf(number: Int): Int = if (number in 0..36) indexMap[number] else 0

    fun numberAt(rawIndex: Int): Int {
        val m = ((rawIndex % 37) + 37) % 37
        return ORDER[m]
    }

    fun signedJump(fromNum: Int, toNum: Int): Int {
        var diff = indexOf(toNum) - indexOf(fromNum)
        if (diff > 18) diff -= 37
        if (diff < -18) diff += 37
        return diff
    }

    fun neighbors(centerNum: Int, radius: Int = 3): List<Int> {
        val idx = indexOf(centerNum)
        val out = mutableListOf<Int>()
        for (d in -radius..radius) out.add(numberAt(idx + d))
        return out
    }
}

/**
 * Kamera perspektifine göre normalize (0..1) çark elips geometrisi.
 */
data class WheelEllipseConfig(
    val cxNorm: Float = 0.50f,
    val cyNorm: Float = 0.30f,
    val rxNorm: Float = 0.34f,
    val ryNorm: Float = 0.14f,
    val tiltDeg: Float = 0f,
    val innerRatio: Float = 0.64f,
    val dropOmegaRadPerSec: Double = 4.2,
    val signalOnlyMode: Boolean = true,
    val audioPhysicsEnabled: Boolean = true
)

object PhysicsPrefs {
    private const val PREF = "rulet_physics_v5"

    fun save(ctx: Context, c: WheelEllipseConfig) {
        ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE).edit()
            .putFloat("cx", c.cxNorm)
            .putFloat("cy", c.cyNorm)
            .putFloat("rx", c.rxNorm)
            .putFloat("ry", c.ryNorm)
            .putFloat("tilt", c.tiltDeg)
            .putFloat("inner", c.innerRatio)
            .putFloat("dropW", c.dropOmegaRadPerSec.toFloat())
            .putBoolean("sigOnly", c.signalOnlyMode)
            .putBoolean("audioOn", c.audioPhysicsEnabled)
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

// =============================================================================
// 1) 1D RADIX-2 FFT FAZ KORELASYONU (0.2 SN'DE ÇARK AÇISAL HIZI)
// =============================================================================
object FftPhaseCorrelator {

    private fun fft(re: DoubleArray, im: DoubleArray, invert: Boolean) {
        val n = re.size
        var j = 0
        for (i in 1 until n) {
            var bit = n shr 1
            while ((j and bit) != 0) {
                j = j xor bit
                bit = bit shr 1
            }
            j = j xor bit
            if (i < j) {
                val tr = re[i]; re[i] = re[j]; re[j] = tr
                val ti = im[i]; im[i] = im[j]; im[j] = ti
            }
        }
        var len = 2
        while (len <= n) {
            val ang = 2.0 * PI / len * if (invert) -1.0 else 1.0
            val wlenRe = cos(ang)
            val wlenIm = sin(ang)
            var i = 0
            while (i < n) {
                var wRe = 1.0
                var wIm = 0.0
                for (k in 0 until len / 2) {
                    val uRe = re[i + k]
                    val uIm = im[i + k]
                    val vRe = re[i + k + len / 2] * wRe - im[i + k + len / 2] * wIm
                    val vIm = re[i + k + len / 2] * wIm + im[i + k + len / 2] * wRe
                    re[i + k] = uRe + vRe
                    im[i + k] = uIm + vIm
                    re[i + k + len / 2] = uRe - vRe
                    im[i + k + len / 2] = uIm - vIm
                    val nextWRe = wRe * wlenRe - wIm * wlenIm
                    wIm = wRe * wlenIm + wIm * wlenRe
                    wRe = nextWRe
                }
                i += len
            }
            len = len shl 1
        }
        if (invert) {
            for (i in 0 until n) {
                re[i] /= n
                im[i] /= n
            }
        }
    }

    /**
     * İki ardışık polar halka sinyali (uzunluk 2'nin kuvveti, örn. 128) arasındaki
     * alt-piksel kaymayı (radyan) ve korelasyon güvenini (0..1) döndürür.
     */
    fun estimateAngularShift(prevRing: DoubleArray, currRing: DoubleArray): Pair<Double, Double> {
        val n = prevRing.size
        if (n != currRing.size || (n and (n - 1)) != 0 || n < 32) return Pair(0.0, 0.0)

        val m1 = prevRing.average()
        val m2 = currRing.average()
        val r1 = DoubleArray(n) { prevRing[it] - m1 }
        val i1 = DoubleArray(n)
        val r2 = DoubleArray(n) { currRing[it] - m2 }
        val i2 = DoubleArray(n)

        fft(r1, i1, false)
        fft(r2, i2, false)

        // Çapraz güç spektrumu: F2 * conj(F1) / |F2 * conj(F1)|
        val cr = DoubleArray(n)
        val ci = DoubleArray(n)
        for (k in 0 until n) {
            val prodRe = r2[k] * r1[k] + i2[k] * i1[k]
            val prodIm = i2[k] * r1[k] - r2[k] * i1[k]
            val mag = hypot(prodRe, prodIm) + 1e-6
            cr[k] = prodRe / mag
            ci[k] = prodIm / mag
        }

        fft(cr, ci, true)

        var bestIdx = 0
        var bestVal = Double.NEGATIVE_INFINITY
        var sumAbs = 0.0
        for (k in 0 until n) {
            val v = cr[k]
            sumAbs += abs(v)
            if (v > bestVal) {
                bestVal = v
                bestIdx = k
            }
        }

        // Parabolik alt-piksel enterpolasyon
        val prevV = cr[(bestIdx - 1 + n) % n]
        val nextV = cr[(bestIdx + 1) % n]
        val denom = 2.0 * (prevV - 2.0 * bestVal + nextV)
        val subBin = if (abs(denom) > 1e-7) ((prevV - nextV) / denom).coerceIn(-0.5, 0.5) else 0.0

        var signedShift = bestIdx + subBin
        if (signedShift > n / 2.0) signedShift -= n

        val radShift = signedShift * (2.0 * PI / n)
        val confidence = if (sumAbs > 1e-6) (bestVal / (sumAbs / n) / 10.0).coerceIn(0.0, 1.0) else 0.0
        return Pair(radShift, confidence)
    }
}

// =============================================================================
// 2) GENİŞLETİLMİŞ KALMAN FİLTRESİ (EKF) — TOP YAVAŞLAMA VE DÜŞÜŞ TAHMİNİ
// =============================================================================
class BallisticEkf {
    // Durum vektörü: [theta (rad), omega (rad/s), c1 (drag), c2 (rolling friction)]
    private val x = doubleArrayOf(0.0, 0.0, 0.018, 0.35)
    private val p = Array(4) { DoubleArray(4) }

    var initialized = false
        private set
    var sampleCount = 0
        private set
    private var lastTimeSec = 0.0
    private var lastUnwrappedTheta = 0.0

    init {
        reset()
    }

    fun reset(defaultC1: Double = 0.018, defaultC2: Double = 0.35) {
        x[0] = 0.0; x[1] = 0.0; x[2] = defaultC1; x[3] = defaultC2
        for (i in 0..3) for (j in 0..3) p[i][j] = 0.0
        p[0][0] = 1.0
        p[1][1] = 40.0
        p[2][2] = 0.01
        p[3][3] = 0.25
        initialized = false
        sampleCount = 0
        lastTimeSec = 0.0
        lastUnwrappedTheta = 0.0
    }

    fun updateMeasurement(measuredThetaWrapped: Double, timestampSec: Double) {
        if (!initialized) {
            x[0] = measuredThetaWrapped
            lastUnwrappedTheta = measuredThetaWrapped
            lastTimeSec = timestampSec
            initialized = true
            sampleCount = 1
            return
        }

        val dt = (timestampSec - lastTimeSec).coerceIn(0.004, 0.25)
        lastTimeSec = timestampSec

        // Açı açma (unwrap)
        var dTheta = measuredThetaWrapped - wrapAngle(lastUnwrappedTheta)
        while (dTheta > PI) dTheta -= 2.0 * PI
        while (dTheta < -PI) dTheta += 2.0 * PI
        val z = lastUnwrappedTheta + dTheta
        lastUnwrappedTheta = z

        if (sampleCount == 1) {
            x[0] = z
            x[1] = (dTheta / dt).coerceIn(-35.0, 35.0)
            sampleCount++
            return
        }

        // 1) Tahmin adımı (Non-linear dynamics: w' = -sign(w)*(c1*w^2 + c2))
        val w = x[1]
        val sgn = if (w >= 0.0) 1.0 else -1.0
        val c1 = x[2].coerceIn(0.002, 0.12)
        val c2 = x[3].coerceIn(0.05, 3.5)
        val alpha = -sgn * (c1 * w * w + c2)

        x[0] += w * dt + 0.5 * alpha * dt * dt
        x[1] += alpha * dt
        x[2] = c1
        x[3] = c2

        // Jacobian F
        val f = Array(4) { DoubleArray(4) }
        for (i in 0..3) f[i][i] = 1.0
        f[0][1] = dt
        f[1][1] = 1.0 - 2.0 * c1 * abs(w) * dt
        f[1][2] = -sgn * w * w * dt
        f[1][3] = -sgn * dt

        // P = F*P*F^T + Q
        val fp = mul4(f, p)
        val nextP = mul4TransposeRight(fp, f)
        val qDiag = doubleArrayOf(0.004, 0.35 * dt, 0.0002 * dt, 0.004 * dt)
        for (i in 0..3) nextP[i][i] += qDiag[i]

        // 2) Ölçüm güncellemesi (H = [1, 0, 0, 0])
        val rMeas = 0.045
        val innovation = z - x[0]
        val sVal = nextP[0][0] + rMeas
        val k = DoubleArray(4) { nextP[it][0] / sVal }

        for (i in 0..3) x[i] += k[i] * innovation
        x[2] = x[2].coerceIn(0.002, 0.12)
        x[3] = x[3].coerceIn(0.05, 3.5)

        for (i in 0..3) {
            for (j in 0..3) {
                p[i][j] = nextP[i][j] - k[i] * nextP[0][j]
            }
        }
        sampleCount++
    }

    data class DropForecast(
        val timeToDropSec: Double,
        val dropAngleRad: Double,
        val uncertaintyPockets: Double,
        val ballOmega: Double,
        val c1: Double,
        val c2: Double
    )

    fun predictDrop(dropOmegaThreshold: Double): DropForecast? {
        if (!initialized || sampleCount < 8) return null
        var simTheta = x[0]
        var simW = x[1]
        if (abs(simW) <= dropOmegaThreshold * 0.9 || abs(simW) > 40.0) return null

        val sgn = if (simW >= 0.0) 1.0 else -1.0
        val c1 = x[2].coerceIn(0.002, 0.12)
        val c2 = x[3].coerceIn(0.05, 3.5)

        var t = 0.0
        val step = 0.01
        while (abs(simW) > dropOmegaThreshold && t < 16.0) {
            val acc = -sgn * (c1 * simW * simW + c2)
            simTheta += simW * step + 0.5 * acc * step * step
            simW += acc * step
            t += step
        }

        // Hata konisini cep cinsinden hesapla
        val sigmaTheta = sqrt(max(0.001, p[0][0]))
        val sigmaW = sqrt(max(0.01, p[1][1]))
        val errRad = sigmaTheta + sigmaW * min(t, 4.0) * 0.35
        val errPockets = (errRad / (2.0 * PI) * 37.0).coerceIn(1.0, 18.0)

        return DropForecast(
            timeToDropSec = t,
            dropAngleRad = wrapAngle(simTheta),
            uncertaintyPockets = errPockets,
            ballOmega = x[1],
            c1 = c1,
            c2 = c2
        )
    }

    private fun wrapAngle(a: Double): Double {
        var r = a % (2.0 * PI)
        if (r < 0.0) r += 2.0 * PI
        return r
    }

    private fun mul4(a: Array<DoubleArray>, b: Array<DoubleArray>): Array<DoubleArray> {
        val out = Array(4) { DoubleArray(4) }
        for (i in 0..3) for (j in 0..3) {
            var s = 0.0
            for (k in 0..3) s += a[i][k] * b[k][j]
            out[i][j] = s
        }
        return out
    }

    private fun mul4TransposeRight(a: Array<DoubleArray>, b: Array<DoubleArray>): Array<DoubleArray> {
        val out = Array(4) { DoubleArray(4) }
        for (i in 0..3) for (j in 0..3) {
            var s = 0.0
            for (k in 0..3) s += a[i][k] * b[j][k]
            out[i][j] = s
        }
        return out
    }
}

// =============================================================================
// 3) 44.1 kHz DAHİLİ SES FİZİĞİ (ELMAS ÇARPIŞMASI & SEKME SÜRESİ)
// =============================================================================
class AudioImpactAnalyzer {
    private var runningFloor = 180.0
    private var lastTransientMs = 0L
    private var firstDropImpactMs = 0L

    @Volatile var lastImpactTimeMs: Long = 0L
        private set
    @Volatile var lastHighFreqEnergy: Double = 0.0
        private set
    @Volatile var lastBounceDurationMs: Long = 0L
        private set
    @Volatile var impactFlashActive: Boolean = false
        private set

    fun resetSpin() {
        firstDropImpactMs = 0L
        lastBounceDurationMs = 0L
    }

    /**
     * 44.1 kHz PCM 16-bit tamponundan yüksek frekanslı keskin darbe (elmas/cep) tespit eder.
     */
    fun processPcmFrame(samples: ShortArray, count: Int, nowMs: Long) {
        if (count < 64) return
        var diffEnergy = 0.0
        var prev = samples[0].toDouble()
        for (i in 1 until count) {
            val cur = samples[i].toDouble()
            // 1. dereceden yüksek geçiren filtre (konuşma ve müzik basını bastırır, top tıkırtısını öne çıkarır)
            val hp = cur - prev
            diffEnergy += hp * hp
            prev = cur
        }
        val rmsHp = sqrt(diffEnergy / count)
        lastHighFreqEnergy = rmsHp

        if (rmsHp > runningFloor * 3.1 && rmsHp > 450.0 && (nowMs - lastTransientMs) > 130L) {
            lastTransientMs = nowMs
            lastImpactTimeMs = nowMs
            impactFlashActive = true
            if (firstDropImpactMs == 0L) {
                firstDropImpactMs = nowMs
            } else {
                val span = nowMs - firstDropImpactMs
                if (span in 200L..4500L) lastBounceDurationMs = span
            }
        } else {
            runningFloor = runningFloor * 0.96 + rmsHp * 0.04
            if (nowMs - lastTransientMs > 320L) impactFlashActive = false
        }
    }
}

// =============================================================================
// 4) ÇİFT YÖNLÜ KRUPİYE İMZASI (CW / CCW) & RAYLEIGH R-TESTİ
// =============================================================================
data class SignatureSummary(
    val cwCount: Int = 0,
    val ccwCount: Int = 0,
    val activeDirection: String = "CW",
    val rayleighR: Double = 0.0,
    val pValue: Double = 1.0,
    val meanJumpPockets: Int = 0,
    val predictedCenterNumber: Int? = null,
    val dealerChangedWarning: Boolean = false
)

class DealerSignatureAnalyzer {
    private val cwJumps = ArrayDeque<Int>()
    private val ccwJumps = ArrayDeque<Int>()
    private var lastNumber: Int? = null
    private var nextIsCw = true
    private var dealerChangedFlag = false

    fun reset() {
        cwJumps.clear()
        ccwJumps.clear()
        lastNumber = null
        nextIsCw = true
        dealerChangedFlag = false
    }

    fun recordSpin(number: Int, detectedCw: Boolean? = null) {
        val prev = lastNumber
        lastNumber = number
        if (prev == null) return

        val isCw = detectedCw ?: nextIsCw
        nextIsCw = !isCw

        val jump = EuroWheelMap.signedJump(prev, number)
        val bucket = if (isCw) cwJumps else ccwJumps

        // Krupiye değişim dedektörü: son 5 sıçrama önceki ortalamadan aşırı koptuysa uyar
        if (bucket.size >= 10) {
            val prevMean = circularMeanJump(bucket.take(bucket.size - 1))
            var err = abs(jump - prevMean)
            if (err > 18.5) err = 37.0 - err
            dealerChangedFlag = err > 12.0 && bucket.takeLast(3).count {
                var e = abs(it - prevMean); if (e > 18.5) e = 37.0 - e; e > 11.0
            } >= 2
        }

        bucket.addLast(jump)
        if (bucket.size > 24) bucket.removeFirst()
    }

    fun getSummary(): SignatureSummary {
        val activeBucket = if (nextIsCw) cwJumps else ccwJumps
        val dirLabel = if (nextIsCw) "CW" else "CCW"
        if (activeBucket.size < 4) {
            return SignatureSummary(
                cwCount = cwJumps.size,
                ccwCount = ccwJumps.size,
                activeDirection = dirLabel
            )
        }
        val (rVal, meanJump) = rayleighStats(activeBucket)
        val pVal = exp(-activeBucket.size * rVal * rVal).coerceIn(0.0, 1.0)
        val predCenter = lastNumber?.let { last ->
            EuroWheelMap.numberAt(EuroWheelMap.indexOf(last) + meanJump.roundToInt())
        }
        return SignatureSummary(
            cwCount = cwJumps.size,
            ccwCount = ccwJumps.size,
            activeDirection = dirLabel,
            rayleighR = rVal,
            pValue = pVal,
            meanJumpPockets = meanJump.roundToInt(),
            predictedCenterNumber = if (pVal < 0.12) predCenter else null,
            dealerChangedWarning = dealerChangedFlag
        )
    }

    private fun circularMeanJump(jumps: List<Int>): Double {
        var sx = 0.0; var sy = 0.0
        for (j in jumps) {
            val th = j * (2.0 * PI / 37.0)
            sx += cos(th); sy += sin(th)
        }
        return atan2(sy, sx) * (37.0 / (2.0 * PI))
    }

    private fun rayleighStats(jumps: Collection<Int>): Pair<Double, Double> {
        var sx = 0.0; var sy = 0.0
        for (j in jumps) {
            val th = j * (2.0 * PI / 37.0)
            sx += cos(th); sy += sin(th)
        }
        val n = jumps.size.toDouble()
        val r = hypot(sx, sy) / n
        val meanJump = atan2(sy, sx) * (37.0 / (2.0 * PI))
        return Pair(r, meanJump)
    }
}

// =============================================================================
// 5) MASA BAZLI DİJİTAL İKİZ & OYNANABİLİRLİK DEDEKTÖRÜ
// =============================================================================
data class DigitalTwinReport(
    val recordedSpins: Int = 0,
    val learnedScatterOffset: Int = 0,
    val scatterTightnessR: Double = 0.0,
    val dominantDiamondSlot: Int = -1,
    val dominantDiamondPct: Int = 0,
    val avgBetWindowSec: Double = 0.0,
    val avgBounceMs: Long = 0L,
    val playabilityScore: Int = 0,
    val verdict: String = "ÖĞRENİYOR (0/20 tur)"
)

class WheelDigitalTwin {
    private val scatterErrors = ArrayDeque<Int>()
    private val diamondHits = IntArray(8)
    private val betWindowsSec = ArrayDeque<Double>()
    private val bounceDurations = ArrayDeque<Long>()
    private val c1Samples = ArrayDeque<Double>()
    private val c2Samples = ArrayDeque<Double>()

    var totalSpins = 0
        private set

    fun reset() {
        scatterErrors.clear()
        for (i in diamondHits.indices) diamondHits[i] = 0
        betWindowsSec.clear()
        bounceDurations.clear()
        c1Samples.clear()
        c2Samples.clear()
        totalSpins = 0
    }

    fun recordCompletedSpin(
        rawPredictedNumber: Int?,
        actualNumber: Int,
        dropAngleRad: Double?,
        betWindowAfterLockSec: Double?,
        bounceMs: Long?,
        c1: Double?,
        c2: Double?
    ) {
        totalSpins++
        if (rawPredictedNumber != null) {
            val err = EuroWheelMap.signedJump(rawPredictedNumber, actualNumber)
            scatterErrors.addLast(err)
            if (scatterErrors.size > 40) scatterErrors.removeFirst()
        }
        if (dropAngleRad != null) {
            val bin = (((dropAngleRad / (2.0 * PI)) * 8.0).toInt() % 8 + 8) % 8
            diamondHits[bin]++
        }
        if (betWindowAfterLockSec != null && betWindowAfterLockSec in 0.0..25.0) {
            betWindowsSec.addLast(betWindowAfterLockSec)
            if (betWindowsSec.
