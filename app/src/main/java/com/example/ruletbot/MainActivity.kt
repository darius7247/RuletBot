package com.example.ruletbot

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.text.InputType
import android.view.View
import android.view.ViewGroup
import android.widget.*
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import java.util.Locale

class MainActivity : AppCompatActivity() {

    private lateinit var profileSpinner: Spinner
    private lateinit var modeSpinner: Spinner
    private lateinit var brainSpinner: Spinner
    private lateinit var strategySpinner: Spinner
    private lateinit var dynamicSideSpinner: Spinner
    private lateinit var over24Spinner: Spinner
    private lateinit var zeroRuleSpinner: Spinner

    private lateinit var chipInput: EditText
    private lateinit var startUnitsInput: EditText
    private lateinit var maxUnitsInput: EditText
    private lateinit var maxMartingaleInput: EditText
    private lateinit var shadowStepsInput: EditText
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

    private lateinit var swAutoMultiChip: Switch
    private lateinit var swProtectCoords: Switch
    private lateinit var swDryRun: Switch
    private lateinit var swAutoSpin: Switch
    private lateinit var swTapChipEveryRound: Switch
    private lateinit var swNaturalTap: Switch
    private lateinit var swAutoRescan: Switch
    private lateinit var swKeepScreenOn: Switch
    private lateinit var swVibrate: Switch

    // v5.0 Fizik & Dijital İkiz kontrolleri
    private lateinit var dropOmegaInput: EditText
    private lateinit var swSignalOnly: Switch
    private lateinit var swAudioPhysics: Switch
    private lateinit var physicsStatusText: TextView
    private lateinit var backtestResultText: TextView

    private val projectionLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { res ->
            if (res.resultCode == Activity.RESULT_OK && res.data != null) {
                PhysicsHub.pendingResultCode = res.resultCode
                PhysicsHub.pendingResultData = res.data
                val svcIntent = Intent(this, PhysicsCaptureService::class.java).apply {
                    action = PhysicsCaptureService.ACTION_START
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    startForegroundService(svcIntent)
                } else {
                    startService(svcIntent)
                }
                physicsStatusText.text = "60 FPS Çark Fiziği + 44.1 kHz Ses Aktif!\nMasaya geçip 'Elips' ve 'Radar' tuşlarına bas."
                physicsStatusText.setTextColor(Color.parseColor("#4ADE80"))
            } else {
                Toast.makeText(this, "Ekran yakalama izni verilmedi.", Toast.LENGTH_SHORT).show()
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val s = BotPrefs.loadSettings(this)
        val pCfg = PhysicsPrefs.load(this)
        val profiles = TableProfile.values()
        val selectedProfileIdx = profiles.indexOfFirst { it.id == s.profileId }.coerceAtLeast(0)

        val scroll = ScrollView(this).apply { setBackgroundColor(Color.parseColor("#0F172A")) }
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(36, 44, 36, 72)
        }

        root.addView(TextView(this).apply {
            text = "RuletBot v5.0 — Fizik & Sinyal Lab"
            setTextColor(Color.parseColor("#38BDF8"))
            textSize = 21f
            setTypeface(null, Typeface.BOLD)
            setPadding(0, 0, 0, 6)
        })
        root.addView(TextView(this).apply {
            text = "1D FFT Faz Korelasyonu + EKF Balistik + 44.1 kHz Ses + Dijital İkiz + Otonom Beyin"
            setTextColor(Color.parseColor("#94A3B8"))
            textSize = 12f
            setPadding(0, 0, 0, 18)
        })

        // 0. v5.0 CANLI ÇARK FİZİĞİ (60 FPS + SES)
        root.addView(sectionHeader("0. v5.0 Canlı Çark Fiziği (FFT + EKF + 44.1 kHz Ses)"))
        physicsStatusText = TextView(this).apply {
            val t = PhysicsHub.telemetry
            text = if (PhysicsHub.isCaptureRunning) {
                "AKTİF (${t.fps} FPS) | ${t.twin.verdict}"
            } else {
                "Pasif — Önce Ses İznini ver, sonra '60 FPS Fizik Motorunu Başlat' de."
            }
            setTextColor(if (PhysicsHub.isCaptureRunning) Color.parseColor("#4ADE80") else Color.parseColor("#CBD5E1"))
            textSize = 12f
            setBackgroundColor(Color.parseColor("#1E293B"))
            setPadding(22, 16, 22, 16)
        }
        root.addView(physicsStatusText)

        root.addView(actionButton("A. Dahili Ses Fiziği İznini Aç (44.1 kHz)", "#1E293B") {
            val perms = mutableListOf(Manifest.permission.RECORD_AUDIO)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                perms.add(Manifest.permission.POST_NOTIFICATIONS)
            }
            ActivityCompat.requestPermissions(this, perms.toTypedArray(), 901)
        })

