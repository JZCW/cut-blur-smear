package com.upo.cbs.view

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.PointF
import android.graphics.RectF
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt
import android.graphics.Path
import kotlin.math.abs

/**
 * Custom image editing view.
 *
 * EditMode.NONE   – zoom/pan only
 * EditMode.CROP   – draggable 8-handle crop overlay; call applyCrop() to commit
 * EditMode.MOSAIC – pixelate brush applied per stroke
 * EditMode.BLUR   – gaussian-like blur brush (scale-down trick) applied per stroke
 * EditMode.PAINT  – color paint brush applied per stroke
 *
 * Each drawing stroke (ACTION_DOWN) automatically pushes the pre-stroke bitmap to undoStack.
 * Undo/Redo is fully supported.
 */
class EditImageView @JvmOverloads constructor(
    context: Context, attrs: AttributeSet? = null
) : View(context, attrs) {

    // ── Edit modes ────────────────────────────────────────────────────────────
    enum class EditMode { NONE, CROP, MOSAIC, BLUR, PAINT, LINE, ARROW, RECT, FILLED_RECT, CIRCLE, FILLED_CIRCLE }

    // ── Public state ──────────────────────────────────────────────────────────
    var editMode: EditMode = EditMode.NONE
        set(value) {
            field = value
            initModeState()
            invalidate()
        }

    var brushSize: Float = 60f       // radius in bitmap pixels (shared by MOSAIC, BLUR, PAINT)
    var paintColor: Int = Color.BLACK

    // ── Internal state ────────────────────────────────────────────────────────
    private var workingBitmap: Bitmap? = null
    private val undoStack = ArrayDeque<Bitmap>()
    private val redoStack = ArrayDeque<Bitmap>()
    private val maxStackDepth = 20

    private val imageMatrix = Matrix()
    private val imageMatrixInverse = Matrix()

    // ── Crop state ────────────────────────────────────────────────────────────
    private var cropRect = RectF()
    private var dragHandle = CropHandle.NONE
    private val handleTouchRadius: Float = 36f * resources.displayMetrics.density
    private val minCropSizePx = 50f

    // ── Gesture tracking ──────────────────────────────────────────────────────
    private var strokeActive = false   // true between ACTION_DOWN and ACTION_UP
    private var lastBitmapX = 0f
    private var lastBitmapY = 0f

    // Brush cursor in screen coords (for MOSAIC / BLUR)
    private var brushScreenX = -1f
    private var brushScreenY = -1f

    private var lastPanX = 0f
    private var lastPanY = 0f

    // ── Shape state ────────────────────────────────────────────────────────────
    private var shapeStartBitmapX = 0f
    private var shapeStartBitmapY = 0f
    private var shapeEndBitmapX = 0f
    private var shapeEndBitmapY = 0f
    private var shapeDragging = false

    private val scaleDetector = ScaleGestureDetector(context,
        object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScale(detector: ScaleGestureDetector): Boolean {
                imageMatrix.postScale(detector.scaleFactor, detector.scaleFactor,
                    detector.focusX, detector.focusY)
                imageMatrix.invert(imageMatrixInverse)
                invalidate()
                return true
            }
        })

    // ── Paints ────────────────────────────────────────────────────────────────
    private val dim = resources.displayMetrics.density

    private val cropOverlayPaint = Paint().apply { color = 0x99000000.toInt(); style = Paint.Style.FILL }
    private val cropBorderPaint  = Paint().apply { color = Color.WHITE; style = Paint.Style.STROKE; strokeWidth = 1.5f * dim; isAntiAlias = true }
    private val cropGridPaint    = Paint().apply { color = 0xAAFFFFFF.toInt(); style = Paint.Style.STROKE; strokeWidth = 0.7f * dim; isAntiAlias = true }
    private val cropHandlePaint  = Paint().apply { color = Color.WHITE; style = Paint.Style.FILL; isAntiAlias = true }
    private val brushCursorFill  = Paint().apply { color = 0x33FFFFFF; style = Paint.Style.FILL; isAntiAlias = true }
    private val brushCursorStroke = Paint().apply { color = Color.WHITE; style = Paint.Style.STROKE; strokeWidth = 1.5f * dim; isAntiAlias = true }
    private val paintBrush = Paint().apply {
        style = Paint.Style.STROKE
        strokeJoin = Paint.Join.ROUND; strokeCap = Paint.Cap.ROUND; isAntiAlias = true
    }
    private val shapePaint = Paint().apply {
        isAntiAlias = true
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }

    // ── Public API ────────────────────────────────────────────────────────────

    fun setBitmap(bitmap: Bitmap) {
        workingBitmap = bitmap.copy(Bitmap.Config.ARGB_8888, true)
        undoStack.clear(); redoStack.clear()
        post { initMatrix(); invalidate() }
    }

    fun getBitmap(): Bitmap? = workingBitmap

    /** Snapshot current crop rect in bitmap coordinates. */
    fun getCropRectSnapshot(): RectF? {
        val bmp = workingBitmap ?: return null
        val l = cropRect.left.coerceIn(0f, bmp.width.toFloat())
        val t = cropRect.top.coerceIn(0f, bmp.height.toFloat())
        val r = cropRect.right.coerceIn(0f, bmp.width.toFloat())
        val b = cropRect.bottom.coerceIn(0f, bmp.height.toFloat())
        if (r - l < 1f || b - t < 1f) return null
        return RectF(l, t, r, b)
    }

    /** Apply crop by bitmap-space rect and keep undo/redo semantics consistent. */
    fun applyCropRect(left: Float, top: Float, right: Float, bottom: Float) {
        val bmp = workingBitmap ?: return
        val clampedLeft = left.coerceIn(0f, bmp.width.toFloat())
        val clampedTop = top.coerceIn(0f, bmp.height.toFloat())
        val clampedRight = right.coerceIn(0f, bmp.width.toFloat())
        val clampedBottom = bottom.coerceIn(0f, bmp.height.toFloat())
        if (clampedRight - clampedLeft < 1f || clampedBottom - clampedTop < 1f) return
        cropRect.set(clampedLeft, clampedTop, clampedRight, clampedBottom)
        applyCrop()
    }

    /** Apply current crop rect and replace working bitmap. Pushes undo entry. */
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

    fun undo() {
        val current = workingBitmap ?: return
        if (undoStack.isEmpty()) return
        pushRedo(current)
        workingBitmap = undoStack.removeLast()
        post { initMatrix(); invalidate() }
    }

    fun redo() {
        val current = workingBitmap ?: return
        if (redoStack.isEmpty()) return
        undoStack.addLast(current.copy(current.config ?: Bitmap.Config.ARGB_8888, true))
        workingBitmap = redoStack.removeLast()
        post { initMatrix(); invalidate() }
    }

    fun canUndo(): Boolean = undoStack.isNotEmpty()
    fun canRedo(): Boolean = redoStack.isNotEmpty()

    // ── Init helpers ──────────────────────────────────────────────────────────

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
            EditMode.LINE, EditMode.ARROW, EditMode.RECT, EditMode.FILLED_RECT,
            EditMode.CIRCLE, EditMode.FILLED_CIRCLE -> {
                shapeDragging = false
            }
            else -> {
                strokeActive = false
                brushScreenX = -1f; brushScreenY = -1f
            }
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
            EditMode.MOSAIC, EditMode.BLUR -> drawBrushCursor(canvas)
            EditMode.LINE, EditMode.ARROW, EditMode.RECT, EditMode.FILLED_RECT,
            EditMode.CIRCLE, EditMode.FILLED_CIRCLE -> {
                if (shapeDragging) drawShapePreview(canvas)
            }
            else -> {}
        }
    }

    private fun drawCropOverlay(canvas: Canvas) {
        val s = RectF(); bitmapRectToScreen(cropRect, s)
        val vw = width.toFloat(); val vh = height.toFloat()
        canvas.drawRect(0f, 0f, vw, s.top, cropOverlayPaint)
        canvas.drawRect(0f, s.bottom, vw, vh, cropOverlayPaint)
        canvas.drawRect(0f, s.top, s.left, s.bottom, cropOverlayPaint)
        canvas.drawRect(s.right, s.top, vw, s.bottom, cropOverlayPaint)
        canvas.drawRect(s, cropBorderPaint)
        val tw = s.width() / 3f; val th = s.height() / 3f
        for (i in 1..2) {
            canvas.drawLine(s.left + tw * i, s.top, s.left + tw * i, s.bottom, cropGridPaint)
            canvas.drawLine(s.left, s.top + th * i, s.right, s.top + th * i, cropGridPaint)
        }
        val hr = handleTouchRadius * 0.45f
        val cx = (s.left + s.right) / 2f; val cy = (s.top + s.bottom) / 2f
        listOf(s.left to s.top, s.right to s.top, s.left to s.bottom, s.right to s.bottom,
               cx to s.top, cx to s.bottom, s.left to cy, s.right to cy
        ).forEach { (hx, hy) -> canvas.drawCircle(hx, hy, hr, cropHandlePaint) }
    }

    private fun drawBrushCursor(canvas: Canvas) {
        if (brushScreenX < 0f) return
        val r = brushSize * currentScale()
        canvas.drawCircle(brushScreenX, brushScreenY, r, brushCursorFill)
        canvas.drawCircle(brushScreenX, brushScreenY, r, brushCursorStroke)
    }

    // ── Touch ─────────────────────────────────────────────────────────────────

    override fun onTouchEvent(event: MotionEvent): Boolean {
        scaleDetector.onTouchEvent(event)
        if (event.pointerCount >= 2) return true
        when (editMode) {
            EditMode.NONE  -> handlePan(event)
            EditMode.CROP  -> handleCrop(event)
            EditMode.MOSAIC -> handleBrush(event, applyFn = ::applyMosaicAt, interpolateFn = ::interpolateMosaic)
            EditMode.BLUR  -> handleBrush(event, applyFn = ::applyGaussianBlurAt, interpolateFn = ::interpolateBlur)
            EditMode.PAINT -> handlePaint(event)
            EditMode.LINE, EditMode.ARROW, EditMode.RECT, EditMode.FILLED_RECT,
            EditMode.CIRCLE, EditMode.FILLED_CIRCLE -> handleShape(event)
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

    /** Generic brush handler for MOSAIC and BLUR tools. */
    private fun handleBrush(
        event: MotionEvent,
        applyFn: (Float, Float) -> Unit,
        interpolateFn: (Float, Float, Float, Float) -> Unit
    ) {
        when (event.action) {
            MotionEvent.ACTION_DOWN -> {
                strokeActive = true
                pushUndo(workingBitmap!!)
                brushScreenX = event.x; brushScreenY = event.y
                lastPanX = event.x; lastPanY = event.y
                applyFn(event.x, event.y)
                invalidate()
            }
            MotionEvent.ACTION_MOVE -> {
                if (strokeActive) {
                    brushScreenX = event.x; brushScreenY = event.y
                    val prevBp = screenToBitmap(lastPanX, lastPanY)
                    val currBp = screenToBitmap(event.x, event.y)
                    interpolateFn(prevBp.x, prevBp.y, currBp.x, currBp.y)
                    lastPanX = event.x; lastPanY = event.y
                    invalidate()
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                strokeActive = false; brushScreenX = -1f; brushScreenY = -1f; invalidate()
            }
        }
    }

    private fun handlePaint(event: MotionEvent) {
        val bmp = workingBitmap ?: return
        val bp = screenToBitmap(event.x, event.y)
        when (event.action) {
            MotionEvent.ACTION_DOWN -> {
                strokeActive = true
                pushUndo(bmp)
                lastBitmapX = bp.x; lastBitmapY = bp.y
                paintBrush.color = paintColor
                paintBrush.strokeWidth = brushSize * 2f
                paintBrush.style = Paint.Style.FILL_AND_STROKE
                Canvas(bmp).drawCircle(bp.x, bp.y, brushSize, paintBrush)
                invalidate()
            }
            MotionEvent.ACTION_MOVE -> {
                if (strokeActive) {
                    paintBrush.color = paintColor
                    paintBrush.strokeWidth = brushSize * 2f
                    paintBrush.style = Paint.Style.STROKE
                    Canvas(bmp).drawLine(lastBitmapX, lastBitmapY, bp.x, bp.y, paintBrush)
                    lastBitmapX = bp.x; lastBitmapY = bp.y
                    invalidate()
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> strokeActive = false
        }
    }

    // ── Crop helpers ──────────────────────────────────────────────────────────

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
        if (dist(sx, sy, s.left,  s.top)    < r) return CropHandle.TOP_LEFT
        if (dist(sx, sy, s.right, s.top)    < r) return CropHandle.TOP_RIGHT
        if (dist(sx, sy, s.left,  s.bottom) < r) return CropHandle.BOTTOM_LEFT
        if (dist(sx, sy, s.right, s.bottom) < r) return CropHandle.BOTTOM_RIGHT
        if (dist(sx, sy, cx,      s.top)    < r) return CropHandle.TOP
        if (dist(sx, sy, cx,      s.bottom) < r) return CropHandle.BOTTOM
        if (dist(sx, sy, s.left,  cy)       < r) return CropHandle.LEFT
        if (dist(sx, sy, s.right, cy)       < r) return CropHandle.RIGHT
        if (s.contains(sx, sy))                   return CropHandle.MOVE
        return CropHandle.NONE
    }

    private fun applyHandleDrag(handle: CropHandle, dx: Float, dy: Float) {
        val bmp = workingBitmap ?: return
        val bw = bmp.width.toFloat(); val bh = bmp.height.toFloat()
        val min = minCropSizePx
        when (handle) {
            CropHandle.TOP_LEFT     -> { cropRect.left  = (cropRect.left  + dx).coerceIn(0f, cropRect.right  - min); cropRect.top    = (cropRect.top    + dy).coerceIn(0f, cropRect.bottom - min) }
            CropHandle.TOP_RIGHT    -> { cropRect.right = (cropRect.right + dx).coerceIn(cropRect.left + min, bw);   cropRect.top    = (cropRect.top    + dy).coerceIn(0f, cropRect.bottom - min) }
            CropHandle.BOTTOM_LEFT  -> { cropRect.left  = (cropRect.left  + dx).coerceIn(0f, cropRect.right  - min); cropRect.bottom = (cropRect.bottom + dy).coerceIn(cropRect.top + min, bh) }
            CropHandle.BOTTOM_RIGHT -> { cropRect.right = (cropRect.right + dx).coerceIn(cropRect.left + min, bw);   cropRect.bottom = (cropRect.bottom + dy).coerceIn(cropRect.top + min, bh) }
            CropHandle.TOP    -> cropRect.top    = (cropRect.top    + dy).coerceIn(0f, cropRect.bottom - min)
            CropHandle.BOTTOM -> cropRect.bottom = (cropRect.bottom + dy).coerceIn(cropRect.top + min, bh)
            CropHandle.LEFT   -> cropRect.left   = (cropRect.left   + dx).coerceIn(0f, cropRect.right  - min)
            CropHandle.RIGHT  -> cropRect.right  = (cropRect.right  + dx).coerceIn(cropRect.left + min, bw)
            CropHandle.MOVE   -> {
                val nl = (cropRect.left + dx).coerceIn(0f, bw - cropRect.width())
                val nt = (cropRect.top  + dy).coerceIn(0f, bh - cropRect.height())
                cropRect.offsetTo(nl, nt)
            }
            CropHandle.NONE -> {}
        }
    }

    // ── Mosaic / Pixelate ─────────────────────────────────────────────────────

    private fun applyMosaicAt(screenX: Float, screenY: Float) {
        val bmp = workingBitmap ?: return
        val bp = screenToBitmap(screenX, screenY)
        val r = brushSize.toInt()
        val x = (bp.x - r).toInt().coerceIn(0, bmp.width)
        val y = (bp.y - r).toInt().coerceIn(0, bmp.height)
        val w = ((bp.x + r).toInt().coerceIn(0, bmp.width)) - x
        val h = ((bp.y + r).toInt().coerceIn(0, bmp.height)) - y
        if (w > 0 && h > 0) pixelateRegion(bmp, x, y, w, h, max(4, (brushSize / 6f).toInt()))
    }

    private fun interpolateMosaic(x0: Float, y0: Float, x1: Float, y1: Float) {
        val bmp = workingBitmap ?: return
        val dist = dist(x0, y0, x1, y1)
        val step = brushSize * 0.5f
        val steps = maxOf(1, (dist / step).toInt())
        for (i in 1..steps) {
            val t = i.toFloat() / steps
            val bx = x0 + (x1 - x0) * t; val by = y0 + (y1 - y0) * t
            val r = brushSize.toInt()
            val lx = (bx - r).toInt().coerceIn(0, bmp.width)
            val ly = (by - r).toInt().coerceIn(0, bmp.height)
            val w = ((bx + r).toInt().coerceIn(0, bmp.width)) - lx
            val h = ((by + r).toInt().coerceIn(0, bmp.height)) - ly
            if (w > 0 && h > 0) pixelateRegion(bmp, lx, ly, w, h, max(4, (brushSize / 6f).toInt()))
        }
    }

    private fun pixelateRegion(bmp: Bitmap, x: Int, y: Int, w: Int, h: Int, blockSize: Int) {
        val pixels = IntArray(w * h)
        bmp.getPixels(pixels, 0, w, x, y, w, h)
        val bs = max(1, blockSize)
        for (bx in 0 until w step bs) for (by in 0 until h step bs) {
            val color = pixels[by * w + bx]
            for (px in bx until minOf(bx + bs, w)) for (py in by until minOf(by + bs, h))
                pixels[py * w + px] = color
        }
        bmp.setPixels(pixels, 0, w, x, y, w, h)
    }

    // ── Gaussian Blur (scale-down trick) ──────────────────────────────────────

    private fun applyGaussianBlurAt(screenX: Float, screenY: Float) {
        val bmp = workingBitmap ?: return
        val bp = screenToBitmap(screenX, screenY)
        gaussianBlurRegionAtBitmap(bmp, bp.x, bp.y)
    }

    private fun interpolateBlur(x0: Float, y0: Float, x1: Float, y1: Float) {
        val bmp = workingBitmap ?: return
        val d = dist(x0, y0, x1, y1)
        val step = brushSize * 0.5f
        val steps = maxOf(1, (d / step).toInt())
        for (i in 1..steps) {
            val t = i.toFloat() / steps
            gaussianBlurRegionAtBitmap(bmp, x0 + (x1 - x0) * t, y0 + (y1 - y0) * t)
        }
    }

    private fun gaussianBlurRegionAtBitmap(bmp: Bitmap, cx: Float, cy: Float) {
        val r = brushSize.toInt()
        val x = (cx - r).toInt().coerceIn(0, bmp.width)
        val y = (cy - r).toInt().coerceIn(0, bmp.height)
        val w = ((cx + r).toInt().coerceIn(0, bmp.width)) - x
        val h = ((cy + r).toInt().coerceIn(0, bmp.height)) - y
        if (w < 4 || h < 4) return
        val region = Bitmap.createBitmap(bmp, x, y, w, h)
        val factor = 10
        val sw = maxOf(1, w / factor); val sh = maxOf(1, h / factor)
        val small   = Bitmap.createScaledBitmap(region, sw, sh, true)
        val blurred = Bitmap.createScaledBitmap(small, w, h, true)
        Canvas(bmp).drawBitmap(blurred, x.toFloat(), y.toFloat(), null)
        small.recycle(); blurred.recycle(); region.recycle()
    }

    // ── Undo/Redo helpers ─────────────────────────────────────────────────────

    private fun pushUndo(bmp: Bitmap) {
        if (undoStack.size >= maxStackDepth) undoStack.removeFirst()
        undoStack.addLast(bmp.copy(bmp.config ?: Bitmap.Config.ARGB_8888, true))
        redoStack.clear()
    }

    private fun pushRedo(bmp: Bitmap) {
        if (redoStack.size >= maxStackDepth) redoStack.removeFirst()
        redoStack.addLast(bmp.copy(bmp.config ?: Bitmap.Config.ARGB_8888, true))
    }

    // ── Coordinate helpers ────────────────────────────────────────────────────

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
        val v = FloatArray(9); imageMatrix.getValues(v); return v[Matrix.MSCALE_X]
    }

    private fun dist(x1: Float, y1: Float, x2: Float, y2: Float): Float {
        val dx = x1 - x2; val dy = y1 - y2
        return sqrt(dx * dx + dy * dy)
    }

    // ── Shape tool ────────────────────────────────────────────────────────────

    private fun handleShape(event: MotionEvent) {
        val bmp = workingBitmap ?: return
        val bp = screenToBitmap(event.x, event.y)
        when (event.action) {
            MotionEvent.ACTION_DOWN -> {
                pushUndo(bmp)
                shapeDragging = true
                shapeStartBitmapX = bp.x; shapeStartBitmapY = bp.y
                shapeEndBitmapX = bp.x; shapeEndBitmapY = bp.y
                invalidate()
            }
            MotionEvent.ACTION_MOVE -> {
                shapeEndBitmapX = bp.x; shapeEndBitmapY = bp.y
                invalidate()
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                shapeEndBitmapX = bp.x; shapeEndBitmapY = bp.y
                commitShape(bmp)
                shapeDragging = false
                invalidate()
            }
        }
    }

    private fun drawShapePreview(canvas: Canvas) {
        val start = bitmapToScreen(shapeStartBitmapX, shapeStartBitmapY)
        val end   = bitmapToScreen(shapeEndBitmapX,   shapeEndBitmapY)
        val scale = currentScale()
        val sw = (brushSize * 0.5f * scale).coerceAtLeast(2f)
        configShapePaint(sw)
        drawShapeOnCanvas(canvas, start.x, start.y, end.x, end.y, sw)
    }

    private fun commitShape(bmp: Bitmap) {
        val sw = (brushSize * 0.5f).coerceAtLeast(2f)
        configShapePaint(sw)
        drawShapeOnCanvas(
            Canvas(bmp),
            shapeStartBitmapX, shapeStartBitmapY,
            shapeEndBitmapX,   shapeEndBitmapY,
            sw
        )
    }

    private fun configShapePaint(sw: Float) {
        shapePaint.color = paintColor
        shapePaint.strokeWidth = sw
    }

    private fun drawShapeOnCanvas(
        canvas: Canvas,
        x0: Float, y0: Float,
        x1: Float, y1: Float,
        sw: Float
    ) {
        when (editMode) {
            EditMode.LINE -> {
                shapePaint.style = Paint.Style.STROKE
                canvas.drawLine(x0, y0, x1, y1, shapePaint)
            }
            EditMode.ARROW -> {
                shapePaint.style = Paint.Style.STROKE
                canvas.drawLine(x0, y0, x1, y1, shapePaint)
                drawArrowHead(canvas, x0, y0, x1, y1, sw)
            }
            EditMode.RECT -> {
                shapePaint.style = Paint.Style.STROKE
                canvas.drawRect(minOf(x0, x1), minOf(y0, y1), maxOf(x0, x1), maxOf(y0, y1), shapePaint)
            }
            EditMode.FILLED_RECT -> {
                shapePaint.style = Paint.Style.FILL
                canvas.drawRect(minOf(x0, x1), minOf(y0, y1), maxOf(x0, x1), maxOf(y0, y1), shapePaint)
            }
            EditMode.CIRCLE -> {
                shapePaint.style = Paint.Style.STROKE
                val cx = (x0 + x1) / 2f; val cy = (y0 + y1) / 2f
                val rx = abs(x1 - x0) / 2f; val ry = abs(y1 - y0) / 2f
                canvas.drawOval(cx - rx, cy - ry, cx + rx, cy + ry, shapePaint)
            }
            EditMode.FILLED_CIRCLE -> {
                shapePaint.style = Paint.Style.FILL
                val cx = (x0 + x1) / 2f; val cy = (y0 + y1) / 2f
                val rx = abs(x1 - x0) / 2f; val ry = abs(y1 - y0) / 2f
                canvas.drawOval(cx - rx, cy - ry, cx + rx, cy + ry, shapePaint)
            }
            else -> {}
        }
    }

    /** Draw a filled arrowhead triangle at (x1,y1) pointing from (x0,y0). */
    private fun drawArrowHead(canvas: Canvas, x0: Float, y0: Float, x1: Float, y1: Float, sw: Float) {
        val dx = x1 - x0; val dy = y1 - y0
        val len = sqrt(dx * dx + dy * dy)
        if (len < 1f) return
        val ux = dx / len; val uy = dy / len
        val headLen   = sw * 5f
        val headWidth = sw * 2.5f
        val ax = x1 - ux * headLen; val ay = y1 - uy * headLen
        val px = -uy * headWidth;   val py =  ux * headWidth
        val path = Path()
        path.moveTo(x1, y1)
        path.lineTo(ax + px, ay + py)
        path.lineTo(ax - px, ay - py)
        path.close()
        val oldStyle = shapePaint.style
        shapePaint.style = Paint.Style.FILL
        canvas.drawPath(path, shapePaint)
        shapePaint.style = oldStyle
    }

    private fun bitmapToScreen(bx: Float, by: Float): PointF {
        val pts = floatArrayOf(bx, by)
        imageMatrix.mapPoints(pts)
        return PointF(pts[0], pts[1])
    }
}
