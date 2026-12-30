package com.markshare

import android.graphics.Color
import android.os.Bundle
import android.view.Gravity
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import com.google.android.material.switchmaterial.SwitchMaterial
import com.markshare.fragments.CameraFragment
import com.markshare.fragments.VideoFragment

class CameraSettingsActivity : AppCompatActivity() {
    private val preferences by lazy { getSharedPreferences("sPrefs", MODE_PRIVATE) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = Color.BLACK
        window.navigationBarColor = Color.BLACK
        window.decorView.setBackgroundColor(Color.BLACK)

        val page = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.BLACK)
        }
        val toolbar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(20), dp(12), dp(20), dp(12))
        }
        val back = TextView(this).apply {
            text = "‹"
            textSize = 36f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            setOnClickListener { finish() }
        }
        toolbar.addView(back, LinearLayout.LayoutParams(dp(44), dp(48)))
        toolbar.addView(TextView(this).apply {
            text = "Pengaturan kamera"
            textSize = 22f
            setTextColor(Color.WHITE)
        })
        page.addView(toolbar)

        val scroll = ScrollView(this)
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(8), dp(20), dp(24))
        }
        addSection(content, "FOTO")
        addSwitch(content, "Garis kisi", "Tampilkan garis bantu komposisi pada layar kamera.", CameraFragment.KEY_GRID, false) { enabled ->
            preferences.edit()
                .putBoolean(CameraFragment.KEY_GRID, enabled)
                .putBoolean(VideoFragment.KEY_GRID, enabled)
                .apply()
        }
        addSwitch(content, "HDR", "Aktifkan HDR jika ekstensi kamera perangkat mendukungnya.", CameraFragment.KEY_HDR, false)
        addSection(content, "VIDEO")
        addSwitch(content, "Garis kisi video", "Tampilkan garis bantu saat merekam video.", VideoFragment.KEY_GRID, false)
        addSection(content, "TENTANG")
        content.addView(TextView(this).apply {
            text = "MarkShare\nAntarmuka kamera terinspirasi dari Samsung Camera. Ketersediaan fitur ditentukan oleh perangkat."
            textSize = 14f
            setTextColor(Color.LTGRAY)
            setPadding(0, dp(12), 0, dp(20))
        })
        scroll.addView(content)
        page.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        setContentView(page)
    }

    private fun addSection(parent: LinearLayout, title: String) {
        parent.addView(TextView(this).apply {
            text = title
            textSize = 12f
            letterSpacing = 0.12f
            setTextColor(Color.rgb(255, 211, 106))
            setPadding(0, dp(24), 0, dp(8))
        })
    }

    private fun addSwitch(
        parent: LinearLayout,
        title: String,
        summary: String,
        key: String,
        defaultValue: Boolean,
        onChanged: ((Boolean) -> Unit)? = null
    ) {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(14), 0, dp(14))
        }
        val labels = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        labels.addView(TextView(this).apply {
            text = title
            textSize = 16f
            setTextColor(Color.WHITE)
        })
        labels.addView(TextView(this).apply {
            text = summary
            textSize = 12f
            setTextColor(Color.LTGRAY)
            setPadding(0, dp(4), dp(8), 0)
        })
        row.addView(labels, LinearLayout.LayoutParams(0, -2, 1f))
        val toggle = SwitchMaterial(this).apply {
            isChecked = preferences.getBoolean(key, defaultValue)
            setOnCheckedChangeListener { _, checked ->
                preferences.edit().putBoolean(key, checked).apply()
                onChanged?.invoke(checked)
            }
        }
        row.addView(toggle)
        parent.addView(row)
        val divider = android.view.View(this).apply { setBackgroundColor(0x33FFFFFF) }
        parent.addView(divider, LinearLayout.LayoutParams(-1, dp(1)))
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()
}
