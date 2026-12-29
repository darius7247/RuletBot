package com.example.ruletbot

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity

class MainActivity : AppCompatActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 96, 48, 48)
        }

        val info = TextView(this).apply {
            text = "Redmi Note 14 Pro (HyperOS) Kurulum:
" +
                   "1) Ekran Üstü iznini aç.
" +
                   "2) Erişilebilirlik gri görünürse: Ayarlar -> Uygulamalar -> RuletBot -> Sağ üst 3 nokta -> Kısıtlı ayarlara izin ver.
" +
                   "3) Oyunu açıp sol üstten 'Kalibre Et' ile 9 noktaya dokun."
            textSize = 14f
            setPadding(0, 0, 0, 32)
        }

        val btnOverlay = Button(this).apply {
            text = "1. Ekran Üstü İznini Ver"
            setOnClickListener {
                val intent = Intent(
                    Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    Uri.parse("package:$packageName")
                )
                startActivity(intent)
            }
        }

        val btnAccessibility = Button(this).apply {
            text = "2. Erişilebilirlik Servisini Aç"
            setOnClickListener {
                startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
            }
        }

        layout.addView(info)
        layout.addView(btnOverlay)
        layout.addView(btnAccessibility)
        setContentView(layout)
    }
}
