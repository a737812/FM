/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.viewer.image

import java8.nio.file.Path
import me.zhanghai.android.files.file.MimeType
import me.zhanghai.android.files.file.guessFromPath
import me.zhanghai.android.files.file.isVideo
import me.zhanghai.android.files.file.isViewableImage
import me.zhanghai.android.files.filelist.SmartFileOpenEngine
import me.zhanghai.android.files.filelist.SmartOpenKind
import me.zhanghai.android.files.provider.archive.isArchivePath
import me.zhanghai.android.files.viewer.video.VideoPlaylist

/** The pages of the image viewer: the images and videos of a folder, mixed as in its list (#47). */
internal object MediaGallery {
    enum class Kind { IMAGE, VIDEO, OTHER }

    fun kindOf(name: String, mimeType: MimeType): Kind = when {
        mimeType.isViewableImage -> Kind.IMAGE
        mimeType.isVideo ||
            SmartFileOpenEngine.classifySmartOpen(mimeType.value, name) == SmartOpenKind.VIDEO -> Kind.VIDEO
        else -> Kind.OTHER
    }

    /**
     * At most [max] pages around [opened], in the order of [items], and where [opened] is in them.
     * [opened] always has its page; without [withVideos] the other ones are only the images.
     */
    fun <T, K> pages(
        items: List<T>,
        opened: K,
        max: Int,
        withVideos: Boolean,
        keyOf: (T) -> K,
        kindOf: (T) -> Kind
    ): Pair<List<K>, Int> {
        val pages = items.mapNotNull { item ->
            val key = keyOf(item)
            val isPage = key == opened || when (kindOf(item)) {
                Kind.IMAGE -> true
                Kind.VIDEO -> withVideos
                Kind.OTHER -> false
            }
            key.takeIf { isPage }
        }
        return VideoPlaylist.window(pages, opened, max)
    }
}

/**
 * Whether the page of this file is a video. Videos in archives are not pages: they would have to be
 * unpacked whole to show anything of them.
 */
internal val Path.isGalleryVideo: Boolean
    get() {
        if (isArchivePath) return false
        val name = fileName?.toString() ?: return false
        return MediaGallery.kindOf(name, MimeType.guessFromPath(name)) == MediaGallery.Kind.VIDEO
    }