        root.addView(actionButton("B. 60 FPS Çark Fiziği + Ses Motorunu BAŞLAT", "#059669") {
            val mpm = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
            projectionLauncher.launch(mpm.createScreenCaptureIntent())
        })

        root.addView(actionButton("C. Fizik Motorunu Durdur", "#991B1B") {
            val stopIntent = Intent(this, PhysicsCaptureService::class.java).apply {
                action = PhysicsCaptureService.ACTION_STOP
            }
            startService(stopIntent)
            physicsStatusText.text = "Fizik motoru durduruldu."
            physicsStatusText.setTextColor(Color.parseColor("#F87171"))
        })

        swSignalOnly = addLabeledSwitch(root, "Sadece Sinyal / Radar Modu (Ekrana tıklama yapma)", pCfg.signalOnlyMode)
        swAudioPhysics = addLabeledSwitch(root, "44.1 kHz Dahili Ses Darbe Analizi (Elmas/Sekme)", pCfg.audioPhysicsEnabled)
        dropOmegaInput = addLabeledInput(root, "Top Düşüş Eşik Hızı (rad/sn — varsayılan 4.2)", "%.1f".format(Locale.US, pCfg.dropOmegaRadPerSec))

        // 1. Kurulum İzinleri
        root.addView(sectionHeader("1. Temel Kurulum İzinleri"))
        root.addView(actionButton("1. Üstte Gösterme İznini Aç", "#1E293B") {
            if (!Settings.canDrawOverlays(this)) {
                startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
            } else {
                Toast.makeText(this, "Üstte gösterme izni zaten açık.", Toast.LENGTH_SHORT).show()
            }
        })
        root.addView(actionButton("2. Erişilebilirlik Servisini Aç (RuletBot)", "#1E293B") {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        })

        // 2. Ana Mod & Otonom Beyin
        root.addView(sectionHeader("2. Ana Mod ve Otonom Beyin"))
        profileSpinner = addLabeledSpinner(root, "Kalibrasyon Masa Profili", profiles.map { it.displayName }, selectedProfileIdx)
        modeSpinner = addLabeledSpinner(root, "Çalışma Modu", BotMode.values().map { it.displayName }, s.botMode.ordinal)
        brainSpinner = addLabeledSpinner(root, "Otonom Beyin Karakteri", BrainPersonality.values().map { it.displayName }, s.brainPersonality.ordinal)
        shadowStepsInput = addLabeledInput(root, "Gölge Martingale (İlk kaç kaybı sanal atlat? 0 = kapalı)", s.shadowLossSteps.toString(), isDecimal = false)

        // 3. Lobi Avcısı & Seri Tetikleyicileri
        root.addView(sectionHeader("3. Lobi Avcısı ve Seri Eşikleri"))
        lobbyPreStreakInput = addLabeledInput(root, "Lobi Ön Eleme Eşiği (1-6)", s.lobbyPreFilterStreak.toString(), isDecimal = false)
        tableConfirmStreakInput = addLabeledInput(root, "Masa İçi Kesin Giriş Eşiği", s.tableConfirmStreak.toString(), isDecimal = false)
        maxMartingaleInput = addLabeledInput(root, "Maksimum Katlama Adımı", s.maxMartingaleSteps.toString(), isDecimal = false)
        maxTableMinBetInput = addLabeledInput(root, "Maks. Masa Alt Limiti", "%.2f".format(Locale.US, s.maxTableMinBet))
        tableCooldownMinInput = addLabeledInput(root, "Masa Soğuma Süresi (Dakika)", s.tableCooldownMin.toString(), isDecimal = false)
        over24Spinner = addLabeledSpinner(root, "24 Üstü (25-36) Karşı Bahis", High24CounterMode.values().map { it.displayName }, s.over24CounterMode.ordinal)
        zeroRuleSpinner = addLabeledSpinner(root, "Sıfır (0) Kuralı", ZeroStreakRule.values().map { it.displayName }, s.zeroRule.ordinal)

