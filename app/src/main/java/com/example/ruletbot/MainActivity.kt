package com.example.ruletbot

import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.text.InputType
import android.view.View
import android.widget.*
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.SwitchCompat

class MainActivity : AppCompatActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val current = BotPrefs.loadSettings(this)

        val scrollView = ScrollView(this).apply {
            setBackgroundColor(Color.parseColor("#0F172A"))
        }

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(40, 64, 40, 80)
        }

        fun sectionHeader(title: String): TextView = TextView(this).apply {
            text = title
            textSize = 16f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.parseColor("#38BDF8"))
            setPadding(0, 32, 0, 12)
        }

        fun fieldLabel(title: String): TextView = TextView(this).apply {
            text = title
            textSize = 13f
            setTextColor(Color.parseColor("#CBD5E1"))
            setPadding(0, 14, 0, 4)
        }

        fun numberInput(initial: String, decimal: Boolean = false): EditText = EditText(this).apply {
            setText(initial)
            setTextColor(Color.WHITE)
            setHintTextColor(Color.GRAY)
            setBackgroundColor(Color.parseColor("#1E293B"))
            setPadding(24, 18, 24, 18)
            inputType = if (decimal) {
                InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
            } else {
                InputType.TYPE_CLASS_NUMBER
            }
        }

        // Başlık
        root.addView(TextView(this).apply {
            text = "RuletBot v2.0 — Evrensel Kontrol"
            textSize = 20f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.WHITE)
            setPadding(0, 0, 0, 12)
        })

        root.addView(TextView(this).apply {
            text = "1) Ekran Üstü ve Erişilebilirlik izinlerini aç.\n" +
                    "2) Aşağıdan stratejini ve limitlerini kaydedip oyuna geç.\n" +
                    "3) Yüzen panelden 'Oto Kalibre' ile masayı otomatik tarat."
            textSize = 13f
            setTextColor(Color.parseColor("#94A3B8"))
            setPadding(0, 0, 0, 20)
        })

        // İzin Butonları
        root.addView(Button(this).apply {
            text = "1. Ekran Üstü İznini Ver"
            setOnClickListener {
                startActivity(
                    Intent(
                        Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                        Uri.parse("package:$packageName")
                    )
                )
            }
        })

        root.addView(Button(this).apply {
            text = "2. Erişilebilirlik Servisini Aç"
            setOnClickListener {
                startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
            }
        })

        // Strateji ve Profil Seçimi
        root.addView(sectionHeader("Strateji & Site Profili"))

        root.addView(fieldLabel("Aktif Strateji (17 Mod)"))
        val strategies = StrategyType.values()
        val strategyDesc = TextView(this).apply {
            textSize = 12f
            setTextColor(Color.parseColor("#94A3B8"))
            setPadding(8, 8, 8, 12)
        }
        val spStrategy = Spinner(this).apply {
            setBackgroundColor(Color.parseColor("#1E293B"))
            adapter = ArrayAdapter(
                this@MainActivity,
                android.R.layout.simple_spinner_dropdown_item,
                strategies.map { it.displayName }
            )
            setSelection(strategies.indexOf(current.strategy).coerceAtLeast(0))
            onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
                override fun onItemSelected(parent: AdapterView<*>?, view: View?, pos: Int, id: Long) {
                    strategyDesc.text = strategies[pos].description
                }
                override fun onNothingSelected(parent: AdapterView<*>?) {}
            }
        }
        strategyDesc.text = current.strategy.description
        root.addView(spStrategy)
        root.addView(strategyDesc)

        root.addView(fieldLabel("Masa / Site Profili (Kayıtlı Kalibrasyon)"))
        val spProfile = Spinner(this).apply {
            setBackgroundColor(Color.parseColor("#1E293B"))
            adapter = ArrayAdapter(
                this@MainActivity,
                android.R.layout.simple_spinner_dropdown_item,
                BotPrefs.profileNames
            )
            setSelection(current.profileId)
        }
        root.addView(spProfile)

        root.addView(fieldLabel("Sabit Bahis (Flat) Hedef Bölgesi"))
        val flatOptions = listOf(BetType.EVEN, BetType.DOZEN, BetType.SIX_LINE, BetType.CORNER, BetType.STRAIGHT, BetType.ZERO)
        val spFlatType = Spinner(this).apply {
            setBackgroundColor(Color.parseColor("#1E293B"))
            adapter = ArrayAdapter(
                this@MainActivity,
                android.R.layout.simple_spinner_dropdown_item,
                flatOptions.map { it.label }
            )
            setSelection(flatOptions.indexOf(current.flatBetType).coerceAtLeast(0))
        }
        root.addView(spFlatType)

        // Kasa ve Risk Yönetimi
        root.addView(sectionHeader("Kasa Yönetimi & Güvenlik"))

        root.addView(fieldLabel("Taban Fiş Değeri (örn. 0.5, 0.1, 1.0)"))
        val etChipVal = numberInput(current.baseChipValue.toString(), decimal = true)
        root.addView(etChipVal)

        root.addView(fieldLabel("Başlangıç Birimi (Taban fiş adedi, örn. 1)"))
        val etBaseUnits = numberInput(current.baseUnits.toString())
        root.addView(etBaseUnits)

        root.addView(fieldLabel("Kâr Al / Take-Profit % (0 = kapalı)"))
        val etTakeProfit = numberInput(current.takeProfitPercent.toString(), decimal = true)
        root.addView(etTakeProfit)

        root.addView(fieldLabel("Zarar Durdur / Stop-Loss % (0 = kapalı)"))
        val etStopLoss = numberInput(current.stopLossPercent.toString(), decimal = true)
        root.addView(etStopLoss)

        root.addView(fieldLabel("Maksimum Bahis Birimi Sınırı (Kasa koruması)"))
        val etMaxUnits = numberInput(current.maxUnitsCap.toString())
        root.addView(etMaxUnits)

        root.addView(fieldLabel("Tur Bekleme Süresi (Saniye — Canlı: 20-25, Demo: 8-12)"))
        val etRoundDelay = numberInput(current.roundDelaySec.toString())
        root.addView(etRoundDelay)

        root.addView(fieldLabel("Orijinal Strateji Hedef Birimi (örn. 400)"))
        val etOrigTarget = numberInput(current.originalTargetUnits.toString())
        root.addView(etOrigTarget)

        // Otomasyon Seçenekleri
        root.addView(sectionHeader("Akıllı Otomasyon"))

        val swDryRun = SwitchCompat(this).apply {
            text = "Sanal Test Modu (Dry-Run — Tıklamadan test eder)"
            setTextColor(Color.WHITE)
            isChecked = current.dryRunMode
            setPadding(0, 12, 0, 12)
        }
        root.addView(swDryRun)

        val swAutoSpin = SwitchCompat(this).apply {
            text = "Oto Döndür / Spin Tuşuna Bas (Demo/RNG masalar)"
            setTextColor(Color.WHITE)
            isChecked = current.autoSpinEnabled
            setPadding(0, 12, 0, 12)
        }
        root.addView(swAutoSpin)

        val swNaturalTap = SwitchCompat(this).apply {
            text = "Doğal Tıklama (Rastgele piksel sapması & gecikme)"
            setTextColor(Color.WHITE)
            isChecked = current.naturalTapEnabled
            setPadding(0, 12, 0, 12)
        }
        root.addView(swNaturalTap)

        val swAutoRescan = SwitchCompat(this).apply {
            text = "Bakiye Kaybolursa Ekranı Otomatik Yeniden Tara"
            setTextColor(Color.WHITE)
            isChecked = current.autoRescanOnFail
            setPadding(0, 12, 0, 24)
        }
        root.addView(swAutoRescan)

        // Kaydet Butonu
        root.addView(Button(this).apply {
            text = "Ayarları Kaydet"
            setBackgroundColor(Color.parseColor("#0284C7"))
            setTextColor(Color.WHITE)
            setOnClickListener {
                val updated = BotSettings(
                    strategy = strategies[spStrategy.selectedItemPosition],
                    profileId = spProfile.selectedItemPosition,
                    baseChipValue = etChipVal.text.toString().replace(",", ".").toDoubleOrNull()?.coerceAtLeast(0.01) ?: 0.5,
                    baseUnits = etBaseUnits.text.toString().toIntOrNull()?.coerceIn(1, 50) ?: 1,
                    takeProfitPercent = etTakeProfit.text.toString().replace(",", ".").toDoubleOrNull()?.coerceAtLeast(0.0) ?: 15.0,
                    stopLossPercent = etStopLoss.text.toString().replace(",", ".").toDoubleOrNull()?.coerceAtLeast(0.0) ?: 20.0,
                    maxUnitsCap = etMaxUnits.text.toString().toIntOrNull()?.coerceIn(1, 500) ?: 32,
                    roundDelaySec = etRoundDelay.text.toString().toIntOrNull()?.coerceIn(4, 120) ?: 22,
                    originalTargetUnits = etOrigTarget.text.toString().toIntOrNull()?.coerceAtLeast(10) ?: 400,
                    flatBetType = flatOptions[spFlatType.selectedItemPosition],
                    dryRunMode = swDryRun.isChecked,
                    autoSpinEnabled = swAutoSpin.isChecked,
                    naturalTapEnabled = swNaturalTap.isChecked,
                    autoRescanOnFail = swAutoRescan.isChecked
                )
                BotPrefs.saveSettings(this@MainActivity, updated)
                Toast.makeText(
                    this@MainActivity,
                    "Kaydedildi: ${updated.strategy.displayName} (${BotPrefs.profileNames[updated.profileId]})",
                    Toast.LENGTH_SHORT
                ).show()
            }
        })

        scrollView.addView(root)
        setContentView(scrollView)
    }
}
