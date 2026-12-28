package com.clearpdf.app.ui.viewer

import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView
import com.clearpdf.app.data.PageBitmapCache
import com.clearpdf.app.data.PdfDocumentHandle
import com.clearpdf.app.databinding.ItemPdfPageBinding
import com.clearpdf.app.domain.PdfRenderSizing
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

class PdfPageAdapter(
    private val documentHandle: PdfDocumentHandle,
    private val cache: PageBitmapCache,
    private val scope: CoroutineScope,
    private var viewportWidthPx: Int,
    initialNightMode: Boolean
) : RecyclerView.Adapter<PdfPageAdapter.PageViewHolder>() {

    private var currentZoomScale: Float = 1f
    private var nightModeEnabled: Boolean = initialNightMode
    private val attachedHolders = HashSet<PageViewHolder>()

    private val nightColorFilter = ColorMatrixColorFilter(
        ColorMatrix(
            floatArrayOf(
                -0.80f, 0f, 0f, 0f, 230f,
                0f, -0.80f, 0f, 0f, 230f,
                0f, 0f, -0.80f, 0f, 230f,
                0f, 0f, 0f, 1f, 0f
            )
        )
    )

    private val horizontalPaddingPx: Int
        get() = (12 * (viewportWidthPx.coerceAtLeast(320) / 360f)).toInt().coerceIn(8, 32)

    override fun getItemCount(): Int = documentHandle.pageCount

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): PageViewHolder {
        val binding = ItemPdfPageBinding.inflate(
            LayoutInflater.from(parent.context),
            parent,
            false
        )
        return PageViewHolder(binding)
    }

    override fun onBindViewHolder(holder: PageViewHolder, position: Int) {
        holder.bind(position)
    }

    override fun onViewAttachedToWindow(holder: PageViewHolder) {
        super.onViewAttachedToWindow(holder)
        attachedHolders.add(holder)
    }

    override fun onViewDetachedFromWindow(holder: PageViewHolder) {
        attachedHolders.remove(holder)
        super.onViewDetachedFromWindow(holder)
    }

    override fun onViewRecycled(holder: PageViewHolder) {
        attachedHolders.remove(holder)
        holder.recycle()
        super.onViewRecycled(holder)
    }

    fun updateViewportWidth(newWidthPx: Int) {
        if (newWidthPx > 0 && newWidthPx != viewportWidthPx) {
            viewportWidthPx = newWidthPx
            notifyDataSetChanged()
        }
    }

    fun updateZoomScale(scale: Float) {
        val oldBucket = PdfRenderSizing.bucketZoomScale(currentZoomScale)
        val newBucket = PdfRenderSizing.bucketZoomScale(scale)
        currentZoomScale = scale
        if (newBucket != oldBucket) {
            for (holder in attachedHolders) {
                holder.renderCurrentPage()
            }
        }
    }

    fun setNightMode(enabled: Boolean) {
        if (nightModeEnabled == enabled) return
        nightModeEnabled = enabled
        for (holder in attachedHolders) {
            holder.applyNightFilter()
        }
        notifyItemRangeChanged(0, itemCount, PAYLOAD_NIGHT_MODE)
    }

    override fun onBindViewHolder(
        holder: PageViewHolder,
        position: Int,
        payloads: MutableList<Any>
    ) {
        if (payloads.contains(PAYLOAD_NIGHT_MODE)) {
            holder.applyNightFilter()
            return
        }
        super.onBindViewHolder(holder, position, payloads)
    }

    inner class PageViewHolder(
        private val binding: ItemPdfPageBinding
    ) : RecyclerView.ViewHolder(binding.root) {

        private var boundPageIndex: Int = RecyclerView.NO_POSITION
        private var renderJob: Job? = null

        fun bind(pageIndex: Int) {
            boundPageIndex = pageIndex
            renderJob?.cancel()

            val targetWidth = (viewportWidthPx - horizontalPaddingPx).coerceAtLeast(1)
            val dims = documentHandle.getPageDimensions(pageIndex)
            val displayHeight = PdfRenderSizing.computeDisplayHeight(
                pageWidth = dims.width,
                pageHeight = dims.height,
                targetWidthPx = targetWidth
            )

            val lp = binding.ivPage.layoutParams
            if (lp.height != displayHeight) {
                lp.height = displayHeight
                binding.ivPage.layoutParams = lp
            }

            applyNightFilter()
            renderCurrentPage()
        }

        fun applyNightFilter() {
            binding.ivPage.colorFilter = if (nightModeEnabled) nightColorFilter else null
        }

        fun renderCurrentPage() {
            val pageIndex = boundPageIndex
            if (pageIndex < 0) return

            renderJob?.cancel()

            val targetWidth = (viewportWidthPx - horizontalPaddingPx).coerceAtLeast(1)
            val dims = documentHandle.getPageDimensions(pageIndex)
            val (renderW, renderH) = PdfRenderSizing.computeRenderDimensions(
                pageWidth = dims.width,
                pageHeight = dims.height,
                viewportWidthPx = targetWidth,
                zoomScale = currentZoomScale
            )

            val exact = cache.get(pageIndex, renderW)
            if (exact != null) {
                binding.ivPage.setImageBitmap(exact)
                return
            }

            val placeholder = cache.getBestAvailable(pageIndex)
            binding.ivPage.setImageBitmap(placeholder)

            renderJob = scope.launch {
                val bitmap = documentHandle.renderPage(pageIndex, renderW, renderH)
                if (bitmap != null && boundPageIndex == pageIndex) {
                    cache.put(pageIndex, renderW, bitmap)
                    binding.ivPage.setImageBitmap(bitmap)
                }
            }
        }

        fun recycle() {
            renderJob?.cancel()
            renderJob = null
            boundPageIndex = RecyclerView.NO_POSITION
            binding.ivPage.setImageDrawable(null)
        }
    }

    companion object {
        private const val PAYLOAD_NIGHT_MODE = "night_mode"
    }
}
