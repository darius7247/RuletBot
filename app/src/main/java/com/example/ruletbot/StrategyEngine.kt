package com.example.ruletbot

import android.content.Context
import android.graphics.PointF
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

enum class BetType(val payout: Int, val label: String) {
    ZERO(35, "Sıfır 0 (35:1)"),
    STRAIGHT(35, "Tek Sayı (35:1)"),
    SPLIT(17, "İkili (17:1)"),
    STREET(11, "Üçlü (11:1)"),
    CORNER(8, "Dörtlü (8:1)"),
    SIX_LINE(5, "Altılı (5:1)"),
    DOZEN(2, "1. Düzine (2:1)"),
    DOZEN_2(2, "2. Düzine (2:1)"),
    DOZEN_3(2, "3. Düzine (2:1)"),
    HIGH_19_36(1, "19-36 (1:1)"),
    EVEN(1, "1:1 Kırmızı/Siyah")
}

data class BetOrder(
    val betType: BetType,
    val chipTaps: Int
)

data class BetDecision(
    val orders: List<BetOrder>,
    val shouldStop: Boolean = false,
    val reason: String = ""
) {
    fun summaryLabel(): String {
        if (orders.isEmpty()) return "-"
        return orders.joinToString(" + ") { "${it.betType.label} x${it.chipTaps}" }
    }
}

enum class StrategyType(val displayName: String, val description: String) {
    ORIGINAL_TARGET(
        "Orijinal Kademeli Hedef",
        "Mevcut orijinal sistemin: hedef birime ulaşmak için farka göre 35:1'den 1:1'e bahis seçer."
    ),
    PAROLI(
        "Paroli (Ters Martingale)",
        "Kayıpta sabit kalır; kazançta 2x katlar (3 galibiyet sonrası başa döner). Düşük risk."
    ),
    DALEMBERT(
        "D'Alembert",
        "Her kayıpta +1 birim artırır, her kazançta -1 birim azaltır. Dengeli kasa yönetimi."
    ),
    OSCARS_GRIND(
        "Oscar's Grind",
        "Her seride net +1 birim kâr hedefler; kayıpta sabit kalır, kazançta +1 artırır."
    ),
    FIBONACCI(
        "Limitli Fibonacci",
        "Kayıpta 1-1-2-3-5-8-13... ilerler, kazançta 2 adım geri döner."
    ),
    MARTINGALE(
        "Klasik Martingale",
        "Kayıpta bahsi 2x katlar, kazançta taban birime döner (Maks. sınır korumalı)."
    ),
    GRAND_MARTINGALE(
        "Grand Martingale",
        "Kayıpta 2x + 1 birim artırır; tek galibiyette ekstra kâr hedefler."
    ),
    LABOUCHERE(
        "Labouchère (İptal Sistemi)",
        "1-2-3-4 dizisinin başı + sonu kadar oynar; kazanınca uçları siler, kaybedince sona ekler."
    ),
    HOLLANDISH(
        "Hollandish (3'lü Blok)",
        "3 ellik bloklar oynar; blok zararda kapanırsa sonraki blokta +2 birim artırır."
    ),
    REVERSE_DALEMBERT(
        "Ters D'Alembert",
        "Kazanç serisinde +1 birim artırır, kayıpta -1 birim azaltır."
    ),
    REVERSE_FIBONACCI(
        "Ters Fibonacci",
        "Kazanç serisinde Fibonacci dizisinde ileri gider, kayıpta 2 adım geri döner."
    ),
    REVERSE_LABOUCHERE(
        "Ters Labouchère",
        "Kazançta diziyi büyütür, kayıpta uçlardan silerek riski sınırlar."
    ),
    SYSTEM_1326(
        "1-3-2-6 Sistemi",
        "4 adımlı pozitif kazanç serisi (1 -> 3 -> 2 -> 6); kayıpta hemen 1 birime döner."
    ),
    DOZEN_PROGRESSION(
        "Düzine İlerleme (2:1)",
        "Tek düzineye 1-1-2-3-4-6-9-14... ilerlemesiyle oynar; kazançta sıfırlanır."
    ),
    DOUBLE_DOZEN(
        "Çift Düzine (24 Sayı)",
        "Aynı elde 1. ve 2. düzineye birden bahis koyar (%64,8 masa kapsamı)."
    ),
    JAMES_BOND(
        "James Bond Sistemi",
        "Tek elde 19-36 (14 br), 13-18 Altılı (5 br) ve 0 (1 br) kombinasyonu yapar."
    ),
    FLAT(
        "Sabit Bahis (Flat)",
        "Seçilen bahis bölgesine katlamadan her el sabit birim oynar."
    )
}

