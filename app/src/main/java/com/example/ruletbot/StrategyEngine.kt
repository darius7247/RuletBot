package com.example.ruletbot

import android.content.Context
import android.graphics.PointF
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.random.Random

enum class BotMode(val displayName: String) {
    AUTONOMOUS_BRAIN("Akıllı Otonom Mod (Masaya Göre Karar)"),
    LOBBY_SNIPER("Lobi Avcısı (Otomatik Ara & Vur)"),
    HYBRID_FIND_AND_STAY("Hibrit (Lobiden Bul & Otonom Kal)"),
    SINGLE_TABLE("Klasik Tek Masa (Manuel Strateji)")
}

enum class BrainPersonality(val displayName: String) {
    CAUTIOUS("Temkinli (Maks 4 Katlama, Sık Kâr Kilidi)"),
    BALANCED_AGGRESSIVE("Dengeli-Atak (Maks 5 Katlama, Hızlı Kâr)")
}

enum class TableProfile(val id: String, val displayName: String) {
    DEFAULT("default", "Varsayılan Masa"),
    DEMO("demo", "Demo / Simülatör Masa"),
    PRAGMATIC("pragmatic", "Pragmatic Play Live"),
    EVOLUTION("evolution", "Evolution Live")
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
    val profileId: String = TableProfile.DEFAULT.id,
    val botMode: BotMode = BotMode.AUTONOMOUS_BRAIN,
    val brainPersonality: BrainPersonality = BrainPersonality.CAUTIOUS,
    val strategy: StrategyType = StrategyType.MARTINGALE,
    val dynamicSide: DynamicSideMode = DynamicSideMode.FIXED_RED,
    val baseChipValue: Double = 0.50,
    val startUnits: Int = 1,
    val maxUnitsCap: Int = 32,
    val maxMartingaleSteps: Int = 5,
    val shadowLossSteps: Int = 0,
    val takeProfitPct: Double = 15.0,
    val stopLossPct: Double = 20.0,
    val trailingStopActivatePct: Double = 10.0,
    val trailingStopLockPct: Double = 5.0,
    val maxRoundsLimit: Int = 0,
    val coolDownLossStreak: Int = 3,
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
    val autoMultiChip: Boolean = true,
    val protectSavedCoords: Boolean = true,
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
    val isVirtual: Boolean = false,
    val reason: String = ""
) {
    fun summaryLabel(): String {
        if (orders.isEmpty()) return reason.ifEmpty { "Bekleniyor" }
        val base = orders.joinToString(" + ") { "${it.betType.label} x${it.chipTaps}" }
        return if (isVirtual) "[GÖLGE] $base" else base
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

    fun colorChar(n: Int): Char = when {
        n == 0 -> 'G'
        isRed(n) -> 'R'
        else -> 'B'
    }

    fun dozenOf(n: Int): Int = when (n) {
        in 1..12 -> 1
        in 13..24 -> 2
        in 25..36 -> 3
        else -> 0
    }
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
            if (predicate(n)) count++ else break
        }
        return count
    }

    private fun countColorCharStreak(
        colors: List<Char>,
        zeroRule: ZeroStreakRule,
        target: Char
    ): Int {
        var count = 0
        for (c in colors) {
            if (c == 'G') {
                if (zeroRule == ZeroStreakRule.BREAKS_STREAK) break
                else continue
            }
            if (c == target) count++ else break
        }
        return count
    }

    fun findBestSignal(
        numbers: List<Int>,
        settings: BotSettings,
        minStreak: Int,
        fallbackColors: List<Char> = emptyList()
    ): StreakSignal? {
        if (minStreak <= 0) return null
        val signals = mutableListOf<StreakSignal>()

        if (numbers.isNotEmpty()) {
            if (settings.triggerColor) {
                val redLen = countLeadingStreak(numbers, settings.zeroRule) { RouletteMath.isRed(it) }
                if (redLen >= minStreak) {
                    signals.add(StreakSignal("RED", redLen, listOf(BetType.BLACK), "${redLen}x Kırmızı -> Siyah"))
                }
                val blackLen = countLeadingStreak(numbers, settings.zeroRule) { RouletteMath.isBlack(it) }
                if (blackLen >= minStreak) {
                    signals.add(StreakSignal("BLACK", blackLen, listOf(BetType.RED), "${blackLen}x Siyah -> Kırmızı"))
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
                    signals.add(StreakSignal("OVER24", over24Len, targets, "${over24Len}x 24 Üstü -> $targetName"))
                }
            }
            if (settings.triggerHighLow) {
                val highLen = countLeadingStreak(numbers, settings.zeroRule) { RouletteMath.isHigh(it) }
                if (highLen >= minStreak) {
                    signals.add(StreakSignal("HIGH", highLen, listOf(BetType.LOW_1_18), "${highLen}x 19-36 -> 1-18"))
                }
                val lowLen = countLeadingStreak(numbers, settings.zeroRule) { RouletteMath.isLow(it) }
                if (lowLen >= minStreak) {
                    signals.add(StreakSignal("LOW", lowLen, listOf(BetType.HIGH_19_36), "${lowLen}x 1-18 -> 19-36"))
                }
            }
            if (settings.triggerEvenOdd) {
                val evenLen = countLeadingStreak(numbers, settings.zeroRule) { RouletteMath.isEven(it) }
                if (evenLen >= minStreak) {
                    signals.add(StreakSignal("EVEN", evenLen, listOf(BetType.ODD_NUM), "${evenLen}x Çift -> Tek"))
                }
                val oddLen = countLeadingStreak(numbers, settings.zeroRule) { RouletteMath.isOdd(it) }
                if (oddLen >= minStreak) {
                    signals.add(StreakSignal("ODD", oddLen, listOf(BetType.EVEN_NUM), "${oddLen}x Tek -> Çift"))
                }
            }
        }

        // Sayı OCR eksikse piksel rengi yedeğinden renk serisi yakala
        if (signals.isEmpty() && settings.triggerColor && fallbackColors.size >= minStreak) {
            val rLen = countColorCharStreak(fallbackColors, settings.zeroRule, 'R')
            if (rLen >= minStreak) {
                signals.add(StreakSignal("RED_PX", rLen, listOf(BetType.BLACK), "${rLen}x Kırmızı (Px) -> Siyah"))
            }
            val bLen = countColorCharStreak(fallbackColors, settings.zeroRule, 'B')
            if (bLen >= minStreak) {
                signals.add(StreakSignal("BLACK_PX", bLen, listOf(BetType.RED), "${bLen}x Siyah (Px) -> Kırmızı"))
            }
        }

        return signals.maxByOrNull { it.streakLength }
    }

    /**
     * Son N sayıda hiç gelmemiş (uyuyan) düzineyi döndürür.
     */
    fun findSleepingDozen(numbers: List<Int>, minMisses: Int = 8): Pair<BetType, Int>? {
        if (numbers.size < minMisses) return null
        val checks = listOf(1 to BetType.DOZEN, 2 to BetType.DOZEN_2, 3 to BetType.DOZEN_3)
        var best: Pair<BetType, Int>? = null
        for ((dIdx, betType) in checks) {
            var misses = 0
            for (n in numbers) {
                if (RouletteMath.dozenOf(n) == dIdx) break
                misses++
            }
            if (misses >= minMisses && (best == null || misses > best.second)) {
                best = Pair(betType, misses)
            }
        }
        return best
    }

    /**
     * Son 4+ elin Kırmızı-Siyah zikzak (K-S-K-S) gidip gitmediğini kontrol eder.
     */
    fun isZigZagColors(colors: List<Char>): Boolean {
        val clean = colors.filter { it == 'R' || it == 'B' }.take(4)
        if (clean.size < 4) return false
        for (i in 0 until clean.size - 1) {
            if (clean[i] == clean[i + 1]) return false
        }
        return true
    }
}

