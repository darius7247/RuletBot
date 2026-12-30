package com.example.ruletbot

import android.content.Context
import android.graphics.PointF
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.random.Random

enum class BotMode(val displayName: String) {
    SINGLE_TABLE("Tek Masa Modu (Masada Kal)"),
    LOBBY_SNIPER("Lobi Avcısı (Tam Otomatik)"),
    HYBRID_FIND_AND_STAY("Hibrit (Lobiden Bul & Masada Kal)")
}

enum class BetType(val label: String, val payout: Int) {
    ZERO("0 (Sıfır)", 35),
    STRAIGHT("Tek Sayı (35:1)", 35),
    SPLIT("İkili (17:1)", 17),
    STREET("Üçlü (11:1)", 11),
    CORNER("Dörtlü (8:1)", 8),
    SIX_LINE("Altılı (5:1)", 5),
    DOZEN("1. Düzine (1-12)", 2),
    DOZEN_2("2. Düzine (13-24)", 2),
    DOZEN_3("3. Düzine (25-36)", 2),
    LOW_1_18("1-18 (Düşük)", 1),
    HIGH_19_36("19-36 (Yüksek)", 1),
    RED("Kırmızı", 1),
    BLACK("Siyah", 1),
    EVEN_NUM("Çift (Even)", 1),
    ODD_NUM("Tek (Odd)", 1),
    EVEN("1:1 Kırmızı/Siyah", 1)
}

enum class DynamicSideMode(val displayName: String) {
    FIXED_RED("Sabit Kırmızı"),
    FIXED_BLACK("Sabit Siyah"),
    ALTERNATE("Dönüşümlü (Kırmızı-Siyah)"),
    FOLLOW_LAST("Son Gelen Rengi Takip Et"),
    SWITCH_ON_LOSS("Kayıpta Karşı Renge Geç")
}

enum class High24CounterMode(val displayName: String) {
    DOZEN_1_AND_2("1. + 2. Düzine (1-24 Kapsama)"),
    LOW_1_18("Sadece 1-18 (1:1)")
}

enum class ZeroStreakRule(val displayName: String) {
    BREAKS_STREAK("0 Gelirse Seriyi Boz"),
    IGNORE_ZERO("0 Seriyi Bozmasın (Devam)")
}

enum class StrategyType(val displayName: String) {
    MARTINGALE("Martingale (2x Katlama)"),
    GRAND_MARTINGALE("Grand Martingale (2x+1)"),
    PAROLI("Paroli (Ters Martingale 3 Adım)"),
    FIBONACCI("Fibonacci Dizisi"),
    DALEMBERT("D'Alembert (+1 / -1)"),
    REVERSE_DALEMBERT("Ters D'Alembert"),
    OSCARS_GRIND("Oscar's Grind (+1 Hedef)"),
    SEQ_1326("1-3-2-6 Kâr Serisi"),
    SEQ_1324("1-3-2-4 Güvenli Seri"),
    LABOUCHERE("Labouchere (1-2-3 İptal)"),
    DOUBLE_DOZEN("Çift Düzine (1-24 Kapsama %64.8)"),
    JAMES_BOND("James Bond (20 Birim Yayılım)"),
    FLAT_BET("Sabit Bahis (1 Birim)"),
    ORIGINAL_TARGET("Orijinal Kademeli Hedef"),
    CUSTOM_SEQUENCE("Özel Dizi (Custom)")
}

data class BotSettings(
    val profileId: String = "default",
    val botMode: BotMode = BotMode.SINGLE_TABLE,
    val strategy: StrategyType = StrategyType.MARTINGALE,
    val dynamicSide: DynamicSideMode = DynamicSideMode.FIXED_RED,
    val baseChipValue: Double = 0.50,
    val startUnits: Int = 1,
    val maxUnitsCap: Int = 32,
    val maxMartingaleSteps: Int = 5,
    val takeProfitPct: Double = 15.0,
    val stopLossPct: Double = 20.0,
    val trailingStopActivatePct: Double = 0.0,
    val trailingStopLockPct: Double = 0.0,
    val maxRoundsLimit: Int = 0,
    val coolDownLossStreak: Int = 0,
    val coolDownSkipRounds: Int = 2,
    val roundDelaySec: Int = 24,
    val originalTargetUnits: Int = 400,
    val customSequenceStr: String = "1,1,2,4,8,12",

    // Lobi Avcısı & Seri Tetikleyicileri
    val lobbyPreFilterStreak: Int = 5,
    val tableConfirmStreak: Int = 7,
    val waitOneIfMinusOne: Boolean = true,
    val triggerColor: Boolean = true,
    val triggerHighLow: Boolean = true,
    val triggerOver24: Boolean = true,
    val triggerEvenOdd: Boolean = false,
    val over24CounterMode: High24CounterMode = High24CounterMode.DOZEN_1_AND_2,
    val zeroRule: ZeroStreakRule = ZeroStreakRule.BREAKS_STREAK,
    val maxTableMinBet: Double = 1.0,
    val tableCooldownMin: Int = 4,
    val preferFastTables: Boolean = false,
    val singleTableWaitTrigger: Boolean = false,

    // Otomasyon & Güvenlik
    val dryRunMode: Boolean = false,
    val autoSpinEnabled: Boolean = false,
    val tapChipEveryRound: Boolean = true,
    val naturalTapEnabled: Boolean = true,
    val autoRescanOnFail: Boolean = true,
    val keepScreenOn: Boolean = true,
    val vibrateOnAlert: Boolean = true
)

