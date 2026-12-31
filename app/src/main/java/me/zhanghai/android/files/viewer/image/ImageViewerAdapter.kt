/*
 * Copyright (c) 2019 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.viewer.image

import android.graphics.BitmapFactory
import android.util.Log
import android.view.View
import android.view.ViewGroup
import androidx.core.view.isVisible
import androidx.exifinterface.media.ExifInterface
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.RecyclerView
import coil.dispose
import coil.load
import coil.size.Precision
import com.davemorrissey.labs.subscaleview.ImageSource
import com.davemorrissey.labs.subscaleview.SubsamplingScaleImageView
import com.davemorrissey.labs.subscaleview.SubsamplingScaleImageView.DefaultOnImageEventListener
import dev.chrisbanes.insetter.applySystemWindowInsetsToPadding
import java8.nio.file.Path
import java8.nio.file.attribute.BasicFileAttributes
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.zhanghai.android.files.coil.fadeIn
import me.zhanghai.android.files.databinding.ImageViewerItemBinding
import me.zhanghai.android.files.databinding.ImageViewerVideoItemBinding
import me.zhanghai.android.files.file.MimeType
import me.zhanghai.android.files.file.asMimeType
import me.zhanghai.android.files.file.asMimeTypeOrNull
import me.zhanghai.android.files.file.fileProviderUri
import me.zhanghai.android.files.filelist.isRemotePath
import me.zhanghai.android.files.provider.archive.ArchivePageCache
import me.zhanghai.android.files.provider.archive.ArchivePasswordRequiredException
import me.zhanghai.android.files.provider.archive.archivePasswords
import me.zhanghai.android.files.provider.common.AndroidFileTypeDetector
import me.zhanghai.android.files.provider.common.newInputStream
import me.zhanghai.android.files.provider.common.readAttributes
import me.zhanghai.android.files.ui.SimpleAdapter
import me.zhanghai.android.files.util.fadeInUnsafe
import me.zhanghai.android.files.util.fadeOutUnsafe
import me.zhanghai.android.files.util.layoutInflater
import me.zhanghai.android.files.util.shortAnimTime
import me.zhanghai.android.files.viewer.image.ImageDisplayPlan.Mode
import java.io.IOException
import kotlin.math.max

internal class ImageViewerAdapter(
    private val lifecycleOwner: LifecycleOwner,
    private val archivePages: ArchivePageCache,
    private val videoPlayer: GalleryVideoPlayer,
    private val onPasswordRequired: (isTapped: Boolean) -> Unit,
    private val listener: (View) -> Unit
) : SimpleAdapter<Path, RecyclerView.ViewHolder>() {
    private val passwordFailures = HashMap<Path, PasswordFailure>()

    /** The pages of videos there are now: the one on screen and its neighbours. */
    private val videoHolders = HashSet<VideoViewHolder>()

    /** The video to go on with as soon as it has a page (after a rotation, or after being hidden). */
    var pendingVideo: GalleryVideoPlayer.Snapshot? = null

    override val hasStableIds: Boolean
        get() = true

    override fun getItemId(position: Int): Long = getItem(position).hashCode().toLong()

    override fun getItemViewType(position: Int): Int =
        if (getItem(position).isGalleryVideo) VIEW_TYPE_VIDEO else VIEW_TYPE_IMAGE

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
        val inflater = parent.context.layoutInflater
        return if (viewType == VIEW_TYPE_VIDEO) {
            VideoViewHolder(ImageViewerVideoItemBinding.inflate(inflater, parent, false)).apply {
                binding.controls.applySystemWindowInsetsToPadding(left = true, right = true, bottom = true)
            }
        } else {
            ViewHolder(ImageViewerItemBinding.inflate(inflater, parent, false))
        }
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        val path = getItem(position)
        when (holder) {
            is ViewHolder -> bindImage(holder, path)
            is VideoViewHolder -> bindVideo(holder, path)
        }
    }

    private fun bindVideo(holder: VideoViewHolder, path: Path) {
        val binding = holder.binding
        // It may be bound again without having been recycled.
        videoPlayer.unbind(binding)
        holder.path = path
        videoHolders += holder
        binding.root.setOnClickListener(listener)
        videoPlayer.bind(path, binding)
        loadThumbnail(holder, path)
        playPendingVideo()
    }

    /** Goes on with [pendingVideo], if its page is there. */
    fun playPendingVideo() {
        val pending = pendingVideo ?: return
        val holder = videoHolders.find { it.path == pending.path } ?: return
        pendingVideo = null
        videoPlayer.play(pending.path, holder.binding, pending.positionMs, pending.isPlaying)
    }

    private fun loadThumbnail(holder: VideoViewHolder, path: Path) {
        val thumbnail = holder.binding.thumbnail
        holder.loadJob?.cancel()
        holder.loadJob = lifecycleOwner.lifecycleScope.launch {
            val attributes = try {
                withContext(Dispatchers.IO) { path.readAttributes(BasicFileAttributes::class.java) }
            } catch (e: IOException) {
                e.printStackTrace()
                return@launch
            }
            val metrics = thumbnail.resources.displayMetrics
            thumbnail.load(path to attributes) {
                if (path.isRemotePath) {
                    // As the thumbnails of the list, which may not be read from a server at all.
                    size(REMOTE_THUMBNAIL_WIDTH_PX, REMOTE_THUMBNAIL_HEIGHT_PX)
                } else {
                    val sizePx = max(metrics.widthPixels, metrics.heightPixels).coerceAtMost(MAX_THUMBNAIL_PX)
                    size(sizePx, sizePx)
                }
                precision(Precision.INEXACT)
                fadeIn(thumbnail.context.shortAnimTime)
            }
        }
    }

    private fun bindImage(holder: ViewHolder, path: Path) {
        val binding = holder.binding
        binding.image.setOnPhotoTapListener { view, _, _ -> listener(view) }
        // Most of the screen, with a wide picture on an upright phone.
        binding.image.setOnOutsidePhotoTapListener { listener(it) }
        binding.largeImage.setOnClickListener(listener)
        // A tap on an error tries again.
        binding.errorText.setOnClickListener {
            if (path in passwordFailures) {
                onPasswordRequired(true)
            } else {
                loadImage(holder, binding, path)
            }
        }
        holder.path = path
        loadImage(holder, binding, path)
    }

    /** Pages passed by in a fast swipe do not hold up the one it ends at. */
    override fun onViewDetachedFromWindow(holder: RecyclerView.ViewHolder) {
        super.onViewDetachedFromWindow(holder)

        if (holder is ViewHolder && holder.loadJob?.isActive == true) {
            holder.loadJob?.cancel()
            holder.isLoadPending = true
        }
    }

    override fun onViewAttachedToWindow(holder: RecyclerView.ViewHolder) {
        super.onViewAttachedToWindow(holder)

        if (holder !is ViewHolder) return
        val path = holder.path
        if (holder.isLoadPending && path != null) {
            loadImage(holder, holder.binding, path)
        }
    }

    /** Set while the page of [path] shows that its archive wants a password. */
    fun getPasswordFailure(path: Path): PasswordFailure? = passwordFailures[path]

    /** Loads again the pages that wanted a password. */
    fun retryPasswordFailures() {
        val failures = passwordFailures.toMap()
        passwordFailures.clear()
        for ((path, failure) in failures) {
            val holder = failure.holder
            if (holder.path == path) loadImage(holder, holder.binding, path)
        }
    }

    override fun onViewRecycled(holder: RecyclerView.ViewHolder) {
        super.onViewRecycled(holder)

        when (holder) {
            is ViewHolder -> recycleImage(holder)
            is VideoViewHolder -> recycleVideo(holder)
        }
    }

    private fun recycleVideo(holder: VideoViewHolder) {
        videoPlayer.unbind(holder.binding)
        videoHolders -= holder
        holder.loadJob?.cancel()
        holder.loadJob = null
        holder.path = null
        holder.binding.thumbnail.dispose()
        holder.binding.thumbnail.setImageDrawable(null)
    }

    private fun recycleImage(holder: ViewHolder) {
        holder.loadJob?.cancel()
        holder.loadJob = null
        holder.isLoadPending = false
        holder.path = null
        val binding = holder.binding
        binding.image.dispose()
        binding.largeImage.recycle()
    }

    private fun loadImage(holder: ViewHolder, binding: ImageViewerItemBinding, path: Path) {
        holder.loadJob?.cancel()
        holder.isLoadPending = false
        passwordFailures.remove(path)
        binding.progress.fadeInUnsafe(true)
        binding.errorText.fadeOutUnsafe()
        binding.image.isVisible = false
        binding.largeImage.isVisible = false
        holder.loadJob = lifecycleOwner.lifecycleScope.launch {
            val imageInfo = try {
                // From here on an image in an archive is a file as any other.
                val readablePath = archivePages.getReadablePath(path)
                withContext(Dispatchers.IO) { readablePath.loadImageInfo() }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                // An archive may ask for more memory than there is.
                if (e !is Exception && e !is OutOfMemoryError) throw e
                // The page may already be another one's.
                ensureActive()
                e.printStackTrace()
                showError(binding, e)
                if (e is ArchivePasswordRequiredException) {
                    passwordFailures[path] =
                        PasswordFailure(e.path, e.path.archivePasswords.size, holder)
                    onPasswordRequired(false)
                }
                return@launch
            }
            loadImageWithInfo(binding, imageInfo.path, imageInfo)
        }
    }

    private fun Path.loadImageInfo(): ImageInfo {
        val attributes = readAttributes(BasicFileAttributes::class.java)
        val mimeType = AndroidFileTypeDetector.getMimeType(this, attributes).asMimeType()
        val bitmapOptions = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        newInputStream().use { BitmapFactory.decodeStream(it, null, bitmapOptions) }
        val actualMimeType = bitmapOptions.outMimeType?.asMimeTypeOrNull() ?: mimeType
        // The tile view cannot read EXIF through our file provider, so rotation is passed to it.
        val rotation = if (ImageDisplayPlan.isRegionDecodable(actualMimeType.value)) {
            try {
                newInputStream().use {
                    ImageDisplayPlan.exifRotation(
                        ExifInterface(it).getAttributeInt(
                            ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL
                        )
                    )
                }
            } catch (e: Exception) {
                0
            }
        } else {
            0
        }
        val transparent = try {
            newInputStream().use { input ->
                val header = ByteArray(64 * 1024)
                var read = 0
                while (read < header.size) {
                    val n = input.read(header, read, header.size - read)
                    if (n < 0) break
                    read += n
                }
                ImageDisplayPlan.hasTransparency(header.copyOf(read))
            }
        } catch (e: Exception) {
            false
        }
        return ImageInfo(
            this, attributes, bitmapOptions.outWidth, bitmapOptions.outHeight, actualMimeType, rotation,
            transparent
        )
    }

    private fun loadImageWithInfo(
        binding: ImageViewerItemBinding,
        path: Path,
        imageInfo: ImageInfo
    ) {
        val metrics = binding.root.resources.displayMetrics
        val mode = ImageDisplayPlan.mode(
            imageInfo.width, imageInfo.height, imageInfo.mimeType.value,
            metrics.widthPixels, metrics.heightPixels
        )
        Log.i(
            TAG, "${imageInfo.width}x${imageInfo.height} ${imageInfo.mimeType.value} " +
                "rotation=${imageInfo.rotation} mode=$mode"
        )
        if (mode == Mode.BITMAP) {
            loadAsBitmap(binding, path, imageInfo)
        } else {
            loadAsTiles(binding, path, imageInfo)
        }
    }

    private fun loadAsBitmap(binding: ImageViewerItemBinding, path: Path, imageInfo: ImageInfo) {
        val metrics = binding.root.resources.displayMetrics
        val targetPx = ImageDisplayPlan.bitmapTargetPx(metrics.widthPixels, metrics.heightPixels)
        binding.largeImage.isVisible = false
        binding.image.apply {
            isVisible = true
            load(path to imageInfo.attributes) {
                // Never more than twice the screen: sharp when zoomed, never the full original.
                size(targetPx, targetPx)
                precision(Precision.INEXACT)
                fadeIn(context.shortAnimTime)
                listener(
                    onSuccess = { _, result ->
                        binding.progress.fadeOutUnsafe()
                        if (imageInfo.hasTransparency) {
                            // Under the image only (not the letterbox), zooming with it.
                            val image = result.drawable
                            val w = image.intrinsicWidth.coerceAtLeast(1)
                            val h = image.intrinsicHeight.coerceAtLeast(1)
                            val square = maxOf(w, h) / 48f
                            binding.image.setImageDrawable(
                                android.graphics.drawable.LayerDrawable(
                                    arrayOf(me.zhanghai.android.files.ui.CheckerboardDrawable(w, h, square), image)
                                )
                            )
                            Log.i(TAG, "transparent image: checkerboard behind it")
                        }
                    },
                    onError = { _, result -> showError(binding, result.throwable) }
                )
            }
        }
    }

    private fun loadAsTiles(binding: ImageViewerItemBinding, path: Path, imageInfo: ImageInfo) {
        binding.largeImage.apply {
            transparencyBackground = imageInfo.hasTransparency
            setDoubleTapZoomDuration(300)
            orientation = imageInfo.rotation
            // Otherwise OnImageEventListener.onReady() is never called.
            isVisible = true
            alpha = 0f
            setOnImageEventListener(object : DefaultOnImageEventListener() {
                override fun onReady() {
                    setDoubleTapZoomScale(binding.largeImage.cropScale)
                    binding.progress.fadeOutUnsafe()
                    binding.largeImage.fadeInUnsafe(true)
                    Log.i(TAG, "tiles ready ${sWidth}x$sHeight orientation=$appliedOrientation")
                }

                override fun onImageLoadError(e: Exception) {
                    Log.w(TAG, "tile decoder failed, falling back to a bitmap", e)
                    binding.largeImage.recycle()
                    if (imageInfo.width.toLong() * imageInfo.height * 4L <=
                        ImageDisplayPlan.MAX_BITMAP_BYTES) {
                        loadAsBitmap(binding, path, imageInfo)
                    } else {
                        showError(binding, e)
                    }
                }
            })
            setImageRestoringSavedState(ImageSource.uri(path.fileProviderUri))
        }
    }

    private val SubsamplingScaleImageView.cropScale: Float
        get() {
            val viewWidth = (width - paddingLeft - paddingRight)
            val viewHeight = (height - paddingTop - paddingBottom)
            val orientation = appliedOrientation
            val rotated90Or270 = orientation == SubsamplingScaleImageView.ORIENTATION_90
                || orientation == SubsamplingScaleImageView.ORIENTATION_270
            val imageWidth = if (rotated90Or270) sHeight else sWidth
            val imageHeight = if (rotated90Or270) sWidth else sHeight
            return max(viewWidth.toFloat() / imageWidth, viewHeight.toFloat() / imageHeight)
        }

    private fun showError(binding: ImageViewerItemBinding, throwable: Throwable) {
        binding.progress.fadeOutUnsafe()
        binding.errorText.text = if (throwable is ArchivePasswordRequiredException) {
            throwable.getMessage(binding.root.context)
        } else {
            throwable.toString()
        }
        binding.errorText.fadeInUnsafe(true)
        binding.image.isVisible = false
        binding.largeImage.isVisible = false
    }

    companion object {
        private const val TAG = "OMImageViewer"

        private const val VIEW_TYPE_IMAGE = 0
        private const val VIEW_TYPE_VIDEO = 1

        /** A frame sharp enough behind a play button; a 4K one would take 33 MB. */
        private const val MAX_THUMBNAIL_PX = 1280
        private const val REMOTE_THUMBNAIL_WIDTH_PX = 512
        private const val REMOTE_THUMBNAIL_HEIGHT_PX = 384
    }

    class VideoViewHolder(
        val binding: ImageViewerVideoItemBinding
    ) : RecyclerView.ViewHolder(binding.root) {
        var path: Path? = null

        var loadJob: Job? = null
    }

    class ViewHolder(val binding: ImageViewerItemBinding) : RecyclerView.ViewHolder(binding.root) {
        var path: Path? = null

        var loadJob: Job? = null

        /** Its load was cancelled when it left the screen. */
        var isLoadPending = false
    }

    /** [path] could not be read with the [passwordCount] passwords known for its archive. */
    class PasswordFailure(
        val path: Path,
        private val passwordCount: Int,
        internal val holder: ViewHolder
    ) {
        val hasNewPassword: Boolean
            get() = path.archivePasswords.size > passwordCount
    }

    private class ImageInfo(
        /** Where it was read from, see [ArchivePageCache]. */
        val path: Path,
        val attributes: BasicFileAttributes,
        val width: Int,
        val height: Int,
        val mimeType: MimeType,
        /** Clockwise degrees from EXIF, as [SubsamplingScaleImageView] orientation. */
        val rotation: Int,
        /** PNG/WebP that can have transparent pixels: shown over a checkerboard. */
        val hasTransparency: Boolean = false
    )
}
