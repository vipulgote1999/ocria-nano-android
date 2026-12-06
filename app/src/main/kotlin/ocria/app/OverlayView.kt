package ocria.app

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.View
import ocria.TextLine

/**
 * The parsed page with the model's line boxes drawn over it. Boxes are semantic: accent for a
 * confident reading, caution for a low-confidence one. Double-tap toggles the layer, so the page
 * can be read without it.
 */
class OverlayView(context: Context) : View(context) {

    private val palette = Design.palette(context)
    private var bitmap: Bitmap? = null
    private var lines: List<TextLine> = emptyList()
    private var pageWidth = 1.0
    private var pageHeight = 1.0
    private val clipPath = Path()
    private val pageRect = RectF()
    private val boxRect = RectF()

    var onDoubleTap: (() -> Unit)? = null

    var showBoxes = true
        set(value) {
            field = value
            invalidate()
        }

    private val pagePaint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = Design.dp(context, 1).toFloat()
        color = palette.hairline
    }
    private val confidentStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = Design.dp(context, 1.25f).toFloat()
        color = palette.accent
    }
    private val confidentFill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Design.tintOver(palette.accent, 0.10f)
    }
    private val unsureStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = Design.dp(context, 1.25f).toFloat()
        color = palette.caution
    }
    private val unsureFill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Design.tintOver(palette.caution, 0.12f)
    }
    private val surfacePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = palette.surface }

    private val gestures = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDoubleTap(e: MotionEvent): Boolean {
            showBoxes = !showBoxes
            onDoubleTap?.invoke()
            return true
        }
    })

    fun setPage(bmp: Bitmap, pageW: Double, pageH: Double, l: List<TextLine>) {
        bitmap = bmp
        pageWidth = pageW.coerceAtLeast(1.0)
        pageHeight = pageH.coerceAtLeast(1.0)
        lines = l
        invalidate()
    }

    fun clear() {
        bitmap = null
        lines = emptyList()
        invalidate()
    }

    fun setLines(l: List<TextLine>) {
        lines = l
        invalidate()
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        gestures.onTouchEvent(event)
        if (event.actionMasked == MotionEvent.ACTION_DOWN) performClick()
        // consume: the page sits in a ScrollView, which would otherwise take the double-tap
        return true
    }

    override fun performClick(): Boolean = super.performClick()

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val bmp = bitmap ?: return
        val radius = Design.dp(context, 16).toFloat()

        clipPath.reset()
        clipPath.addRoundRect(0f, 0f, width.toFloat(), height.toFloat(), radius, radius, Path.Direction.CW)
        canvas.save()
        canvas.clipPath(clipPath)

        val scale = minOf(width.toFloat() / bmp.width, height.toFloat() / bmp.height)
        val drawW = bmp.width * scale
        val drawH = bmp.height * scale
        val ox = (width - drawW) / 2f
        val oy = (height - drawH) / 2f

        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), surfacePaint)
        pageRect.set(ox, oy, ox + drawW, oy + drawH)
        canvas.drawBitmap(bmp, null, pageRect, pagePaint)
        canvas.drawRect(pageRect, borderPaint)

        if (showBoxes) {
            val pxX = drawW / pageWidth
            val pxY = drawH / pageHeight
            for (line in lines) {
                boxRect.set(
                    (ox + line.bbox.x * pxX).toFloat(),
                    (oy + line.bbox.y * pxY).toFloat(),
                    (ox + (line.bbox.x + line.bbox.w) * pxX).toFloat(),
                    (oy + (line.bbox.y + line.bbox.h) * pxY).toFloat(),
                )
                val unsure = line.confidence != null && line.confidence < 0.75
                canvas.drawRoundRect(boxRect, 2f, 2f, if (unsure) unsureFill else confidentFill)
                canvas.drawRoundRect(boxRect, 2f, 2f, if (unsure) unsureStroke else confidentStroke)
            }
        }
        canvas.restore()
    }
}
