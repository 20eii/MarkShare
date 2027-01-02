package com.markshare.utils

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.util.TypedValue
import android.view.Gravity
import android.widget.LinearLayout
import android.widget.TextView

data class QuickControlChoice(
    val label: String,
    val selected: Boolean = false,
    val enabled: Boolean = true,
    val action: () -> Unit
)

object QuickControlMenu {
    fun render(
        context: Context,
        container: LinearLayout,
        choices: List<QuickControlChoice>,
        onUnavailable: (() -> Unit)? = null
    ) {
        container.removeAllViews()
        val density = context.resources.displayMetrics.density
        val selectableBackground = TypedValue().also {
            context.theme.resolveAttribute(
                android.R.attr.selectableItemBackgroundBorderless,
                it,
                true
            )
        }.resourceId

        choices.forEach { choice ->
            val item = TextView(context).apply {
                layoutParams = LinearLayout.LayoutParams(
                    (58f * density).toInt(),
                    (46f * density).toInt()
                )
                gravity = Gravity.CENTER
                text = choice.label
                textSize = 12f
                maxLines = 1
                setTextColor(Color.WHITE)
                alpha = when {
                    !choice.enabled -> 0.36f
                    choice.selected -> 1f
                    else -> 0.78f
                }
                typeface = if (choice.selected) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
                isClickable = true
                isFocusable = true
                contentDescription = choice.label
                if (selectableBackground != 0) setBackgroundResource(selectableBackground)
                setOnClickListener {
                    if (choice.enabled) choice.action() else onUnavailable?.invoke()
                }
            }
            container.addView(item)
        }
    }
}