        swWaitMinusOne = addLabeledSwitch(root, "Eşik - 1 ise içeride 1 el bekle", s.waitOneIfMinusOne)
        swTriggerColor = addLabeledSwitch(root, "Tetikleyici: Kırmızı / Siyah (Piksel destekli)", s.triggerColor)
        swTriggerHighLow = addLabeledSwitch(root, "Tetikleyici: 1-18 / 19-36", s.triggerHighLow)
        swTriggerOver24 = addLabeledSwitch(root, "Tetikleyici: 24 Üstü (25-36)", s.triggerOver24)
        swTriggerEvenOdd = addLabeledSwitch(root, "Tetikleyici: Tek / Çift", s.triggerEvenOdd)
        swPreferFast = addLabeledSwitch(root, "Hızlı Masalara (Auto / Speed) Öncelik Ver", s.preferFastTables)

        // 4. Kasa & Risk Yönetimi
        root.addView(sectionHeader("4. Kasa ve Risk Yönetimi"))
        chipInput = addLabeledInput(root, "Taban Fiş Değeri (örn. 0.50)", "%.2f".format(Locale.US, s.baseChipValue))
        startUnitsInput = addLabeledInput(root, "Başlangıç Birimi", s.startUnits.toString(), isDecimal = false)
        maxUnitsInput = addLabeledInput(root, "Maksimum Bahis Birimi", s.maxUnitsCap.toString(), isDecimal = false)
        takeProfitInput = addLabeledInput(root, "Kâr Al / Take Profit %", "%.1f".format(Locale.US, s.takeProfitPct))
        stopLossInput = addLabeledInput(root, "Zarar Durdur / Stop-Loss %", "%.1f".format(Locale.US, s.stopLossPct))
        trailingActInput = addLabeledInput(root, "Kâr Kilidi Başlangıç %", "%.1f".format(Locale.US, s.trailingStopActivatePct))
        trailingLockInput = addLabeledInput(root, "Kâr Kilidi Taban %", "%.1f".format(Locale.US, s.trailingStopLockPct))
        maxRoundsInput = addLabeledInput(root, "Maksimum El Sınırı (0 = sınırsız)", s.maxRoundsLimit.toString(), isDecimal = false)
        coolDownLossInput = addLabeledInput(root, "Soğuma Molası: Kayıp sayısı", s.coolDownLossStreak.toString(), isDecimal = false)
        coolDownSkipInput = addLabeledInput(root, "Soğuma Molası: Kaç el izlesin?", s.coolDownSkipRounds.toString(), isDecimal = false)
        roundDelayInput = addLabeledInput(root, "Tur Bekleme Süresi (Saniye)", s.roundDelaySec.toString(), isDecimal = false)

        // 5. Klasik Manuel Strateji
        root.addView(sectionHeader("5. Klasik Tek Masa Ayarları"))
        strategySpinner = addLabeledSpinner(root, "Manuel Strateji", StrategyType.values().map { it.displayName }, s.strategy.ordinal)
        dynamicSideSpinner = addLabeledSpinner(root, "1:1 Renk Seçimi", DynamicSideMode.values().map { it.displayName }, s.dynamicSide.ordinal)
        customSeqInput = addLabeledInput(root, "Özel Dizi (Custom)", s.customSequenceStr, isText = true)
        originalTargetInput = addLabeledInput(root, "Orijinal Strateji Hedef Birimi", s.originalTargetUnits.toString(), isDecimal = false)
        swSingleTableWait = addLabeledSwitch(root, "Klasik Modda Seri Eşiğini Bekle", s.singleTableWaitTrigger)

