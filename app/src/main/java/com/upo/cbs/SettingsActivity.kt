package com.upo.cbs

import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.DocumentsContract
import android.os.Bundle
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import com.upo.cbs.databinding.ActivitySettingsBinding
import androidx.core.content.edit
import androidx.core.net.toUri

class SettingsActivity : AppCompatActivity() {

    companion object {
        const val PREFS_NAME = "app_prefs"
        const val KEY_SAVE_TREE_URI = "save_tree_uri"
        const val DEFAULT_SAVE_PATH = "Pictures/PhotoEditor"
    }

    private lateinit var binding: ActivitySettingsBinding

    private val dirPickerLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocumentTree()
    ) { uri: Uri? ->
        if (uri == null) return@registerForActivityResult
        val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        contentResolver.takePersistableUriPermission(uri, flags)
        getSharedPreferences(PREFS_NAME, MODE_PRIVATE)
            .edit {
                putString(KEY_SAVE_TREE_URI, uri.toString())
            }
        updateSavePathDisplay()
        Toast.makeText(this, getString(R.string.settings_save_path_updated), Toast.LENGTH_SHORT).show()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        binding = ActivitySettingsBinding.inflate(layoutInflater)
        setContentView(binding.root)
        applySystemBarInsets()

        binding.btnBack.setOnClickListener { finish() }
        binding.itemSavePath.setOnClickListener {
            val initialUri = DocumentsContract.buildDocumentUri(
                "com.android.external storage.documents",
                "primary:$DEFAULT_SAVE_PATH"
            )
            dirPickerLauncher.launch(initialUri)
        }

        binding.tvVersion.text = getAppVersionName()
        updateSavePathDisplay()
    }

    private fun getAppVersionName(): String {
        return try {
            val info = packageManager.getPackageInfo(packageName, PackageManager.PackageInfoFlags.of(0))
            info.versionName ?: "-"
        } catch (_: Exception) {
            "-"
        }
    }

    private fun applySystemBarInsets() {
        val titleBar = binding.titleBar
        val baseHeight = titleBar.layoutParams.height
        val basePaddingTop = titleBar.paddingTop
        val basePaddingLeft = titleBar.paddingLeft
        val basePaddingRight = titleBar.paddingRight
        val basePaddingBottom = titleBar.paddingBottom

        ViewCompat.setOnApplyWindowInsetsListener(binding.settingsRoot) { _, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            titleBar.layoutParams.height = baseHeight + bars.top
            titleBar.setPadding(
                basePaddingLeft + bars.left,
                basePaddingTop + bars.top,
                basePaddingRight + bars.right,
                basePaddingBottom
            )
            titleBar.requestLayout()
            insets
        }
        ViewCompat.requestApplyInsets(binding.settingsRoot)
    }

    private fun updateSavePathDisplay() {
        val uriString = getSharedPreferences(PREFS_NAME, MODE_PRIVATE)
            .getString(KEY_SAVE_TREE_URI, null)
        if (uriString == null) {
            binding.tvSavePathValue.text = DEFAULT_SAVE_PATH
        } else {
            val displayPath = uriString.toUri().lastPathSegment
                ?.removePrefix("primary:")
                ?: uriString
            binding.tvSavePathValue.text = displayPath
        }
    }
}