object BotPrefs {
    private const val PREF_NAME = "rulet_bot_v4_prefs"

    fun saveSettings(context: Context, s: BotSettings) {
        context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE).edit().apply {
            putString("profileId", s.profileId)
            putString("botMode", s.botMode.name)
            putString("brainPersonality", s.brainPersonality.name)
            putString("strategy", s.strategy.name)
            putString("dynamicSide", s.dynamicSide.name)
            putString("baseChipValue", s.baseChipValue.toString())
            putInt("startUnits", s.startUnits)
            putInt("maxUnitsCap", s.maxUnitsCap)
            putInt("maxMartingaleSteps", s.maxMartingaleSteps)
            putInt("shadowLossSteps", s.shadowLossSteps)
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

            putBoolean("autoMultiChip", s.autoMultiChip)
            putBoolean("protectSavedCoords", s.protectSavedCoords)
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
        val mode = runCatching { BotMode.valueOf(p.getString("botMode", BotMode.AUTONOMOUS_BRAIN.name)!!) }
            .getOrDefault(BotMode.AUTONOMOUS_BRAIN)
        val brain = runCatching {
            BrainPersonality.valueOf(p.getString("brainPersonality", BrainPersonality.CAUTIOUS.name)!!)
        }.getOrDefault(BrainPersonality.CAUTIOUS)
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
            profileId = p.getString("profileId", TableProfile.DEFAULT.id) ?: TableProfile.DEFAULT.id,
            botMode = mode,
            brainPersonality = brain,
            strategy = strat,
            dynamicSide = dynSide,
            baseChipValue = p.getString("baseChipValue", "0.50")?.toDoubleOrNull()?.coerceAtLeast(0.05) ?: 0.50,
            startUnits = p.getInt("startUnits", 1).coerceAtLeast(1),
            maxUnitsCap = p.getInt("maxUnitsCap", 32).coerceAtLeast(1),
            maxMartingaleSteps = p.getInt("maxMartingaleSteps", 5).coerceIn(1, 12),
            shadowLossSteps = p.getInt("shadowLossSteps", 0).coerceIn(0, 5),
            takeProfitPct = p.getString("takeProfitPct", "15.0")?.toDoubleOrNull()?.coerceAtLeast(0.0) ?: 15.0,
            stopLossPct = p.getString("stopLossPct", "20.0")?.toDoubleOrNull()?.coerceAtLeast(0.0) ?: 20.0,
            trailingStopActivatePct = p.getString("trailingStopActivatePct", "10.0")?.toDoubleOrNull()?.coerceAtLeast(0.0) ?: 10.0,
            trailingStopLockPct = p.getString("trailingStopLockPct", "5.0")?.toDoubleOrNull()?.coerceAtLeast(0.0) ?: 5.0,
            maxRoundsLimit = p.getInt("maxRoundsLimit", 0).coerceAtLeast(0),
            coolDownLossStreak = p.getInt("coolDownLossStreak", 3).coerceAtLeast(0),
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

            autoMultiChip = p.getBoolean("autoMultiChip", true),
            protectSavedCoords = p.getBoolean("protectSavedCoords", true),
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

    fun saveChipDenom(context: Context, profileId: String, denom: Double, x: Float, y: Float) {
        val tag = chipTag(denom)
        context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE).edit()
            .putFloat("chip_${profileId}_${tag}_x", x)
            .putFloat("chip_${profileId}_${tag}_y", y)
            .putBoolean("chip_${profileId}_${tag}_set", true)
            .apply()
    }

