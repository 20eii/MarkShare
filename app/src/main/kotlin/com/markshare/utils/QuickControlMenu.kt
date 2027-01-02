package com.markshare.utils

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.util.TypedValue
import android.view.Gravity
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView

data class QuickControlChoice(
    val label: String,
    val selected: Boolean = false,
    val enabled: Boolean = true,
    val iconRes: Int,
    val badge: String? = null,
    val action: () -> Unit
)

object QuickControlMenu {
    private const val SAMSUNG_SELECTED = 0xffffcb0c.toInt()

    fun render(
        context: Context,
        container: LinearLayout,
        choices: List<QuickControlChoice>,
        onUnavailable: (() -> Unit)? = null
    ) {
        container.removeAllViews()
        val density = context.resources.displayMetrics.density
        val selectableBackground = TypedValue().also {
            context.theme.resolveAttribute(android.R.attr.selectableItemBackgroundBorderless, it, true)
        }.resourceId

        choices.forEach { choice ->
            val item = FrameLayout(context).apply {
                layoutParams = LinearLayout.LayoutParams((46f * density).toInt(), (46f * density).toInt()).also {
                    val side = (1f * density).toInt()
                    it.setMargins(side, 0, side, 0)
                }
                isClickable = true
                isFocusable = true
                isEnabled = choice.enabled
                contentDescription = choice.label
                alpha = if (choice.enabled) 1f else 0.36f
                if (selectableBackground != 0) setBackgroundResource(selectableBackground)
                setOnClickListener {
                    if (choice.enabled) choice.action() else onUnavailable?.invoke()
                }
            }
            val icon = ImageView(context).apply {
                layoutParams = FrameLayout.LayoutParams((40f * density).toInt(), (40f * density).toInt(), Gravity.CENTER)
                scaleType = ImageView.ScaleType.FIT_XY
                setImageResource(choice.iconRes)
                if (choice.selected) imageTintList = ColorStateList.valueOf(SAMSUNG_SELECTED)
            }
            item.addView(icon)
            choice.badge?.takeIf { it.isNotBlank() }?.let { badgeText ->
                val badge = TextView(context).apply {
                    layoutParams = FrameLayout.LayoutParams(
                        FrameLayout.LayoutParams.WRAP_CONTENT,
                        (13f * density).toInt(),
                        Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
                    )
                    text = badgeText
                    textSize = 7.5f
                    maxLines = 1
                    gravity = Gravity.CENTER
                    setTextColor(Color.WHITE)
                    typeface = android.graphics.Typeface.DEFAULT_BOLD
                    setShadowLayer(2f * density, 0f, density, Color.BLACK)
                    importantForAccessibility = android.view.View.IMPORTANT_FOR_ACCESSIBILITY_NO
                }
                item.addView(badge)
            }
            container.addView(item)
        }
    }
}