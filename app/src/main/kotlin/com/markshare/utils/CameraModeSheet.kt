package com.markshare.utils

import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.widget.LinearLayout
import android.widget.TextView
import androidx.fragment.app.Fragment
import com.google.android.material.bottomsheet.BottomSheetDialog

object CameraModeSheet {
    fun show(fragment: Fragment, activeMode: String, onSelect: (String) -> Unit) {
        val context = fragment.requireContext()
        val dialog = BottomSheetDialog(context)
        val root = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(context, 20), dp(context, 20), dp(context, 20), dp(context, 28))
            setBackgroundColor(Color.rgb(18, 19, 22))
        }
        root.addView(TextView(context).apply {
            text = "Mode kamera"
            textSize = 20f
            setTextColor(Color.WHITE)
            typeface = Typeface.DEFAULT_BOLD
            setPadding(0, 0, 0, dp(context, 5))
        })
        root.addView(TextView(context).apply {
            text = "Pilih mode pemotretan"
            textSize = 13f
            setTextColor(Color.LTGRAY)
            setPadding(0, 0, 0, dp(context, 18))
        })

        val rows = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
        }
        val available = listOf(
            Triple("Foto", "Ambil foto", "photo"),
            Triple("Video", "Rekam video", "video")
        )
        val unavailable = listOf(
            "Potret" to "Efek latar belakang",
            "Pro" to "Kontrol manual",
            "Panorama" to "Foto sudut lebar",
            "Gerak lambat" to "Slow motion"
        )

        fun tile(title: String, summary: String, enabled: Boolean, selected: Boolean, action: () -> Unit): LinearLayout {
            val card = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(context, 14), dp(context, 13), dp(context, 14), dp(context, 13))
                background = GradientDrawable().apply {
                    setColor(if (selected) Color.rgb(55, 48, 31) else Color.rgb(38, 40, 44))
                    cornerRadius = dp(context, 14).toFloat()
                    if (selected) setStroke(dp(context, 1), Color.rgb(255, 211, 106))
                }
                alpha = if (enabled) 1f else 0.48f
                isEnabled = enabled
                setOnClickListener { if (enabled) { dialog.dismiss(); action() } }
            }
            card.addView(TextView(context).apply {
                text = title
                textSize = 15f
                setTextColor(if (selected) Color.rgb(255, 211, 106) else Color.WHITE)
                typeface = if (selected) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
            })
            card.addView(TextView(context).apply {
                text = summary
                textSize = 11f
                setTextColor(Color.LTGRAY)
                setPadding(0, dp(context, 4), 0, 0)
            })
            return card
        }

        val grid = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
        }
        for (index in available.indices step 2) {
            val line = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
            }
            for (itemIndex in index until minOf(index + 2, available.size)) {
                val item = available[itemIndex]
                val card = tile(item.first, item.second, true, activeMode == item.third) {
                    onSelect(item.third)
                }
                val params = LinearLayout.LayoutParams(0, dp(context, 76), 1f)
                if (itemIndex == index) params.marginEnd = dp(context, 7)
                line.addView(card, params)
            }
            grid.addView(line)
            if (index + 2 < available.size) {
                grid.addView(android.view.View(context), LinearLayout.LayoutParams(1, dp(context, 8)))
            }
        }
        rows.addView(grid)
        rows.addView(TextView(context).apply {
            text = "MODE LAIN"
            textSize = 11f
            letterSpacing = 0.12f
            setTextColor(Color.rgb(255, 211, 106))
            setPadding(0, dp(context, 22), 0, dp(context, 9))
        })
        val unavailableGrid = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
        }
        for (index in unavailable.indices step 2) {
            val line = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
            }
            for (itemIndex in index until minOf(index + 2, unavailable.size)) {
                val item = unavailable[itemIndex]
                val card = tile(item.first, "Segera hadir · ${item.second}", false, false) {}
                val params = LinearLayout.LayoutParams(0, dp(context, 76), 1f)
                if (itemIndex == index) params.marginEnd = dp(context, 7)
                line.addView(card, params)
            }
            unavailableGrid.addView(line)
            if (index + 2 < unavailable.size) {
                unavailableGrid.addView(android.view.View(context), LinearLayout.LayoutParams(1, dp(context, 8)))
            }
        }
        rows.addView(unavailableGrid)
        root.addView(rows)
        dialog.setContentView(root)
        dialog.show()
    }

    private fun dp(context: android.content.Context, value: Int): Int =
        (value * context.resources.displayMetrics.density).toInt()
}