data class BetOrder(
    val betType: BetType,
    val chipTaps: Int
)

data class BetDecision(
    val orders: List<BetOrder>,
    val shouldStop: Boolean = false,
    val skipRound: Boolean = false,
    val reason: String = ""
) {
    fun summaryLabel(): String {
        if (orders.isEmpty()) return reason.ifEmpty { "Bekleniyor" }
        return orders.joinToString(" + ") { "${it.betType.label} x${it.chipTaps}" }
    }
}

data class StreakSignal(
    val category: String,
    val streakLength: Int,
    val counterBets: List<BetType>,
    val description: String
)

data class BacktestReport(
    val roundsPlayed: Int,
    val wins: Int,
    val losses: Int,
    val endBalance: Double,
    val maxDrawdownPct: Double,
    val stopReason: String
)

object RouletteMath {
    val redNumbers = setOf(1, 3, 5, 7, 9, 12, 14, 16, 18, 19, 21, 23, 25, 27, 30, 32, 34, 36)
    val blackNumbers = setOf(2, 4, 6, 8, 10, 11, 13, 15, 17, 20, 22, 24, 26, 28, 29, 31, 33, 35)

    fun isRed(n: Int): Boolean = n in redNumbers
    fun isBlack(n: Int): Boolean = n in blackNumbers
    fun isLow(n: Int): Boolean = n in 1..18
    fun isHigh(n: Int): Boolean = n in 19..36
    fun isOver24(n: Int): Boolean = n in 25..36
    fun isEven(n: Int): Boolean = n in 1..36 && n % 2 == 0
    fun isOdd(n: Int): Boolean = n in 1..36 && n % 2 == 1
}

object StreakAnalyzer {

    private fun countLeadingStreak(
        numbers: List<Int>,
        zeroRule: ZeroStreakRule,
        predicate: (Int) -> Boolean
    ): Int {
        var count = 0
        for (n in numbers) {
            if (n == 0) {
                if (zeroRule == ZeroStreakRule.BREAKS_STREAK) break
                else continue
            }
            if (predicate(n)) {
                count++
            } else {
                break
            }
        }
        return count
    }

    /**
     * Sayı listesi soldan sağa (index 0 = en son gelen sayı) olacak şekilde
     * aktif tetikleyicilere uyan en güçlü seriyi döndürür.
     */
    fun findBestSignal(
        numbers: List<Int>,
        settings: BotSettings,
        minStreak: Int
    ): StreakSignal? {
        if (numbers.isEmpty() || minStreak <= 0) return null
        val signals = mutableListOf<StreakSignal>()

        if (settings.triggerColor) {
            val redLen = countLeadingStreak(numbers, settings.zeroRule) { RouletteMath.isRed(it) }
            if (redLen >= minStreak) {
                signals.add(
                    StreakSignal(
                        category = "RED",
                        streakLength = redLen,
                        counterBets = listOf(BetType.BLACK),
                        description = "${redLen}x Kırmızı -> Siyah"
                    )
                )
            }
            val blackLen = countLeadingStreak(numbers, settings.zeroRule) { RouletteMath.isBlack(it) }
            if (blackLen >= minStreak) {
                signals.add(
                    StreakSignal(
                        category = "BLACK",
                        streakLength = blackLen,
                        counterBets = listOf(BetType.RED),
                        description = "${blackLen}x Siyah -> Kırmızı"
                    )
                )
            }
        }

        if (settings.triggerOver24) {
            val over24Len = countLeadingStreak(numbers, settings.zeroRule) { RouletteMath.isOver24(it) }
            if (over24Len >= minStreak) {
                val targets = if (settings.over24CounterMode == High24CounterMode.DOZEN_1_AND_2) {
                    listOf(BetType.DOZEN, BetType.DOZEN_2)
                } else {
                    listOf(BetType.LOW_1_18)
                }
                val targetName = if (targets.size == 2) "1-24 (1.+2.Düz)" else "1-18"
                signals.add(
                    StreakSignal(
                        category = "OVER24",
                        streakLength = over24Len,
                        counterBets = targets,
                        description = "${over24Len}x 24 Üstü -> $targetName"
                    )
                )
            }
        }

        if (settings.triggerHighLow) {
            val highLen = countLeadingStreak(numbers, settings.zeroRule) { RouletteMath.isHigh(it) }
            if (highLen >= minStreak) {
                signals.add(
                    StreakSignal(
                        category = "HIGH",
                        streakLength = highLen,
                        counterBets = listOf(BetType.LOW_1_18),
                        description = "${highLen}x 19-36 -> 1-18"
                    )
                )
            }
            val lowLen = countLeadingStreak(numbers, settings.zeroRule) { RouletteMath.isLow(it) }
            if (lowLen >= minStreak) {
                signals.add(
                    StreakSignal(
                        category = "LOW",
                        streakLength = lowLen,
                        counterBets = listOf(BetType.HIGH_19_36),
                        description = "${lowLen}x 1-18 -> 19-36"
                    )
                )
            }
        }

        if (settings.triggerEvenOdd) {
            val evenLen = countLeadingStreak(numbers, settings.zeroRule) { RouletteMath.isEven(it) }
            if (evenLen >= minStreak) {
                signals.add(
                    StreakSignal(
                        category = "EVEN",
                        streakLength = evenLen,
                        counterBets = listOf(BetType.ODD_NUM),
                        description = "${evenLen}x Çift -> Tek"
                    )
                )
            }
            val oddLen = countLeadingStreak(numbers, settings.zeroRule) { RouletteMath.isOdd(it) }
            if (oddLen >= minStreak) {
                signals.add(
                    StreakSignal(
                        category = "ODD",
                        streakLength = oddLen,
                        counterBets = listOf(BetType.EVEN_NUM),
                        description = "${oddLen}x Tek -> Çift"
                    )
                )
            }
        }

        return signals.maxByOrNull { it.streakLength }
    }
}

