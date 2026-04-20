package com.upo.cbs

import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.os.Bundle
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.FileProvider
import com.upo.cbs.databinding.ActivityMainBinding
import java.io.File

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private var cameraImageUri: Uri? = null

    private val galleryLauncher = registerForActivityResult(
        ActivityResultContracts.GetContent()
    ) { uri: Uri? ->
        uri?.let { openEditor(imageUri = it) }
    }

    private val cameraLauncher = registerForActivityResult(
        ActivityResultContracts.TakePicture()
    ) { success: Boolean ->
        if (success) cameraImageUri?.let { openEditor(imageUri = it) }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        binding.btnGallery.setOnClickListener {
            galleryLauncher.launch("image/*")
        }

        binding.btnCamera.setOnClickListener {
            launchCamera()
        }

        binding.btnCanvas.setOnClickListener {
            showCanvasSizeDialog()
        }
    }

    private fun launchCamera() {
        val imageFile = File(cacheDir, "camera_capture.jpg")
        cameraImageUri = FileProvider.getUriForFile(this, "${packageName}.provider", imageFile)
        cameraLauncher.launch(cameraImageUri)
    }

    private fun showCanvasSizeDialog() {
        val labels = arrayOf(
            getString(R.string.canvas_a4_landscape),
            getString(R.string.canvas_hd),
            getString(R.string.canvas_square)
        )
        val dimensions = listOf(1754 to 1240, 1920 to 1080, 1080 to 1080)

        AlertDialog.Builder(this)
            .setTitle(R.string.canvas_size)
            .setItems(labels) { _, which ->
                val (w, h) = dimensions[which]
                openEditor(canvasWidth = w, canvasHeight = h)
            }
            .show()
    }

    private fun openEditor(imageUri: Uri? = null, canvasWidth: Int = 0, canvasHeight: Int = 0) {
        val intent = Intent(this, EditActivity::class.java).apply {
            imageUri?.let { putExtra(EditActivity.EXTRA_IMAGE_URI, it.toString()) }
            if (canvasWidth > 0) {
                putExtra(EditActivity.EXTRA_CANVAS_WIDTH, canvasWidth)
                putExtra(EditActivity.EXTRA_CANVAS_HEIGHT, canvasHeight)
            }
        }
        startActivity(intent)
    }
}