data class BotSettings(
    val strategy: StrategyType = StrategyType.PAROLI,
    val profileId: Int = 0,
    val baseChipValue: Double = 0.5,
    val baseUnits: Int = 1,
    val takeProfitPercent: Double = 15.0,
    val stopLossPercent: Double = 20.0,
    val maxUnitsCap: Int = 32,
    val roundDelaySec: Int = 22,
    val originalTargetUnits: Int = 400,
    val flatBetType: BetType = BetType.EVEN,
    val dryRunMode: Boolean = false,
    val autoSpinEnabled: Boolean = false,
    val naturalTapEnabled: Boolean = true,
    val autoRescanOnFail: Boolean = true
)

object BotPrefs {
    private const val SETTINGS_PREF = "ruletbot_v2_settings"
    private const val COORDS_PREF = "ruletbot_coords"

    val profileNames = listOf(
        "Profil 1 (Evrensel Oto)",
        "Profil 2 (Playtech)",
        "Profil 3 (Evoplay / Demo)",
        "Profil 4 (Canlı / Özel)"
    )

    fun loadSettings(context: Context): BotSettings {
        val p = context.getSharedPreferences(SETTINGS_PREF, Context.MODE_PRIVATE)
        val stratName = p.getString("strategy", StrategyType.PAROLI.name) ?: StrategyType.PAROLI.name
        val flatName = p.getString("flatBetType", BetType.EVEN.name) ?: BetType.EVEN.name
        return BotSettings(
            strategy = runCatching { StrategyType.valueOf(stratName) }.getOrDefault(StrategyType.PAROLI),
            profileId = p.getInt("profileId", 0).coerceIn(0, profileNames.lastIndex),
            baseChipValue = p.getFloat("baseChipValue", 0.5f).toDouble().coerceAtLeast(0.01),
            baseUnits = p.getInt("baseUnits", 1).coerceIn(1, 50),
            takeProfitPercent = p.getFloat("takeProfitPercent", 15f).toDouble().coerceAtLeast(0.0),
            stopLossPercent = p.getFloat("stopLossPercent", 20f).toDouble().coerceAtLeast(0.0),
            maxUnitsCap = p.getInt("maxUnitsCap", 32).coerceIn(1, 500),
            roundDelaySec = p.getInt("roundDelaySec", 22).coerceIn(4, 120),
            originalTargetUnits = p.getInt("originalTargetUnits", 400).coerceAtLeast(10),
            flatBetType = runCatching { BetType.valueOf(flatName) }.getOrDefault(BetType.EVEN),
            dryRunMode = p.getBoolean("dryRunMode", false),
            autoSpinEnabled = p.getBoolean("autoSpinEnabled", false),
            naturalTapEnabled = p.getBoolean("naturalTapEnabled", true),
            autoRescanOnFail = p.getBoolean("autoRescanOnFail", true)
        )
    }

    fun saveSettings(context: Context, s: BotSettings) {
        context.getSharedPreferences(SETTINGS_PREF, Context.MODE_PRIVATE).edit()
            .putString("strategy", s.strategy.name)
            .putInt("profileId", s.profileId)
            .putFloat("baseChipValue", s.baseChipValue.toFloat())
            .putInt("baseUnits", s.baseUnits)
            .putFloat("takeProfitPercent", s.takeProfitPercent.toFloat())
            .putFloat("stopLossPercent", s.stopLossPercent.toFloat())
            .putInt("maxUnitsCap", s.maxUnitsCap)
            .putInt("roundDelaySec", s.roundDelaySec)
            .putInt("originalTargetUnits", s.originalTargetUnits)
            .putString("flatBetType", s.flatBetType.name)
            .putBoolean("dryRunMode", s.dryRunMode)
            .putBoolean("autoSpinEnabled", s.autoSpinEnabled)
            .putBoolean("naturalTapEnabled", s.naturalTapEnabled)
            .putBoolean("autoRescanOnFail", s.autoRescanOnFail)
            .apply()
    }

    private fun keyPrefix(profileId: Int): String = if (profileId == 0) "" else "p${profileId}_"

    fun savePoint(context: Context, profileId: Int, key: String, x: Float, y: Float) {
        val pref = context.getSharedPreferences(COORDS_PREF, Context.MODE_PRIVATE)
        val pfx = keyPrefix(profileId)
        pref.edit()
            .putFloat("${pfx}${key}_x", x)
            .putFloat("${pfx}${key}_y", y)
            .putBoolean("${pfx}${key}_set", true)
            .apply()
    }

