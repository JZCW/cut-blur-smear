package com.upo.cbs

import android.content.Intent
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Bundle
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.constraintlayout.widget.ConstraintLayout
import androidx.core.content.FileProvider
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updateLayoutParams
import com.upo.cbs.databinding.ActivityCropBinding
import com.upo.cbs.view.EditImageView

class CropActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_IMAGE_URI = "crop_image_uri"
        const val EXTRA_CROP_LEFT = "crop_left"
        const val EXTRA_CROP_TOP = "crop_top"
        const val EXTRA_CROP_RIGHT = "crop_right"
        const val EXTRA_CROP_BOTTOM = "crop_bottom"
    }

    private lateinit var binding: ActivityCropBinding

    override fun finish() {
        super.finish()
        overridePendingTransition(0, R.anim.crop_popup_exit)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        binding = ActivityCropBinding.inflate(layoutInflater)
        setContentView(binding.root)
        applySystemBarInsets()
        setupTitleBar()
        loadImageForCrop()
    }

    private fun applySystemBarInsets() {
        val root = binding.root
        val titleBar = binding.titleBar

        val rootBaseLeft = root.paddingLeft
        val rootBaseRight = root.paddingRight
        val rootBaseBottom = root.paddingBottom

        val titleBaseHeight = titleBar.layoutParams.height
        val titleBaseLeft = titleBar.paddingLeft
        val titleBaseTop = titleBar.paddingTop
        val titleBaseRight = titleBar.paddingRight
        val titleBaseBottom = titleBar.paddingBottom

        ViewCompat.setOnApplyWindowInsetsListener(root) { _, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())

            root.setPadding(
                rootBaseLeft + bars.left,
                0,
                rootBaseRight + bars.right,
                rootBaseBottom + bars.bottom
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

            insets
        }
        ViewCompat.requestApplyInsets(root)
    }

    private fun setupTitleBar() {
        binding.btnBack.setOnClickListener { finish() }
        binding.btnConfirm.setOnClickListener { confirmCrop() }
    }

    private fun loadImageForCrop() {
        val uri = intent.getParcelableExtra<Uri>(EXTRA_IMAGE_URI)
        if (uri == null) {
            Toast.makeText(this, getString(R.string.error_load_image), Toast.LENGTH_SHORT).show()
            finish()
            return
        }
        try {
            contentResolver.openInputStream(uri)?.use { stream ->
                val bmp = BitmapFactory.decodeStream(stream)
                if (bmp == null) {
                    Toast.makeText(this, getString(R.string.error_load_image), Toast.LENGTH_SHORT).show()
                    finish()
                    return
                }
                binding.editImageView.setBitmap(bmp)
                binding.editImageView.editMode = EditImageView.EditMode.CROP
            }
        } catch (_: Exception) {
            Toast.makeText(this, getString(R.string.error_load_image), Toast.LENGTH_SHORT).show()
            finish()
        }
    }

    private fun confirmCrop() {
        val cropRect = binding.editImageView.getCropRectSnapshot() ?: run {
            Toast.makeText(this, getString(R.string.crop_failed), Toast.LENGTH_SHORT).show()
            return
        }
        val data = Intent()
            .putExtra(EXTRA_CROP_LEFT, cropRect.left)
            .putExtra(EXTRA_CROP_TOP, cropRect.top)
            .putExtra(EXTRA_CROP_RIGHT, cropRect.right)
            .putExtra(EXTRA_CROP_BOTTOM, cropRect.bottom)
        setResult(RESULT_OK, data)
        finish()
    }
}