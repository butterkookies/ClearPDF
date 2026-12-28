package com.clearpdf.app.ui.viewer

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.print.PrintManager
import android.text.InputType
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.Toast
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.IntentCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.clearpdf.app.R
import com.clearpdf.app.data.OpenErrorReason
import com.clearpdf.app.data.OpenResult
import com.clearpdf.app.data.PageBitmapCache
import com.clearpdf.app.data.PdfDocumentHandle
import com.clearpdf.app.data.PdfDocumentRepository
import com.clearpdf.app.data.RecentDocumentsStore
import com.clearpdf.app.databinding.ActivityPdfViewerBinding
import com.clearpdf.app.domain.DocumentType
import com.clearpdf.app.domain.RecentDocument
import com.clearpdf.app.ui.common.UpdatePromptController
import com.clearpdf.app.ui.office.OfficeViewerActivity
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

class PdfViewerActivity : AppCompatActivity() {

    private lateinit var binding: ActivityPdfViewerBinding
    private lateinit var repository: PdfDocumentRepository
    private lateinit var store: RecentDocumentsStore
    private lateinit var layoutManager: LinearLayoutManager
    private lateinit var insetsController: WindowInsetsControllerCompat

    private var currentUri: Uri? = null
    private var documentHandle: PdfDocumentHandle? = null
    private var pageCache: PageBitmapCache? = null
    private var pageAdapter: PdfPageAdapter? = null

    private var currentPageIndex: Int = 0
    private var isHudVisible: Boolean = true
    private var isNightMode: Boolean = false
    private var isUpdatingSlider: Boolean = false
    private var hasPersistableReadPermission: Boolean = false

