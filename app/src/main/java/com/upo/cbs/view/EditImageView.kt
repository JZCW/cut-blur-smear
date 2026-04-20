package com.upo.cbs.view

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PointF
import android.graphics.RectF
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Custom image editing view supporting zoom/pan display and three edit modes:
 * CROP – draggable crop handles overlay
 * BLUR – mosaic/pixelate brush applied directly to the bitmap
 * SMEAR – color paint brush applied directly to the bitmap
 */
class EditImageView @JvmOverloads constructor(
    context: Context, attrs: AttributeSet? = null
) : View(context, attrs) {

    // ── Edit modes ────────────────────────────────────────────────────────────
    enum class EditMode { NONE, CROP, BLUR, SMEAR }

    // ── Public properties ─────────────────────────────────────────────────────
    var editMode: EditMode = EditMode.NONE
        set(value) {
            field = value
            initModeState()
            invalidate()
        }

    var blurBrushSize: Float = 60f   // radius in bitmap pixels
    var smearBrushSize: Float = 30f  // radius in bitmap pixels
    var smearColor: Int = Color.BLACK

    // ── Internal state ────────────────────────────────────────────────────────
    private var workingBitmap: Bitmap? = null
    private val undoStack = ArrayDeque<Bitmap>()
    private val maxUndoDepth = 15

    /** Bitmap saved when a blur/smear session begins, used for Cancel. */
    private var sessionSnapshot: Bitmap? = null

    // Matrix mapping bitmap coords → screen coords
    private val imageMatrix = Matrix()
    private val imageMatrixInverse = Matrix()

    // ── Crop state ────────────────────────────────────────────────────────────
    private var cropRect = RectF()
    private var dragHandle = CropHandle.NONE
    private val handleTouchRadius: Float = 36f * resources.displayMetrics.density
    private val minCropSizePx = 50f

    // ── Gesture tracking ──────────────────────────────────────────────────────
    private var gestureActive = false
    private var lastBitmapX = 0f
    private var lastBitmapY = 0f

    // Brush cursor position in screen coords (BLUR mode)
    private var brushScreenX = -1f
    private var brushScreenY = -1f

    // Pan tracking
    private var lastPanX = 0f
    private var lastPanY = 0f

    private val scaleDetector = ScaleGestureDetector(context,
        object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScale(detector: ScaleGestureDetector): Boolean {
                imageMatrix.postScale(
                    detector.scaleFactor, detector.scaleFactor,
                    detector.focusX, detector.focusY
                )
                imageMatrix.invert(imageMatrixInverse)
                invalidate()
                return true
            }
        })

    // ── Paints ────────────────────────────────────────────────────────────────
    private val cropOverlayPaint = Paint().apply {
        color = 0x99000000.toInt(); style = Paint.Style.FILL
    }
    private val cropBorderPaint = Paint().apply {
        color = Color.WHITE; style = Paint.Style.STROKE
        strokeWidth = 1.5f * resources.displayMetrics.density; isAntiAlias = true
    }
    private val cropGridPaint = Paint().apply {
        color = 0xAAFFFFFF.toInt(); style = Paint.Style.STROKE
        strokeWidth = 0.7f * resources.displayMetrics.density; isAntiAlias = true
    }
    private val cropHandlePaint = Paint().apply {
        color = Color.WHITE; style = Paint.Style.FILL; isAntiAlias = true
    }
    private val blurCursorFillPaint = Paint().apply {
        color = 0x33FFFFFF; style = Paint.Style.FILL; isAntiAlias = true
    }
    private val blurCursorStrokePaint = Paint().apply {
        color = Color.WHITE; style = Paint.Style.STROKE
        strokeWidth = 1.5f * resources.displayMetrics.density; isAntiAlias = true
    }
    private val smearPaint = Paint().apply {
        style = Paint.Style.STROKE
        strokeJoin = Paint.Join.ROUND; strokeCap = Paint.Cap.ROUND; isAntiAlias = true
    }

    // ── Public API ────────────────────────────────────────────────────────────

    fun setBitmap(bitmap: Bitmap) {
        workingBitmap = bitmap.copy(Bitmap.Config.ARGB_8888, true)
        undoStack.clear()
        sessionSnapshot = null
        post { initMatrix(); invalidate() }
    }

    fun getBitmap(): Bitmap? = workingBitmap

    /** Commit crop region and replace working bitmap. */
    fun applyCrop() {
        val bmp = workingBitmap ?: return
        val l = cropRect.left.toInt().coerceIn(0, bmp.width - 1)
        val t = cropRect.top.toInt().coerceIn(0, bmp.height - 1)
        val r = cropRect.right.toInt().coerceIn(l + 1, bmp.width)
        val b = cropRect.bottom.toInt().coerceIn(t + 1, bmp.height)
        pushUndo(bmp)
        workingBitmap = Bitmap.createBitmap(bmp, l, t, r - l, b - t)
        editMode = EditMode.NONE
        post { initMatrix(); invalidate() }
    }

    /** Discard current tool session (restore session snapshot for blur/smear). */
    fun cancelTool() {
        sessionSnapshot?.let { snap ->
            workingBitmap = snap.copy(snap.config ?: Bitmap.Config.ARGB_8888, true)
            // Remove the undo entry pushed at session start
            if (undoStack.isNotEmpty()) undoStack.removeLast()
        }
        sessionSnapshot = null
        brushScreenX = -1f; brushScreenY = -1f
        editMode = EditMode.NONE
        invalidate()
    }

    fun undo() {
        if (undoStack.isEmpty()) return
        workingBitmap = undoStack.removeLast()
        post { initMatrix(); invalidate() }
    }

    fun canUndo(): Boolean = undoStack.isNotEmpty()

    // ── Initialisation ────────────────────────────────────────────────────────

    private fun initMatrix() {
        val bmp = workingBitmap ?: return
        if (width == 0 || height == 0) return
        val scale = min(width.toFloat() / bmp.width, height.toFloat() / bmp.height)
        val dx = (width - bmp.width * scale) / 2f
        val dy = (height - bmp.height * scale) / 2f
        imageMatrix.setScale(scale, scale)
        imageMatrix.postTranslate(dx, dy)
        imageMatrix.invert(imageMatrixInverse)
    }

    private fun initModeState() {
        val bmp = workingBitmap ?: return
        when (editMode) {
            EditMode.CROP -> cropRect.set(0f, 0f, bmp.width.toFloat(), bmp.height.toFloat())
            EditMode.BLUR, EditMode.SMEAR -> {
                gestureActive = false
                sessionSnapshot = bmp.copy(bmp.config ?: Bitmap.Config.ARGB_8888, true)
                pushUndo(bmp)   // undo will restore pre-session state
            }
            EditMode.NONE -> {}
        }
    }

    // ── Drawing ───────────────────────────────────────────────────────────────

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (workingBitmap != null) initMatrix()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val bmp = workingBitmap ?: return
        canvas.drawBitmap(bmp, imageMatrix, null)
        when (editMode) {
            EditMode.CROP -> drawCropOverlay(canvas)
            EditMode.BLUR -> drawBlurCursor(canvas)
            else -> {}
        }
    }

    private fun drawCropOverlay(canvas: Canvas) {
        val screen = RectF()
        bitmapRectToScreen(cropRect, screen)
        val vw = width.toFloat(); val vh = height.toFloat()

        // Dimmed outside areas
        canvas.drawRect(0f, 0f, vw, screen.top, cropOverlayPaint)
        canvas.drawRect(0f, screen.bottom, vw, vh, cropOverlayPaint)
        canvas.drawRect(0f, screen.top, screen.left, screen.bottom, cropOverlayPaint)
        canvas.drawRect(screen.right, screen.top, vw, screen.bottom, cropOverlayPaint)

        // Border
        canvas.drawRect(screen, cropBorderPaint)

        // Rule-of-thirds grid
        val tw = screen.width() / 3f; val th = screen.height() / 3f
        for (i in 1..2) {
            canvas.drawLine(screen.left + tw * i, screen.top, screen.left + tw * i, screen.bottom, cropGridPaint)
            canvas.drawLine(screen.left, screen.top + th * i, screen.right, screen.top + th * i, cropGridPaint)
        }

        // Corner and edge handles
        val hr = handleTouchRadius * 0.45f
        val cx = (screen.left + screen.right) / 2f
        val cy = (screen.top + screen.bottom) / 2f
        for ((hx, hy) in listOf(
            screen.left to screen.top, screen.right to screen.top,
            screen.left to screen.bottom, screen.right to screen.bottom,
            cx to screen.top, cx to screen.bottom,
            screen.left to cy, screen.right to cy
        )) {
            canvas.drawCircle(hx, hy, hr, cropHandlePaint)
        }
    }

    private fun drawBlurCursor(canvas: Canvas) {
        if (brushScreenX < 0f) return
        val r = blurBrushSize * currentScale()
        canvas.drawCircle(brushScreenX, brushScreenY, r, blurCursorFillPaint)
        canvas.drawCircle(brushScreenX, brushScreenY, r, blurCursorStrokePaint)
    }

    // ── Touch handling ────────────────────────────────────────────────────────

    override fun onTouchEvent(event: MotionEvent): Boolean {
        scaleDetector.onTouchEvent(event)
        if (event.pointerCount >= 2) return true  // let scale detector handle

        when (editMode) {
            EditMode.NONE -> handlePan(event)
            EditMode.CROP -> handleCrop(event)
            EditMode.BLUR -> handleBlur(event)
            EditMode.SMEAR -> handleSmear(event)
        }
        return true
    }

    private fun handlePan(event: MotionEvent) {
        when (event.action) {
            MotionEvent.ACTION_DOWN -> { lastPanX = event.x; lastPanY = event.y }
            MotionEvent.ACTION_MOVE -> {
                imageMatrix.postTranslate(event.x - lastPanX, event.y - lastPanY)
                imageMatrix.invert(imageMatrixInverse)
                lastPanX = event.x; lastPanY = event.y
                invalidate()
            }
        }
    }

    private fun handleCrop(event: MotionEvent) {
        when (event.action) {
            MotionEvent.ACTION_DOWN -> {
                dragHandle = detectHandle(event.x, event.y)
                val bp = screenToBitmap(event.x, event.y)
                lastBitmapX = bp.x; lastBitmapY = bp.y
            }
            MotionEvent.ACTION_MOVE -> {
                val bp = screenToBitmap(event.x, event.y)
                applyHandleDrag(dragHandle, bp.x - lastBitmapX, bp.y - lastBitmapY)
                lastBitmapX = bp.x; lastBitmapY = bp.y
                invalidate()
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> dragHandle = CropHandle.NONE
        }
    }

    private fun handleBlur(event: MotionEvent) {
        when (event.action) {
            MotionEvent.ACTION_DOWN -> {
                gestureActive = true
                brushScreenX = event.x; brushScreenY = event.y
                applyPixelateAt(event.x, event.y)
                invalidate()
            }
            MotionEvent.ACTION_MOVE -> {
                if (gestureActive) {
                    brushScreenX = event.x; brushScreenY = event.y
                    // Interpolate along the stroke for smooth coverage
                    val bp = screenToBitmap(event.x, event.y)
                    val prev = screenToBitmap(lastPanX, lastPanY)
                    interpolateBlur(prev.x, prev.y, bp.x, bp.y)
                    lastPanX = event.x; lastPanY = event.y
                    invalidate()
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                gestureActive = false
                brushScreenX = -1f; brushScreenY = -1f
                invalidate()
            }
        }
        if (event.action == MotionEvent.ACTION_DOWN) {
            lastPanX = event.x; lastPanY = event.y
        }
    }

    private fun handleSmear(event: MotionEvent) {
        val bmp = workingBitmap ?: return
        val bp = screenToBitmap(event.x, event.y)
        when (event.action) {
            MotionEvent.ACTION_DOWN -> {
                gestureActive = true
                lastBitmapX = bp.x; lastBitmapY = bp.y
                val c = Canvas(bmp)
                smearPaint.color = smearColor
                smearPaint.strokeWidth = smearBrushSize * 2f
                smearPaint.style = Paint.Style.FILL_AND_STROKE
                c.drawCircle(bp.x, bp.y, smearBrushSize, smearPaint)
                invalidate()
            }
            MotionEvent.ACTION_MOVE -> {
                if (gestureActive) {
                    val c = Canvas(bmp)
                    smearPaint.color = smearColor
                    smearPaint.strokeWidth = smearBrushSize * 2f
                    smearPaint.style = Paint.Style.STROKE
                    c.drawLine(lastBitmapX, lastBitmapY, bp.x, bp.y, smearPaint)
                    lastBitmapX = bp.x; lastBitmapY = bp.y
                    invalidate()
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> gestureActive = false
        }
    }

    // ── Crop handle detection and dragging ────────────────────────────────────

    private enum class CropHandle {
        NONE, MOVE,
        TOP_LEFT, TOP, TOP_RIGHT,
        LEFT, RIGHT,
        BOTTOM_LEFT, BOTTOM, BOTTOM_RIGHT
    }

    private fun detectHandle(sx: Float, sy: Float): CropHandle {
        val s = RectF(); bitmapRectToScreen(cropRect, s)
        val r = handleTouchRadius
        val cx = (s.left + s.right) / 2f; val cy = (s.top + s.bottom) / 2f

        if (dist(sx, sy, s.left, s.top) < r)    return CropHandle.TOP_LEFT
        if (dist(sx, sy, s.right, s.top) < r)   return CropHandle.TOP_RIGHT
        if (dist(sx, sy, s.left, s.bottom) < r) return CropHandle.BOTTOM_LEFT
        if (dist(sx, sy, s.right, s.bottom) < r) return CropHandle.BOTTOM_RIGHT
        if (dist(sx, sy, cx, s.top) < r)        return CropHandle.TOP
        if (dist(sx, sy, cx, s.bottom) < r)     return CropHandle.BOTTOM
        if (dist(sx, sy, s.left, cy) < r)       return CropHandle.LEFT
        if (dist(sx, sy, s.right, cy) < r)      return CropHandle.RIGHT
        if (s.contains(sx, sy))                  return CropHandle.MOVE
        return CropHandle.NONE
    }

    private fun applyHandleDrag(handle: CropHandle, dx: Float, dy: Float) {
        val bmp = workingBitmap ?: return
        val bw = bmp.width.toFloat(); val bh = bmp.height.toFloat()
        val min = minCropSizePx
        when (handle) {
            CropHandle.TOP_LEFT -> {
                cropRect.left = (cropRect.left + dx).coerceIn(0f, cropRect.right - min)
                cropRect.top  = (cropRect.top  + dy).coerceIn(0f, cropRect.bottom - min)
            }
            CropHandle.TOP_RIGHT -> {
                cropRect.right = (cropRect.right + dx).coerceIn(cropRect.left + min, bw)
                cropRect.top   = (cropRect.top   + dy).coerceIn(0f, cropRect.bottom - min)
            }
            CropHandle.BOTTOM_LEFT -> {
                cropRect.left   = (cropRect.left   + dx).coerceIn(0f, cropRect.right - min)
                cropRect.bottom = (cropRect.bottom + dy).coerceIn(cropRect.top + min, bh)
            }
            CropHandle.BOTTOM_RIGHT -> {
                cropRect.right  = (cropRect.right  + dx).coerceIn(cropRect.left + min, bw)
                cropRect.bottom = (cropRect.bottom + dy).coerceIn(cropRect.top + min, bh)
            }
            CropHandle.TOP    -> cropRect.top    = (cropRect.top    + dy).coerceIn(0f, cropRect.bottom - min)
            CropHandle.BOTTOM -> cropRect.bottom = (cropRect.bottom + dy).coerceIn(cropRect.top + min, bh)
            CropHandle.LEFT   -> cropRect.left   = (cropRect.left   + dx).coerceIn(0f, cropRect.right - min)
            CropHandle.RIGHT  -> cropRect.right  = (cropRect.right  + dx).coerceIn(cropRect.left + min, bw)
            CropHandle.MOVE   -> {
                val nl = (cropRect.left + dx).coerceIn(0f, bw - cropRect.width())
                val nt = (cropRect.top  + dy).coerceIn(0f, bh - cropRect.height())
                cropRect.offsetTo(nl, nt)
            }
            CropHandle.NONE -> {}
        }
    }

    // ── Blur / Pixelate ───────────────────────────────────────────────────────

    private fun applyPixelateAt(screenX: Float, screenY: Float) {
        val bmp = workingBitmap ?: return
        val bp = screenToBitmap(screenX, screenY)
        val r = blurBrushSize.toInt()
        val x = (bp.x - r).toInt().coerceIn(0, bmp.width)
        val y = (bp.y - r).toInt().coerceIn(0, bmp.height)
        val w = ((bp.x + r).toInt().coerceIn(0, bmp.width)) - x
        val h = ((bp.y + r).toInt().coerceIn(0, bmp.height)) - y
        if (w <= 0 || h <= 0) return
        val blockSize = max(4, (blurBrushSize / 6f).toInt())
        pixelateRegion(bmp, x, y, w, h, blockSize)
    }

    private fun interpolateBlur(x0: Float, y0: Float, x1: Float, y1: Float) {
        val bmp = workingBitmap ?: return
        val dist = sqrt((x1 - x0) * (x1 - x0) + (y1 - y0) * (y1 - y0))
        val step = blurBrushSize * 0.5f   // step by half-brush each time
        if (dist <= step) { applyPixelateAt(brushScreenX, brushScreenY); return }
        val steps = (dist / step).toInt()
        for (i in 1..steps) {
            val t = i.toFloat() / steps
            val bx = x0 + (x1 - x0) * t
            val by = y0 + (y1 - y0) * t
            val r = blurBrushSize.toInt()
            val lx = (bx - r).toInt().coerceIn(0, bmp.width)
            val ly = (by - r).toInt().coerceIn(0, bmp.height)
            val w = ((bx + r).toInt().coerceIn(0, bmp.width)) - lx
            val h = ((by + r).toInt().coerceIn(0, bmp.height)) - ly
            if (w > 0 && h > 0) pixelateRegion(bmp, lx, ly, w, h, max(4, (blurBrushSize / 6f).toInt()))
        }
    }

    private fun pixelateRegion(bmp: Bitmap, x: Int, y: Int, w: Int, h: Int, blockSize: Int) {
        val pixels = IntArray(w * h)
        bmp.getPixels(pixels, 0, w, x, y, w, h)
        val bs = max(1, blockSize)
        for (bx in 0 until w step bs) {
            for (by in 0 until h step bs) {
                val bw = min(bs, w - bx)
                val bh = min(bs, h - by)
                val color = pixels[by * w + bx]
                for (px in bx until bx + bw)
                    for (py in by until by + bh)
                        pixels[py * w + px] = color
            }
        }
        bmp.setPixels(pixels, 0, w, x, y, w, h)
    }

    // ── Helpers ───────────────────────────────────────────────────────────────

    private fun pushUndo(bmp: Bitmap) {
        if (undoStack.size >= maxUndoDepth) undoStack.removeFirst()
        undoStack.addLast(bmp.copy(bmp.config ?: Bitmap.Config.ARGB_8888, true))
    }

    private fun bitmapRectToScreen(src: RectF, dst: RectF) {
        val pts = floatArrayOf(src.left, src.top, src.right, src.bottom)
        imageMatrix.mapPoints(pts)
        dst.set(pts[0], pts[1], pts[2], pts[3])
    }

    private fun screenToBitmap(sx: Float, sy: Float): PointF {
        val pts = floatArrayOf(sx, sy)
        imageMatrixInverse.mapPoints(pts)
        return PointF(pts[0], pts[1])
    }

    private fun currentScale(): Float {
        val vals = FloatArray(9)
        imageMatrix.getValues(vals)
        return vals[Matrix.MSCALE_X]
    }

    private fun dist(x1: Float, y1: Float, x2: Float, y2: Float): Float {
        val dx = x1 - x2; val dy = y1 - y2
        return sqrt(dx * dx + dy * dy)
    }
}
