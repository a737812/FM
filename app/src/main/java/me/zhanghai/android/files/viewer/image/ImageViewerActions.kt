/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.viewer.image

import java8.nio.file.Path
import me.zhanghai.android.files.provider.archive.isArchivePath

/** What the viewer's menu can do with images, which may be in an archive. */
internal object ImageViewerActions {
    /** The viewer does not change archives. */
    fun canDelete(paths: List<Path>): Boolean = paths.none { it.isArchivePath }

    /** Other apps get copies with the images' own names, as when sharing from the file list. */
    fun sharesCopies(paths: List<Path>): Boolean = paths.any { it.isArchivePath }
}