object BotPrefs {
    private const val PREF_NAME = "rulet_bot_v3_prefs"

    fun saveSettings(context: Context, s: BotSettings) {
        context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE).edit().apply {
            putString("profileId", s.profileId)
            putString("botMode", s.botMode.name)
            putString("strategy", s.strategy.name)
            putString("dynamicSide", s.dynamicSide.name)
            putString("baseChipValue", s.baseChipValue.toString())
            putInt("startUnits", s.startUnits)
            putInt("maxUnitsCap", s.maxUnitsCap)
            putInt("maxMartingaleSteps", s.maxMartingaleSteps)
            putString("takeProfitPct", s.takeProfitPct.toString())
            putString("stopLossPct", s.stopLossPct.toString())
            putString("trailingStopActivatePct", s.trailingStopActivatePct.toString())
            putString("trailingStopLockPct", s.trailingStopLockPct.toString())
            putInt("maxRoundsLimit", s.maxRoundsLimit)
            putInt("coolDownLossStreak", s.coolDownLossStreak)
            putInt("coolDownSkipRounds", s.coolDownSkipRounds)
            putInt("roundDelaySec", s.roundDelaySec)
            putInt("originalTargetUnits", s.originalTargetUnits)
            putString("customSequenceStr", s.customSequenceStr)

            putInt("lobbyPreFilterStreak", s.lobbyPreFilterStreak)
            putInt("tableConfirmStreak", s.tableConfirmStreak)
            putBoolean("waitOneIfMinusOne", s.waitOneIfMinusOne)
            putBoolean("triggerColor", s.triggerColor)
            putBoolean("triggerHighLow", s.triggerHighLow)
            putBoolean("triggerOver24", s.triggerOver24)
            putBoolean("triggerEvenOdd", s.triggerEvenOdd)
            putString("over24CounterMode", s.over24CounterMode.name)
            putString("zeroRule", s.zeroRule.name)
            putString("maxTableMinBet", s.maxTableMinBet.toString())
            putInt("tableCooldownMin", s.tableCooldownMin)
            putBoolean("preferFastTables", s.preferFastTables)
            putBoolean("singleTableWaitTrigger", s.singleTableWaitTrigger)

            putBoolean("dryRunMode", s.dryRunMode)
            putBoolean("autoSpinEnabled", s.autoSpinEnabled)
            putBoolean("tapChipEveryRound", s.tapChipEveryRound)
            putBoolean("naturalTapEnabled", s.naturalTapEnabled)
            putBoolean("autoRescanOnFail", s.autoRescanOnFail)
            putBoolean("keepScreenOn", s.keepScreenOn)
            putBoolean("vibrateOnAlert", s.vibrateOnAlert)
            apply()
        }
    }

    fun loadSettings(context: Context): BotSettings {
        val p = context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        val mode = runCatching { BotMode.valueOf(p.getString("botMode", BotMode.SINGLE_TABLE.name)!!) }
            .getOrDefault(BotMode.SINGLE_TABLE)
        val strat = runCatching { StrategyType.valueOf(p.getString("strategy", StrategyType.MARTINGALE.name)!!) }
            .getOrDefault(StrategyType.MARTINGALE)
        val dynSide = runCatching { DynamicSideMode.valueOf(p.getString("dynamicSide", DynamicSideMode.FIXED_RED.name)!!) }
            .getOrDefault(DynamicSideMode.FIXED_RED)
        val over24 = runCatching {
            High24CounterMode.valueOf(p.getString("over24CounterMode", High24CounterMode.DOZEN_1_AND_2.name)!!)
        }.getOrDefault(High24CounterMode.DOZEN_1_AND_2)
        val zeroR = runCatching {
            ZeroStreakRule.valueOf(p.getString("zeroRule", ZeroStreakRule.BREAKS_STREAK.name)!!)
        }.getOrDefault(ZeroStreakRule.BREAKS_STREAK)

        return BotSettings(
            profileId = p.getString("profileId", "default") ?: "default",
            botMode = mode,
            strategy = strat,
            dynamicSide = dynSide,
            baseChipValue = p.getString("baseChipValue", "0.50")?.toDoubleOrNull()?.coerceAtLeast(0.05) ?: 0.50,
            startUnits = p.getInt("startUnits", 1).coerceAtLeast(1),
            maxUnitsCap = p.getInt("maxUnitsCap", 32).coerceAtLeast(1),
            maxMartingaleSteps = p.getInt("maxMartingaleSteps", 5).coerceIn(1, 12),
            takeProfitPct = p.getString("takeProfitPct", "15.0")?.toDoubleOrNull()?.coerceAtLeast(0.0) ?: 15.0,
            stopLossPct = p.getString("stopLossPct", "20.0")?.toDoubleOrNull()?.coerceAtLeast(0.0) ?: 20.0,
            trailingStopActivatePct = p.getString("trailingStopActivatePct", "0.0")?.toDoubleOrNull()?.coerceAtLeast(0.0) ?: 0.0,
            trailingStopLockPct = p.getString("trailingStopLockPct", "0.0")?.toDoubleOrNull()?.coerceAtLeast(0.0) ?: 0.0,
            maxRoundsLimit = p.getInt("maxRoundsLimit", 0).coerceAtLeast(0),
            coolDownLossStreak = p.getInt("coolDownLossStreak", 0).coerceAtLeast(0),
            coolDownSkipRounds = p.getInt("coolDownSkipRounds", 2).coerceIn(1, 10),
            roundDelaySec = p.getInt("roundDelaySec", 24).coerceIn(4, 60),
            originalTargetUnits = p.getInt("originalTargetUnits", 400).coerceAtLeast(10),
            customSequenceStr = p.getString("customSequenceStr", "1,1,2,4,8,12") ?: "1,1,2,4,8,12",

            lobbyPreFilterStreak = p.getInt("lobbyPreFilterStreak", 5).coerceIn(1, 6),
            tableConfirmStreak = p.getInt("tableConfirmStreak", 7).coerceIn(1, 20),
            waitOneIfMinusOne = p.getBoolean("waitOneIfMinusOne", true),
            triggerColor = p.getBoolean("triggerColor", true),
            triggerHighLow = p.getBoolean("triggerHighLow", true),
            triggerOver24 = p.getBoolean("triggerOver24", true),
            triggerEvenOdd = p.getBoolean("triggerEvenOdd", false),
            over24CounterMode = over24,
            zeroRule = zeroR,
            maxTableMinBet = p.getString("maxTableMinBet", "1.0")?.toDoubleOrNull()?.coerceAtLeast(0.1) ?: 1.0,
            tableCooldownMin = p.getInt("tableCooldownMin", 4).coerceIn(0, 60),
            preferFastTables = p.getBoolean("preferFastTables", false),
            singleTableWaitTrigger = p.getBoolean("singleTableWaitTrigger", false),

            dryRunMode = p.getBoolean("dryRunMode", false),
            autoSpinEnabled = p.getBoolean("autoSpinEnabled", false),
            tapChipEveryRound = p.getBoolean("tapChipEveryRound", true),
            naturalTapEnabled = p.getBoolean("naturalTapEnabled", true),
            autoRescanOnFail = p.getBoolean("autoRescanOnFail", true),
            keepScreenOn = p.getBoolean("keepScreenOn", true),
            vibrateOnAlert = p.getBoolean("vibrateOnAlert", true)
        )
    }

    fun savePoint(context: Context, profileId: String, key: String, x: Float, y: Float) {
        context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE).edit()
            .putFloat("pt_${profileId}_${key}_x", x)
            .putFloat("pt_${profileId}_${key}_y", y)
            .putBoolean("pt_${profileId}_${key}_set", true)
            .apply()
    }

    fun hasPoint(context: Context, profileId: String, key: String): Boolean {
        val p = context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        return p.getBoolean("pt_${profileId}_${key}_set", false)
    }

    fun getPoint(context: Context, profileId: String, key: String, defX: Float, defY: Float): PointF {
        val p = context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        val x = p.getFloat("pt_${profileId}_${key}_x", defX)
        val y = p.getFloat("pt_${profileId}_${key}_y", defY)
        return PointF(x, y)
    }

    fun getAllSavedPoints(context: Context, profileId: String): Map<String, PointF> {
        val keys = listOf(
            "BAL_CENTER", "chip05", "SPIN_BTN", "EXIT_BTN",
            "ZERO", "STRAIGHT", "SPLIT", "STREET", "CORNER", "SIX_LINE",
            "RED", "BLACK", "LOW_1_18", "HIGH_19_36", "EVEN_NUM", "ODD_NUM",
            "DOZEN", "DOZEN_2", "DOZEN_3"
        )
        val out = LinkedHashMap<String, PointF>()
        for (k in keys) {
            if (hasPoint(context, profileId, k)) {
                out[k] = getPoint(context, profileId, k, 0f, 0f)
            }
        }
        return out
    }

    fun savePanelPos(context: Context, x: Int, y: Int) {
        context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE).edit()
            .putInt("panel_x", x)
            .putInt("panel_y", y)
            .apply()
    }

    fun getPanelPos(context: Context): Pair<Int, Int> {
        val p = context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        return Pair(p.getInt("panel_x", 24), p.getInt("panel_y", 140))
    }
}

