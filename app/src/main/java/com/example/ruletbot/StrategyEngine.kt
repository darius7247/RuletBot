package com.example.ruletbot

enum class BetType(val payout: Int, val label: String) {
    STRAIGHT(35, "Tek Sayı (35:1)"),
    SPLIT(17, "İkili (17:1)"),
    STREET(11, "Üçlü (11:1)"),
    CORNER(8, "Dörtlü (8:1)"),
    SIX_LINE(5, "Altılı (5:1)"),
    DOZEN(2, "Düzine (2:1)"),
    EVEN(1, "1:1 Dış Bahis")
}

data class BetDecision(
    val betType: BetType,
    val chipTaps: Int,
    val shouldStop: Boolean = false,
    val reason: String = ""
)

object StrategyEngine {

    fun nextMove(balanceUnits: Int, targetUnits: Int): BetDecision {
        if (balanceUnits <= 0) {
            return BetDecision(BetType.EVEN, 0, true, "Bakiye bitti")
        }
        val gap = targetUnits - balanceUnits
        if (gap <= 0) {
            return BetDecision(BetType.EVEN, 0, true, "Hedefe ulaşıldı")
        }

        if (gap >= 70) {
            val units = minOf(balanceUnits, maxOf(1, gap / 35))
            return BetDecision(BetType.STRAIGHT, units)
        }

        val exactOrder = listOf(
            BetType.STRAIGHT, BetType.SPLIT, BetType.STREET, BetType.CORNER, BetType.SIX_LINE
        )
        for (type in exactOrder) {
            if (gap % type.payout == 0) {
                val units = gap / type.payout
                if (units in 1..balanceUnits) {
                    return BetDecision(type, units)
                }
            }
        }

        val fallbackOrder = listOf(
            BetType.SPLIT, BetType.STREET, BetType.CORNER, BetType.SIX_LINE, BetType.DOZEN
        )
        for (type in fallbackOrder) {
            val units = gap / type.payout
            if (units in 1..balanceUnits) {
                return BetDecision(type, units)
            }
        }

        val finalUnits = minOf(gap, balanceUnits)
        return BetDecision(BetType.EVEN, finalUnits)
    }
}