        // 6. Otomasyon
        root.addView(sectionHeader("6. Akıllı Otomasyon & Koruma"))
        swAutoMultiChip = addLabeledSwitch(root, "Çoklu Fiş Kombinasyonu", s.autoMultiChip)
        swProtectCoords = addLabeledSwitch(root, "Kayıtlı Noktaları Koru", s.protectSavedCoords)
        swDryRun = addLabeledSwitch(root, "Sanal Test Modu (Dry-Run)", s.dryRunMode)
        swAutoSpin = addLabeledSwitch(root, "Oto Döndür / Spin Tuşuna Bas", s.autoSpinEnabled)
        swTapChipEveryRound = addLabeledSwitch(root, "Her El Fişe Tekrar Tıkla", s.tapChipEveryRound)
        swNaturalTap = addLabeledSwitch(root, "Doğal Tıklama Sapması", s.naturalTapEnabled)
        swAutoRescan = addLabeledSwitch(root, "Bakiye Kaybolursa Yeniden Tara", s.autoRescanOnFail)
        swKeepScreenOn = addLabeledSwitch(root, "Ekranı Uyanık Tut", s.keepScreenOn)
        swVibrate = addLabeledSwitch(root, "Uyarıda Titreşim Ver", s.vibrateOnAlert)

        root.addView(actionButton("TÜM v5.0 AYARLARINI KAYDET", "#0284C7") {
            BotPrefs.saveSettings(this, collectSettings())
            val oldP = PhysicsPrefs.load(this)
            val newDropW = dropOmegaInput.text.toString().replace(",", ".").toDoubleOrNull() ?: 4.2
            PhysicsPrefs.save(
                this,
                oldP.copy(
                    dropOmegaRadPerSec = newDropW.coerceIn(2.0, 8.0),
                    signalOnlyMode = swSignalOnly.isChecked,
                    audioPhysicsEnabled = swAudioPhysics.isChecked
                )
            )
            Toast.makeText(this, "v5.0 ayarları kaydedildi!", Toast.LENGTH_SHORT).show()
        })

