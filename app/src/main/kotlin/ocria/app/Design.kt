package ocria.app

import android.content.Context
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.content.res.ColorStateList
import android.util.TypedValue
import android.widget.TextView

/**
 * Design tokens for the app: one paper/ink palette, a 4-10-16 radius scale (plus pills), a
 * 4-8-12-16-24-32 spacing scale, four type roles. See DESIGN.md.
 */
object Design {

    data class Palette(
        val paper: Int,
        val surface: Int,
        val ink: Int,
        val muted: Int,
        val hairline: Int,
        val accent: Int,
        val caution: Int,
        val danger: Int,
        val dangerSurface: Int,
        val codeSurface: Int,
    )

    private val light = Palette(
        paper = 0xFFF6F5F2.toInt(),
        surface = 0xFFFFFFFF.toInt(),
        ink = 0xFF121317.toInt(),
        muted = 0xFF6B6E76.toInt(),
        hairline = 0xFFE4E1DA.toInt(),
        accent = 0xFF1F5AE0.toInt(),
        caution = 0xFFB47500.toInt(),
        danger = 0xFFB3261E.toInt(),
        dangerSurface = 0xFFFDECEA.toInt(),
        codeSurface = 0xFFF2F1ED.toInt(),
    )

    private val dark = Palette(
        paper = 0xFF141517.toInt(),
        surface = 0xFF1C1D21.toInt(),
        ink = 0xFFF2F1EE.toInt(),
        muted = 0xFF9EA1A9.toInt(),
        hairline = 0xFF2E3036.toInt(),
        accent = 0xFF7CA0FF.toInt(),
        caution = 0xFFE0A343.toInt(),
        danger = 0xFFFF8A80.toInt(),
        dangerSurface = 0xFF3A1F1D.toInt(),
        codeSurface = 0xFF232428.toInt(),
    )

    fun palette(context: Context): Palette {
        val night = (context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
            Configuration.UI_MODE_NIGHT_YES
        return if (night) dark else light
    }

    // ---------------------------------------------------------------- metrics

    fun dp(context: Context, value: Float): Int =
        (value * context.resources.displayMetrics.density + 0.5f).toInt()

    fun dp(context: Context, value: Int): Int = dp(context, value.toFloat())

    fun spToPx(context: Context, value: Float): Float =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, value, context.resources.displayMetrics)

    // ----------------------------------------------------------------- shapes

    fun fill(color: Int, radiusPx: Int, strokePx: Int = 0, strokeColor: Int = 0): GradientDrawable =
        GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            setColor(color)
            cornerRadius = radiusPx.toFloat()
            if (strokePx > 0) setStroke(strokePx, strokeColor)
        }

    /** Filled shape with a pressed-state ripple (native press feedback, no custom animation). */
    fun ripple(context: Context, fillColor: Int, radiusPx: Int, rippleColor: Int): RippleDrawable =
        RippleDrawable(
            ColorStateList.valueOf(rippleColor),
            fill(fillColor, radiusPx),
            fill(Color.WHITE, radiusPx),
        )

    fun tintOver(color: Int, alpha: Float): Int = Color.argb(
        (alpha * 255).toInt(),
        Color.red(color), Color.green(color), Color.blue(color),
    )

    // ------------------------------------------------------------------- type

    val sans: Typeface = Typeface.create("sans-serif", Typeface.NORMAL)
    val medium: Typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    val mono: Typeface = Typeface.create("monospace", Typeface.NORMAL)

}

/** Applies one of the four type roles to a TextView. */
internal fun TextView.style(
    sizeSp: Float,
    color: Int,
    face: Typeface = Design.sans,
    spacing: Float = 0f,
): TextView {
    setTextSize(TypedValue.COMPLEX_UNIT_SP, sizeSp)
    setTextColor(color)
    typeface = face
    if (spacing != 0f) letterSpacing = spacing
    return this
}
