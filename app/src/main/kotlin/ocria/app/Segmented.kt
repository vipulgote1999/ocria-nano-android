package ocria.app

import android.content.Context
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView

/**
 * Three-segment control. Selected segment is a solid ink pill on the paper ground;
 * unselected segments are muted text, so state is readable without colour alone.
 */
class Segmented(context: Context, labels: List<String>, private val onSelect: (Int) -> Unit) :
    LinearLayout(context) {

    private val palette = Design.palette(context)
    private val segments = ArrayList<TextView>()
    private var selected = 0

    init {
        orientation = HORIZONTAL
        background = Design.fill(palette.codeSurface, Design.dp(context, 10))
        setPadding(Design.dp(context, 3), Design.dp(context, 3), Design.dp(context, 3), Design.dp(context, 3))
        for ((i, label) in labels.withIndex()) {
            val tv = TextView(context).apply {
                text = label
                gravity = Gravity.CENTER
                style(13f, palette.muted, Design.medium)
                setPadding(Design.dp(context, 8), Design.dp(context, 9), Design.dp(context, 8), Design.dp(context, 9))
                isClickable = true
                isFocusable = true
                setOnClickListener {
                    if (selected != i) {
                        select(i)
                        onSelect(i)
                    }
                }
            }
            segments.add(tv)
            addView(tv, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        }
        select(0)
    }

    fun select(index: Int) {
        selected = index
        for ((i, tv) in segments.withIndex()) {
            if (i == index) {
                tv.background = Design.fill(palette.ink, Design.dp(context, 8))
                tv.setTextColor(palette.surface)
            } else {
                tv.background = null
                tv.setTextColor(palette.muted)
            }
        }
    }

    override fun setEnabled(enabled: Boolean) {
        super.setEnabled(enabled)
        for (tv in segments) tv.isEnabled = enabled
        alpha = if (enabled) 1f else 0.5f
    }
}

/** A small pill used for metadata (page size, box toggle, timings, counts). */
class Chip(context: Context, label: String, private val onTap: (() -> Unit)? = null) : TextView(context) {

    private val palette = Design.palette(context)
    var active: Boolean = false
        set(value) {
            field = value
            paint()
        }

    init {
        text = label
        gravity = Gravity.CENTER
        style(11f, palette.muted, Design.medium, 0.02f)
        val padH = Design.dp(context, 10)
        val padV = Design.dp(context, 5)
        setPadding(padH, padV, padH, padV)
        if (onTap != null) {
            isClickable = true
            isFocusable = true
            minimumHeight = Design.dp(context, 40)
            gravity = Gravity.CENTER
            setOnClickListener { onTap() }
        }
        paint()
    }

    private fun paint() {
        if (onTap != null) {
            background = Design.ripple(
                context, if (active) palette.ink else palette.surface,
                Design.dp(context, 999), Design.tintOver(palette.ink, 0.08f),
            )
            setTextColor(if (active) palette.surface else palette.ink)
        } else {
            background = Design.fill(palette.codeSurface, Design.dp(context, 999))
            setTextColor(palette.muted)
        }
    }
}

/** Hairline divider. */
class Rule(context: Context) : View(context) {
    init {
        setBackgroundColor(Design.palette(context).hairline)
    }
}

internal fun Context.sp(v: Float): Float =
    TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, v, resources.displayMetrics)