class SessionState {
    var startBalance: Double = 0.0
    var peakBalance: Double = 0.0
    var totalRounds: Int = 0
    var totalWins: Int = 0
    var totalLosses: Int = 0
    var consecutiveLosses: Int = 0
    var coolDownRemaining: Int = 0

    // Strateji adım sayaçları
    var stepIndex: Int = 0
    var paroliStreak: Int = 0
    var dalembertUnits: Int = 1
    var oscarUnits: Int = 1
    var oscarCycleProfit: Int = 0
    val labouchereList: MutableList<Int> = mutableListOf(1, 2, 3)
    var currentSideRed: Boolean = true
    var sniperStep: Int = 0

    fun reset(initialBalance: Double = 0.0) {
        startBalance = initialBalance
        peakBalance = initialBalance
        totalRounds = 0
        totalWins = 0
        totalLosses = 0
        consecutiveLosses = 0
        coolDownRemaining = 0
        stepIndex = 0
        paroliStreak = 0
        dalembertUnits = 1
        oscarUnits = 1
        oscarCycleProfit = 0
        labouchereList.clear()
        labouchereList.addAll(listOf(1, 2, 3))
        currentSideRed = true
        sniperStep = 0
    }
}

object StrategyEngine {

    val liveState = SessionState()

    val startBalance: Double get() = liveState.startBalance
    val totalRounds: Int get() = liveState.totalRounds
    val totalWins: Int get() = liveState.totalWins
    val totalLosses: Int get() = liveState.totalLosses

