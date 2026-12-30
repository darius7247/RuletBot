package com.example.ruletbot

import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.text.InputType
import android.view.View
import android.view.ViewGroup
import android.widget.*
import androidx.appcompat.app.AppCompatActivity
import java.util.Locale

class MainActivity : AppCompatActivity() {

    private lateinit var modeSpinner: Spinner
    private lateinit var strategySpinner: Spinner
    private lateinit var dynamicSideSpinner: Spinner
    private lateinit var over24Spinner: Spinner
    private lateinit var zeroRuleSpinner: Spinner

    private lateinit var chipInput: EditText
    private lateinit var startUnitsInput: EditText
    private lateinit var maxUnitsInput: EditText
    private lateinit var maxMartingaleInput: EditText
    private lateinit var takeProfitInput: EditText
    private lateinit var stopLossInput: EditText
    private lateinit var trailingActInput: EditText
    private lateinit var trailingLockInput: EditText
    private lateinit var maxRoundsInput: EditText
    private lateinit var coolDownLossInput: EditText
    private lateinit var coolDownSkipInput: EditText
    private lateinit var roundDelayInput: EditText
    private lateinit var originalTargetInput: EditText
    private lateinit var customSeqInput: EditText

    private lateinit var lobbyPreStreakInput: EditText
    private lateinit var tableConfirmStreakInput: EditText
    private lateinit var maxTableMinBetInput: EditText
    private lateinit var tableCooldownMinInput: EditText

    private lateinit var swWaitMinusOne: Switch
    private lateinit var swTriggerColor: Switch
    private lateinit var swTriggerHighLow: Switch
    private lateinit var swTriggerOver24: Switch
    private lateinit var swTriggerEvenOdd: Switch
    private lateinit var swPreferFast: Switch
    private lateinit var swSingleTableWait: Switch

    private lateinit var swDryRun: Switch
    private lateinit var swAutoSpin: Switch
    private lateinit var swTapChipEveryRound: Switch
    private lateinit var swNaturalTap: Switch
    private lateinit var swAutoRescan: Switch
    private lateinit var swKeepScreenOn: Switch
    private lateinit var swVibrate: Switch

    private lateinit var backtestResultText: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val s = BotPrefs.loadSettings(this)