    fun clearChipDenoms(context: Context, profileId: String) {
        val ed = context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE).edit()
        for (d in supportedChipDenoms) {
            val tag = chipTag(d)
            ed.remove("chip_${profileId}_${tag}_set")
        }
        ed.apply()
    }

    val supportedChipDenoms = listOf(0.1, 0.2, 0.25, 0.5, 1.0, 2.0, 2.5, 5.0, 10.0, 25.0, 50.0, 100.0)

    private fun chipTag(denom: Double): String = (denom * 100.0).roundToInt().toString()

    fun getSavedChipDenoms(context: Context, profileId: String): List<Pair<Double, PointF>> {
        val p = context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        val list = mutableListOf<Pair<Double, PointF>>()
        for (d in supportedChipDenoms) {
            val tag = chipTag(d)
            if (p.getBoolean("chip_${profileId}_${tag}_set", false)) {
                val x = p.getFloat("chip_${profileId}_${tag}_x", 0f)
                val y = p.getFloat("chip_${profileId}_${tag}_y", 0f)
                list.add(Pair(d, PointF(x, y)))
            }
        }
        return list.sortedByDescending { it.first }
    }

    fun hasCoreTableCalibration(context: Context, profileId: String): Boolean {
        return hasPoint(context, profileId, "BAL_CENTER") &&
                hasPoint(context, profileId, "chip05") &&
                hasPoint(context, profileId, "RED") &&
                hasPoint(context, profileId, "BLACK")
    }

    /**
     * Sadece 1 ve 36 kutularının merkezinden tüm Avrupa rulet masasını milimetrik hesaplar.
     */
    fun saveTwoPointGrid(
        context: Context,
        profileId: String,
        pt1: PointF,
        pt36: PointF,
        screenWidth: Float
    ) {
        val cellW = (pt36.x - pt1.x) / 2.0f
        val cellH = (pt36.y - pt1.y) / 11.0f
        if (cellW < 18f || cellH < 18f) return

        val ox = pt1.x
        val oy = pt1.y
        val gridLeft = ox - 0.5f * cellW
        val gridRight = ox + 2.5f * cellW

        fun cell(row: Float, col: Float) = PointF(ox + col * cellW, oy + row * cellH)

        // İç bahisler
        savePoint(context, profileId, "ZERO", ox + 1.0f * cellW, oy - 0.92f * cellH)
        savePoint(context, profileId, "STRAIGHT", cell(5f, 1f).x, cell(5f, 1f).y)
        savePoint(context, profileId, "SPLIT", cell(4f, 1.5f).x, cell(4f, 1.5f).y)
        savePoint(context, profileId, "CORNER", cell(9.5f, 0.5f).x, cell(9.5f, 0.5f).y)
        val streetX = if (gridRight < screenWidth * 0.90f) ox + 2.48f * cellW else ox - 0.48f * cellW
        savePoint(context, profileId, "STREET", streetX, oy + 6.0f * cellH)
        savePoint(context, profileId, "SIX_LINE", streetX, oy + 4.5f * cellH)

        // Dış bahisler (dikey mobil masada solda mı sağda mı?)
        val outsideOnLeft = gridLeft > screenWidth * 0.24f
        val dozenColX = if (outsideOnLeft) {
            (gridLeft - 0.48f * cellW).coerceAtLeast(screenWidth * 0.14f)
        } else {
            (gridRight + 0.48f * cellW).coerceAtMost(screenWidth * 0.86f)
        }
        val outerColX = if (outsideOnLeft) {
            (gridLeft - 1.38f * cellW).coerceAtLeast(screenWidth * 0.06f)
        } else {
            (gridRight + 1.38f * cellW).coerceAtMost(screenWidth * 0.94f)
        }

        savePoint(context, profileId, "DOZEN", dozenColX, oy + 1.5f * cellH)
        savePoint(context, profileId, "DOZEN_2", dozenColX, oy + 5.5f * cellH)
        savePoint(context, profileId, "DOZEN_3", dozenColX, oy + 9.5f * cellH)

        savePoint(context, profileId, "LOW_1_18", outerColX, oy + 0.5f * cellH)
        savePoint(context, profileId, "EVEN_NUM", outerColX, oy + 2.5f * cellH)
        savePoint(context, profileId, "RED", outerColX, oy + 4.5f * cellH)
        savePoint(context, profileId, "EVEN", outerColX, oy + 4.5f * cellH)
        savePoint(context, profileId, "BLACK", outerColX, oy + 6.5f * cellH)
        savePoint(context, profileId, "ODD_NUM", outerColX, oy + 8.5f * cellH)
        savePoint(context, profileId, "HIGH_19_36", outerColX, oy + 10.5f * cellH)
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

    // Klasik strateji sayaçları
    var stepIndex: Int = 0
    var paroliStreak: Int = 0
    var dalembertUnits: Int = 1
    var oscarUnits: Int = 1
    var oscarCycleProfit: Int = 0
    val labouchereList: MutableList<Int> = mutableListOf(1, 2, 3)
    var currentSideRed: Boolean = true
    var sniperStep: Int = 0

    // Otonom Beyin & Gölge Martingale sayaçları
    var activeBrainTag: String = "HAZIR"
    var brainMartingaleStep: Int = 0
    var brainLockedTarget: List<BetType> = emptyList()
    var brainDozenAttempts: Int = 0
    var brainParoliStep: Int = 0
    var brainDefensiveMode: Boolean = false
    var shadowLossCount: Int = 0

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

        activeBrainTag = "HAZIR"
        brainMartingaleStep = 0
        brainLockedTarget = emptyList()
        brainDozenAttempts = 0
        brainParoliStep = 0
        brainDefensiveMode = false
        shadowLossCount = 0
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
    private val dozenGentleSeq = listOf(1, 1, 2, 3)

    fun resetSession(initialBalance: Double = 0.0) {
        liveState.reset(initialBalance)
    }

    /**
     * Toplam tutarı mevcut tanınmış fişlere (örn. 10, 5, 1, 0.5) bölerek en az dokunuşla bahis planı üretir.
     */
    fun decomposeAmountToChips(
        totalMoney: Double,
        availableChips: List<Pair<Double, PointF>>,
        fallbackChipPt: PointF,
        baseChipValue: Double
    ): List<Pair<PointF, Int>> {
        if (availableChips.isEmpty()) {
            val taps = max(1, (totalMoney / baseChipValue).roundToInt())
            return listOf(Pair(fallbackChipPt, taps))
        }
        val sorted = availableChips.sortedByDescending { it.first }
        var remaining = totalMoney + 0.0001
        val plan = mutableListOf<Pair<PointF, Int>>()

        for ((denom, pt) in sorted) {
            if (denom <= 0.01) continue
            val count = (remaining / denom).toInt()
            if (count > 0) {
                plan.add(Pair(pt, count))
                remaining -= count * denom
            }
        }
        if (plan.isEmpty()) {
            val smallest = sorted.last()
            plan.add(Pair(smallest.second, 1))
        }
        return plan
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
            return BetDecision(emptyList(), shouldStop = true, reason = "Kâr Al hedefine ulaşıldı (+%.1f%%)".format(netPct))
        }
        if (settings.stopLossPct > 0.0 && netPct <= -settings.stopLossPct) {
            return BetDecision(emptyList(), shouldStop = true, reason = "Zarar Durdur tetiklendi (%.1f%%)".format(netPct))
        }

        // Otonom modda Trailing Stop kapalı bırakılsa bile karakterine göre otomatik kâr kilidi korur
        val effTrailAct = if (settings.trailingStopActivatePct > 0.0) {
            settings.trailingStopActivatePct
        } else if (settings.botMode == BotMode.AUTONOMOUS_BRAIN || settings.botMode == BotMode.HYBRID_FIND_AND_STAY) {
            if (settings.brainPersonality == BrainPersonality.CAUTIOUS) 10.0 else 15.0
        } else 0.0

        val effTrailLock = if (settings.trailingStopLockPct > 0.0) {
            settings.trailingStopLockPct
        } else effTrailAct * 0.5

        if (effTrailAct > 0.0 && effTrailLock > 0.0) {
            val peakPct = ((state.peakBalance - state.startBalance) / state.startBalance) * 100.0
            if (peakPct >= effTrailAct && netPct <= effTrailLock) {
                return BetDecision(emptyList(), shouldStop = true, reason = "Otomatik Kâr Kilidi (+%.1f%%)".format(netPct))
            }
        }
        return null
    }

    /**
     * v4.0 OTONOM BEYİN: Masa gidişatına (seri, uyuyan düzine, zikzak, kasa baskısı) göre
     * hangi bölgeye ve hangi vitesle oynayacağını kendi belirler.
     */
    fun nextAutonomousMove(
        currentBalance: Double,
        settings: BotSettings,
        historyNumbers: List<Int>,
        historyColors: List<Char>,
        state: SessionState = liveState
    ): BetDecision {
        checkRiskLimits(currentBalance, settings, state)?.let { return it }

        if (state.coolDownRemaining > 0) {
            state.coolDownRemaining--
            state.activeBrainTag = "SOĞUMA"
            return BetDecision(
                emptyList(),
                skipRound = true,
                reason = "Otonom Soğuma (${state.coolDownRemaining + 1} el izle)"
            )
        }

        val balanceUnits = (currentBalance / settings.baseChipValue).toInt()
        if (balanceUnits <= 0) {
            return BetDecision(emptyList(), shouldStop = true, reason = "Yetersiz bakiye")
        }

        val isCautious = settings.brainPersonality == BrainPersonality.CAUTIOUS
        val maxBrainSteps = if (isCautious) min(4, settings.maxMartingaleSteps) else min(5, settings.maxMartingaleSteps)
        val streakMin = if (isCautious) 5 else 4
        val cap = min(balanceUnits, settings.maxUnitsCap).coerceAtLeast(1)

        // Kasa baskı altındaysa (zirveden %8 düşüş veya 3 kayıp) Defansif Vites aç
        val ddFromStart = if (state.startBalance > 0.0) ((state.startBalance - currentBalance) / state.startBalance) * 100.0 else 0.0
        state.brainDefensiveMode = ddFromStart >= (if (isCautious) 7.0 else 10.0) || state.consecutiveLosses >= 3

        val effectiveColors = if (historyNumbers.isNotEmpty()) {
            historyNumbers.map { RouletteMath.colorChar(it) }
        } else {
            historyColors
        }

        // 1) Devam eden bir Ters-Trend katlaması varsa (limit dolmadıysa) devam et
        if (state.brainMartingaleStep in 1 until maxBrainSteps && state.brainLockedTarget.isNotEmpty()) {
            val mult = 1 shl state.brainMartingaleStep.coerceIn(0, 8)
            val perTarget = (settings.startUnits * mult).coerceIn(1, max(1, cap / state.brainLockedTarget.size))
            val orders = state.brainLockedTarget.map { BetOrder(it, perTarget) }
            state.activeBrainTag = "TERS-TREND #${state.brainMartingaleStep + 1}"
            return applyShadowWrapper(orders, "Beyin: Ters Trend Adım ${state.brainMartingaleStep + 1}", settings, state)
        } else if (state.brainMartingaleStep >= maxBrainSteps) {
            // Maksimum adıma ulaştıysa inat etme, sıfırla ve 1 el izle
            state.brainMartingaleStep = 0
            state.brainLockedTarget = emptyList()
            state.activeBrainTag = "LİMİT-MOLA"
            return BetDecision(emptyList(), skipRound = true, reason = "Beyin: Katlama sınırı doldu, yeni fırsat bekleniyor")
        }

        // 2) Defansif Vites aktifse küçük birimle sakin D'Alembert uygula
        if (state.brainDefensiveMode) {
            val side = if (effectiveColors.firstOrNull() == 'R') BetType.BLACK else BetType.RED
            val units = (settings.startUnits * state.dalembertUnits.coerceIn(1, 3)).coerceIn(1, cap)
            state.activeBrainTag = "DEFANSİF"
            return applyShadowWrapper(
                listOf(BetOrder(side, units)),
                "Beyin [Defansif]: ${side.label} x$units",
                settings,
                state
            )
        }

        // 3) Uzun Seri yakalandıysa -> Ters Trend (Sniper) girişi
        val signal = StreakAnalyzer.findBestSignal(historyNumbers, settings, streakMin, effectiveColors)
        if (signal != null) {
            state.brainLockedTarget = signal.counterBets
            state.brainMartingaleStep = 0
            val perTarget = settings.startUnits.coerceIn(1, max(1, cap / signal.counterBets.size))
            val orders = signal.counterBets.map { BetOrder(it, perTarget) }
            state.activeBrainTag = "SNIPER"
            return applyShadowWrapper(orders, "Beyin [Seri]: ${signal.description}", settings, state)
        }

        // 4) Uyuyan Düzine (8+ eldir çıkmayan) -> Kademeli düzine girişi
        val sleepingDozen = StreakAnalyzer.findSleepingDozen(historyNumbers, minMisses = if (isCautious) 9 else 8)
        if (sleepingDozen != null && state.brainDozenAttempts < dozenGentleSeq.size) {
            val mult = dozenGentleSeq[state.brainDozenAttempts.coerceIn(0, dozenGentleSeq.lastIndex)]
            val units = (settings.startUnits * mult).coerceIn(1, cap)
            state.brainLockedTarget = listOf(sleepingDozen.first)
            state.activeBrainTag = "UYUYAN-DÜZ"
            return applyShadowWrapper(
                listOf(BetOrder(sleepingDozen.first, units)),
                "Beyin [Uyuyan]: ${sleepingDozen.first.label} (${sleepingDozen.second} el yok)",
                settings,
                state
            )
        } else {
            state.brainDozenAttempts = 0
        }

        // 5) Zikzak Piyasa (K-S-K-S) -> Paroli ritim takibi (kazançta 2x, kayıpta sabit)
        if (StreakAnalyzer.isZigZagColors(effectiveColors)) {
            val nextSide = if (effectiveColors.first() == 'R') BetType.BLACK else BetType.RED
            val mult = 1 shl state.brainParoliStep.coerceIn(0, 2)
            val units = (settings.startUnits * mult).coerceIn(1, cap)
            state.brainLockedTarget = listOf(nextSide)
            state.activeBrainTag = "ZİKZAK-PAROLİ"
            return applyShadowWrapper(
                listOf(BetOrder(nextSide, units)),
                "Beyin [Zikzak]: ${nextSide.label} x$units (Paroli ${state.brainParoliStep + 1})",
                settings,
                state
            )
        }

        // 6) Nötr Masa -> Temkinli karakterde şerit varsa sakin D'Alembert, agresifse akıcı D'Alembert
        val side = if (state.currentSideRed) BetType.RED else BetType.BLACK
        state.currentSideRed = !state.currentSideRed
        val units = (settings.startUnits * state.dalembertUnits.coerceIn(1, if (isCautious) 4 else 6)).coerceIn(1, cap)
        state.brainLockedTarget = listOf(side)
        state.activeBrainTag = "DENGELİ"
        return applyShadowWrapper(
            listOf(BetOrder(side, units)),
            "Beyin [Dengeli]: ${side.label} x$units",
            settings,
            state
        )
    }

    private fun applyShadowWrapper(
        orders: List<BetOrder>,
        reason: String,
        settings: BotSettings,
        state: SessionState
    ): BetDecision {
        val isVirtual = settings.shadowLossSteps > 0 && state.shadowLossCount < settings.shadowLossSteps
        val tag = if (isVirtual) {
            "Gölge (${state.shadowLossCount}/${settings.shadowLossSteps}) | $reason"
        } else {
            reason
        }
        return BetDecision(orders = orders, isVirtual = isVirtual, reason = tag)
    }

    fun recordShadowOutcome(won: Boolean, state: SessionState = liveState) {
        if (won) {
            state.shadowLossCount = 0
        } else {
            state.shadowLossCount++
        }
    }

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
        val perTargetUnits = rawUnits.coerceAtMost(max(1, balanceUnits / max(1, signal.counterBets.size)))

        if (perTargetUnits * signal.counterBets.size > balanceUnits) {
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
            return BetDecision(emptyList(), skipRound = true, reason = "Kayıp molası (${state.coolDownRemaining + 1} el pas)")
        }

        val balanceUnits = (currentBalance / settings.baseChipValue).toInt()
        if (balanceUnits <= 0) {
            return BetDecision(emptyList(), shouldStop = true, reason = "Yetersiz bakiye")
        }

        val sideBet = resolveDynamicSide(settings.dynamicSide, lastRolledNumber, state)
        val cap = min(balanceUnits, settings.maxUnitsCap).coerceAtLeast(1)

        val rawDecision = when (settings.strategy) {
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
                BetDecision(listOf(BetOrder(sideBet, (settings.startUnits * fib).coerceIn(1, cap))))
            }
            StrategyType.DALEMBERT, StrategyType.REVERSE_DALEMBERT -> {
                BetDecision(listOf(BetOrder(sideBet, (settings.startUnits * state.dalembertUnits.coerceAtLeast(1)).coerceIn(1, cap))))
            }
            StrategyType.OSCARS_GRIND -> {
                BetDecision(listOf(BetOrder(sideBet, (settings.startUnits * state.oscarUnits.coerceAtLeast(1)).coerceIn(1, cap))))
            }
            StrategyType.SEQ_1326 -> {
                val mult = seq1326[state.paroliStreak.coerceIn(0, seq1326.lastIndex)]
                BetDecision(listOf(BetOrder(sideBet, (settings.startUnits * mult).coerceIn(1, cap))))
            }
            StrategyType.SEQ_1324 -> {
                val mult = seq1324[state.paroliStreak.coerceIn(0, seq1324.lastIndex)]
                BetDecision(listOf(BetOrder(sideBet, (settings.startUnits * mult).coerceIn(1, cap))))
            }
            StrategyType.LABOUCHERE -> {
                if (state.labouchereList.isEmpty()) state.labouchereList.addAll(listOf(1, 2, 3))
                val raw = if (state.labouchereList.size == 1) state.labouchereList.first()
                else state.labouchereList.first() + state.labouchereList.last()
                BetDecision(listOf(BetOrder(sideBet, (settings.startUnits * raw).coerceIn(1, cap))))
            }
            StrategyType.DOUBLE_DOZEN -> {
                val mult = doubleDozenRecovery[state.stepIndex.coerceIn(0, doubleDozenRecovery.lastIndex)]
                val eachCap = min(balanceUnits / 2, settings.maxUnitsCap).coerceAtLeast(1)
                val units = (settings.startUnits * mult).coerceIn(1, eachCap)
                if (units * 2 > balanceUnits) BetDecision(emptyList(), shouldStop = true, reason = "Çift Düzine için bakiye yetersiz")
                else BetDecision(listOf(BetOrder(BetType.DOZEN, units), BetOrder(BetType.DOZEN_2, units)))
            }
            StrategyType.JAMES_BOND -> {
                val scale = settings.startUnits.coerceAtLeast(1)
                if (balanceUnits < 20 * scale) BetDecision(listOf(BetOrder(BetType.HIGH_19_36, min(balanceUnits, cap))))
                else BetDecision(
                    listOf(
                        BetOrder(BetType.HIGH_19_36, min(14 * scale, cap)),
                        BetOrder(BetType.SIX_LINE, min(5 * scale, cap)),
                        BetOrder(BetType.ZERO, min(1 * scale, cap))
                    )
                )
            }
            StrategyType.FLAT_BET -> BetDecision(listOf(BetOrder(sideBet, settings.startUnits.coerceIn(1, cap))))
            StrategyType.ORIGINAL_TARGET -> nextOriginalMove(balanceUnits, settings.originalTargetUnits)
            StrategyType.CUSTOM_SEQUENCE -> {
                val seq = parseCustomSequence(settings.customSequenceStr)
                val mult = seq[state.stepIndex.coerceIn(0, seq.lastIndex)]
                BetDecision(listOf(BetOrder(sideBet, (settings.startUnits * mult).coerceIn(1, cap))))
            }
        }

        if (rawDecision.shouldStop || rawDecision.skipRound) return rawDecision
        return applyShadowWrapper(rawDecision.orders, settings.strategy.displayName, settings, state)
    }

    private fun resolveDynamicSide(mode: DynamicSideMode, lastRolled: Int?, state: SessionState): BetType {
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
                    lastRolled == null || lastRolled == 0 -> if (state.currentSideRed) BetType.RED else BetType.BLACK
                    RouletteMath.isRed(lastRolled) -> { state.currentSideRed = true; BetType.RED }
                    else -> { state.currentSideRed = false; BetType.BLACK }
                }
            }
            DynamicSideMode.SWITCH_ON_LOSS -> if (state.currentSideRed) BetType.RED else BetType.BLACK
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
            state.shadowLossCount = 0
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

        // Lobi Avcısı & Otonom Beyin adım güncellemeleri
        if (won) {
            state.sniperStep = 0
            state.brainMartingaleStep = 0
            state.brainLockedTarget = emptyList()
            state.brainDozenAttempts = 0
            state.brainParoliStep = if (state.brainParoliStep >= 2) 0 else state.brainParoliStep + 1
        } else {
            state.sniperStep++
            state.brainParoliStep = 0
            when {
                state.activeBrainTag.startsWith("SNIPER") || state.activeBrainTag.startsWith("TERS-TREND") ->
                    state.brainMartingaleStep++
                state.activeBrainTag == "UYUYAN-DÜZ" ->
                    state.brainDozenAttempts++
            }
        }

        // D'Alembert hem Otonom Beyin hem klasik modda güncel kalır
        if (won) {
            state.dalembertUnits = (state.dalembertUnits - 1).coerceAtLeast(1)
        } else {
            state.dalembertUnits = (state.dalembertUnits + 1).coerceAtMost(settings.maxUnitsCap)
        }

        when (settings.strategy) {
            StrategyType.MARTINGALE, StrategyType.GRAND_MARTINGALE, StrategyType.DOUBLE_DOZEN -> {
                if (won) state.stepIndex = 0 else state.stepIndex = (state.stepIndex + 1).coerceAtMost(10)
            }
            StrategyType.PAROLI -> {
                state.paroliStreak = if (won) (if (state.paroliStreak >= 2) 0 else state.paroliStreak + 1) else 0
            }
            StrategyType.FIBONACCI -> {
                state.stepIndex = if (won) (state.stepIndex - 2).coerceAtLeast(0) else (state.stepIndex + 1).coerceAtMost(fibonacciSeq.lastIndex)
            }
            StrategyType.REVERSE_DALEMBERT -> {
                state.dalembertUnits = if (won) (state.dalembertUnits + 2).coerceAtMost(settings.maxUnitsCap) else (state.dalembertUnits - 2).coerceAtLeast(1)
            }
            StrategyType.OSCARS_GRIND -> {
                state.oscarCycleProfit += netProfitUnits
                if (state.oscarCycleProfit >= settings.startUnits) {
                    state.oscarCycleProfit = 0; state.oscarUnits = 1
                } else if (won) {
                    state.oscarUnits = (state.oscarUnits + 1).coerceAtMost(settings.maxUnitsCap)
                }
            }
            StrategyType.SEQ_1326, StrategyType.SEQ_1324 -> {
                state.paroliStreak = if (won) (if (state.paroliStreak >= 3) 0 else state.paroliStreak + 1) else 0
            }
            StrategyType.LABOUCHERE -> {
                if (state.labouchereList.isEmpty()) state.labouchereList.addAll(listOf(1, 2, 3))
                if (won) {
                    if (state.labouchereList.size <= 2) {
                        state.labouchereList.clear(); state.labouchereList.addAll(listOf(1, 2, 3))
                    } else {
                        state.labouchereList.removeAt(0)
                        state.labouchereList.removeAt(state.labouchereList.lastIndex)
                    }
                } else {
                    val lastBet = if (state.labouchereList.size == 1) state.labouchereList.first()
                    else state.labouchereList.first() + state.labouchereList.last()
                    state.labouchereList.add(lastBet.coerceAtMost(settings.maxUnitsCap))
                    if (state.labouchereList.size > 12) {
                        state.labouchereList.clear(); state.labouchereList.addAll(listOf(1, 2, 3))
                    }
                }
            }
            StrategyType.CUSTOM_SEQUENCE -> {
                val seq = parseCustomSequence(settings.customSequenceStr)
                if (won) state.stepIndex = 0 else state.stepIndex = (state.stepIndex + 1).coerceAtMost(seq.lastIndex)
            }
            StrategyType.DALEMBERT, StrategyType.FLAT_BET, StrategyType.JAMES_BOND, StrategyType.ORIGINAL_TARGET -> Unit
        }
    }

    private fun parseCustomSequence(raw: String): List<Int> {
        val parsed = raw.split(",", " ", ";", "-").mapNotNull { it.trim().toIntOrNull() }.filter { it > 0 }
        return if (parsed.isEmpty()) listOf(1, 2, 4, 8) else parsed
    }

    private fun nextOriginalMove(balanceUnits: Int, targetUnits: Int): BetDecision {
        if (balanceUnits <= 0) return BetDecision(emptyList(), shouldStop = true, reason = "Bakiye bitti")
        val gap = targetUnits - balanceUnits
        if (gap <= 0) return BetDecision(emptyList(), shouldStop = true, reason = "Hedefe ulaşıldı")
        if (gap >= 70) return BetDecision(listOf(BetOrder(BetType.STRAIGHT, min(balanceUnits, max(1, gap / 35)))))

        for (type in listOf(BetType.STRAIGHT, BetType.SPLIT, BetType.STREET, BetType.CORNER, BetType.SIX_LINE)) {
            if (gap % type.payout == 0) {
                val units = gap / type.payout
                if (units in 1..balanceUnits) return BetDecision(listOf(BetOrder(type, units)))
            }
        }
        for (type in listOf(BetType.SPLIT, BetType.STREET, BetType.CORNER, BetType.SIX_LINE, BetType.DOZEN)) {
            val units = gap / type.payout
            if (units in 1..balanceUnits) return BetDecision(listOf(BetOrder(type, units)))
        }
        return BetDecision(listOf(BetOrder(BetType.RED, min(gap, balanceUnits))))
    }

    fun evaluateDryRun(orders: List<BetOrder>, rolledNumber: Int): Int {
        var netUnits = 0
        for (order in orders) {
            val won = when (order.betType) {
                BetType.ZERO -> rolledNumber == 0
                BetType.STRAIGHT -> rolledNumber == 17
                BetType.SPLIT -> rolledNumber == 14 || rolledNumber == 15
                BetType.STREET -> rolledNumber in 19..21
                BetType.CORNER -> rolledNumber in setOf(28, 29, 31, 32)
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
        val history = ArrayDeque<Int>()
        repeat(12) { history.addFirst(Random.nextInt(0, 37)) }

        var balance = startBalance
        var peak = startBalance
        var maxDdPct = 0.0
        var stopReason = "$rounds el tamamlandı"

        for (i in 1..rounds) {
            val nums = history.toList()
            val decision = if (settings.botMode == BotMode.AUTONOMOUS_BRAIN || settings.botMode == BotMode.HYBRID_FIND_AND_STAY) {
                nextAutonomousMove(balance, settings, nums, nums.map { RouletteMath.colorChar(it) }, simState)
            } else {
                nextMove(balance, settings, nums.firstOrNull(), simState)
            }

            if (decision.shouldStop) {
                stopReason = decision.reason
                break
            }
            val rolled = Random.nextInt(0, 37)
            history.addFirst(rolled)
            if (history.size > 20) history.removeLast()

            if (decision.skipRound) continue

            val netUnits = evaluateDryRun(decision.orders, rolled)
            if (decision.isVirtual) {
                recordShadowOutcome(won = netUnits > 0, state = simState)
                continue
            }

            balance = (balance + netUnits * settings.baseChipValue).coerceAtLeast(0.0)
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