    private val fibonacciSeq = listOf(1, 1, 2, 3, 5, 8, 13, 21, 34, 55, 89)
    private val seq1326 = listOf(1, 3, 2, 6)
    private val seq1324 = listOf(1, 3, 2, 4)
    private val doubleDozenRecovery = listOf(1, 3, 8, 20, 50)

    fun resetSession(initialBalance: Double = 0.0) {
        liveState.reset(initialBalance)
    }

    fun checkRiskLimits(
        currentBalance: Double,
        settings: BotSettings,
        state: SessionState = liveState
    ): BetDecision? {
        if (currentBalance <= 0.001) {
            return BetDecision(emptyList(), shouldStop = true, reason = "Bakiye tükendi")
        }
        if (state.startBalance <= 0.0) {
            state.startBalance = currentBalance
            state.peakBalance = currentBalance
        }
        if (currentBalance > state.peakBalance) {
            state.peakBalance = currentBalance
        }
        if (settings.maxRoundsLimit > 0 && state.totalRounds >= settings.maxRoundsLimit) {
            return BetDecision(emptyList(), shouldStop = true, reason = "El sınırına ulaşıldı (${settings.maxRoundsLimit})")
        }

        val netPct = ((currentBalance - state.startBalance) / state.startBalance) * 100.0
        if (settings.takeProfitPct > 0.0 && netPct >= settings.takeProfitPct) {
            return BetDecision(
                emptyList(),
                shouldStop = true,
                reason = "Kâr Al hedefine ulaşıldı (+%.1f%%)".format(netPct)
            )
        }
        if (settings.stopLossPct > 0.0 && netPct <= -settings.stopLossPct) {
            return BetDecision(
                emptyList(),
                shouldStop = true,
                reason = "Zarar Durdur tetiklendi (%.1f%%)".format(netPct)
            )
        }
        if (settings.trailingStopActivatePct > 0.0 && settings.trailingStopLockPct > 0.0) {
            val peakPct = ((state.peakBalance - state.startBalance) / state.startBalance) * 100.0
            if (peakPct >= settings.trailingStopActivatePct && netPct <= settings.trailingStopLockPct) {
                return BetDecision(
                    emptyList(),
                    shouldStop = true,
                    reason = "Takip Eden Kâr Kilidi (+%.1f%%)".format(netPct)
                )
            }
        }
        return null
    }

    /**
     * Lobi Avcısı modu için 2x Martingale karşı bahis kararı üretir.
     */
    fun nextSniperMove(
        currentBalance: Double,
        settings: BotSettings,
        signal: StreakSignal,
        state: SessionState = liveState
    ): BetDecision {
        checkRiskLimits(currentBalance, settings, state)?.let { return it }

        val balanceUnits = (currentBalance / settings.baseChipValue).toInt()
        if (balanceUnits <= 0) {
            return BetDecision(emptyList(), shouldStop = true, reason = "Yetersiz bakiye")
        }

        val mult = 1 shl state.sniperStep.coerceIn(0, 10)
        val rawUnits = (settings.startUnits * mult).coerceAtMost(settings.maxUnitsCap)
        val perTargetUnits = (rawUnits).coerceAtMost(max(1, balanceUnits / max(1, signal.counterBets.size)))

        val totalCost = perTargetUnits * signal.counterBets.size
        if (totalCost > balanceUnits) {
            return BetDecision(emptyList(), shouldStop = true, reason = "Bakiye katlama için yetersiz")
        }

        val orders = signal.counterBets.map { BetOrder(it, perTargetUnits) }
        return BetDecision(orders, reason = "${signal.description} (Adım ${state.sniperStep + 1})")
    }

