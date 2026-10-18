package com.upo.cbs

import android.content.ContentValues
import android.content.Intent
import android.appwidget.AppWidgetManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.provider.MediaStore
import android.text.Editable
import android.text.InputFilter
import android.text.TextWatcher
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.PopupMenu
import android.widget.PopupWindow
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.constraintlayout.widget.ConstraintLayout
import androidx.core.content.FileProvider
import androidx.core.graphics.createBitmap
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updateLayoutParams
import androidx.documentfile.provider.DocumentFile
import com.upo.cbs.databinding.ActivityEditBinding
import com.upo.cbs.view.EditImageView
import java.io.File
import java.io.FileOutputStream
import androidx.core.graphics.drawable.toDrawable
import androidx.core.content.edit
import androidx.core.graphics.withClip
import androidx.core.net.toUri

class EditActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_IMAGE_URI = "image_uri"
        const val EXTRA_BITMAP_WIDTH  = "bitmap_width"
        const val EXTRA_BITMAP_HEIGHT = "bitmap_height"
        const val EXTRA_WIDGET_ID = "widget_id"
        private const val PREFS_NAME = "edit_style_prefs"
        private const val KEY_LAST_PAINT_COLOR = "last_paint_color"

        // Toolbar button alpha
        private const val TOOLBAR_ALPHA_ACTIVE   = 1f
        private const val TOOLBAR_ALPHA_INACTIVE = 0.4f

        // Brush-size seekbar mapping: brushSize = BRUSH_SIZE_MIN + progress * BRUSH_SIZE_STEP
        private const val BRUSH_SIZE_MIN  = 10f
        private const val BRUSH_SIZE_STEP = 1.5f

        // Style popup max width: min(widthPx * RATIO, R.dimen.style_popup_max_width)
        private const val STYLE_POPUP_MAX_WIDTH_RATIO = 0.86f

        private val PALETTE = listOf(
            0xFF000000.toInt(), 0xFFECEFF1.toInt(), 0xFFFF3D00.toInt(), 0xFF8E24AA.toInt(), 0xFFFF9800.toInt(),
            0xFF00C853.toInt(), 0xFF0000FF.toInt(), 0xFFFF0000.toInt(), 0xFFE91E63.toInt(), 0xFFFFFF00.toInt(),
            0x7D000000.toInt(), 0x93493FFF.toInt(), 0x8500BCD4.toInt(), 0x7DFF40F9.toInt(), 0x6AFFFF00.toInt(),
        )
    }

    private lateinit var binding: ActivityEditBinding
    private var stylePopupWindow: PopupWindow? = null
    private var toolPopupMenu: PopupMenu? = null
    private var customColor: Int? = null
    private val widgetId: Int
        get() = intent.getIntExtra(EXTRA_WIDGET_ID, AppWidgetManager.INVALID_APPWIDGET_ID)
    private val stylePrefs by lazy { getSharedPreferences(PREFS_NAME, MODE_PRIVATE) }

    // Which toolbar button is currently "active" (for tinting)
    private enum class ToolbarActive { NONE, STYLE, TOOL }
    private var toolbarActive = ToolbarActive.NONE

    private val cropLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode != RESULT_OK) return@registerForActivityResult
        val data = result.data ?: return@registerForActivityResult
        val left = data.getFloatExtra(CropActivity.EXTRA_CROP_LEFT, Float.NaN)
        val top = data.getFloatExtra(CropActivity.EXTRA_CROP_TOP, Float.NaN)
        val right = data.getFloatExtra(CropActivity.EXTRA_CROP_RIGHT, Float.NaN)
        val bottom = data.getFloatExtra(CropActivity.EXTRA_CROP_BOTTOM, Float.NaN)
        if (left.isNaN() || top.isNaN() || right.isNaN() || bottom.isNaN()) {
            Toast.makeText(this, getString(R.string.error_crop_result), Toast.LENGTH_SHORT).show()
            return@registerForActivityResult
        }
        binding.editImageView.applyCropRect(left, top, right, bottom)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        binding = ActivityEditBinding.inflate(layoutInflater)
        setContentView(binding.root)
        applySystemBarInsets()

        loadImage()
        restoreLastPaintColor()
        setupToolbar()
        setupTitleBar()

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() { confirmLeave() }
        })

        // Set default tool to PAINT
        setEditMode(EditImageView.EditMode.PAINT)
        updateStyleSelectorIcon()
    }

    override fun onDestroy() {
        dismissToolDropdown()
        dismissStylePopup()
        super.onDestroy()
    }

    private fun applySystemBarInsets() {
        val root = binding.root
        val titleBar = binding.titleBar
        val toolbar = binding.toolbar

        val rootBaseLeft = root.paddingLeft
        val rootBaseTop = root.paddingTop
        val rootBaseRight = root.paddingRight
        val rootBaseBottom = root.paddingBottom

        val titleBaseHeight = titleBar.layoutParams.height
        val titleBaseLeft = titleBar.paddingLeft
        val titleBaseTop = titleBar.paddingTop
        val titleBaseRight = titleBar.paddingRight
        val titleBaseBottom = titleBar.paddingBottom

        val toolbarBaseHeight = toolbar.layoutParams.height
        val toolbarBaseLeft = toolbar.paddingLeft
        val toolbarBaseTop = toolbar.paddingTop
        val toolbarBaseRight = toolbar.paddingRight
        val toolbarBaseBottom = toolbar.paddingBottom

        ViewCompat.setOnApplyWindowInsetsListener(root) { _, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())

            root.setPadding(
                rootBaseLeft + bars.left,
                rootBaseTop,
                rootBaseRight + bars.right,
                rootBaseBottom
            )

            titleBar.updateLayoutParams<ConstraintLayout.LayoutParams> {
                height = titleBaseHeight + bars.top
            }
            titleBar.setPadding(
                titleBaseLeft,
                titleBaseTop + bars.top,
                titleBaseRight,
                titleBaseBottom
            )

            toolbar.updateLayoutParams<ConstraintLayout.LayoutParams> {
                height = toolbarBaseHeight + bars.bottom
            }
            toolbar.setPadding(
                toolbarBaseLeft,
                toolbarBaseTop,
                toolbarBaseRight,
                toolbarBaseBottom + bars.bottom
            )

            insets
        }
        ViewCompat.requestApplyInsets(root)
    }

    // ── Load image ────────────────────────────────────────────────────────────

    private fun loadImage() {
        // White canvas from extras
        val w = intent.getIntExtra(EXTRA_BITMAP_WIDTH, 0)
        val h = intent.getIntExtra(EXTRA_BITMAP_HEIGHT, 0)
        if (w > 0 && h > 0) {
            val bmp = createBitmap(w, h)
            bmp.eraseColor(Color.WHITE)
            binding.editImageView.setBitmap(bmp)
            return
        }

        val uri = if (widgetId != AppWidgetManager.INVALID_APPWIDGET_ID) {
            Uri.fromFile(WidgetImageStore.imageFile(this, widgetId))
        } else {
            intent.getParcelableExtra(EXTRA_IMAGE_URI, Uri::class.java) ?: return
        }
        try {
            contentResolver.openInputStream(uri)?.use { stream ->
                val bmp = BitmapFactory.decodeStream(stream)
                binding.editImageView.setBitmap(bmp)
            }
        } catch (_: Exception) {
            Toast.makeText(this, getString(R.string.error_load_image), Toast.LENGTH_SHORT).show()
            finish()
        }
    }

    // ── Title bar ─────────────────────────────────────────────────────────────

    private fun setupTitleBar() {
        val isWidgetEdit = widgetId != AppWidgetManager.INVALID_APPWIDGET_ID
        if (isWidgetEdit) binding.tvTitle.setText(R.string.widget_edit_mode_title)
        binding.btnSave.setOnClickListener { saveToGallery() }
        binding.btnShare.setOnClickListener { shareImage() }
        binding.btnSettings.setOnClickListener { startActivity(Intent(this, SettingsActivity::class.java)) }
        binding.btnShare.visibility = if (isWidgetEdit) View.GONE else View.VISIBLE
        binding.btnSettings.visibility = if (isWidgetEdit) View.GONE else View.VISIBLE
        binding.btnWidgetLock.visibility = if (isWidgetEdit) View.VISIBLE else View.GONE
        binding.btnWidgetLock.setOnClickListener { confirmWidgetLock() }
    }

    private fun confirmWidgetLock() {
        if (widgetId == AppWidgetManager.INVALID_APPWIDGET_ID || WidgetImageStore.isLocked(this, widgetId)) return
        AlertDialog.Builder(this)
            .setTitle(getString(R.string.widget_lock_title))
            .setMessage(getString(R.string.widget_lock_message))
            .setPositiveButton(getString(R.string.widget_lock_confirm)) { _, _ ->
                WidgetImageStore.setLocked(this, widgetId, true)
                DesktopImageWidgetProvider.updateWidget(this, widgetId)
                binding.btnWidgetLock.visibility = View.GONE
                Toast.makeText(this, getString(R.string.widget_locked), Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton(getString(R.string.cancel), null)
            .show()
    }

    private fun confirmLeave() {
        if (!binding.editImageView.isModified) {
            finish()
            return
        }
        AlertDialog.Builder(this)
            .setTitle(getString(R.string.unsaved_changes_title))
            .setMessage(getString(R.string.unsaved_changes_message))
            .setPositiveButton(getString(R.string.leave_without_saving)) { _, _ -> finish() }
            .setNegativeButton(getString(R.string.cancel), null)
            .show()
    }

    // ── Toolbar (5 buttons) ───────────────────────────────────────────────────

    private fun setupToolbar() {
        binding.tbStyle.setOnClickListener { toggleStylePopup() }
        binding.tbTool.setOnClickListener  { toggleToolDropdown() }
        binding.tbCrop.setOnClickListener  { openCropActivity() }
        binding.tbUndo.setOnClickListener  { binding.editImageView.undo() }
        binding.tbRedo.setOnClickListener  { binding.editImageView.redo() }
    }

    private fun toggleStylePopup() {
        dismissToolDropdown()
        if (stylePopupWindow?.isShowing == true) {
            dismissStylePopup()
            toolbarActive = ToolbarActive.NONE
            updateToolbarTints()
            return
        }

        toolbarActive = ToolbarActive.STYLE
        showStylePopup()
        updateToolbarTints()
    }

    private fun toggleToolDropdown() {
        if (toolPopupMenu != null) {
            dismissToolDropdown()
            toolbarActive = ToolbarActive.NONE
            updateToolbarTints()
            return
        }

        dismissStylePopup()
        toolbarActive = ToolbarActive.TOOL
        updateToolbarTints()
        showToolDropdown()
    }

    private fun showToolDropdown() {
        val popup = PopupMenu(this, binding.tbTool, Gravity.START).apply {
            menu.add(0, 0, 0, getString(R.string.move))
            menu.add(0, 1, 1, getString(R.string.paint))
            menu.add(0, 2, 2, getString(R.string.mosaic))
            menu.add(0, 3, 3, getString(R.string.blur))
            menu.add(0, 4, 4, getString(R.string.text))
            menu.add(0, 5, 5, getString(R.string.line))
            menu.add(0, 6, 6, getString(R.string.arrow))
            menu.add(0, 7, 7, getString(R.string.rectangle))
            menu.add(0, 8, 8, getString(R.string.filled_rectangle))
            menu.add(0, 9, 9, getString(R.string.circle))
            menu.add(0, 10, 10, getString(R.string.filled_circle))

            setOnMenuItemClickListener { item ->
                when (item.itemId) {
                    0 -> setEditMode(EditImageView.EditMode.MOVE)
                    1 -> setEditMode(EditImageView.EditMode.PAINT)
                    2 -> setEditMode(EditImageView.EditMode.MOSAIC)
                    3 -> setEditMode(EditImageView.EditMode.BLUR)
                    4 -> setEditMode(EditImageView.EditMode.TEXT)
                    5 -> setEditMode(EditImageView.EditMode.LINE)
                    6 -> setEditMode(EditImageView.EditMode.ARROW)
                    7 -> setEditMode(EditImageView.EditMode.RECT)
                    8 -> setEditMode(EditImageView.EditMode.FILLED_RECT)
                    9 -> setEditMode(EditImageView.EditMode.CIRCLE)
                    10 -> setEditMode(EditImageView.EditMode.FILLED_CIRCLE)
                }
                toolbarActive = ToolbarActive.NONE
                updateToolbarTints()
                true
            }

            setOnDismissListener {
                toolPopupMenu = null
                if (toolbarActive == ToolbarActive.TOOL) {
                    toolbarActive = ToolbarActive.NONE
                    updateToolbarTints()
                }
            }
        }

        toolPopupMenu = popup
        popup.show()
    }

    private fun dismissToolDropdown() {
        toolPopupMenu?.setOnDismissListener(null)
        toolPopupMenu?.dismiss()
        toolPopupMenu = null
    }

    private fun updateToolbarTints() {
        binding.tbUndo.alpha = TOOLBAR_ALPHA_ACTIVE
        binding.tbRedo.alpha = TOOLBAR_ALPHA_ACTIVE
        if (toolbarActive == ToolbarActive.NONE) {
            binding.tbStyle.alpha = TOOLBAR_ALPHA_ACTIVE
            binding.tbTool.alpha  = TOOLBAR_ALPHA_ACTIVE
            binding.tbCrop.alpha  = TOOLBAR_ALPHA_ACTIVE
        } else {
            binding.tbStyle.alpha = if (toolbarActive == ToolbarActive.STYLE) TOOLBAR_ALPHA_ACTIVE else TOOLBAR_ALPHA_INACTIVE
            binding.tbTool.alpha  = if (toolbarActive == ToolbarActive.TOOL)  TOOLBAR_ALPHA_ACTIVE else TOOLBAR_ALPHA_INACTIVE
            binding.tbCrop.alpha  = TOOLBAR_ALPHA_INACTIVE
        }
    }

    private fun openCropActivity() {
        dismissStylePopup()
        dismissToolDropdown()
        toolbarActive = ToolbarActive.NONE
        updateToolbarTints()

        val bmp = binding.editImageView.getBitmap() ?: return
        val imageUri = writeBitmapToCache(bmp, "crop_source") ?: run {
            Toast.makeText(this, getString(R.string.error_open_crop), Toast.LENGTH_SHORT).show()
            return
        }

        val intent = Intent(this, CropActivity::class.java).apply {
            putExtra(CropActivity.EXTRA_IMAGE_URI, imageUri)
        }
        cropLauncher.launch(intent)
        overrideActivityTransition(OVERRIDE_TRANSITION_OPEN, R.anim.crop_popup_enter, 0)
    }

    private fun writeBitmapToCache(bitmap: Bitmap, prefix: String): Uri? {
        return try {
            val file = File(cacheDir, "${prefix}_${System.currentTimeMillis()}.png")
            FileOutputStream(file).use { out ->
                if (!bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)) return null
            }
            FileProvider.getUriForFile(this, "${packageName}.provider", file)
        } catch (_: Exception) {
            null
        }
    }

    // ── Style popup ───────────────────────────────────────────────────────────

    private fun showStylePopup() {
        val popupView = LayoutInflater.from(this).inflate(R.layout.popup_style_selector, null)
        val tvPresetColors = popupView.findViewById<TextView>(R.id.tvPresetColors)
        val colorWrapContainer = popupView.findViewById<LinearLayout>(R.id.colorSwatchWrapContainer)
        val currentColorRow = popupView.findViewById<LinearLayout>(R.id.currentColorRow)
        val currentColorPreview = popupView.findViewById<View>(R.id.currentColorPreview)
        val brushSizeRow = popupView.findViewById<LinearLayout>(R.id.brushSizeRow)
        val tvBrushSizeStart = popupView.findViewById<TextView>(R.id.tvBrushSizeStart)
        val tvBrushSizeEnd = popupView.findViewById<TextView>(R.id.tvBrushSizeEnd)
        val seekBrushSize = popupView.findViewById<SeekBar>(R.id.seekBrushSizePopup)

        val mode = binding.editImageView.editMode
        val isBlurLikeMode = mode == EditImageView.EditMode.MOSAIC || mode == EditImageView.EditMode.BLUR
        val isFilledShapeMode =
            mode == EditImageView.EditMode.FILLED_RECT || mode == EditImageView.EditMode.FILLED_CIRCLE
        val showColorSelector = !isBlurLikeMode
        val showSizeSlider = !isFilledShapeMode

        tvPresetColors.visibility = if (showColorSelector) View.VISIBLE else View.GONE
        colorWrapContainer.visibility = if (showColorSelector) View.VISIBLE else View.GONE
        currentColorRow.visibility = if (showColorSelector) View.VISIBLE else View.GONE

        brushSizeRow.visibility = if (showSizeSlider) View.VISIBLE else View.GONE
        if (showSizeSlider) {
            if (isBlurLikeMode) {
                tvBrushSizeStart.text = getString(R.string.blur_strength)
                tvBrushSizeEnd.visibility = View.GONE
            } else {
                tvBrushSizeStart.text = getString(R.string.brush_small)
                tvBrushSizeEnd.visibility = View.VISIBLE
            }
        }

        seekBrushSize.progress = ((binding.editImageView.brushSize - BRUSH_SIZE_MIN) / BRUSH_SIZE_STEP)
            .toInt()
            .coerceIn(0, 100)
        seekBrushSize.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar, p: Int, user: Boolean) {
                binding.editImageView.brushSize = BRUSH_SIZE_MIN + p.toFloat() * BRUSH_SIZE_STEP
            }
            override fun onStartTrackingTouch(sb: SeekBar) {}
            override fun onStopTrackingTouch(sb: SeekBar) {}
        })

        val dm = resources.displayMetrics
        val popupWidth = minOf(
            (dm.widthPixels * STYLE_POPUP_MAX_WIDTH_RATIO).toInt(),
            resources.getDimensionPixelSize(R.dimen.style_popup_max_width)
        )
        if (showColorSelector) {
            buildPresetColorSwatches(colorWrapContainer, currentColorPreview, popupWidth)
        }

        val openCustomColorPicker = {
            showCustomColorDialog { selected ->
                customColor = selected
                applyPaintColor(selected)
                buildPresetColorSwatches(colorWrapContainer, currentColorPreview, popupWidth)
            }
        }

        if (showColorSelector) {
            currentColorPreview.setOnClickListener { openCustomColorPicker() }
        }

        binding.dimOverlay.visibility = View.VISIBLE

        stylePopupWindow = PopupWindow(
            popupView,
            popupWidth,
            LinearLayout.LayoutParams.WRAP_CONTENT,
            true
        ).apply {
            elevation = 12f
            isOutsideTouchable = true
            setBackgroundDrawable(Color.TRANSPARENT.toDrawable())
            setOnDismissListener {
                stylePopupWindow = null
                binding.dimOverlay.visibility = View.GONE
                if (toolbarActive == ToolbarActive.STYLE) {
                    toolbarActive = ToolbarActive.NONE
                    updateToolbarTints()
                }
            }
            showAtLocation(binding.root, Gravity.CENTER, 0, 0)
        }
        // PopupWindow with focusable=true adds its own system dim; remove it so only
        // our dimOverlay is used
        stylePopupWindow?.contentView?.rootView?.let {
            val wm = getSystemService(WINDOW_SERVICE) as android.view.WindowManager
            val decorView = it.parent as? View ?: return@let
            (decorView.layoutParams as? android.view.WindowManager.LayoutParams)?.let { lp ->
                lp.dimAmount = 0f
                lp.flags = lp.flags and android.view.WindowManager.LayoutParams.FLAG_DIM_BEHIND.inv()
                wm.updateViewLayout(decorView, lp)
            }
        }
    }

    private fun dismissStylePopup() {
        stylePopupWindow?.setOnDismissListener(null)
        stylePopupWindow?.dismiss()
        stylePopupWindow = null
        binding.dimOverlay.visibility = View.GONE
    }

    // ── Color swatches ────────────────────────────────────────────────────────

    private fun buildPresetColorSwatches(
        container: LinearLayout,
        currentColorPreview: View,
        popupWidthPx: Int
    ) {
        container.removeAllViews()
        val padding = resources.getDimensionPixelSize(R.dimen.popup_outer_padding)
        val size = resources.getDimensionPixelSize(R.dimen.swatch_size)
        val margin = resources.getDimensionPixelSize(R.dimen.swatch_margin)
        val strokeW = resources.getDimension(R.dimen.swatch_stroke_width)
        val selectedColor = binding.editImageView.paintColor
        val itemWidth = size + margin * 2
        val maxColumns = ((popupWidthPx - padding * 2) / itemWidth).coerceAtLeast(1)

        PALETTE.chunked(maxColumns).forEach { rowColors ->
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                )
            }
            rowColors.forEach { color ->
                val v = View(this)
                val isSelected = color == selectedColor
                v.background = makeSwatchDrawable(
                    color, (size / 2f), strokeW,
                    if (isSelected) Color.BLACK else 0xFFBBBBBB.toInt()
                )
                val swatchLp = android.widget.FrameLayout.LayoutParams(size, size, Gravity.CENTER)
                v.layoutParams = swatchLp
                v.alpha = if (isSelected) 1f else 0.7f
                v.setOnClickListener {
                    applyPaintColor(color)
                    buildPresetColorSwatches(container, currentColorPreview, popupWidthPx)
                }
                val slot = android.widget.FrameLayout(this).apply {
                    layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                    setPadding(margin, margin, margin, margin)
                    addView(v)
                }
                row.addView(slot)
            }
            repeat((maxColumns - rowColors.size).coerceAtLeast(0)) {
                row.addView(
                    android.widget.FrameLayout(this).apply {
                        layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                        setPadding(margin, margin, margin, margin)
                    }
                )
            }
            container.addView(row)
        }

        currentColorPreview.background = makeSwatchDrawable(selectedColor, size / 2f, strokeW, 0xFFBBBBBB.toInt())
    }

    private fun applyPaintColor(color: Int) {
        binding.editImageView.paintColor = color
        customColor = color
        stylePrefs.edit { putInt(KEY_LAST_PAINT_COLOR, color) }
        updateStyleSelectorIcon()
    }

    private fun restoreLastPaintColor() {
        val color = stylePrefs.getInt(KEY_LAST_PAINT_COLOR, Color.BLACK)
        binding.editImageView.paintColor = color
        if (color !in PALETTE) {
            customColor = color
        }
        updateStyleSelectorIcon()
    }

    private fun setEditMode(mode: EditImageView.EditMode) {
        binding.editImageView.editMode = mode
        updateToolSelectorIcon()
    }

    private fun updateToolSelectorIcon() {
        binding.ivTbTool.setImageResource(iconForMode(binding.editImageView.editMode))
    }

    private fun iconForMode(mode: EditImageView.EditMode): Int {
        return when (mode) {
            EditImageView.EditMode.MOVE -> R.drawable.ic_move
            EditImageView.EditMode.PAINT -> R.drawable.ic_smear
            EditImageView.EditMode.MOSAIC -> R.drawable.ic_blur
            EditImageView.EditMode.BLUR -> R.drawable.ic_blur_circle
            EditImageView.EditMode.TEXT -> R.drawable.ic_text_tool
            EditImageView.EditMode.LINE -> R.drawable.ic_shape_line
            EditImageView.EditMode.ARROW -> R.drawable.ic_shape_arrow
            EditImageView.EditMode.RECT -> R.drawable.ic_shape_rect
            EditImageView.EditMode.FILLED_RECT -> R.drawable.ic_shape_rect_filled
            EditImageView.EditMode.CIRCLE -> R.drawable.ic_shape_circle
            EditImageView.EditMode.FILLED_CIRCLE -> R.drawable.ic_shape_circle_filled
            EditImageView.EditMode.CROP -> R.drawable.ic_crop
            EditImageView.EditMode.NONE -> R.drawable.ic_smear
        }
    }

    private fun updateStyleSelectorIcon() {
        val color = binding.editImageView.paintColor
        val size = resources.getDimensionPixelSize(R.dimen.edit_toolbar_icon_size)
        val radius = size / 2f
        val strokeWidthPx = resources.getDimension(R.dimen.swatch_stroke_width)
        binding.ivTbStyle.setImageDrawable(makeSwatchDrawable(color, radius, strokeWidthPx, Color.WHITE, 4f))
        binding.ivTbStyle.scaleType = ImageView.ScaleType.FIT_CENTER
    }

    private fun showCustomColorDialog(onColorSelected: (Int) -> Unit) {
        val initial = customColor ?: binding.editImageView.paintColor
        var alpha = Color.alpha(initial)
        var red = Color.red(initial)
        var green = Color.green(initial)
        var blue = Color.blue(initial)

        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(
                resources.getDimensionPixelSize(R.dimen.color_dialog_padding_h),
                resources.getDimensionPixelSize(R.dimen.color_dialog_padding_top),
                resources.getDimensionPixelSize(R.dimen.color_dialog_padding_h),
                resources.getDimensionPixelSize(R.dimen.color_dialog_padding_bottom)
            )
        }

        val preview = View(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                resources.getDimensionPixelSize(R.dimen.color_dialog_preview_height)
            )
            background = makeAlphaPreviewDrawable(initial)
        }
        container.addView(preview)

        val hexRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_HORIZONTAL or Gravity.CENTER_VERTICAL
            setPadding(0, resources.getDimensionPixelSize(R.dimen.color_dialog_hex_row_padding_v), 0, resources.getDimensionPixelSize(R.dimen.color_dialog_hex_row_padding_v))
        }

        val hexPrefix = TextView(this).apply {
            text = "#"
            setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, resources.getDimension(R.dimen.color_dialog_hex_text_size))
            setTextColor(Color.BLACK)
            setPadding(0, 0, resources.getDimensionPixelSize(R.dimen.color_dialog_hex_prefix_padding_end), 0)
        }

        val hexInput = EditText(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
            setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, resources.getDimension(R.dimen.color_dialog_hex_text_size))
            setTextColor(Color.BLACK)
            gravity = Gravity.CENTER_HORIZONTAL
            inputType = android.text.InputType.TYPE_CLASS_TEXT
            filters = arrayOf(InputFilter.LengthFilter(8))
            setEms(8)
        }

        hexRow.addView(hexPrefix)
        hexRow.addView(hexInput)
        container.addView(hexRow)

        var syncingFromInput = false
        var syncingFromSliders = false

        fun currentColor() = Color.argb(alpha, red, green, blue)

        fun updatePreviewAndInput() {
            val c = currentColor()
            preview.background = makeAlphaPreviewDrawable(c)
            val hex = String.format("%08X", c)
            syncingFromSliders = true
            hexInput.setText(hex)
            hexInput.setSelection(hex.length)
            syncingFromSliders = false
            hexInput.error = null
        }

        fun addChannelRow(label: String, startValue: Int, onChanged: (Int) -> Unit): SeekBar {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            val tv = TextView(this).apply {
                text = label
                setTextColor(Color.BLACK)
                setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, resources.getDimension(R.dimen.color_dialog_channel_text_size))
                layoutParams = LinearLayout.LayoutParams(resources.getDimensionPixelSize(R.dimen.color_dialog_channel_label_width), LinearLayout.LayoutParams.WRAP_CONTENT)
            }
            val seek = SeekBar(this).apply {
                max = 255
                progress = startValue
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            }
            val valueView = TextView(this).apply {
                text = startValue.toString()
                setTextColor(Color.BLACK)
                setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, resources.getDimension(R.dimen.color_dialog_channel_text_size))
                gravity = Gravity.END
                layoutParams = LinearLayout.LayoutParams(resources.getDimensionPixelSize(R.dimen.color_dialog_channel_value_width), LinearLayout.LayoutParams.WRAP_CONTENT)
            }
            seek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar, progress: Int, fromUser: Boolean) {
                    valueView.text = progress.toString()
                    onChanged(progress)
                    if (!syncingFromInput) {
                        updatePreviewAndInput()
                    }
                }
                override fun onStartTrackingTouch(sb: SeekBar) {}
                override fun onStopTrackingTouch(sb: SeekBar) {}
            })
            row.addView(tv)
            row.addView(seek)
            row.addView(valueView)
            container.addView(row)
            return seek
        }

        val alphaSeek = addChannelRow(getString(R.string.custom_color_alpha), alpha) { alpha = it }
        val redSeek = addChannelRow(getString(R.string.custom_color_red), red) { red = it }
        val greenSeek = addChannelRow(getString(R.string.custom_color_green), green) { green = it }
        val blueSeek = addChannelRow(getString(R.string.custom_color_blue), blue) { blue = it }

        fun parseArgbFromInput(raw: String): Int? {
            val normalized = raw.trim().removePrefix("#")
            return when (normalized.length) {
                6 -> normalized.toLongOrNull(16)?.let { v ->
                    val r = ((v shr 16) and 0xFF).toInt()
                    val g = ((v shr 8) and 0xFF).toInt()
                    val b = (v and 0xFF).toInt()
                    Color.argb(255, r, g, b)
                }
                8 -> normalized.toLongOrNull(16)?.toInt()
                else -> null
            }
        }

        hexInput.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) {
                if (syncingFromSliders) return
                val raw = s?.toString().orEmpty()
                if (raw.isBlank()) {
                    hexInput.error = null
                    return
                }
                val parsed = parseArgbFromInput(raw)
                if (parsed == null) {
                    val normalized = raw.trim().removePrefix("#")
                    if (normalized.length == 6 || normalized.length == 8) {
                        hexInput.error = getString(R.string.custom_color_input_error)
                    } else {
                        hexInput.error = null
                    }
                    return
                }

                syncingFromInput = true
                alpha = Color.alpha(parsed)
                red = Color.red(parsed)
                green = Color.green(parsed)
                blue = Color.blue(parsed)
                alphaSeek.progress = alpha
                redSeek.progress = red
                greenSeek.progress = green
                blueSeek.progress = blue
                preview.background = makeAlphaPreviewDrawable(currentColor())
                hexInput.error = null
                syncingFromInput = false
            }
        })

        updatePreviewAndInput()

        AlertDialog.Builder(this)
            .setTitle(getString(R.string.custom_color_title))
            .setView(container)
            .setNegativeButton(getString(R.string.cancel), null)
            .setPositiveButton(getString(R.string.apply)) { _, _ ->
                onColorSelected(Color.argb(alpha, red, green, blue))
            }
            .create()
            .also { dialog ->
                // Clear before show so the system never renders its own dim layer;
                // our dimOverlay already handles the background darkening.
                dialog.window?.clearFlags(android.view.WindowManager.LayoutParams.FLAG_DIM_BEHIND)
                dialog.show()
            }
    }

    // Shared checkerboard paints (created once, used by both swatch and preview drawables)
    private val checkerLightPaint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFF0F0F0.toInt()
        style = android.graphics.Paint.Style.FILL
    }
    private val checkerDarkPaint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFD5D5D5.toInt()
        style = android.graphics.Paint.Style.FILL
    }

    /** Draw an alternating light/dark checkerboard grid inside [left,top,right,bottom]. */
    private fun android.graphics.Canvas.drawCheckerboard(
        left: Float, top: Float, right: Float, bottom: Float, cellPx: Float
    ) {
        var y = top; var row = 0
        while (y < bottom) {
            var x = left; var col = 0
            while (x < right) {
                val p = if ((row + col) % 2 == 0) checkerLightPaint else checkerDarkPaint
                drawRect(x, y, minOf(x + cellPx, right), minOf(y + cellPx, bottom), p)
                x += cellPx; col++
            }
            y += cellPx; row++
        }
    }

    private fun makeSwatchDrawable(color: Int, radius: Float, strokeW: Float, strokeColor: Int = Color.WHITE, cellSize: Float = 8f)
        : android.graphics.drawable.Drawable {
        return object : android.graphics.drawable.Drawable() {
            private val fp = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
                this.color = color
                style = android.graphics.Paint.Style.FILL
            }
            private val sp = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
                this.color = strokeColor
                style = android.graphics.Paint.Style.STROKE
                strokeWidth = strokeW
            }

            override fun draw(c: android.graphics.Canvas) {
                val cx = bounds.exactCenterX()
                val cy = bounds.exactCenterY()
                val fillRadius = (radius - strokeW).coerceAtLeast(0f)
                val cell = (resources.displayMetrics.density * cellSize).coerceAtLeast(2f)
                val clipPath = android.graphics.Path().apply {
                    addCircle(cx, cy, fillRadius, android.graphics.Path.Direction.CW)
                }
                c.withClip(clipPath) {
                    drawCheckerboard(cx - fillRadius, cy - fillRadius, cx + fillRadius, cy + fillRadius, cell)
                }
                c.drawCircle(cx, cy, fillRadius, fp)
                c.drawCircle(cx, cy, fillRadius, sp)
            }

            override fun setAlpha(a: Int) { fp.alpha = a; sp.alpha = a }
            override fun setColorFilter(cf: android.graphics.ColorFilter?) { fp.colorFilter = cf }
            @Suppress("OVERRIDE_DEPRECATION")
            override fun getOpacity() = android.graphics.PixelFormat.TRANSLUCENT
        }
    }

    private fun makeAlphaPreviewDrawable(color: Int): android.graphics.drawable.Drawable {
        return object : android.graphics.drawable.Drawable() {
            private val overlay = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
                this.color = color
                style = android.graphics.Paint.Style.FILL
            }

            override fun draw(c: android.graphics.Canvas) {
                val cell = (resources.displayMetrics.density * 8f).coerceAtLeast(2f)
                c.drawCheckerboard(bounds.left.toFloat(), bounds.top.toFloat(), bounds.right.toFloat(), bounds.bottom.toFloat(), cell)
                c.drawRect(bounds, overlay)
            }

            override fun setAlpha(alpha: Int) { overlay.alpha = alpha }
            override fun setColorFilter(colorFilter: android.graphics.ColorFilter?) { overlay.colorFilter = colorFilter }
            @Suppress("OVERRIDE_DEPRECATION")
            override fun getOpacity() = android.graphics.PixelFormat.TRANSLUCENT
        }
    }

    // ── Save / Share ──────────────────────────────────────────────────────────

    private fun saveToGallery() {
        if (!binding.editImageView.isModified) {
            Toast.makeText(this, getString(R.string.no_changes_to_save), Toast.LENGTH_SHORT).show()
            return
        }

        val bmp = binding.editImageView.getBitmap() ?: run {
            Toast.makeText(this, getString(R.string.save_failed), Toast.LENGTH_SHORT).show()
            return
        }
        if (widgetId != AppWidgetManager.INVALID_APPWIDGET_ID) {
            try {
                WidgetImageStore.writeBitmap(this, widgetId, bmp)
                DesktopImageWidgetProvider.updateWidget(this, widgetId)
                binding.editImageView.markSaved()
                Toast.makeText(this, getString(R.string.widget_image_updated), Toast.LENGTH_SHORT).show()
            } catch (_: Exception) {
                Toast.makeText(this, getString(R.string.widget_image_update_failed), Toast.LENGTH_SHORT).show()
            }
            return
        }

        try {
            val prefs = getSharedPreferences(SettingsActivity.PREFS_NAME, MODE_PRIVATE)
            val customTreeUriString = prefs.getString(SettingsActivity.KEY_SAVE_TREE_URI, null)

            val timestamp = java.text.SimpleDateFormat("yyyy-MM-dd_HH-mm-ss", java.util.Locale.getDefault())
                .format(java.util.Date())
            val fileName = "edit_$timestamp.png"

            if (customTreeUriString != null) {
                val treeUri = customTreeUriString.toUri()
                val dir = DocumentFile.fromTreeUri(this, treeUri)
                    ?: throw Exception("cannot open tree uri")
                val file = dir.createFile("image/png", fileName)
                    ?: throw Exception("createFile returned null")
                contentResolver.openOutputStream(file.uri)?.use { out ->
                    if (!bmp.compress(Bitmap.CompressFormat.PNG, 100, out))
                        throw Exception("compress failed")
                }
            } else {
                val values = ContentValues().apply {
                    put(MediaStore.Images.Media.DISPLAY_NAME, fileName)
                    put(MediaStore.Images.Media.MIME_TYPE, "image/png")
                    put(MediaStore.Images.Media.RELATIVE_PATH, SettingsActivity.DEFAULT_SAVE_PATH)
                }
                val uri = contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
                    ?: throw Exception("insert returned null")
                contentResolver.openOutputStream(uri)?.use { out ->
                    if (!bmp.compress(Bitmap.CompressFormat.PNG, 100, out))
                        throw Exception("compress failed")
                }
            }
            binding.editImageView.markSaved()
            Toast.makeText(this, getString(R.string.saved), Toast.LENGTH_SHORT).show()
        } catch (_: Exception) {
            Toast.makeText(this, getString(R.string.save_failed), Toast.LENGTH_SHORT).show()
        }
    }

    private fun shareImage() {
        val bmp = binding.editImageView.getBitmap() ?: return
        try {
            val file = File(cacheDir, "share_${System.currentTimeMillis()}.png")
            FileOutputStream(file).use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
            val uri = FileProvider.getUriForFile(this, "${packageName}.provider", file)
            val intent = Intent(Intent.ACTION_SEND).apply {
                type = "image/png"
                putExtra(Intent.EXTRA_STREAM, uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            startActivity(Intent.createChooser(intent, null))
        } catch (_: Exception) {
            Toast.makeText(this, getString(R.string.save_failed), Toast.LENGTH_SHORT).show()
        }
    }
}