    fun hasPoint(context: Context, profileId: Int, key: String): Boolean {
        val pref = context.getSharedPreferences(COORDS_PREF, Context.MODE_PRIVATE)
        val pfx = keyPrefix(profileId)
        return pref.getBoolean("${pfx}${key}_set", false) || pref.contains("${pfx}${key}_x")
    }

    fun getPoint(context: Context, profileId: Int, key: String, defaultX: Float, defaultY: Float): PointF {
        val pref = context.getSharedPreferences(COORDS_PREF, Context.MODE_PRIVATE)
        val pfx = keyPrefix(profileId)
        val x = if (pref.contains("${pfx}${key}_x")) pref.getFloat("${pfx}${key}_x", defaultX)
        else pref.getFloat("${key}_x", defaultX)
        val y = if (pref.contains("${pfx}${key}_y")) pref.getFloat("${pfx}${key}_y", defaultY)
        else pref.getFloat("${key}_y", defaultY)
        return PointF(x, y)
    }

    fun savePanelPos(context: Context, x: Int, y: Int) {
        context.getSharedPreferences(SETTINGS_PREF, Context.MODE_PRIVATE).edit()
            .putInt("panel_x", x)
            .putInt("panel_y", y)
            .apply()
    }

    fun getPanelPos(context: Context): Pair<Int, Int> {
        val p = context.getSharedPreferences(SETTINGS_PREF, Context.MODE_PRIVATE)
        return Pair(p.getInt("panel_x", 20), p.getInt("panel_y", 140))
    }
}

object StrategyEngine {

    private val fibSeq = listOf(1, 1, 2, 3, 5, 8, 13, 21, 34, 55, 89, 144)
    private val seq1326 = listOf(1, 3, 2, 6)
    private val dozenSeq = listOf(1, 1, 2, 3, 4, 6, 9, 14, 21, 31, 47)
    private val redNumbers = setOf(
        1, 3, 5, 7, 9, 12, 14, 16, 18,
        19, 21, 23, 25, 27, 30, 32, 34, 36
    )

    var startBalance: Double = 0.0
        private set
    var totalRounds: Int = 0
        private set
    var totalWins: Int = 0
        private set
    var totalLosses: Int = 0
        private set
    var currentStreak: Int = 0
        private set

    // Strateji durum değişkenleri
    private var stepIndex = 0
    private var currentMultiplier = 1
    private var labList = mutableListOf(1, 2, 3, 4)
    private var hollandishBlockRound = 0
    private var hollandishBlockProfit = 0
    private var hollandishUnits = 1
    private var oscarCycleProfit = 0
    private var oscarUnits = 1
    private var paroliWins = 0
    private var doubleDozenMult = 1

    fun resetSession(initialBalance: Double) {
        startBalance = initialBalance
        totalRounds = 0
        totalWins = 0
        totalLosses = 0
        currentStreak = 0
        resetStrategyState()
    }

    fun resetStrategyState() {
        stepIndex = 0
        currentMultiplier = 1
        labList = mutableListOf(1, 2, 3, 4)
        hollandishBlockRound = 0
        hollandishBlockProfit = 0
        hollandishUnits = 1
        oscarCycleProfit = 0
        oscarUnits = 1
        paroliWins = 0
        doubleDozenMult = 1
    }

