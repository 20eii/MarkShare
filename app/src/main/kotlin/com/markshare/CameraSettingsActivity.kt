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
        window.statusBarColor = Color.rgb(16, 17, 20)
        window.navigationBarColor = Color.rgb(16, 17, 20)
        window.decorView.setBackgroundColor(Color.rgb(16, 17, 20))

        val page = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.rgb(16, 17, 20))
        }

        val toolbar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), dp(10), dp(20), dp(10))
        }
        toolbar.addView(TextView(this).apply {
            text = "‹"
            textSize = 38f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            setOnClickListener { finish() }
        }, LinearLayout.LayoutParams(dp(48), dp(52)))

        val heading = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_VERTICAL
        }
        heading.addView(TextView(this).apply {
            text = "Pengaturan"
            textSize = 22f
            setTextColor(Color.WHITE)
        })
        heading.addView(TextView(this).apply {
            text = "Kamera dan video"
            textSize = 12f
            setTextColor(Color.LTGRAY)
        })
        toolbar.addView(heading)
        page.addView(toolbar)

        val scroll = ScrollView(this).apply {
            clipToPadding = false
            isFillViewport = true
        }
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(4), dp(20), dp(32))
        }

        addSection(content, "FOTO")
        addSwitch(
            content,
            "Garis kisi",
            "Tampilkan garis bantu komposisi pada layar kamera.",
            CameraFragment.KEY_GRID,
            false
        )
        addSwitch(
            content,
            "HDR",
            "Aktifkan HDR jika ekstensi kamera perangkat mendukungnya.",
            CameraFragment.KEY_HDR,
            false
        )

        addSection(content, "VIDEO")
        addSwitch(
            content,
            "Garis kisi",
            "Tampilkan garis bantu komposisi saat merekam video.",
            VideoFragment.KEY_GRID,
            false
        )

        addSection(content, "TENTANG")
        content.addView(TextView(this).apply {
            text = "MarkShare\nAntarmuka kamera terinspirasi dari Samsung Camera. Ketersediaan fitur bergantung pada dukungan perangkat."
            textSize = 13f
            setTextColor(Color.LTGRAY)
            setLineSpacing(dp(3).toFloat(), 1f)
            setPadding(0, dp(8), 0, dp(16))
        })

        scroll.addView(content)
        page.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        setContentView(page)
    }

    private fun addSection(parent: LinearLayout, title: String) {
        parent.addView(TextView(this).apply {
            text = title
            textSize = 12f
            letterSpacing = 0.14f
            setTextColor(Color.rgb(255, 211, 106))
            setPadding(0, dp(26), 0, dp(8))
        })
    }

    private fun addSwitch(
        parent: LinearLayout,
        title: String,
        summary: String,
        key: String,
        defaultValue: Boolean
    ) {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(76)
            setPadding(0, dp(12), 0, dp(12))
        }

        val labels = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        labels.addView(TextView(this).apply {
            text = title
            textSize = 16f
            setTextColor(Color.WHITE)
        })
        labels.addView(TextView(this).apply {
            text = summary
            textSize = 12f
            setTextColor(Color.rgb(176, 178, 184))
            setPadding(0, dp(4), dp(12), 0)
        })
        row.addView(labels, LinearLayout.LayoutParams(0, -2, 1f))

        val toggle = SwitchMaterial(this).apply {
            isChecked = preferences.getBoolean(key, defaultValue)
            setOnCheckedChangeListener { _, checked ->
                preferences.edit().putBoolean(key, checked).apply()
            }
        }
        row.addView(toggle)
        row.setOnClickListener { toggle.isChecked = !toggle.isChecked }
        parent.addView(row)

        parent.addView(android.view.View(this).apply {
            setBackgroundColor(0x26FFFFFF)
        }, LinearLayout.LayoutParams(-1, dp(1)))
    }

    private fun dp(value: Int): Int =
        (value * resources.displayMetrics.density).toInt()
}
