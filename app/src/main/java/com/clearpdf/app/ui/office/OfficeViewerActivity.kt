package com.clearpdf.app.ui.office

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.print.PrintManager
import android.text.InputType
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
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
import com.clearpdf.app.R
import com.clearpdf.app.data.LoadedOfficeDocument
import com.clearpdf.app.data.OfficeDocumentRepository
import com.clearpdf.app.data.OfficeErrorReason
import com.clearpdf.app.data.OfficeOpenResult
import com.clearpdf.app.data.RecentDocumentsStore
import com.clearpdf.app.databinding.ActivityOfficeViewerBinding
import com.clearpdf.app.domain.DocumentType
import com.clearpdf.app.domain.OoxmlArchive
import com.clearpdf.app.domain.RecentDocument
import com.clearpdf.app.ui.common.UpdatePromptController
import com.clearpdf.app.ui.viewer.PdfViewerActivity
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.launch
import java.io.ByteArrayInputStream
import kotlin.math.roundToInt

class OfficeViewerActivity : AppCompatActivity() {

    private lateinit var binding: ActivityOfficeViewerBinding
    private lateinit var repository: OfficeDocumentRepository
    private lateinit var store: RecentDocumentsStore
    private lateinit var insetsController: WindowInsetsControllerCompat

    private var currentUri: Uri? = null
    private var loadedDocument: LoadedOfficeDocument? = null
    private var currentSlideIndex: Int = 0
    private var isHudVisible: Boolean = true
    private var isNightMode: Boolean = false
    private var isUpdatingSlider: Boolean = false
    private var hasPersistableReadPermission: Boolean = false
    private var pendingScrollRatio: Float? = null
    private var pendingRestoreSlide: Int? = null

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
            if (type == DocumentType.PDF) {
                val intent = Intent(this, PdfViewerActivity::class.java).apply {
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

        binding = ActivityOfficeViewerBinding.inflate(layoutInflater)
        setContentView(binding.root)

        repository = OfficeDocumentRepository(this)
        store = RecentDocumentsStore(this)
        isNightMode = store.isNightReadingMode()
        insetsController = WindowInsetsControllerCompat(window, binding.root).apply {
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }

        configureWebView()
        setupListeners()
        applyWindowInsets()
        updateNightModeIcon()

        val initialUri = extractUriFromIntent(intent)
        if (initialUri == null) {
            showError(getString(R.string.error_no_file_uri))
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
            loadDocument(uri)
        }
    }

    override fun onPause() {
        super.onPause()
        persistProgress()
    }

    override fun onDestroy() {
        binding.webView.stopLoading()
        binding.webView.destroy()
        super.onDestroy()
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun configureWebView() {
        val settings = binding.webView.settings
        settings.javaScriptEnabled = false
        settings.allowFileAccess = false
        settings.allowContentAccess = false
        settings.domStorageEnabled = false
        settings.setSupportZoom(true)
        settings.builtInZoomControls = true
        settings.displayZoomControls = false
        settings.useWideViewPort = true
        settings.loadWithOverviewMode = true
        settings.mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
        settings.blockNetworkLoads = true

        binding.webView.webViewClient = object : WebViewClient() {
            override fun shouldInterceptRequest(
                view: WebView?,
                request: WebResourceRequest?
            ): WebResourceResponse? {
                val url = request?.url ?: return blockedResponse()
                val host = url.host?.lowercase()
                val path = url.path.orEmpty()
                if (url.scheme.equals("https", ignoreCase = true) &&
                    host == OoxmlArchive.APP_ASSETS_HOST &&
                    path.startsWith("/media/")
                ) {
                    val key = path.removePrefix("/media/")
                    val asset = loadedDocument?.mediaByKey?.get(key)
                    if (asset != null) {
                        return WebResourceResponse(
                            asset.mimeType,
                            null,
                            ByteArrayInputStream(asset.bytes)
                        )
                    }
                }
                return blockedResponse()
            }

            override fun shouldOverrideUrlLoading(
                view: WebView?,
                request: WebResourceRequest?
            ): Boolean {
                val url = request?.url ?: return true
                val scheme = url.scheme?.lowercase()
                if (scheme == "http" || scheme == "https" || scheme == "mailto") {
                    try {
                        startActivity(Intent(Intent.ACTION_VIEW, url))
                    } catch (_: Exception) {
                        Toast.makeText(
                            this@OfficeViewerActivity,
                            R.string.update_open_failed,
                            Toast.LENGTH_SHORT
                        ).show()
                    }
                }
                return true
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                super.onPageFinished(view, url)
                val ratio = pendingScrollRatio
                val restoreSlide = pendingRestoreSlide
                pendingScrollRatio = null
                pendingRestoreSlide = null

                binding.webView.postDelayed({
                    if (isFinishing || isDestroyed) return@postDelayed
                    when {
                        ratio != null -> {
                            val contentPx = (binding.webView.contentHeight * binding.webView.scale).toInt()
                            val maxScroll = (contentPx - binding.webView.height).coerceAtLeast(0)
                            binding.webView.scrollTo(0, (maxScroll * ratio).roundToInt())
                        }
                        restoreSlide != null && restoreSlide > 0 -> {
                            scrollToSlide(restoreSlide)
                        }
                    }
                }, 120L)
            }
        }

        val tapDetector = GestureDetector(
            this,
            object : GestureDetector.SimpleOnGestureListener() {
                override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
                    setHudVisible(!isHudVisible)
                    return false
                }
            }
        )
        binding.webView.setOnTouchListener { _, event ->
            tapDetector.onTouchEvent(event)
            false
        }

        binding.webView.setOnScrollChangeListener { _, _, scrollY, _, _ ->
            updateCurrentSlideFromScroll(scrollY)
        }
    }

    private fun blockedResponse(): WebResourceResponse {
        return WebResourceResponse(
            "text/plain",
            "UTF-8",
            403,
            "Forbidden",
            emptyMap(),
            ByteArrayInputStream(ByteArray(0))
        )
    }

    private fun setupListeners() {
        binding.btnBack.setOnClickListener {
            finish()
        }

        binding.btnNightMode.setOnClickListener {
            val doc = loadedDocument ?: return@setOnClickListener
            val contentPx = (binding.webView.contentHeight * binding.webView.scale).toInt()
            val maxScroll = (contentPx - binding.webView.height).coerceAtLeast(1)
            pendingScrollRatio = (binding.webView.scrollY.toFloat() / maxScroll.toFloat()).coerceIn(0f, 1f)

            isNightMode = !isNightMode
            store.setNightReadingMode(isNightMode)
            updateNightModeIcon()
            renderDocument(doc)
        }

        binding.btnPrint.setOnClickListener {
            printCurrentDocument()
        }

        binding.btnShare.setOnClickListener {
            shareCurrentDocument()
        }

        binding.btnOpenAnother.setOnClickListener {
            openAnotherLauncher.launch(DocumentType.ALL_SUPPORTED_MIME_TYPES)
        }

        binding.tvSlidePill.setOnClickListener {
            showJumpToSlideDialog()
        }

        binding.slideSlider.addOnChangeListener { _, value, fromUser ->
            if (fromUser && !isUpdatingSlider) {
                val total = loadedDocument?.pageCount ?: return@addOnChangeListener
                val targetIndex = (value.roundToInt() - 1).coerceIn(0, (total - 1).coerceAtLeast(0))
                currentSlideIndex = targetIndex
                updateSlideIndicator()
                scrollToSlide(targetIndex)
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

            binding.webView.setPadding(0, topHudMinHeight + bars.top, 0, bars.bottom)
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
            else -> intent.data ?: intent.getStringExtra(EXTRA_OFFICE_URI)?.let { Uri.parse(it) }
        }
    }

    private fun loadDocument(uri: Uri) {
        currentUri = uri
        hasPersistableReadPermission = checkPersistablePermission(uri)

        binding.progressLoading.visibility = View.VISIBLE
        binding.errorOverlay.visibility = View.GONE
        binding.bottomHud.visibility = View.GONE

        lifecycleScope.launch {
            when (val result = repository.open(uri)) {
                is OfficeOpenResult.Success -> onDocumentLoaded(uri, result.document)
                is OfficeOpenResult.Error -> {
                    binding.progressLoading.visibility = View.GONE
                    val message = when (result.reason) {
                        OfficeErrorReason.UNAVAILABLE -> getString(R.string.error_office_unavailable)
                        OfficeErrorReason.CORRUPTED -> getString(R.string.error_office_corrupted)
                        OfficeErrorReason.ENCRYPTED_OR_LEGACY -> getString(R.string.error_office_encrypted_or_legacy)
                        OfficeErrorReason.TOO_LARGE -> getString(R.string.error_office_too_large)
                    }
                    showError(message)
                }
            }
        }
    }

    private fun onDocumentLoaded(uri: Uri, doc: LoadedOfficeDocument) {
        binding.progressLoading.visibility = View.GONE
        binding.errorOverlay.visibility = View.GONE
        binding.webView.visibility = View.VISIBLE
        binding.btnPrint.visibility = View.VISIBLE
        binding.btnShare.visibility = View.VISIBLE

        loadedDocument = doc
        binding.tvDocTitle.text = doc.displayName

        if (doc.docType == DocumentType.PPTX && doc.pageCount > 1) {
            binding.bottomHud.visibility = if (isHudVisible) View.VISIBLE else View.GONE
            isUpdatingSlider = true
            binding.slideSlider.valueFrom = 1f
            binding.slideSlider.valueTo = doc.pageCount.toFloat()
            binding.slideSlider.stepSize = 1f
            binding.slideSlider.value = 1f
            isUpdatingSlider = false

            val savedSlide = store.getSavedPage(uri.toString(), doc.displayName, doc.fileSizeBytes)
            currentSlideIndex = savedSlide.coerceIn(0, (doc.pageCount - 1).coerceAtLeast(0))
            pendingRestoreSlide = if (currentSlideIndex > 0) currentSlideIndex else null
            updateSlideIndicator()
        } else {
            binding.bottomHud.visibility = View.GONE
            currentSlideIndex = 0
            pendingRestoreSlide = null
        }

        renderDocument(doc)
        persistProgress()
    }

    private fun renderDocument(doc: LoadedOfficeDocument) {
        val html = doc.renderHtml(nightMode = isNightMode)
        val baseUrl = "https://${OoxmlArchive.APP_ASSETS_HOST}/"
        binding.webView.loadDataWithBaseURL(baseUrl, html, "text/html", "UTF-8", null)
    }

    private fun scrollToSlide(targetIndex: Int) {
        val total = loadedDocument?.pageCount ?: return
        if (total <= 1) return
        val contentPx = (binding.webView.contentHeight * binding.webView.scale).toInt()
        val maxScroll = (contentPx - binding.webView.height).coerceAtLeast(0)
        val step = contentPx.toFloat() / total.toFloat()
        val targetY = (step * targetIndex).roundToInt().coerceIn(0, maxScroll)
        binding.webView.scrollTo(0, targetY)
    }

    private fun updateCurrentSlideFromScroll(scrollY: Int) {
        val doc = loadedDocument ?: return
        if (doc.docType != DocumentType.PPTX || doc.pageCount <= 1) return

        val contentPx = (binding.webView.contentHeight * binding.webView.scale).toFloat()
        if (contentPx <= 1f) return
        val step = contentPx / doc.pageCount.toFloat()
        val centerY = scrollY + binding.webView.height * 0.35f
        val idx = (centerY / step).toInt().coerceIn(0, doc.pageCount - 1)
        if (idx != currentSlideIndex) {
            currentSlideIndex = idx
            updateSlideIndicator()
        }
    }

    private fun updateSlideIndicator() {
        val total = loadedDocument?.pageCount ?: 0
        if (total <= 0) return

        val display = (currentSlideIndex + 1).coerceIn(1, total)
        binding.tvSlidePill.text = getString(R.string.slide_indicator, display, total)

        if (total > 1 && binding.slideSlider.visibility == View.VISIBLE) {
            isUpdatingSlider = true
            binding.slideSlider.value = display.toFloat().coerceIn(
                binding.slideSlider.valueFrom,
                binding.slideSlider.valueTo
            )
            isUpdatingSlider = false
        }
    }

    private fun showJumpToSlideDialog() {
        val total = loadedDocument?.pageCount ?: return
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
            .setTitle(R.string.jump_to_slide)
            .setView(container)
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton(R.string.go) { _, _ ->
                val target = input.text?.toString()?.trim()?.toIntOrNull()
                if (target != null && target in 1..total) {
                    currentSlideIndex = target - 1
                    updateSlideIndicator()
                    scrollToSlide(currentSlideIndex)
                    persistProgress()
                } else {
                    Toast.makeText(
                        this,
                        getString(R.string.invalid_slide, total),
                        Toast.LENGTH_SHORT
                    ).show()
                }
            }
            .show()
    }

    private fun setHudVisible(visible: Boolean) {
        if (isHudVisible == visible) return
        isHudVisible = visible

        val showBottomHud = loadedDocument?.let {
            it.docType == DocumentType.PPTX && it.pageCount > 1
        } ?: false

        if (visible) {
            insetsController.show(WindowInsetsCompat.Type.systemBars())
            binding.topHud.visibility = View.VISIBLE
            binding.topHud.animate().alpha(1f).setDuration(180L).start()
            if (showBottomHud) {
                binding.bottomHud.visibility = View.VISIBLE
                binding.bottomHud.animate().alpha(1f).setDuration(180L).start()
            }
        } else {
            insetsController.hide(WindowInsetsCompat.Type.systemBars())
            binding.topHud.animate().alpha(0f).setDuration(180L).withEndAction {
                if (!isHudVisible) binding.topHud.visibility = View.GONE
            }.start()
            if (binding.bottomHud.visibility == View.VISIBLE) {
                binding.bottomHud.animate().alpha(0f).setDuration(180L).withEndAction {
                    if (!isHudVisible) binding.bottomHud.visibility = View.GONE
                }.start()
            }
        }
    }

    private fun updateNightModeIcon() {
        val iconRes = if (isNightMode) R.drawable.ic_day_mode else R.drawable.ic_night_mode
        binding.btnNightMode.setImageResource(iconRes)
    }

    private fun showError(message: String) {
        binding.webView.visibility = View.GONE
        binding.bottomHud.visibility = View.GONE
        binding.btnPrint.visibility = View.GONE
        binding.btnShare.visibility = View.GONE
        binding.errorOverlay.visibility = View.VISIBLE
        binding.tvErrorMessage.text = message
        setHudVisible(true)
    }

    private fun shareCurrentDocument() {
        val uri = currentUri ?: return
        val doc = loadedDocument ?: return
        try {
            val shareIntent = Intent(Intent.ACTION_SEND).apply {
                type = doc.docType.mimeType
                putExtra(Intent.EXTRA_STREAM, uri)
                putExtra(Intent.EXTRA_TITLE, doc.displayName)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            startActivity(Intent.createChooser(shareIntent, getString(R.string.share_pdf)))
        } catch (_: Exception) {
            Toast.makeText(this, R.string.error_share_file_failed, Toast.LENGTH_SHORT).show()
        }
    }

    private fun printCurrentDocument() {
        val doc = loadedDocument ?: return
        try {
            val printManager = getSystemService(Context.PRINT_SERVICE) as? PrintManager ?: return
            val adapter = binding.webView.createPrintDocumentAdapter(doc.displayName)
            printManager.print(doc.displayName, adapter, null)
        } catch (_: Exception) {
            Toast.makeText(this, R.string.error_print_failed, Toast.LENGTH_SHORT).show()
        }
    }

    private fun persistProgress() {
        val uri = currentUri ?: return
        val doc = loadedDocument ?: return
        store.recordDocument(
            RecentDocument(
                uriString = uri.toString(),
                displayName = doc.displayName,
                fileSizeBytes = doc.fileSizeBytes,
                lastPage = currentSlideIndex,
                pageCount = doc.pageCount,
                lastOpenedAt = System.currentTimeMillis(),
                hasPersistablePermission = hasPersistableReadPermission,
                docType = doc.docType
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
        const val EXTRA_OFFICE_URI = "com.clearpdf.app.EXTRA_OFFICE_URI"
    }
}