    fun recordOutcome(won: Boolean, netProfitUnits: Int, settings: BotSettings) {
        totalRounds++
        if (won) {
            totalWins++
            currentStreak = if (currentStreak >= 0) currentStreak + 1 else 1
        } else {
            totalLosses++
            currentStreak = if (currentStreak <= 0) currentStreak - 1 else -1
        }

        val maxMult = max(1, settings.maxUnitsCap / max(1, settings.baseUnits))

        when (settings.strategy) {
            StrategyType.ORIGINAL_TARGET, StrategyType.FLAT, StrategyType.JAMES_BOND -> Unit

            StrategyType.MARTINGALE -> {
                currentMultiplier = if (won) 1 else (currentMultiplier * 2).coerceAtMost(maxMult)
            }

            StrategyType.GRAND_MARTINGALE -> {
                currentMultiplier = if (won) 1 else (currentMultiplier * 2 + 1).coerceAtMost(maxMult)
            }

            StrategyType.DALEMBERT -> {
                currentMultiplier = if (won) max(1, currentMultiplier - 1)
                else (currentMultiplier + 1).coerceAtMost(maxMult)
            }

            StrategyType.REVERSE_DALEMBERT -> {
                currentMultiplier = if (won) (currentMultiplier + 1).coerceAtMost(maxMult)
                else max(1, currentMultiplier - 1)
            }

            StrategyType.FIBONACCI -> {
                stepIndex = if (won) max(0, stepIndex - 2)
                else min(fibSeq.lastIndex, stepIndex + 1)
            }

            StrategyType.REVERSE_FIBONACCI -> {
                stepIndex = if (won) min(fibSeq.lastIndex, stepIndex + 1)
                else max(0, stepIndex - 2)
            }

            StrategyType.PAROLI -> {
                if (won) {
                    paroliWins++
                    if (paroliWins >= 3) {
                        paroliWins = 0
                        currentMultiplier = 1
                    } else {
                        currentMultiplier = (currentMultiplier * 2).coerceAtMost(maxMult)
                    }
                } else {
                    paroliWins = 0
                    currentMultiplier = 1
                }
            }

            StrategyType.SYSTEM_1326 -> {
                stepIndex = if (won) (stepIndex + 1) % seq1326.size else 0
            }

            StrategyType.OSCARS_GRIND -> {
                oscarCycleProfit += netProfitUnits
                if (oscarCycleProfit >= settings.baseUnits) {
                    oscarCycleProfit = 0
                    oscarUnits = 1
                } else if (won) {
                    val needed = max(1, (settings.baseUnits - oscarCycleProfit) / max(1, settings.baseUnits))
                    oscarUnits = min(min(oscarUnits + 1, needed), maxMult)
                }
            }

            StrategyType.LABOUCHERE -> {
                val lastBet = currentLabBet()
                if (won) {
                    if (labList.size <= 2) {
                        labList = mutableListOf(1, 2, 3, 4)
                    } else {
                        labList.removeAt(0)
                        labList.removeAt(labList.lastIndex)
                    }
                } else {
                    labList.add(lastBet.coerceAtMost(maxMult))
                    if (labList.size > 16) labList = mutableListOf(1, 2, 3, 4)
                }
            }

            StrategyType.REVERSE_LABOUCHERE -> {
                val lastBet = currentLabBet()
                if (won) {
                    labList.add(lastBet.coerceAtMost(maxMult))
                    if (labList.size > 10) labList = mutableListOf(1, 2, 3, 4)
                } else {
                    if (labList.size <= 2) {
                        labList = mutableListOf(1, 2, 3, 4)
                    } else {
                        labList.removeAt(0)
                        labList.removeAt(labList.lastIndex)
                    }
                }
            }

            StrategyType.HOLLANDISH -> {
                hollandishBlockRound++
                hollandishBlockProfit += netProfitUnits
                if (hollandishBlockRound >= 3) {
                    if (hollandishBlockProfit < 0) {
                        hollandishUnits = (hollandishUnits + 2).coerceAtMost(maxMult)
                    } else {
                        hollandishUnits = 1
                    }
                    hollandishBlockRound = 0
                    hollandishBlockProfit = 0
                }
            }

            StrategyType.DOZEN_PROGRESSION -> {
                stepIndex = if (won) 0 else min(dozenSeq.lastIndex, stepIndex + 1)
            }

            StrategyType.DOUBLE_DOZEN -> {
                doubleDozenMult = if (won) 1 else (doubleDozenMult * 3).coerceAtMost(max(1, maxMult / 2))
            }
        }
    }

    private fun currentLabBet(): Int {
        if (labList.isEmpty()) labList = mutableListOf(1, 2, 3, 4)
        return if (labList.size == 1) labList[0] else labList.first() + labList.last()
    }