    fun nextMove(
        currentBalance: Double,
        settings: BotSettings,
        lastRolledNumber: Int? = null,
        state: SessionState = liveState
    ): BetDecision {
        checkRiskLimits(currentBalance, settings, state)?.let { return it }

        if (state.coolDownRemaining > 0) {
            state.coolDownRemaining--
            return BetDecision(
                emptyList(),
                shouldStop = false,
                skipRound = true,
                reason = "Kayıp molası (${state.coolDownRemaining + 1} el pas)"
            )
        }

        val balanceUnits = (currentBalance / settings.baseChipValue).toInt()
        if (balanceUnits <= 0) {
            return BetDecision(emptyList(), shouldStop = true, reason = "Yetersiz bakiye")
        }

        val sideBet = resolveDynamicSide(settings.dynamicSide, lastRolledNumber, state)
        val cap = min(balanceUnits, settings.maxUnitsCap).coerceAtLeast(1)

        return when (settings.strategy) {
            StrategyType.MARTINGALE -> {
                val units = (settings.startUnits * (1 shl state.stepIndex.coerceIn(0, 10))).coerceIn(1, cap)
                BetDecision(listOf(BetOrder(sideBet, units)))
            }
            StrategyType.GRAND_MARTINGALE -> {
                var u = settings.startUnits
                repeat(state.stepIndex.coerceIn(0, 10)) { u = u * 2 + settings.startUnits }
                BetDecision(listOf(BetOrder(sideBet, u.coerceIn(1, cap))))
            }
            StrategyType.PAROLI -> {
                val units = (settings.startUnits * (1 shl state.paroliStreak.coerceIn(0, 2))).coerceIn(1, cap)
                BetDecision(listOf(BetOrder(sideBet, units)))
            }
            StrategyType.FIBONACCI -> {
                val fib = fibonacciSeq[state.stepIndex.coerceIn(0, fibonacciSeq.lastIndex)]
                val units = (settings.startUnits * fib).coerceIn(1, cap)
                BetDecision(listOf(BetOrder(sideBet, units)))
            }
            StrategyType.DALEMBERT, StrategyType.REVERSE_DALEMBERT -> {
                val units = (settings.startUnits * state.dalembertUnits.coerceAtLeast(1)).coerceIn(1, cap)
                BetDecision(listOf(BetOrder(sideBet, units)))
            }
            StrategyType.OSCARS_GRIND -> {
                val units = (settings.startUnits * state.oscarUnits.coerceAtLeast(1)).coerceIn(1, cap)
                BetDecision(listOf(BetOrder(sideBet, units)))
            }
            StrategyType.SEQ_1326 -> {
                val mult = seq1326[state.paroliStreak.coerceIn(0, seq1326.lastIndex)]
                val units = (settings.startUnits * mult).coerceIn(1, cap)
                BetDecision(listOf(BetOrder(sideBet, units)))
            }
            StrategyType.SEQ_1324 -> {
                val mult = seq1324[state.paroliStreak.coerceIn(0, seq1324.lastIndex)]
                val units = (settings.startUnits * mult).coerceIn(1, cap)
                BetDecision(listOf(BetOrder(sideBet, units)))
            }
            StrategyType.LABOUCHERE -> {
                if (state.labouchereList.isEmpty()) {
                    state.labouchereList.addAll(listOf(1, 2, 3))
                }
                val raw = if (state.labouchereList.size == 1) {
                    state.labouchereList.first()
                } else {
                    state.labouchereList.first() + state.labouchereList.last()
                }
                val units = (settings.startUnits * raw).coerceIn(1, cap)
                BetDecision(listOf(BetOrder(sideBet, units)))
            }
            StrategyType.DOUBLE_DOZEN -> {
                val mult = doubleDozenRecovery[state.stepIndex.coerceIn(0, doubleDozenRecovery.lastIndex)]
                val eachCap = min(balanceUnits / 2, settings.maxUnitsCap).coerceAtLeast(1)
                val units = (settings.startUnits * mult).coerceIn(1, eachCap)
                if (units * 2 > balanceUnits) {
                    BetDecision(emptyList(), shouldStop = true, reason = "Çift Düzine için bakiye yetersiz")
                } else {
                    BetDecision(listOf(BetOrder(BetType.DOZEN, units), BetOrder(BetType.DOZEN_2, units)))
                }
            }
            StrategyType.JAMES_BOND -> {
                val scale = settings.startUnits.coerceAtLeast(1)
                val need = 20 * scale
                if (balanceUnits < need) {
                    val fallback = min(balanceUnits, cap)
                    BetDecision(listOf(BetOrder(BetType.HIGH_19_36, fallback)))
                } else {
                    BetDecision(
                        listOf(
                            BetOrder(BetType.HIGH_19_36, min(14 * scale, cap)),
                            BetOrder(BetType.SIX_LINE, min(5 * scale, cap)),
                            BetOrder(BetType.ZERO, min(1 * scale, cap))
                        )
                    )
                }
            }
            StrategyType.FLAT_BET -> {
                BetDecision(listOf(BetOrder(sideBet, settings.startUnits.coerceIn(1, cap))))
            }
            StrategyType.ORIGINAL_TARGET -> {
                nextOriginalMove(balanceUnits, settings.originalTargetUnits)
            }
            StrategyType.CUSTOM_SEQUENCE -> {
                val seq = parseCustomSequence(settings.customSequenceStr)
                val mult = seq[state.stepIndex.coerceIn(0, seq.lastIndex)]
                val units = (settings.startUnits * mult).coerceIn(1, cap)
                BetDecision(listOf(BetOrder(sideBet, units)))
            }
        }
    }

