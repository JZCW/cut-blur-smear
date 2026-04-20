package com.upo.cbs

import android.content.ContentValues
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.os.Environment
import android.provider.MediaStore
import android.view.View
import android.widget.ImageView
import android.widget.SeekBar
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.FileProvider
import androidx.core.graphics.drawable.toDrawable
import com.upo.cbs.databinding.ActivityEditBinding
import com.upo.cbs.view.EditImageView
import java.io.File

class EditActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_IMAGE_URI    = "extra_image_uri"
        const val EXTRA_CANVAS_WIDTH  = "extra_canvas_width"
        const val EXTRA_CANVAS_HEIGHT = "extra_canvas_height"
    }

    private lateinit var binding: ActivityEditBinding

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityEditBinding.inflate(layoutInflater)
        setContentView(binding.root)

        loadImage()
        setupToolbar()
        setupOptions()
    }

    // ── Image loading ─────────────────────────────────────────────────────────

    private fun loadImage() {
        val uriString = intent.getStringExtra(EXTRA_IMAGE_URI)
        val cw = intent.getIntExtra(EXTRA_CANVAS_WIDTH, 0)
        val ch = intent.getIntExtra(EXTRA_CANVAS_HEIGHT, 0)

        val bitmap: Bitmap? = when {
            uriString != null -> decodeBitmap(Uri.parse(uriString))
            cw > 0 -> Bitmap.createBitmap(cw, ch, Bitmap.Config.ARGB_8888).also {
                it.eraseColor(Color.WHITE)
            }
            else -> null
        }

        bitmap?.let { binding.editImageView.setBitmap(it) }
    }

    private fun decodeBitmap(uri: Uri): Bitmap? = try {
        contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it) }
    } catch (e: Exception) {
        Toast.makeText(this, e.message, Toast.LENGTH_SHORT).show()
        null
    }

    // ── Toolbar state machine ─────────────────────────────────────────────────

    private var activeTool: EditImageView.EditMode = EditImageView.EditMode.NONE

    private fun setupToolbar() {
        // Normal title bar
        binding.btnBack.setOnClickListener { finish() }
        binding.btnSave.setOnClickListener { saveToGallery() }
        binding.btnShare.setOnClickListener { shareImage() }

        // Tool-active title bar
        binding.btnToolCancel.setOnClickListener { cancelTool() }
        binding.btnToolApply.setOnClickListener { applyTool() }

        // Tool buttons
        binding.btnCrop.setOnClickListener  { activateTool(EditImageView.EditMode.CROP) }
        binding.btnBlur.setOnClickListener  { activateTool(EditImageView.EditMode.BLUR) }
        binding.btnSmear.setOnClickListener { activateTool(EditImageView.EditMode.SMEAR) }
        binding.btnUndo.setOnClickListener  { binding.editImageView.undo(); refreshUndoState() }
    }

    private fun activateTool(mode: EditImageView.EditMode) {
        if (activeTool == mode) return   // already active – no-op
        activeTool = mode
        binding.editImageView.editMode = mode

        // Swap title bars
        binding.titleBarNormal.visibility = View.GONE
        binding.titleBarTool.visibility   = View.VISIBLE
        binding.tvToolName.text = when (mode) {
            EditImageView.EditMode.CROP  -> getString(R.string.crop)
            EditImageView.EditMode.BLUR  -> getString(R.string.blur)
            EditImageView.EditMode.SMEAR -> getString(R.string.smear)
            EditImageView.EditMode.NONE  -> ""
        }

        // Options row visibility
        binding.optionsRow.visibility       = if (mode != EditImageView.EditMode.CROP) View.VISIBLE else View.GONE
        binding.colorPaletteRow.visibility  = if (mode == EditImageView.EditMode.SMEAR) View.VISIBLE else View.GONE
        binding.brushSizeRow.visibility     = View.VISIBLE

        // Highlight active tool icon
        refreshToolHighlights()
    }

    private fun applyTool() {
        when (activeTool) {
            EditImageView.EditMode.CROP -> binding.editImageView.applyCrop()
            else -> { /* blur/smear applied live; just commit the session */ }
        }
        exitTool()
    }

    private fun cancelTool() {
        binding.editImageView.cancelTool()
        exitTool()
    }

    private fun exitTool() {
        activeTool = EditImageView.EditMode.NONE
        binding.titleBarNormal.visibility = View.VISIBLE
        binding.titleBarTool.visibility   = View.GONE
        binding.optionsRow.visibility     = View.GONE
        refreshToolHighlights()
        refreshUndoState()
    }

    private fun refreshToolHighlights() {
        mapOf(
            binding.iconCrop  to EditImageView.EditMode.CROP,
            binding.iconBlur  to EditImageView.EditMode.BLUR,
            binding.iconSmear to EditImageView.EditMode.SMEAR
        ).forEach { (icon, mode) ->
            val tint = if (mode == activeTool) R.color.tool_selected_tint else R.color.tool_normal_tint
            icon.setColorFilter(getColor(tint))
        }
        val undoTint = if (binding.editImageView.canUndo()) R.color.tool_normal_tint else R.color.edit_bg
        binding.iconUndo.setColorFilter(getColor(undoTint))
    }

    private fun refreshUndoState() {
        val undoTint = if (binding.editImageView.canUndo()) R.color.tool_normal_tint else R.color.edit_bg
        binding.iconUndo.setColorFilter(getColor(undoTint))
    }

    // ── Options row (brush size + color palette) ──────────────────────────────

    private fun setupOptions() {
        // Brush size SeekBar
        binding.seekBrushSize.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar, progress: Int, fromUser: Boolean) {
                val size = 20f + progress * 1.4f   // range ~20 – 160 px
                if (activeTool == EditImageView.EditMode.BLUR) {
                    binding.editImageView.blurBrushSize = size
                } else {
                    binding.editImageView.smearBrushSize = size * 0.3f
                }
            }
            override fun onStartTrackingTouch(sb: SeekBar) {}
            override fun onStopTrackingTouch(sb: SeekBar) {}
        })

        // Color swatches
        val colorMap = mapOf(
            binding.colorBlack  to Color.BLACK,
            binding.colorWhite  to Color.WHITE,
            binding.colorRed    to Color.parseColor("#F44336"),
            binding.colorOrange to Color.parseColor("#FF9800"),
            binding.colorYellow to Color.parseColor("#FFEB3B"),
            binding.colorGreen  to Color.parseColor("#4CAF50"),
            binding.colorBlue   to Color.parseColor("#2196F3"),
            binding.colorPurple to Color.parseColor("#9C27B0")
        )
        colorMap.forEach { (swatch, color) ->
            swatch.setOnClickListener {
                binding.editImageView.smearColor = color
                highlightSelectedColor(swatch, colorMap.keys)
            }
        }
    }

    private fun highlightSelectedColor(selected: View, all: Set<View>) {
        all.forEach { swatch ->
            swatch.scaleX = if (swatch === selected) 1.3f else 1.0f
            swatch.scaleY = if (swatch === selected) 1.3f else 1.0f
        }
    }

    // ── Save / Share ──────────────────────────────────────────────────────────

    private fun saveToGallery() {
        val bitmap = binding.editImageView.getBitmap() ?: return
        val name = "CBS_${System.currentTimeMillis()}.jpg"
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, name)
            put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
            put(MediaStore.Images.Media.RELATIVE_PATH,
                Environment.DIRECTORY_PICTURES + "/CutBlurSmear")
        }
        val uri = contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
        uri?.let { dest ->
            contentResolver.openOutputStream(dest)?.use { out ->
                bitmap.compress(Bitmap.CompressFormat.JPEG, 90, out)
            }
            Toast.makeText(this, R.string.saved, Toast.LENGTH_SHORT).show()
        }
    }

    private fun shareImage() {
        val bitmap = binding.editImageView.getBitmap() ?: return
        val file = File(cacheDir, "share_cbs.jpg")
        file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.JPEG, 90, it) }
        val uri = FileProvider.getUriForFile(this, "${packageName}.provider", file)
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "image/jpeg"
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        startActivity(Intent.createChooser(intent, getString(R.string.share)))
    }
}