        val scroll = ScrollView(this).apply {
            setBackgroundColor(Color.parseColor("#0F172A"))
        }
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(36, 44, 36, 72)
        }

        // Başlık
        root.addView(TextView(this).apply {
            text = "RuletBot v3.0 — Kontrol Merkezi"
            setTextColor(Color.parseColor("#38BDF8"))
            textSize = 21f
            setTypeface(null, Typeface.BOLD)
            setPadding(0, 0, 0, 8)
        })
        root.addView(TextView(this).apply {
            text = "Tek Masa (15 Strateji) + Tam Otomatik Lobi Avcısı + Hibrit Mod"
            setTextColor(Color.parseColor("#94A3B8"))
            textSize = 12f
            setPadding(0, 0, 0, 24)
        })

        // 1. İzinler & Hızlı Test
        root.addView(sectionHeader("1. Kurulum İzinleri"))
        root.addView(actionButton("1. Üstte Gösterme İznini Aç", "#1E293B") {
            if (!Settings.canDrawOverlays(this)) {
                val intent = Intent(
                    Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    Uri.parse("package:$packageName")
                )
                startActivity(intent)
            } else {
                Toast.makeText(this, "Üstte gösterme izni zaten açık.", Toast.LENGTH_SHORT).show()
            }
        })
        root.addView(actionButton("2. Erişilebilirlik Servisini Aç (RuletBot)", "#1E293B") {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        })

        // 2. Çalışma Modu & Strateji
        root.addView(sectionHeader("2. Çalışma Modu ve Strateji"))
        modeSpinner = addLabeledSpinner(root, "Çalışma Modu", BotMode.values().map { it.displayName }, s.botMode.ordinal)
        strategySpinner = addLabeledSpinner(root, "Tek Masa / Hibrit Stratejisi", StrategyType.values().map { it.displayName }, s.strategy.ordinal)
        dynamicSideSpinner = addLabeledSpinner(root, "1:1 Renk Seçimi (Tek Masa)", DynamicSideMode.values().map { it.displayName }, s.dynamicSide.ordinal)
        customSeqInput = addLabeledInput(root, "Özel Dizi (Custom Strateji — virgülle ayır)", s.customSequenceStr, isText = true)

        // 3. Lobi Avcısı & Seri Tetikleyicileri
        root.addView(sectionHeader("3. Lobi Avcısı ve Seri Eşikleri"))
        lobbyPreStreakInput = addLabeledInput(root, "Lobi Ön Eleme Eşiği (Karttaki 6 sayıdan kaç seri? 1-6)", s.lobbyPreFilterStreak.toString(), isDecimal = false)
        tableConfirmStreakInput = addLabeledInput(root, "Masa İçi Kesin Giriş Eşiği (İçeri girince kaç seri?)", s.tableConfirmStreak.toString(), isDecimal = false)
        maxMartingaleInput = addLabeledInput(root, "Lobi Avcısı Maks. Katlama Adımı (Masa başı)", s.maxMartingaleSteps.toString(), isDecimal = false)
        maxTableMinBetInput = addLabeledInput(root, "Maks. Masa Alt Limiti (örn. 1.0 RON üstünü atla)", "%.2f".format(Locale.US, s.maxTableMinBet))
        tableCooldownMinInput = addLabeledInput(root, "Masa Soğuma Süresi (Dakika — aynı masaya dönme)", s.tableCooldownMin.toString(), isDecimal = false)
        over24Spinner = addLabeledSpinner(root, "24 Üstü (25-36) Gelirse Karşı Bahis", High24CounterMode.values().map { it.displayName }, s.over24CounterMode.ordinal)
        zeroRuleSpinner = addLabeledSpinner(root, "Seri İçinde Sıfır (0) Kuralı", ZeroStreakRule.values().map { it.displayName }, s.zeroRule.ordinal)

        swWaitMinusOne = addLabeledSwitch(root, "Eşik - 1 ise içeride 1 el bekle", s.waitOneIfMinusOne)
        swTriggerColor = addLabeledSwitch(root, "Tetikleyici: Kırmızı / Siyah Serisi", s.triggerColor)
        swTriggerHighLow = addLabeledSwitch(root, "Tetikleyici: 1-18 / 19-36 Serisi", s.triggerHighLow)
        swTriggerOver24 = addLabeledSwitch(root, "Tetikleyici: 24 Üstü (25-36) Serisi", s.triggerOver24)
        swTriggerEvenOdd = addLabeledSwitch(root, "Tetikleyici: Tek / Çift Serisi", s.triggerEvenOdd)
        swPreferFast = addLabeledSwitch(root, "Hızlı Masalara (Auto / Speed) Öncelik Ver", s.preferFastTables)
        swSingleTableWait = addLabeledSwitch(root, "Tek Masa Modunda da Seri Eşiğini Bekle", s.singleTableWaitTrigger)

        // 4. Kasa & Risk Yönetimi
        root.addView(sectionHeader("4. Kasa ve Risk Yönetimi"))
        chipInput = addLabeledInput(root, "Taban Fiş Değeri (örn. 0.50 veya 0.20)", "%.2f".format(Locale.US, s.baseChipValue))
        startUnitsInput = addLabeledInput(root, "Başlangıç Birimi (Fiş adedi)", s.startUnits.toString(), isDecimal = false)
        maxUnitsInput = addLabeledInput(root, "Maksimum Bahis Birimi Sınırı", s.maxUnitsCap.toString(), isDecimal = false)
        takeProfitInput = addLabeledInput(root, "Kâr Al / Take Profit % (0 = kapalı)", "%.1f".format(Locale.US, s.takeProfitPct))
        stopLossInput = addLabeledInput(root, "Zarar Durdur / Stop-Loss % (0 = kapalı)", "%.1f".format(Locale.US, s.stopLossPct))
        trailingActInput = addLabeledInput(root, "Takip Eden Kâr Kilidi Başlangıç % (0 = kapalı, örn. 20)", "%.1f".format(Locale.US, s.trailingStopActivatePct))
        trailingLockInput = addLabeledInput(root, "Takip Eden Kâr Kilidi Taban % (örn. 10)", "%.1f".format(Locale.US, s.trailingStopLockPct))
        maxRoundsInput = addLabeledInput(root, "Maksimum El Sınırı (0 = sınırsız)", s.maxRoundsLimit.toString(), isDecimal = false)
        coolDownLossInput = addLabeledInput(root, "Kayıp Serisi Molası: Kaç üst üste kayıpta? (0 = kapalı)", s.coolDownLossStreak.toString(), isDecimal = false)
        coolDownSkipInput = addLabeledInput(root, "Kayıp Serisi Molası: Kaç el pas geçilsin?", s.coolDownSkipRounds.toString(), isDecimal = false)
        roundDelayInput = addLabeledInput(root, "Tur Bekleme Süresi (Saniye — Canlı: 24-28, Demo: 10)", s.roundDelaySec.toString(), isDecimal = false)
        originalTargetInput = addLabeledInput(root, "Orijinal Strateji Hedef Birimi", s.originalTargetUnits.toString(), isDecimal = false)

        // 5. Akıllı Otomasyon
        root.addView(sectionHeader("5. Akıllı Otomasyon"))
        swDryRun = addLabeledSwitch(root, "Sanal Test Modu (Dry-Run — Tıklamadan test eder)", s.dryRunMode)
        swAutoSpin = addLabeledSwitch(root, "Oto Döndür / Spin Tuşuna Bas (Demo/RNG masalar)", s.autoSpinEnabled)
        swTapChipEveryRound = addLabeledSwitch(root, "Her El Fişe Tekrar Tıkla (Kapalıysa fiş seçili kalır)", s.tapChipEveryRound)
        swNaturalTap = addLabeledSwitch(root, "Doğal Tıklama (Rastgele piksel sapması & gecikme)", s.naturalTapEnabled)
        swAutoRescan = addLabeledSwitch(root, "Bakiye Kaybolursa Ekranı Otomatik Yeniden Tara", s.autoRescanOnFail)
        swKeepScreenOn = addLabeledSwitch(root, "Bot Çalışırken Ekranı Uyanık Tut", s.keepScreenOn)
        swVibrate = addLabeledSwitch(root, "Durduğunda veya Uyarıda Titreşim Ver", s.vibrateOnAlert)

        // Kaydet butonu
        root.addView(actionButton("AYARLARI KAYDET", "#0284C7") {
            val updated = collectSettings()
            BotPrefs.saveSettings(this, updated)
            Toast.makeText(this, "v3.0 ayarları kaydedildi!", Toast.LENGTH_SHORT).show()
        })

        // 1000 El Hızlı Test
        root.addView(sectionHeader("6. Strateji Simülatörü (1000 El Hızlı Test)"))
        backtestResultText = TextView(this).apply {
            text = "Seçili strateji ve kasa ayarlarını 500 birim başlangıçla 1 saniyede test et."
            setTextColor(Color.parseColor("#CBD5E1"))
            textSize = 12f
            setBackgroundColor(Color.parseColor("#1E293B"))
            setPadding(24, 20, 24, 20)
        }
        root.addView(actionButton("1000 EL HIZLI TEST ÇALIŞTIR", "#0F766E") {
            val cur = collectSettings()
            val report = StrategyEngine.runQuickBacktest(cur, startBalance = 500.0, rounds = 1000)
            val net = report.endBalance - 500.0
            val sign = if (net >= 0.0) "+" else ""
            backtestResultText.text =
                "Strateji: ${cur.strategy.displayName}\n" +
                "Oynanan El: ${report.roundsPlayed} (${report.wins}G / ${report.losses}K)\n" +
                "Bitiş Bakiyesi: %.2f (%s%.2f)\n".format(report.endBalance, sign, net) +
                "Maks. Düşüş (Drawdown): %.1f%%\n".format(report.maxDrawdownPct) +
                "Sonuç: ${report.stopReason}"
            backtestResultText.setTextColor(
                if (net >= 0.0) Color.parseColor("#4ADE80") else Color.parseColor("#F87171")
            )
        })
        root.addView(backtestResultText)

        scroll.addView(root)
        setContentView(scroll)
    }

    private fun collectSettings(): BotSettings {
        fun EditText.dbl(def: Double) = text.toString().trim().replace(",", ".").toDoubleOrNull() ?: def
        fun EditText.intVal(def: Int) = text.toString().trim().toIntOrNull() ?: def

        return BotSettings(
            profileId = "default",
            botMode = BotMode.values()[modeSpinner.selectedItemPosition],
            strategy = StrategyType.values()[strategySpinner.selectedItemPosition],
            dynamicSide = DynamicSideMode.values()[dynamicSideSpinner.selectedItemPosition],
            baseChipValue = chipInput.dbl(0.50).coerceAtLeast(0.05),
            startUnits = startUnitsInput.intVal(1).coerceAtLeast(1),
            maxUnitsCap = maxUnitsInput.intVal(32).coerceAtLeast(1),
            maxMartingaleSteps = maxMartingaleInput.intVal(5).coerceIn(1, 12),
            takeProfitPct = takeProfitInput.dbl(15.0).coerceAtLeast(0.0),
            stopLossPct = stopLossInput.dbl(20.0).coerceAtLeast(0.0),
            trailingStopActivatePct = trailingActInput.dbl(0.0).coerceAtLeast(0.0),
            trailingStopLockPct = trailingLockInput.dbl(0.0).coerceAtLeast(0.0),
            maxRoundsLimit = maxRoundsInput.intVal(0).coerceAtLeast(0),
            coolDownLossStreak = coolDownLossInput.intVal(0).coerceAtLeast(0),
            coolDownSkipRounds = coolDownSkipInput.intVal(2).coerceIn(1, 10),
            roundDelaySec = roundDelayInput.intVal(24).coerceIn(4, 60),
            originalTargetUnits = originalTargetInput.intVal(400).coerceAtLeast(10),
            customSequenceStr = customSeqInput.text.toString().trim().ifEmpty { "1,1,2,4,8,12" },

            lobbyPreFilterStreak = lobbyPreStreakInput.intVal(5).coerceIn(1, 6),
            tableConfirmStreak = tableConfirmStreakInput.intVal(7).coerceIn(1, 20),
            waitOneIfMinusOne = swWaitMinusOne.isChecked,
            triggerColor = swTriggerColor.isChecked,
            triggerHighLow = swTriggerHighLow.isChecked,
            triggerOver24 = swTriggerOver24.isChecked,
            triggerEvenOdd = swTriggerEvenOdd.isChecked,
            over24CounterMode = High24CounterMode.values()[over24Spinner.selectedItemPosition],
            zeroRule = ZeroStreakRule.values()[zeroRuleSpinner.selectedItemPosition],
            maxTableMinBet = maxTableMinBetInput.dbl(1.0).coerceAtLeast(0.1),
            tableCooldownMin = tableCooldownMinInput.intVal(4).coerceIn(0, 60),
            preferFastTables = swPreferFast.isChecked,
            singleTableWaitTrigger = swSingleTableWait.isChecked,

            dryRunMode = swDryRun.isChecked,
            autoSpinEnabled = swAutoSpin.isChecked,
            tapChipEveryRound = swTapChipEveryRound.isChecked,
            naturalTapEnabled = swNaturalTap.isChecked,
            autoRescanOnFail = swAutoRescan.isChecked,
            keepScreenOn = swKeepScreenOn.isChecked,
            vibrateOnAlert = swVibrate.isChecked
        )
    }

    private fun sectionHeader(title: String): TextView = TextView(this).apply {
        text = title
        setTextColor(Color.parseColor("#38BDF8"))
        textSize = 15f
        setTypeface(null, Typeface.BOLD)
        setPadding(0, 32, 0, 12)
    }

    private fun actionButton(label: String, bgHex: String, onClick: () -> Unit): Button = Button(this).apply {
        text = label
        setTextColor(Color.WHITE)
        setBackgroundColor(Color.parseColor(bgHex))
        setTypeface(null, Typeface.BOLD)
        val lp = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { setMargins(0, 10, 0, 12) }
        layoutParams = lp
        setOnClickListener { onClick() }
    }

    private fun addLabeledInput(
        parent: LinearLayout,
        label: String,
        initial: String,
        isDecimal: Boolean = true,
        isText: Boolean = false
    ): EditText {
        parent.addView(TextView(this).apply {
            text = label
            setTextColor(Color.parseColor("#E2E8F0"))
            textSize = 13f
            setPadding(0, 12, 0, 4)
        })
        val edit = EditText(this).apply {
            setText(initial)
            setTextColor(Color.WHITE)
            setBackgroundColor(Color.parseColor("#1E293B"))
            setPadding(24, 18, 24, 18)
            inputType = when {
                isText -> InputType.TYPE_CLASS_TEXT
                isDecimal -> InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
                else -> InputType.TYPE_CLASS_NUMBER
            }
        }
        parent.addView(edit)
        return edit
    }

    private fun addLabeledSwitch(parent: LinearLayout, label: String, checked: Boolean): Switch {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, 14, 0, 14)
        }
        val tv = TextView(this).apply {
            text = label
            setTextColor(Color.parseColor("#E2E8F0"))
            textSize = 13f
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        val sw = Switch(this).apply {
            isChecked = checked
        }
        row.addView(tv)
        row.addView(sw)
        parent.addView(row)
        return sw
    }

    private fun addLabeledSpinner(
        parent: LinearLayout,
        label: String,
        items: List<String>,
        selectedIndex: Int
    ): Spinner {
        parent.addView(TextView(this).apply {
            text = label
            setTextColor(Color.parseColor("#E2E8F0"))
            textSize = 13f
            setPadding(0, 12, 0, 4)
        })
        val spinner = Spinner(this).apply {
            setBackgroundColor(Color.parseColor("#1E293B"))
            setPadding(12, 10, 12, 10)
            adapter = object : ArrayAdapter<String>(this@MainActivity, android.R.layout.simple_spinner_item, items) {
                override fun getView(position: Int, convertView: View?, parentView: ViewGroup): View {
                    val v = super.getView(position, convertView, parentView) as TextView
                    v.setTextColor(Color.WHITE)
                    v.textSize = 13f
                    v.setPadding(14, 14, 14, 14)
                    return v
                }

                override fun getDropDownView(position: Int, convertView: View?, parentView: ViewGroup): View {
                    val v = super.getDropDownView(position, convertView, parentView) as TextView
                    v.setTextColor(Color.WHITE)
                    v.setBackgroundColor(Color.parseColor("#1E293B"))
                    v.textSize = 13f
                    v.setPadding(24, 20, 24, 20)
                    return v
                }
            }
            setSelection(selectedIndex.coerceIn(0, (items.size - 1).coerceAtLeast(0)))
        }
        parent.addView(spinner)
        return spinner
    }
}