    private fun resolveDynamicSide(
        mode: DynamicSideMode,
        lastRolledNumber: Int?,
        state: SessionState
    ): BetType {
        return when (mode) {
            DynamicSideMode.FIXED_RED -> BetType.RED
            DynamicSideMode.FIXED_BLACK -> BetType.BLACK
            DynamicSideMode.ALTERNATE -> {
                val bet = if (state.currentSideRed) BetType.RED else BetType.BLACK
                state.currentSideRed = !state.currentSideRed
                bet
            }
            DynamicSideMode.FOLLOW_LAST -> {
                when {
                    lastRolledNumber == null || lastRolledNumber == 0 ->
                        if (state.currentSideRed) BetType.RED else BetType.BLACK
                    RouletteMath.isRed(lastRolledNumber) -> {
                        state.currentSideRed = true
                        BetType.RED
                    }
                    else -> {
                        state.currentSideRed = false
                        BetType.BLACK
                    }
                }
            }
            DynamicSideMode.SWITCH_ON_LOSS -> {
                if (state.currentSideRed) BetType.RED else BetType.BLACK
            }
        }
    }

    fun recordOutcome(
        won: Boolean,
        netProfitUnits: Int,
        settings: BotSettings,
        state: SessionState = liveState
    ) {
        state.totalRounds++
        if (won) {
            state.totalWins++
            state.consecutiveLosses = 0
        } else {
            state.totalLosses++
            state.consecutiveLosses++
            if (settings.dynamicSide == DynamicSideMode.SWITCH_ON_LOSS) {
                state.currentSideRed = !state.currentSideRed
            }
            if (settings.coolDownLossStreak > 0 && state.consecutiveLosses >= settings.coolDownLossStreak) {
                state.coolDownRemaining = settings.coolDownSkipRounds
                state.consecutiveLosses = 0
            }
        }

        // Lobi Avcısı adım güncellemesi
        if (won) {
            state.sniperStep = 0
        } else {
            state.sniperStep++
        }

        when (settings.strategy) {
            StrategyType.MARTINGALE, StrategyType.GRAND_MARTINGALE, StrategyType.DOUBLE_DOZEN -> {
                if (won) state.stepIndex = 0 else state.stepIndex = (state.stepIndex + 1).coerceAtMost(10)
            }
            StrategyType.PAROLI -> {
                if (won) {
                    state.paroliStreak = if (state.paroliStreak >= 2) 0 else state.paroliStreak + 1
                } else {
                    state.paroliStreak = 0
                }
            }
            StrategyType.FIBONACCI -> {
                if (won) {
                    state.stepIndex = (state.stepIndex - 2).coerceAtLeast(0)
                } else {
                    state.stepIndex = (state.stepIndex + 1).coerceAtMost(fibonacciSeq.lastIndex)
                }
            }
            StrategyType.DALEMBERT -> {
                if (won) {
                    state.dalembertUnits = (state.dalembertUnits - 1).coerceAtLeast(1)
                } else {
                    state.dalembertUnits = (state.dalembertUnits + 1).coerceAtMost(settings.maxUnitsCap)
                }
            }
            StrategyType.REVERSE_DALEMBERT -> {
                if (won) {
                    state.dalembertUnits = (state.dalembertUnits + 1).coerceAtMost(settings.maxUnitsCap)
                } else {
                    state.dalembertUnits = (state.dalembertUnits - 1).coerceAtLeast(1)
                }
            }
            StrategyType.OSCARS_GRIND -> {
                state.oscarCycleProfit += netProfitUnits
                if (state.oscarCycleProfit >= settings.startUnits) {
                    state.oscarCycleProfit = 0
                    state.oscarUnits = 1
                } else if (won) {
                    state.oscarUnits = (state.oscarUnits + 1).coerceAtMost(settings.maxUnitsCap)
                }
            }
            StrategyType.SEQ_1326, StrategyType.SEQ_1324 -> {
                if (won) {
                    state.paroliStreak = if (state.paroliStreak >= 3) 0 else state.paroliStreak + 1
                } else {
                    state.paroliStreak = 0
                }
            }
            StrategyType.LABOUCHERE -> {
                if (state.labouchereList.isEmpty()) state.labouchereList.addAll(listOf(1, 2, 3))
                if (won) {
                    if (state.labouchereList.size <= 2) {
                        state.labouchereList.clear()
                        state.labouchereList.addAll(listOf(1, 2, 3))
                    } else {
                        state.labouchereList.removeAt(0)
                        state.labouchereList.removeAt(state.labouchereList.lastIndex)
                    }
                } else {
                    val lastBet = if (state.labouchereList.size == 1) {
                        state.labouchereList.first()
                    } else {
                        state.labouchereList.first() + state.labouchereList.last()
                    }
                    state.labouchereList.add(lastBet.coerceAtMost(settings.maxUnitsCap))
                    if (state.labouchereList.size > 12) {
                        state.labouchereList.clear()
                        state.labouchereList.addAll(listOf(1, 2, 3))
                    }
                }
            }
            StrategyType.CUSTOM_SEQUENCE -> {
                val seq = parseCustomSequence(settings.customSequenceStr)
                if (won) state.stepIndex = 0 else state.stepIndex = (state.stepIndex + 1).coerceAtMost(seq.lastIndex)
            }
            StrategyType.FLAT_BET, StrategyType.JAMES_BOND, StrategyType.ORIGINAL_TARGET -> Unit
        }
    }