    fun nextMove(currentBalance: Double, settings: BotSettings): BetDecision {
        if (startBalance <= 0.0 && currentBalance > 0.0) {
            startBalance = currentBalance
        }

        val balanceUnits = (currentBalance / settings.baseChipValue).toInt()
        if (balanceUnits <= 0) {
            return BetDecision(emptyList(), shouldStop = true, reason = "Bakiye tükendi")
        }

        // Kâr Al / Zarar Durdur korumaları
        if (startBalance > 0.0) {
            val changePct = ((currentBalance - startBalance) / startBalance) * 100.0
            if (settings.takeProfitPercent > 0.0 && changePct >= settings.takeProfitPercent) {
                return BetDecision(
                    emptyList(),
                    shouldStop = true,
                    reason = "Kâr Al (+%.1f%%)".format(changePct)
                )
            }
            if (settings.stopLossPercent > 0.0 && changePct <= -settings.stopLossPercent) {
                return BetDecision(
                    emptyList(),
                    shouldStop = true,
                    reason = "Zarar Durdur (%.1f%%)".format(changePct)
                )
            }
        }

        fun clampUnits(rawUnits: Int): Int {
            return rawUnits.coerceIn(1, min(settings.maxUnitsCap, balanceUnits))
        }

        return when (settings.strategy) {
            StrategyType.ORIGINAL_TARGET -> nextOriginalMove(balanceUnits, settings.originalTargetUnits)

            StrategyType.MARTINGALE,
            StrategyType.GRAND_MARTINGALE,
            StrategyType.DALEMBERT,
            StrategyType.REVERSE_DALEMBERT,
            StrategyType.PAROLI -> {
                val units = clampUnits(currentMultiplier * settings.baseUnits)
                BetDecision(listOf(BetOrder(BetType.EVEN, units)))
            }

            StrategyType.FIBONACCI,
            StrategyType.REVERSE_FIBONACCI -> {
                val mult = fibSeq[stepIndex.coerceIn(0, fibSeq.lastIndex)]
                val units = clampUnits(mult * settings.baseUnits)
                BetDecision(listOf(BetOrder(BetType.EVEN, units)))
            }

            StrategyType.SYSTEM_1326 -> {
                val mult = seq1326[stepIndex.coerceIn(0, seq1326.lastIndex)]
                val units = clampUnits(mult * settings.baseUnits)
                BetDecision(listOf(BetOrder(BetType.EVEN, units)))
            }

            StrategyType.OSCARS_GRIND -> {
                val units = clampUnits(oscarUnits * settings.baseUnits)
                BetDecision(listOf(BetOrder(BetType.EVEN, units)))
            }

            StrategyType.LABOUCHERE,
            StrategyType.REVERSE_LABOUCHERE -> {
                val units = clampUnits(currentLabBet() * settings.baseUnits)
                BetDecision(listOf(BetOrder(BetType.EVEN, units)))
            }

            StrategyType.HOLLANDISH -> {
                val units = clampUnits(hollandishUnits * settings.baseUnits)
                BetDecision(listOf(BetOrder(BetType.EVEN, units)))
            }

            StrategyType.DOZEN_PROGRESSION -> {
                val mult = dozenSeq[stepIndex.coerceIn(0, dozenSeq.lastIndex)]
                val units = clampUnits(mult * settings.baseUnits)
                BetDecision(listOf(BetOrder(BetType.DOZEN, units)))
            }

            StrategyType.DOUBLE_DOZEN -> {
                val perDozenMax = max(1, min(settings.maxUnitsCap, balanceUnits) / 2)
                if (balanceUnits < 2) {
                    BetDecision(emptyList(), shouldStop = true, reason = "Çift Düzine için yetersiz bakiye")
                } else {
                    val u = (doubleDozenMult * settings.baseUnits).coerceIn(1, perDozenMax)
                    BetDecision(
                        listOf(
                            BetOrder(BetType.DOZEN, u),
                            BetOrder(BetType.DOZEN_2, u)
                        )
                    )
                }
            }

            StrategyType.JAMES_BOND -> {
                val scale = max(1, min(settings.baseUnits, min(settings.maxUnitsCap, balanceUnits) / 20))
                if (balanceUnits < 20) {
                    BetDecision(emptyList(), shouldStop = true, reason = "James Bond için en az 20 birim gerekir")
                } else {
                    BetDecision(
                        listOf(
                            BetOrder(BetType.HIGH_19_36, 14 * scale),
                            BetOrder(BetType.SIX_LINE, 5 * scale),
                            BetOrder(BetType.ZERO, 1 * scale)
                        )
                    )
                }
            }

            StrategyType.FLAT -> {
                val units = clampUnits(settings.baseUnits)
                BetDecision(listOf(BetOrder(settings.flatBetType, units)))
            }
        }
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
        return BetDecision(listOf(BetOrder(BetType.EVEN, finalUnits)))
    }

    /**
     * Sanal Test (Dry-Run) modunda Avrupa ruleti (0..36) sonucuna göre net kâr/zararı birim cinsinden hesaplar.
     */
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
                BetType.HIGH_19_36 -> rolledNumber in 19..36
                BetType.EVEN -> rolledNumber in redNumbers
            }
            netUnits += if (won) order.chipTaps * order.betType.payout else -order.chipTaps
        }
        return netUnits
    }
}