    private val openAnotherLauncher = registerForActivityResult(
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
            val mime = try {
                contentResolver.getType(uri)
            } catch (_: Exception) {
                null
            }
            val type = DocumentType.fromMimeAndName(mime, uri.lastPathSegment)
            if (type == DocumentType.DOCX || type == DocumentType.PPTX) {
                val intent = Intent(this, OfficeViewerActivity::class.java).apply {
                    data = uri
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                startActivity(intent)
                finish()
            } else {
                loadDocument(uri)
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)

        binding = ActivityPdfViewerBinding.inflate(layoutInflater)
        setContentView(binding.root)

        repository = PdfDocumentRepository(this)
        store = RecentDocumentsStore(this)
        isNightMode = store.isNightReadingMode()
        insetsController = WindowInsetsControllerCompat(window, binding.root).apply {
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }

        layoutManager = LinearLayoutManager(this)
        binding.rvPages.layoutManager = layoutManager
        binding.rvPages.itemAnimator = null

        setupListeners()
        applyWindowInsets()
        updateNightModeIcon()

        val initialUri = extractUriFromIntent(intent)
        if (initialUri == null) {
            showError(getString(R.string.error_no_uri))
        } else {
            loadDocument(initialUri)
        }

        UpdatePromptController.checkOncePerSession(this, store)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        val uri = extractUriFromIntent(intent)
        if (uri != null) {
            val mime = try {
                contentResolver.getType(uri)
            } catch (_: Exception) {
                null
            }
            val type = DocumentType.fromMimeAndName(mime, uri.lastPathSegment)
            if (type == DocumentType.DOCX || type == DocumentType.PPTX) {
                val intent = Intent(this, OfficeViewerActivity::class.java).apply {
                    data = uri
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                startActivity(intent)
                finish()
            } else {
                loadDocument(uri)
            }
        }
    }

    override fun onPause() {
        super.onPause()
        persistProgress()
    }

    override fun onDestroy() {
        val handle = documentHandle
        documentHandle = null
        pageCache?.clear()
        pageCache = null
        if (handle != null) {
            kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.IO).launch {
                handle.close()
            }
        }
        super.onDestroy()
    }

    private fun setupListeners() {
        binding.btnBack.setOnClickListener {
            finish()
        }

        binding.btnNightMode.setOnClickListener {
            isNightMode = !isNightMode
            store.setNightReadingMode(isNightMode)
            updateNightModeIcon()
            pageAdapter?.setNightMode(isNightMode)
        }

        binding.btnPrint.setOnClickListener {
            printCurrentPdf()
        }

        binding.btnShare.setOnClickListener {
            shareCurrentPdf()
        }

        binding.btnOpenAnother.setOnClickListener {
            openAnotherLauncher.launch(DocumentType.ALL_SUPPORTED_MIME_TYPES)
        }

        binding.tvPagePill.setOnClickListener {
            showJumpToPageDialog()
        }

        binding.rvPages.onSingleTapListener = {
            setHudVisible(!isHudVisible)
        }

        binding.rvPages.onZoomSettledListener = { scale ->
            pageAdapter?.updateZoomScale(scale)
        }

        binding.rvPages.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) {
                updateCurrentPageFromScroll()
            }

            override fun onScrollStateChanged(recyclerView: RecyclerView, newState: Int) {
                if (newState == RecyclerView.SCROLL_STATE_IDLE) {
                    persistProgress()
                }
            }
        })

        binding.rvPages.addOnLayoutChangeListener { _, left, _, right, _, oldLeft, _, oldRight, _ ->
            val newWidth = right - left
            val oldWidth = oldRight - oldLeft
            if (newWidth > 0 && newWidth != oldWidth) {
                pageAdapter?.updateViewportWidth(newWidth)
            }
        }

        binding.pageSlider.addOnChangeListener { _, value, fromUser ->
            if (fromUser && !isUpdatingSlider) {
                val targetIndex = (value.roundToInt() - 1).coerceIn(
                    0,
                    ((documentHandle?.pageCount ?: 1) - 1).coerceAtLeast(0)
                )
                currentPageIndex = targetIndex
                updatePageIndicator()
                layoutManager.scrollToPositionWithOffset(targetIndex, 0)
            }
        }
    }

    private fun applyWindowInsets() {
        val baseBottomMargin = (16 * resources.displayMetrics.density).toInt()
        val topHudMinHeight = (56 * resources.displayMetrics.density).toInt()

        ViewCompat.setOnApplyWindowInsetsListener(binding.viewerRoot) { _, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())

            binding.topHud.setPadding(
                (4 * resources.displayMetrics.density).toInt() + bars.left,
                bars.top,
                (4 * resources.displayMetrics.density).toInt() + bars.right,
                0
            )
            binding.topHud.minimumHeight = topHudMinHeight + bars.top

            val bottomLp = binding.bottomHud.layoutParams as? ViewGroup.MarginLayoutParams
            if (bottomLp != null) {
                bottomLp.bottomMargin = baseBottomMargin + bars.bottom
                bottomLp.marginStart = baseBottomMargin + bars.left
                bottomLp.marginEnd = baseBottomMargin + bars.right
                binding.bottomHud.layoutParams = bottomLp
            }

            binding.rvPages.setPadding(
                bars.left,
                topHudMinHeight + bars.top,
                bars.right,
                (84 * resources.displayMetrics.density).toInt() + bars.bottom
            )

            insets
        }
    }

    private fun extractUriFromIntent(intent: Intent?): Uri? {
        if (intent == null) return null
        return when (intent.action) {
            Intent.ACTION_VIEW -> intent.data
            Intent.ACTION_SEND -> IntentCompat.getParcelableExtra(
                intent,
                Intent.EXTRA_STREAM,
                Uri::class.java
            )
            else -> intent.data ?: intent.getStringExtra(EXTRA_PDF_URI)?.let { Uri.parse(it) }
        }
    }

    private fun loadDocument(uri: Uri, password: String? = null) {
        currentUri = uri
        hasPersistableReadPermission = checkPersistablePermission(uri)

        binding.progressLoading.visibility = View.VISIBLE
        binding.errorOverlay.visibility = View.GONE
        binding.rvPages.resetZoom()

        lifecycleScope.launch {
            val previousHandle = documentHandle
            documentHandle = null
            pageCache?.clear()
            previousHandle?.close()

            when (val result = repository.open(uri, password)) {
                is OpenResult.Success -> onDocumentLoaded(uri, result.handle)
                OpenResult.PasswordRequired -> {
                    binding.progressLoading.visibility = View.GONE
                    promptForPassword(uri, wrongAttempt = !password.isNullOrEmpty())
                }
                is OpenResult.Error -> {
                    binding.progressLoading.visibility = View.GONE
                    val message = when (result.reason) {
                        OpenErrorReason.UNAVAILABLE -> getString(R.string.error_file_unavailable)
                        OpenErrorReason.CORRUPTED -> getString(R.string.error_corrupted)
                        OpenErrorReason.PASSWORD_UNSUPPORTED -> getString(R.string.password_unsupported_message)
                    }
                    showError(message)
                }
            }
        }
    }

    private fun onDocumentLoaded(uri: Uri, handle: PdfDocumentHandle) {
        binding.progressLoading.visibility = View.GONE
        binding.errorOverlay.visibility = View.GONE
        binding.rvPages.visibility = View.VISIBLE
        binding.bottomHud.visibility = View.VISIBLE
        binding.btnPrint.visibility = View.VISIBLE
        binding.btnShare.visibility = View.VISIBLE

        documentHandle = handle
        val cache = PageBitmapCache()
        pageCache = cache

        binding.tvDocTitle.text = handle.displayName

        val widthPx = binding.rvPages.width.takeIf { it > 0 }
            ?: resources.displayMetrics.widthPixels

        val adapter = PdfPageAdapter(
            documentHandle = handle,
            cache = cache,
            scope = lifecycleScope,
            viewportWidthPx = widthPx,
            initialNightMode = isNightMode
        )
        pageAdapter = adapter
        binding.rvPages.adapter = adapter

        if (handle.pageCount <= 1) {
            binding.pageSlider.visibility = View.GONE
        } else {
            binding.pageSlider.visibility = View.VISIBLE
            isUpdatingSlider = true
            binding.pageSlider.valueFrom = 1f
            binding.pageSlider.valueTo = handle.pageCount.toFloat()
            binding.pageSlider.stepSize = 1f
            binding.pageSlider.value = 1f
            isUpdatingSlider = false
        }

        val savedPage = store.getSavedPage(
            uriString = uri.toString(),
            displayName = handle.displayName,
            fileSizeBytes = handle.fileSizeBytes
        )
        currentPageIndex = savedPage.coerceIn(0, (handle.pageCount - 1).coerceAtLeast(0))
        updatePageIndicator()
        if (currentPageIndex > 0) {
            layoutManager.scrollToPositionWithOffset(currentPageIndex, 0)
        }

        persistProgress()
    }

    private fun promptForPassword(uri: Uri, wrongAttempt: Boolean) {
        val input = EditText(this).apply {
            hint = getString(R.string.password_hint)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            setSingleLine()
        }
        val container = FrameLayout(this).apply {
            val pad = (20 * resources.displayMetrics.density).toInt()
            setPadding(pad, (8 * resources.displayMetrics.density).toInt(), pad, 0)
            addView(input)
        }

        val msg = if (wrongAttempt) {
            "${getString(R.string.password_required_message)}\n(Incorrect password)"
        } else {
            getString(R.string.password_required_message)
        }

        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.password_required_title)
            .setMessage(msg)
            .setView(container)
            .setCancelable(false)
            .setNegativeButton(R.string.cancel) { _, _ -> finish() }
            .setPositiveButton(R.string.open) { _, _ ->
                loadDocument(uri, input.text?.toString().orEmpty())
            }
            .show()
    }

    private fun showJumpToPageDialog() {
        val total = documentHandle?.pageCount ?: return
        if (total <= 1) return

        val input = EditText(this).apply {
            hint = getString(R.string.jump_page_hint, total)
            inputType = InputType.TYPE_CLASS_NUMBER
            setSingleLine()
        }
        val container = FrameLayout(this).apply {
            val pad = (20 * resources.displayMetrics.density).toInt()
            setPadding(pad, (8 * resources.displayMetrics.density).toInt(), pad, 0)
            addView(input)
        }

        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.jump_to_page)
            .setView(container)
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton(R.string.go) { _, _ ->
                val target = input.text?.toString()?.trim()?.toIntOrNull()
                if (target != null && target in 1..total) {
                    currentPageIndex = target - 1
                    updatePageIndicator()
                    layoutManager.scrollToPositionWithOffset(currentPageIndex, 0)
                    persistProgress()
                } else {
                    Toast.makeText(
                        this,
                        getString(R.string.invalid_page, total),
                        Toast.LENGTH_SHORT
                    ).show()
                }
            }
            .show()
    }

    private fun updateCurrentPageFromScroll() {
        val handle = documentHandle ?: return
        val firstVisible = layoutManager.findFirstVisibleItemPosition()
        if (firstVisible == RecyclerView.NO_POSITION) return

        // Choose the page occupying the vertical center of the viewport for accurate indicator updates.
        val centerY = binding.rvPages.height / 2
        var bestPos = firstVisible
        for (i in 0 until layoutManager.childCount) {
            val child = layoutManager.getChildAt(i) ?: continue
            if (child.top <= centerY && child.bottom >= centerY) {
                val pos = layoutManager.getPosition(child)
                if (pos != RecyclerView.NO_POSITION) {
                    bestPos = pos
                    break
                }
            }
        }

        val clamped = bestPos.coerceIn(0, (handle.pageCount - 1).coerceAtLeast(0))
        if (clamped != currentPageIndex) {
            currentPageIndex = clamped
            updatePageIndicator()
        }
    }

    private fun updatePageIndicator() {
        val total = documentHandle?.pageCount ?: 0
        if (total <= 0) return

        val displayPage = (currentPageIndex + 1).coerceIn(1, total)
        binding.tvPagePill.text = getString(R.string.page_indicator, displayPage, total)

        if (total > 1 && binding.pageSlider.visibility == View.VISIBLE) {
            isUpdatingSlider = true
            binding.pageSlider.value = displayPage.toFloat().coerceIn(
                binding.pageSlider.valueFrom,
                binding.pageSlider.valueTo
            )
            isUpdatingSlider = false
        }
    }

    private fun setHudVisible(visible: Boolean) {
        if (isHudVisible == visible) return
        isHudVisible = visible

        if (visible) {
            insetsController.show(WindowInsetsCompat.Type.systemBars())
            binding.topHud.visibility = View.VISIBLE
            binding.topHud.animate().alpha(1f).setDuration(180L).start()
            if (documentHandle != null) {
                binding.bottomHud.visibility = View.VISIBLE
                binding.bottomHud.animate().alpha(1f).setDuration(180L).start()
            }
        } else {
            insetsController.hide(WindowInsetsCompat.Type.systemBars())
            binding.topHud.animate().alpha(0f).setDuration(180L).withEndAction {
                if (!isHudVisible) binding.topHud.visibility = View.GONE
            }.start()
            binding.bottomHud.animate().alpha(0f).setDuration(180L).withEndAction {
                if (!isHudVisible) binding.bottomHud.visibility = View.GONE
            }.start()
        }
    }

    private fun updateNightModeIcon() {
        val iconRes = if (isNightMode) R.drawable.ic_day_mode else R.drawable.ic_night_mode
        binding.btnNightMode.setImageResource(iconRes)
    }

    private fun showError(message: String) {
        binding.rvPages.visibility = View.GONE
        binding.bottomHud.visibility = View.GONE
        binding.btnPrint.visibility = View.GONE
        binding.btnShare.visibility = View.GONE
        binding.errorOverlay.visibility = View.VISIBLE
        binding.tvErrorMessage.text = message
        setHudVisible(true)
    }

    private fun shareCurrentPdf() {
        val uri = currentUri ?: return
        val name = documentHandle?.displayName ?: "Document.pdf"
        try {
            val shareIntent = Intent(Intent.ACTION_SEND).apply {
                type = "application/pdf"
                putExtra(Intent.EXTRA_STREAM, uri)
                putExtra(Intent.EXTRA_TITLE, name)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            startActivity(Intent.createChooser(shareIntent, getString(R.string.share_pdf)))
        } catch (_: Exception) {
            Toast.makeText(this, R.string.error_share_failed, Toast.LENGTH_SHORT).show()
        }
    }

    private fun printCurrentPdf() {
        val uri = currentUri ?: return
        val handle = documentHandle ?: return
        try {
            val printManager = getSystemService(Context.PRINT_SERVICE) as? PrintManager ?: return
            val adapter = PdfUriPrintAdapter(
                context = this,
                uri = uri,
                documentName = handle.displayName,
                pageCount = handle.pageCount
            )
            printManager.print(handle.displayName, adapter, null)
        } catch (_: Exception) {
            Toast.makeText(this, R.string.error_print_failed, Toast.LENGTH_SHORT).show()
        }
    }

    private fun persistProgress() {
        val uri = currentUri ?: return
        val handle = documentHandle ?: return
        store.recordDocument(
            RecentDocument(
                uriString = uri.toString(),
                displayName = handle.displayName,
                fileSizeBytes = handle.fileSizeBytes,
                lastPage = currentPageIndex,
                pageCount = handle.pageCount,
                lastOpenedAt = System.currentTimeMillis(),
                hasPersistablePermission = hasPersistableReadPermission
            )
        )
    }

    private fun checkPersistablePermission(uri: Uri): Boolean {
        return try {
            contentResolver.persistedUriPermissions.any { perm ->
                perm.uri == uri && perm.isReadPermission
            }
        } catch (_: Exception) {
            false
        }
    }

    companion object {
        const val EXTRA_PDF_URI = "com.clearpdf.app.EXTRA_PDF_URI"
        const val EXTRA_FROM_HOME = "com.clearpdf.app.EXTRA_FROM_HOME"
    }
}
