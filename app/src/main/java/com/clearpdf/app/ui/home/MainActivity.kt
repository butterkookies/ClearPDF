package com.clearpdf.app.ui.home

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.View
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.recyclerview.widget.LinearLayoutManager
import com.clearpdf.app.R
import com.clearpdf.app.data.RecentDocumentsStore
import com.clearpdf.app.databinding.ActivityMainBinding
import com.clearpdf.app.domain.RecentDocument
import com.clearpdf.app.ui.common.UpdatePromptController
import com.clearpdf.app.ui.viewer.PdfViewerActivity
import com.google.android.material.dialog.MaterialAlertDialogBuilder

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private lateinit var store: RecentDocumentsStore
    private lateinit var adapter: RecentDocumentsAdapter

    private val openDocumentLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri != null) {
            try {
                contentResolver.takePersistableUriPermission(
                    uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION
                )
            } catch (_: SecurityException) {
            }
            launchViewer(uri)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)

        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        store = RecentDocumentsStore(this)
        adapter = RecentDocumentsAdapter(
            onOpenClick = { doc -> openRecentDocument(doc) },
            onRemoveClick = { doc ->
                store.removeRecent(doc.uriString)
                refreshRecents()
            }
        )

        binding.rvRecents.layoutManager = LinearLayoutManager(this)
        binding.rvRecents.adapter = adapter

        binding.fabOpenPdf.setOnClickListener {
            openDocumentLauncher.launch(arrayOf("application/pdf"))
        }

        binding.btnClearRecents.setOnClickListener {
            MaterialAlertDialogBuilder(this)
                .setTitle(R.string.clear_recents_title)
                .setMessage(R.string.clear_recents_message)
                .setNegativeButton(R.string.cancel, null)
                .setPositiveButton(R.string.clear) { _, _ ->
                    store.clearRecents()
                    refreshRecents()
                }
                .show()
        }

        applyWindowInsets()
        UpdatePromptController.checkOncePerSession(this, store)
    }

    override fun onResume() {
        super.onResume()
        refreshRecents()
    }

    private fun applyWindowInsets() {
        val baseFabMarginBottom = (20 * resources.displayMetrics.density).toInt()
        val baseFabMarginEnd = (20 * resources.displayMetrics.density).toInt()

        ViewCompat.setOnApplyWindowInsetsListener(binding.rootContainer) { _, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            binding.rootContainer.setPadding(bars.left, bars.top, bars.right, 0)
            binding.rvRecents.setPadding(
                0,
                0,
                0,
                (96 * resources.displayMetrics.density).toInt() + bars.bottom
            )
            val lp = binding.fabOpenPdf.layoutParams as? android.view.ViewGroup.MarginLayoutParams
            if (lp != null) {
                lp.bottomMargin = baseFabMarginBottom + bars.bottom
                lp.marginEnd = baseFabMarginEnd
                binding.fabOpenPdf.layoutParams = lp
            }
            insets
        }
    }

    private fun refreshRecents() {
        val recents = store.getRecents(persistableOnly = true)
        adapter.submitList(recents)
        val hasItems = recents.isNotEmpty()
        binding.emptyState.visibility = if (hasItems) View.GONE else View.VISIBLE
        binding.rvRecents.visibility = if (hasItems) View.VISIBLE else View.GONE
        binding.tvRecentLabel.visibility = if (hasItems) View.VISIBLE else View.GONE
        binding.btnClearRecents.visibility = if (hasItems) View.VISIBLE else View.GONE
    }

    private fun openRecentDocument(doc: RecentDocument) {
        val uri = Uri.parse(doc.uriString)
        val accessible = try {
            contentResolver.openFileDescriptor(uri, "r")?.use { true } ?: false
        } catch (_: Exception) {
            false
        }

        if (!accessible) {
            MaterialAlertDialogBuilder(this)
                .setTitle(R.string.file_missing_title)
                .setMessage(R.string.file_missing_message)
                .setNegativeButton(R.string.cancel, null)
                .setPositiveButton(R.string.remove) { _, _ ->
                    store.removeRecent(doc.uriString)
                    refreshRecents()
                }
                .show()
            return
        }

        launchViewer(uri)
    }

    private fun launchViewer(uri: Uri) {
        val intent = Intent(this, PdfViewerActivity::class.java).apply {
            data = uri
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            putExtra(PdfViewerActivity.EXTRA_FROM_HOME, true)
        }
        startActivity(intent)
    }
}
