package ocria.app

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.view.View

/**
 * Authored empty-state mark: a page with ruled text and two detection boxes on it — the product's
 * own idea, drawn at one stroke weight instead of borrowed from an icon set.
 */
class PageGlyph(context: Context, private val sizeDp: Int = 72) : View(context) {

    private val palette = Design.palette(context)
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = Design.dp(context, 1.5f).toFloat()
        color = palette.hairline
        strokeCap = Paint.Cap.ROUND
    }
    private val accent = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = Design.dp(context, 1.5f).toFloat()
        color = palette.accent
        strokeCap = Paint.Cap.ROUND
    }
    private val accentFill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Design.tintOver(palette.accent, 0.10f)
    }
    private val path = Path()
    private val rect = RectF()

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val size = Design.dp(context, sizeDp)
        setMeasuredDimension(size, size)
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        val pad = Design.dp(context, 6).toFloat()
        val pageW = w * 0.62f
        val pageH = h * 0.86f
        val left = (w - pageW) / 2
        val top = (h - pageH) / 2

        rect.set(left, top, left + pageW, top + pageH)
        val radius = Design.dp(context, 4).toFloat()
        path.reset()
        path.addRoundRect(rect, radius, radius, Path.Direction.CW)
        canvas.drawPath(path, stroke)

        // ruled lines
        val lineLeft = rect.left + pad
        val lineRight = rect.right - pad
        var y = rect.top + pad * 1.6f
        val lineGap = (pageH - pad * 3) / 7f
        for (i in 0 until 5) {
            val end = if (i % 2 == 0) lineRight else lineRight - pageW * 0.22f
            canvas.drawLine(lineLeft, y, end, y, stroke)
            y += lineGap
        }

        // two detection boxes over the text
        val box1 = RectF(lineLeft - pad * 0.3f, rect.top + pad * 1.3f, lineRight + pad * 0.3f, rect.top + pad * 2.4f)
        canvas.drawRoundRect(box1, 2f, 2f, accentFill)
        canvas.drawRoundRect(box1, 2f, 2f, accent)

        val box2Top = rect.top + pad * 1.6f + lineGap * 3 - pad * 0.55f
        val box2 = RectF(lineLeft - pad * 0.3f, box2Top, lineLeft + (lineRight - lineLeft) * 0.55f, box2Top + pad * 1.2f)
        canvas.drawRoundRect(box2, 2f, 2f, accentFill)
        canvas.drawRoundRect(box2, 2f, 2f, accent)
    }
}
