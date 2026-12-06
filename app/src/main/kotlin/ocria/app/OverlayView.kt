package ocria.app

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.view.View
import ocria.TextLine

/**
 * Page preview with the detected line boxes drawn over it. Boxes arrive in page points; the
 * bitmap is the page render, so the scale is view width / page width.
 */
class OverlayView(context: android.content.Context) : View(context) {

    private var bitmap: Bitmap? = null
    private var lines: List<TextLine> = emptyList()
    private var pageWidth = 1.0
    private var pageHeight = 1.0
    var showBoxes = true
        set(value) { field = value; invalidate() }

    private val bitmapPaint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val boxPaint = Paint().apply {
        style = Paint.Style.STROKE
        strokeWidth = 2.5f
        color = Color.rgb(59, 130, 246)
    }
    private val lowConfPaint = Paint().apply {
        style = Paint.Style.STROKE
        strokeWidth = 2.5f
        color = Color.rgb(220, 38, 38)
    }

    fun setPage(bmp: Bitmap, pageW: Double, pageH: Double, lines: List<TextLine>) {
        this.bitmap = bmp
        this.pageWidth = pageW.coerceAtLeast(1.0)
        this.pageHeight = pageH.coerceAtLeast(1.0)
        this.lines = lines
        invalidate()
    }

    fun setLines(l: List<TextLine>) {
        lines = l
        invalidate()
    }

    private fun scale(): Pair<Float, Float> {
        val bmp = bitmap ?: return 0f to 0f
        val sx = width.toFloat() / bmp.width
        val sy = height.toFloat() / bmp.height
        val s = minOf(sx, sy)
        return s to s
    }

    private fun offset(): Pair<Float, Float> {
        val bmp = bitmap ?: return 0f to 0f
        val (s, _) = scale()
        return (width - bmp.width * s) / 2f to (height - bmp.height * s) / 2f
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val bmp = bitmap ?: run {
            canvas.drawColor(Color.WHITE)
            return
        }
        val (s, _) = scale()
        val (ox, oy) = offset()
        canvas.drawColor(Color.rgb(245, 245, 245))
        canvas.save()
        canvas.translate(ox, oy)
        canvas.scale(s, s)
        canvas.drawBitmap(bmp, 0f, 0f, bitmapPaint)
        canvas.restore()

        if (!showBoxes) return
        val pxPerPointX = (bmp.width * s) / pageWidth
        val pxPerPointY = (bmp.height * s) / pageHeight
        for (l in lines) {
            val r = RectF(
                (ox + l.bbox.x * pxPerPointX).toFloat(),
                (oy + l.bbox.y * pxPerPointY).toFloat(),
                (ox + (l.bbox.x + l.bbox.w) * pxPerPointX).toFloat(),
                (oy + (l.bbox.y + l.bbox.h) * pxPerPointY).toFloat(),
            )
            val lowConf = l.confidence != null && l.confidence < 0.75
            canvas.drawRect(r, if (lowConf) lowConfPaint else boxPaint)
        }
    }
}