        // 7. Simülatör
        root.addView(sectionHeader("7. Hızlı Simülatör (1000 El)"))
        backtestResultText = TextView(this).apply {
            text = "Seçili modu 500 birimle 1 saniyede test et."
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
                "Oynanan El: ${report.roundsPlayed} (${report.wins}G / ${report.losses}K)\n" +
                "Bitiş: %.2f (%s%.2f) | Maks DD: %.1f%%\n".format(report.endBalance, sign, net, report.maxDrawdownPct) +
                "Sonuç: ${report.stopReason}"
            backtestResultText.setTextColor(if (net >= 0.0) Color.parseColor("#4ADE80") else Color.parseColor("#F87171"))
        })
        root.addView(backtestResultText)

        scroll.addView(root)
        setContentView(scroll)
    }

    override fun onResume() {
        super.onResume()
        if (::physicsStatusText.isInitialized) {
            val t = PhysicsHub.telemetry
            val audioOk = ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
            physicsStatusText.text =
                "Durum: ${if (PhysicsHub.isCaptureRunning) "AKTİF (${t.fps} FPS)" else "PASİF"} | Ses İzni: ${if (audioOk) "OK" else "YOK"}\n" +
                "Dijital İkiz: ${t.twin.verdict} | R=${"%.2f".format(t.signature.rayleighR)}"
        }
    }

    private fun collectSettings(): BotSettings {
        fun EditText.dbl(def: Double) = text.toString().trim().replace(",", ".").toDoubleOrNull() ?: def
        fun EditText.intVal(def: Int) = text.toString().trim().toIntOrNull() ?: def

        return BotSettings(
            profileId = TableProfile.values()[profileSpinner.selectedItemPosition].id,
            botMode = BotMode.values()[modeSpinner.selectedItemPosition],
            brainPersonality = BrainPersonality.values()[brainSpinner.selectedItemPosition],
            strategy = StrategyType.values()[strategySpinner.selectedItemPosition],
            dynamicSide = DynamicSideMode.values()[dynamicSideSpinner.selectedItemPosition],
            baseChipValue = chipInput.dbl(0.50).coerceAtLeast(0.05),
            startUnits = startUnitsInput.intVal(1).coerceAtLeast(1),
            maxUnitsCap = maxUnitsInput.intVal(32).coerceAtLeast(1),
            maxMartingaleSteps = maxMartingaleInput.intVal(5).coerceIn(1, 12),
            shadowLossSteps = shadowStepsInput.intVal(0).coerceIn(0, 5),
            takeProfitPct = takeProfitInput.dbl(15.0).coerceAtLeast(0.0),
            stopLossPct = stopLossInput.dbl(20.0).coerceAtLeast(0.0),
            trailingStopActivatePct = trailingActInput.dbl(10.0).coerceAtLeast(0.0),
            trailingStopLockPct = trailingLockInput.dbl(5.0).coerceAtLeast(0.0),
            maxRoundsLimit = maxRoundsInput.intVal(0).coerceAtLeast(0),
            coolDownLossStreak = coolDownLossInput.intVal(3).coerceAtLeast(0),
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

            autoMultiChip = swAutoMultiChip.isChecked,
            protectSavedCoords = swProtectCoords.isChecked,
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
        setPadding(0, 28, 0, 10)
    }

    private fun actionButton(label: String, bgHex: String, onClick: () -> Unit): Button = Button(this).apply {
        text = label
        setTextColor(Color.WHITE)
        setBackgroundColor(Color.parseColor(bgHex))
        setTypeface(null, Typeface.BOLD)
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { setMargins(0, 10, 0, 10) }
        setOnClickListener { onClick() }
    }

    private fun addLabeledInput(
        parent: LinearLayout, label: String, initial: String,
        isDecimal: Boolean = true, isText: Boolean = false
    ): EditText {
        parent.addView(TextView(this).apply {
            text = label
            setTextColor(Color.parseColor("#E2E8F0"))
            textSize = 13f
            setPadding(0, 10, 0, 4)
        })
        val edit = EditText(this).apply {
            setText(initial)
            setTextColor(Color.WHITE)
            setBackgroundColor(Color.parseColor("#1E293B"))
            setPadding(24, 16, 24, 16)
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
            setPadding(0, 12, 0, 12)
        }
        val tv = TextView(this).apply {
            text = label
            setTextColor(Color.parseColor("#E2E8F0"))
            textSize = 13f
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        val sw = Switch(this).apply { isChecked = checked }
        row.addView(tv)
        row.addView(sw)
        parent.addView(row)
        return sw
    }

    private fun addLabeledSpinner(
        parent: LinearLayout, label: String, items: List<String>, selectedIndex: Int
    ): Spinner {
        parent.addView(TextView(this).apply {
            text = label
            setTextColor(Color.parseColor("#E2E8F0"))
            textSize = 13f
            setPadding(0, 10, 0, 4)
        })
        val spinner = Spinner(this).apply {
            setBackgroundColor(Color.parseColor("#1E293B"))
            setPadding(12, 10, 12, 10)
            adapter = object : ArrayAdapter<String>(this@MainActivity, android.R.layout.simple_spinner_item, items) {
                override fun getView(position: Int, convertView: View?, parentView: ViewGroup): View {
                    val v = super.getView(position, convertView, parentView) as TextView
                    v.setTextColor(Color.WHITE); v.textSize = 13f; v.setPadding(14, 14, 14, 14)
                    return v
                }
                override fun getDropDownView(position: Int, convertView: View?, parentView: ViewGroup): View {
                    val v = super.getDropDownView(position, convertView, parentView) as TextView
                    v.setTextColor(Color.WHITE); v.setBackgroundColor(Color.parseColor("#1E293B"))
                    v.textSize = 13f; v.setPadding(24, 20, 24, 20)
                    return v
                }
            }
            setSelection(selectedIndex.coerceIn(0, (items.size - 1).coerceAtLeast(0)))
        }
        parent.addView(spinner)
        return spinner
    }
}
