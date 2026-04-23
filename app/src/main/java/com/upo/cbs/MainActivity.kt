package com.upo.cbs

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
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

    private val cameraPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted: Boolean ->
        if (granted) doLaunchCamera()
        else Toast.makeText(this, getString(R.string.permission_required), Toast.LENGTH_SHORT).show()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)
        applySystemBarInsets()

        binding.btnGallery.setOnClickListener { galleryLauncher.launch("image/*") }
        binding.btnCamera.setOnClickListener  { launchCameraWithPermission() }
        binding.btnCanvas.setOnClickListener  { openWhiteCanvas() }
    }

    private fun applySystemBarInsets() {
        val actions = binding.entryActions
        val baseLeft = actions.paddingLeft
        val baseTop = actions.paddingTop
        val baseRight = actions.paddingRight
        val baseBottom = actions.paddingBottom

        ViewCompat.setOnApplyWindowInsetsListener(actions) { view, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            view.setPadding(
                baseLeft + bars.left,
                baseTop,
                baseRight + bars.right,
                baseBottom + bars.bottom
            )
            insets
        }
        ViewCompat.requestApplyInsets(actions)
    }

    private fun launchCameraWithPermission() {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA)
            == PackageManager.PERMISSION_GRANTED
        ) {
            doLaunchCamera()
        } else {
            cameraPermissionLauncher.launch(Manifest.permission.CAMERA)
        }
    }

    private fun doLaunchCamera() {
        val imageFile = File(cacheDir, "camera_capture_${System.currentTimeMillis()}.jpg")
        cameraImageUri = FileProvider.getUriForFile(this, "${packageName}.provider", imageFile)
        cameraLauncher.launch(cameraImageUri)
    }

    /** White canvas at device screen resolution. */
    private fun openWhiteCanvas() {
        val dm = resources.displayMetrics
        openEditor(canvasWidth = dm.widthPixels, canvasHeight = dm.heightPixels)
    }

    private fun openEditor(imageUri: Uri? = null, canvasWidth: Int = 0, canvasHeight: Int = 0) {
        val intent = Intent(this, EditActivity::class.java).apply {
            imageUri?.let { putExtra(EditActivity.EXTRA_IMAGE_URI, it) }
            if (canvasWidth > 0) {
                putExtra(EditActivity.EXTRA_BITMAP_WIDTH,  canvasWidth)
                putExtra(EditActivity.EXTRA_BITMAP_HEIGHT, canvasHeight)
            }
        }
        startActivity(intent)
    }
}
