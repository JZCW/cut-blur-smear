package com.upo.cbs.view

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Paint.Style
import android.graphics.PointF
import android.graphics.RectF
import android.util.AttributeSet
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.view.inputmethod.BaseInputConnection
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.view.inputmethod.InputMethodManager
import android.text.InputType
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt
import android.graphics.Path
import kotlin.math.abs

/**
 * Custom image editing view.
 *
 * EditMode.NONE   – zoom/pan only
 * EditMode.CROP   – draggable 8-handle crop overlay; call applyCrop() to commit
 * EditMode.MOSAIC – drag a rectangle selection and pixelate it on release
 * EditMode.BLUR   – drag a rectangle selection and blur it on release
 * EditMode.TEXT   – tap canvas to place text
 * EditMode.PAINT  – color paint brush applied per stroke
 *
 * Each drawing stroke (ACTION_DOWN) automatically pushes the pre-stroke bitmap to undoStack.
 * Undo/Redo is fully supported.
 */
class EditImageView @JvmOverloads constructor(
    context: Context, attrs: AttributeSet? = null
) : View(context, attrs) {

    // ── Edit modes ────────────────────────────────────────────────────────────
    enum class EditMode { MOVE, NONE, CROP, MOSAIC, BLUR, PAINT, TEXT, LINE, ARROW, RECT, FILLED_RECT, CIRCLE, FILLED_CIRCLE }

    companion object {
        // Undo/redo history depth
        private const val MAX_UNDO_STACK_DEPTH = 20

        // Crop overlay
        private const val CROP_HANDLE_TOUCH_RADIUS_DP = 24f
        private const val MIN_CROP_SIZE_PX = 50f

        // Paint brush stroke
        private const val STROKE_WIDTH_FACTOR = 0.5f   // strokeWidth = brushSize * STROKE_WIDTH_FACTOR
        private const val STROKE_STEP_FACTOR  = 0.35f  // step = radius * STROKE_STEP_FACTOR
        private const val STROKE_MIN_PX       = 2f
        private const val BRUSH_FEATHER       = 0.75f  // feather zone around brush edge

        // Text tool
        private const val TEXT_SIZE_SCALE = 1.4f  // textSize = brushSize * TEXT_SIZE_SCALE
        private const val TEXT_SIZE_MIN_PX = 20f
        private const val TEXT_SIZE_MAX_PX = 240f

        // Arrow head proportions relative to stroke width
        private const val ARROW_HEAD_LENGTH_FACTOR = 5f
        private const val ARROW_HEAD_WIDTH_FACTOR  = 2.5f

        // Mosaic pixelate block size: max(MOSAIC_BLOCK_MIN, brushSize / MOSAIC_BLOCK_DIVISOR)
        private const val MOSAIC_BLOCK_DIVISOR = 6f
        private const val MOSAIC_BLOCK_MIN     = 4

        // Gaussian blur: shrink region to 1/BLUR_SCALE_FACTOR then scale back up
        private const val BLUR_SCALE_FACTOR = 10
    }

    // ── Public state ──────────────────────────────────────────────────────────
    var editMode: EditMode = EditMode.NONE
        set(value) {
            field = value
            initModeState()
            invalidate()
        }

    var brushSize: Float = 40f       // shared style value for mosaic intensity, blur strength and paint/shape stroke size
    var paintColor: Int = Color.BLACK

    // ── Internal state ────────────────────────────────────────────────────────
    private var workingBitmap: Bitmap? = null
    private val undoStack = ArrayDeque<Bitmap>()
    private val redoStack = ArrayDeque<Bitmap>()
    private val maxStackDepth = MAX_UNDO_STACK_DEPTH

    private val imageMatrix = Matrix()
    private val imageMatrixInverse = Matrix()

    // ── Crop state ────────────────────────────────────────────────────────────
    private var cropRect = RectF()
    private var dragHandle = CropHandle.NONE
    private val handleTouchRadius: Float = CROP_HANDLE_TOUCH_RADIUS_DP * resources.displayMetrics.density
    private val minCropSizePx = MIN_CROP_SIZE_PX

    // ── Gesture tracking ──────────────────────────────────────────────────────
    private var strokeActive = false   // true between ACTION_DOWN and ACTION_UP
    private var lastBitmapX = 0f
    private var lastBitmapY = 0f

    // Paint mode: keep max per-pixel alpha within a stroke to avoid cumulative darkening.
    private var paintStrokeMaxAlpha: IntArray? = null
    private var paintStrokeBasePixels: IntArray? = null
    private var paintStrokeBitmapWidth = 0
    private var paintStrokeBitmapHeight = 0

    private var lastPanX = 0f
    private var lastPanY = 0f

    // ── Effect selection state ───────────────────────────────────────────────
    private var effectSelectionRect = RectF()
    private var effectSelectionActive = false

    // ── Shape state ────────────────────────────────────────────────────────────
    private var shapeStartBitmapX = 0f
    private var shapeStartBitmapY = 0f
    private var shapeEndBitmapX = 0f
    private var shapeEndBitmapY = 0f
    private var shapeDragging = false

    // ── Text input state ───────────────────────────────────────────────────────
    private var textInputActive = false
    private var textAnchorX = 0f
    private var textAnchorY = 0f
    private val textBuffer = StringBuilder()

    private val imm: InputMethodManager by lazy {
        context.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
    }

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

    private val cropOverlayPaint = Paint().apply { color = 0x55000000.toInt(); style = Paint.Style.FILL }
    private val cropBorderPaint  = Paint().apply { color = Color.WHITE; style = Paint.Style.STROKE; strokeWidth = 1.5f * dim; isAntiAlias = true }
    private val cropGridPaint    = Paint().apply { color = 0xAA7F7F7F.toInt(); style = Paint.Style.STROKE; strokeWidth = 0.7f * dim; isAntiAlias = true }
    private val cropHandlePaint  = Paint().apply { color = Color.WHITE; style = Paint.Style.FILL; isAntiAlias = true }
    private val effectSelectionFill = Paint().apply { color = 0x2200BCD4; style = Style.FILL; isAntiAlias = true }
    private val effectSelectionStroke = Paint().apply { color = Color.WHITE; style = Style.STROKE; strokeWidth = 1.5f * dim; isAntiAlias = true }
    private val shapePaint = Paint().apply {
        isAntiAlias = true
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val textPaint = Paint().apply {
        isAntiAlias = true
        color = Color.BLACK
        style = Paint.Style.FILL
        textAlign = Paint.Align.LEFT
    }

    init {
        isFocusable = true
        isFocusableInTouchMode = true
    }

    // ── Public API ────────────────────────────────────────────────────────────

    fun setBitmap(bitmap: Bitmap) {
        workingBitmap = bitmap.copy(Bitmap.Config.ARGB_8888, true)
        undoStack.clear(); redoStack.clear()
        post { initMatrix(); invalidate() }
    }

    fun getBitmap(): Bitmap? = workingBitmap

    fun addTextAt(bitmapX: Float, bitmapY: Float, text: String) {
        val bmp = workingBitmap ?: return
        val normalizedText = text.takeIf { it.isNotBlank() } ?: return

        pushUndo(bmp)
        textPaint.color = paintColor
        textPaint.textSize = (brushSize * TEXT_SIZE_SCALE).coerceIn(TEXT_SIZE_MIN_PX, TEXT_SIZE_MAX_PX)

        val canvas = Canvas(bmp)
        val baseline = bitmapY - textPaint.fontMetrics.ascent
        val lines = normalizedText.split("\n")
        val lineHeight = textPaint.fontSpacing
        lines.forEachIndexed { index, line ->
            canvas.drawText(line, bitmapX, baseline + index * lineHeight, textPaint)
        }
        invalidate()
    }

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

    /** True if the bitmap has been edited since the last [markSaved] call. */
    var isModified: Boolean = false
        private set

    /** Reset the modified flag after the user saves. */
    fun markSaved() { isModified = false }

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
            EditMode.MOVE -> {
                strokeActive = false
            }
            EditMode.CROP -> cropRect.set(0f, 0f, bmp.width.toFloat(), bmp.height.toFloat())
            EditMode.MOSAIC, EditMode.BLUR -> {
                strokeActive = false
                effectSelectionActive = false
                effectSelectionRect.setEmpty()
            }
            EditMode.TEXT -> {
                strokeActive = false
            }
            EditMode.PAINT -> {
                strokeActive = false
                clearPaintStrokeState()
            }
            EditMode.LINE, EditMode.ARROW, EditMode.RECT, EditMode.FILLED_RECT,
            EditMode.CIRCLE, EditMode.FILLED_CIRCLE -> {
                finishTextInput(commit = true)
                shapeDragging = false
            }
            else -> {
                finishTextInput(commit = true)
                strokeActive = false
                effectSelectionActive = false
                effectSelectionRect.setEmpty()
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
            EditMode.MOSAIC, EditMode.BLUR -> {
                if (effectSelectionActive) drawEffectSelectionOverlay(canvas)
            }
            EditMode.TEXT -> {
                if (textInputActive) drawTextPreview(canvas)
            }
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
        val hr = handleTouchRadius * 0.3f
        val cx = (s.left + s.right) / 2f; val cy = (s.top + s.bottom) / 2f
        listOf(s.left to s.top, s.right to s.top, s.left to s.bottom, s.right to s.bottom,
               cx to s.top, cx to s.bottom, s.left to cy, s.right to cy
        ).forEach { (hx, hy) -> canvas.drawCircle(hx, hy, hr, cropHandlePaint) }
    }

    private fun drawEffectSelectionOverlay(canvas: Canvas) {
        val selection = effectSelectionRect.normalized().takeIf { it.width() > 0f && it.height() > 0f } ?: return
        val screenRect = RectF()
        bitmapRectToScreen(selection, screenRect)
        canvas.drawRect(screenRect, effectSelectionFill)
        canvas.drawRect(screenRect, effectSelectionStroke)
    }

    private fun drawTextPreview(canvas: Canvas) {
        if (textBuffer.isEmpty()) return
        val p = bitmapToScreen(textAnchorX, textAnchorY)
        val scale = currentScale()
        textPaint.color = paintColor
        textPaint.textSize = (brushSize * TEXT_SIZE_SCALE * scale).coerceIn(TEXT_SIZE_MIN_PX, TEXT_SIZE_MAX_PX)
        val baseline = p.y - textPaint.fontMetrics.ascent
        val lines = textBuffer.toString().split("\n")
        val lineHeight = textPaint.fontSpacing
        lines.forEachIndexed { index, line ->
            canvas.drawText(line, p.x, baseline + index * lineHeight, textPaint)
        }
    }

    // ── Touch ─────────────────────────────────────────────────────────────────

    override fun onTouchEvent(event: MotionEvent): Boolean {
        // Only allow pinch-to-zoom and pan in MOVE mode
        if (editMode == EditMode.MOVE || editMode == EditMode.NONE) {
            scaleDetector.onTouchEvent(event)
            if (event.pointerCount >= 2) return true
        }
        
        when (editMode) {
            EditMode.MOVE  -> handlePan(event)
            EditMode.NONE  -> handlePan(event)
            EditMode.CROP  -> handleCrop(event)
            EditMode.MOSAIC, EditMode.BLUR -> handleEffectSelection(event)
            EditMode.PAINT -> handlePaint(event)
            EditMode.TEXT -> handleTextPlacement(event)
            EditMode.LINE, EditMode.ARROW, EditMode.RECT, EditMode.FILLED_RECT,
            EditMode.CIRCLE, EditMode.FILLED_CIRCLE -> handleShape(event)
        }
        return true
    }

    private fun handleTextPlacement(event: MotionEvent) {
        if (event.action != MotionEvent.ACTION_UP) return
        val bp = screenToBitmap(event.x, event.y)
        if (textInputActive && textBuffer.isNotEmpty()) {
            commitActiveText()
        }
        textAnchorX = bp.x
        textAnchorY = bp.y
        textBuffer.clear()
        textInputActive = true
        requestFocus()
        imm.showSoftInput(this, InputMethodManager.SHOW_IMPLICIT)
        invalidate()
    }

    private fun commitActiveText() {
        val text = textBuffer.toString()
        if (text.isBlank()) return
        addTextAt(textAnchorX, textAnchorY, text)
    }

    private fun finishTextInput(commit: Boolean) {
        if (!textInputActive && textBuffer.isEmpty()) return
        if (commit) commitActiveText()
        textBuffer.clear()
        textInputActive = false
        imm.hideSoftInputFromWindow(windowToken, 0)
        invalidate()
    }

    private fun appendInputText(text: CharSequence?) {
        if (!textInputActive) return
        val content = text?.toString().orEmpty()
        if (content.isEmpty()) return
        textBuffer.append(content)
        invalidate()
    }

    private fun deleteLastInputChar() {
        if (!textInputActive || textBuffer.isEmpty()) return
        textBuffer.deleteCharAt(textBuffer.length - 1)
        invalidate()
    }

    override fun onCheckIsTextEditor(): Boolean {
        return editMode == EditMode.TEXT
    }

    override fun onCreateInputConnection(outAttrs: EditorInfo): InputConnection {
        outAttrs.inputType = InputType.TYPE_CLASS_TEXT or
            InputType.TYPE_TEXT_FLAG_MULTI_LINE or
            InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
        outAttrs.imeOptions = EditorInfo.IME_FLAG_NO_EXTRACT_UI or EditorInfo.IME_ACTION_DONE

        return object : BaseInputConnection(this, false) {
            override fun commitText(text: CharSequence?, newCursorPosition: Int): Boolean {
                appendInputText(text)
                return true
            }

            override fun deleteSurroundingText(beforeLength: Int, afterLength: Int): Boolean {
                if (beforeLength > 0) {
                    repeat(beforeLength) { deleteLastInputChar() }
                }
                return true
            }

            override fun sendKeyEvent(event: KeyEvent): Boolean {
                if (event.action != KeyEvent.ACTION_DOWN) return true
                when (event.keyCode) {
                    KeyEvent.KEYCODE_DEL -> {
                        deleteLastInputChar()
                        return true
                    }
                    KeyEvent.KEYCODE_ENTER -> {
                        appendInputText("\n")
                        return true
                    }
                }
                return super.sendKeyEvent(event)
            }

            override fun performEditorAction(actionCode: Int): Boolean {
                if (actionCode == EditorInfo.IME_ACTION_DONE) {
                    finishTextInput(commit = true)
                    return true
                }
                return super.performEditorAction(actionCode)
            }
        }
    }

    override fun onDetachedFromWindow() {
        finishTextInput(commit = true)
        clearPaintStrokeState()
        super.onDetachedFromWindow()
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

    private fun handleEffectSelection(event: MotionEvent) {
        val bmp = workingBitmap ?: return
        val bp = screenToBitmap(event.x, event.y)
        when (event.action) {
            MotionEvent.ACTION_DOWN -> {
                strokeActive = true
                effectSelectionActive = true
                effectSelectionRect.set(bp.x, bp.y, bp.x, bp.y)
                invalidate()
            }
            MotionEvent.ACTION_MOVE -> {
                if (strokeActive) {
                    effectSelectionRect.right = bp.x
                    effectSelectionRect.bottom = bp.y
                    invalidate()
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (strokeActive) {
                    effectSelectionRect.right = bp.x
                    effectSelectionRect.bottom = bp.y
                    applySelectedEffect(bmp)
                }
                strokeActive = false
                effectSelectionActive = false
                effectSelectionRect.setEmpty()
                invalidate()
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
                beginPaintStroke(bmp)
                lastBitmapX = bp.x; lastBitmapY = bp.y
                applyPaintSegmentOnce(bmp, bp.x, bp.y, bp.x, bp.y)
                invalidate()
            }
            MotionEvent.ACTION_MOVE -> {
                if (strokeActive) {
                    applyPaintSegmentOnce(bmp, lastBitmapX, lastBitmapY, bp.x, bp.y)
                    lastBitmapX = bp.x; lastBitmapY = bp.y
                    invalidate()
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                strokeActive = false
                clearPaintStrokeState()
            }
        }
    }

    private fun beginPaintStroke(bmp: Bitmap) {
        val w = bmp.width
        val h = bmp.height
        val size = w * h

        val alphaMap = paintStrokeMaxAlpha?.takeIf { it.size == size } ?: IntArray(size)
        alphaMap.fill(0)
        paintStrokeMaxAlpha = alphaMap

        val basePixels = paintStrokeBasePixels?.takeIf { it.size == size } ?: IntArray(size)
        bmp.getPixels(basePixels, 0, w, 0, 0, w, h)
        paintStrokeBasePixels = basePixels

        paintStrokeBitmapWidth = w
        paintStrokeBitmapHeight = h
    }

    private fun clearPaintStrokeState() {
        paintStrokeMaxAlpha = null
        paintStrokeBasePixels = null
        paintStrokeBitmapWidth = 0
        paintStrokeBitmapHeight = 0
    }

    private fun applyPaintSegmentOnce(bmp: Bitmap, x0: Float, y0: Float, x1: Float, y1: Float) {
        val alphaMap = paintStrokeMaxAlpha ?: return
        val basePixels = paintStrokeBasePixels ?: return
        val w = paintStrokeBitmapWidth
        val h = paintStrokeBitmapHeight
        if (w <= 0 || h <= 0 || w != bmp.width || h != bmp.height) return

        val strokeWidth = (brushSize * STROKE_WIDTH_FACTOR).coerceAtLeast(STROKE_MIN_PX)
        val radius = strokeWidth * 0.5f
        val distance = dist(x0, y0, x1, y1)
        val step = (radius * STROKE_STEP_FACTOR).coerceAtLeast(0.5f)
        val steps = max(1, ceil(distance / step).toInt())

        for (i in 0..steps) {
            val t = i.toFloat() / steps
            val cx = x0 + (x1 - x0) * t
            val cy = y0 + (y1 - y0) * t
            stampBrushCircleOnce(bmp, cx, cy, radius, alphaMap, basePixels, w, h)
        }
    }

    private fun stampBrushCircleOnce(
        bmp: Bitmap,
        cx: Float,
        cy: Float,
        radius: Float,
        alphaMap: IntArray,
        basePixels: IntArray,
        w: Int,
        h: Int
    ) {
        if (radius <= 0f) return

        val left = floor(cx - radius - 0.5f).toInt().coerceIn(0, w - 1)
        val right = ceil(cx + radius + 0.5f).toInt().coerceIn(0, w - 1)
        val top = floor(cy - radius - 0.5f).toInt().coerceIn(0, h - 1)
        val bottom = ceil(cy + radius + 0.5f).toInt().coerceIn(0, h - 1)
        if (left > right || top > bottom) return

        val feather = BRUSH_FEATHER
        val rInner = (radius - feather).coerceAtLeast(0f)
        val rInner2 = rInner * rInner
        val rOuter = radius + feather
        val rOuter2 = rOuter * rOuter

        for (y in top..bottom) {
            val py = y + 0.5f
            for (x in left..right) {
                val px = x + 0.5f
                val dx = px - cx
                val dy = py - cy
                val d2 = dx * dx + dy * dy
                if (d2 > rOuter2) continue

                val idx = y * w + x
                val coverage = if (d2 <= rInner2) {
                    1f
                } else {
                    val d = sqrt(d2)
                    ((rOuter - d) / (rOuter - rInner)).coerceIn(0f, 1f)
                }
                if (coverage <= 0f) continue

                val srcAlpha = (Color.alpha(paintColor) * coverage).roundToInt().coerceIn(0, 255)
                if (srcAlpha <= 0) continue
                if (srcAlpha <= alphaMap[idx]) continue
                alphaMap[idx] = srcAlpha

                val srcColor = (paintColor and 0x00FFFFFF) or (srcAlpha shl 24)
                bmp.setPixel(x, y, blendSrcOver(srcColor, basePixels[idx]))
            }
        }
    }

    private fun blendSrcOver(src: Int, dst: Int): Int {
        val sa = Color.alpha(src) / 255f
        val da = Color.alpha(dst) / 255f
        val outA = sa + da * (1f - sa)
        if (outA <= 0f) return 0

        val sr = Color.red(src) / 255f
        val sg = Color.green(src) / 255f
        val sb = Color.blue(src) / 255f
        val dr = Color.red(dst) / 255f
        val dg = Color.green(dst) / 255f
        val db = Color.blue(dst) / 255f

        val outR = (sr * sa + dr * da * (1f - sa)) / outA
        val outG = (sg * sa + dg * da * (1f - sa)) / outA
        val outB = (sb * sa + db * da * (1f - sa)) / outA

        return Color.argb(
            (outA * 255f).roundToInt().coerceIn(0, 255),
            (outR * 255f).roundToInt().coerceIn(0, 255),
            (outG * 255f).roundToInt().coerceIn(0, 255),
            (outB * 255f).roundToInt().coerceIn(0, 255)
        )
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

    private fun applySelectedEffect(bmp: Bitmap) {
        val rect = effectSelectionRect.normalized()
        val left = rect.left.toInt().coerceIn(0, bmp.width)
        val top = rect.top.toInt().coerceIn(0, bmp.height)
        val right = rect.right.toInt().coerceIn(0, bmp.width)
        val bottom = rect.bottom.toInt().coerceIn(0, bmp.height)
        val width = right - left
        val height = bottom - top
        if (width < 2 || height < 2) return

        pushUndo(bmp)
        when (editMode) {
            EditMode.MOSAIC -> pixelateRegion(bmp, left, top, width, height, max(MOSAIC_BLOCK_MIN, (brushSize / MOSAIC_BLOCK_DIVISOR).toInt()))
            EditMode.BLUR -> gaussianBlurRegion(bmp, left, top, width, height)
            else -> Unit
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

    private fun gaussianBlurRegion(bmp: Bitmap, x: Int, y: Int, w: Int, h: Int) {
        if (w < 4 || h < 4) return
        val region = Bitmap.createBitmap(bmp, x, y, w, h)
        val factor = BLUR_SCALE_FACTOR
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
        isModified = true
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
        val sw = (brushSize * STROKE_WIDTH_FACTOR * scale).coerceAtLeast(STROKE_MIN_PX)
        configShapePaint(sw)
        drawShapeOnCanvas(canvas, start.x, start.y, end.x, end.y, sw)
    }

    private fun commitShape(bmp: Bitmap) {
        val sw = (brushSize * STROKE_WIDTH_FACTOR).coerceAtLeast(STROKE_MIN_PX)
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
                val dx = x1 - x0; val dy = y1 - y0
                val len = sqrt(dx * dx + dy * dy)
                if (len >= 1f) {
                    val ux = dx / len; val uy = dy / len
                    val headLen = sw * ARROW_HEAD_LENGTH_FACTOR
                    val lineEndX = x1 - ux * headLen
                    val lineEndY = y1 - uy * headLen
                    shapePaint.style = Paint.Style.STROKE
                    canvas.drawLine(x0, y0, lineEndX, lineEndY, shapePaint)
                    drawArrowHead(canvas, x0, y0, x1, y1, sw)
                }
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
        val headLen   = sw * ARROW_HEAD_LENGTH_FACTOR
        val headWidth = sw * ARROW_HEAD_WIDTH_FACTOR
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

    private fun RectF.normalized(): RectF {
        return RectF(minOf(left, right), minOf(top, bottom), maxOf(left, right), maxOf(top, bottom))
    }
}