    private fun parseCustomSequence(raw: String): List<Int> {
        val parsed = raw.split(",", " ", ";", "-")
            .mapNotNull { it.trim().toIntOrNull() }
            .filter { it > 0 }
        return if (parsed.isEmpty()) listOf(1, 2, 4, 8) else parsed
    }

    private fun nextOriginalMove(balanceUnits: Int, targetUnits: Int): BetDecision {
        if (balanceUnits <= 0) {
            return BetDecision(emptyList(), shouldStop = true, reason = "Bakiye bitti")
        }
        val gap = targetUnits - balanceUnits
        if (gap <= 0) {
            return BetDecision(emptyList(), shouldStop = true, reason = "Hedefe ulaşıldı")
        }
        if (gap >= 70) {
            val units = min(balanceUnits, max(1, gap / 35))
            return BetDecision(listOf(BetOrder(BetType.STRAIGHT, units)))
        }
        val exactOrder = listOf(
            BetType.STRAIGHT, BetType.SPLIT, BetType.STREET, BetType.CORNER, BetType.SIX_LINE
        )
        for (type in exactOrder) {
            if (gap % type.payout == 0) {
                val units = gap / type.payout
                if (units in 1..balanceUnits) {
                    return BetDecision(listOf(BetOrder(type, units)))
                }
            }
        }
        val fallbackOrder = listOf(
            BetType.SPLIT, BetType.STREET, BetType.CORNER, BetType.SIX_LINE, BetType.DOZEN
        )
        for (type in fallbackOrder) {
            val units = gap / type.payout
            if (units in 1..balanceUnits) {
                return BetDecision(listOf(BetOrder(type, units)))
            }
        }
        val finalUnits = min(gap, balanceUnits)
        return BetDecision(listOf(BetOrder(BetType.RED, finalUnits)))
    }

    fun evaluateDryRun(orders: List<BetOrder>, rolledNumber: Int): Int {
        var netUnits = 0
        for (order in orders) {
            val won = when (order.betType) {
                BetType.ZERO -> rolledNumber == 0
                BetType.STRAIGHT -> rolledNumber == 17
                BetType.SPLIT -> rolledNumber == 14 || rolledNumber == 15
                BetType.STREET -> rolledNumber in 19..21
                BetType.CORNER -> rolledNumber in setOf(25, 26, 28, 29)
                BetType.SIX_LINE -> rolledNumber in 13..18
                BetType.DOZEN -> rolledNumber in 1..12
                BetType.DOZEN_2 -> rolledNumber in 13..24
                BetType.DOZEN_3 -> rolledNumber in 25..36
                BetType.LOW_1_18 -> rolledNumber in 1..18
                BetType.HIGH_19_36 -> rolledNumber in 19..36
                BetType.RED, BetType.EVEN -> RouletteMath.isRed(rolledNumber)
                BetType.BLACK -> RouletteMath.isBlack(rolledNumber)
                BetType.EVEN_NUM -> RouletteMath.isEven(rolledNumber)
                BetType.ODD_NUM -> RouletteMath.isOdd(rolledNumber)
            }
            netUnits += if (won) order.chipTaps * order.betType.payout else -order.chipTaps
        }
        return netUnits
    }

    fun runQuickBacktest(
        settings: BotSettings,
        startBalance: Double = 500.0,
        rounds: Int = 1000
    ): BacktestReport {
        val simState = SessionState().apply { reset(startBalance) }
        var balance = startBalance
        var peak = startBalance
        var maxDdPct = 0.0
        var lastRoll: Int? = null
        var stopReason = "$rounds el tamamlandı"

        for (i in 1..rounds) {
            val decision = nextMove(balance, settings, lastRoll, simState)
            if (decision.shouldStop) {
                stopReason = decision.reason
                break
            }
            if (decision.skipRound) {
                lastRoll = Random.nextInt(0, 37)
                continue
            }
            val rolled = Random.nextInt(0, 37)
            lastRoll = rolled
            val netUnits = evaluateDryRun(decision.orders, rolled)
            balance += netUnits * settings.baseChipValue
            if (balance < 0.0) balance = 0.0
            if (balance > peak) peak = balance
            if (peak > 0.0) {
                val dd = ((peak - balance) / peak) * 100.0
                if (dd > maxDdPct) maxDdPct = dd
            }
            recordOutcome(won = netUnits > 0, netProfitUnits = netUnits, settings = settings, state = simState)
        }

        return BacktestReport(
            roundsPlayed = simState.totalRounds,
            wins = simState.totalWins,
            losses = simState.totalLosses,
            endBalance = balance,
            maxDrawdownPct = maxDdPct,
            stopReason = stopReason
        )
    }
}
