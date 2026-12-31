/*
 * Copyright (c) 2019 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.provider.document

import android.database.ContentObserver
import android.database.Cursor
import android.net.Uri
import android.os.Build
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import me.zhanghai.android.files.file.MimeType
import me.zhanghai.android.files.provider.common.AbstractPathObservable
import me.zhanghai.android.files.provider.content.resolver.ResolverException
import me.zhanghai.android.files.provider.document.resolver.DocumentResolver

internal class DocumentPathObservable(
    private val watchedPath: DocumentPath,
    intervalMillis: Long
) : AbstractPathObservable(intervalMillis) {
    private val cursor: Cursor

    private val contentObserver = object : ContentObserver(handler) {
        override fun deliverSelfNotifications(): Boolean = true

        override fun onChange(selfChange: Boolean) {
            notifyObservers()
        }
    }

    init {
        val uri = try {
            watchedPath.observableUri
        } catch (e: ResolverException) {
            throw e.toFileSystemException(watchedPath.toString())
        }
        cursor = try {
            DocumentResolver.query(uri, emptyArray(), null)
        } catch (e: ResolverException) {
            throw e.toFileSystemException(watchedPath.toString())
        }
        cursor.registerContentObserver(contentObserver)
        activeObservables.add(this)
    }

    override fun onCloseLocked() {
        activeObservables.remove(this)
        cursor.unregisterContentObserver(contentObserver)
        cursor.close()
    }

    private fun onLocalChange(changedPath: DocumentPath) {
        if (watchedPath == changedPath || watchedPath == changedPath.parent) {
            notifyObservers()
        }
    }

    private val DocumentPath.observableUri: Uri
        @Throws(ResolverException::class)
        get() {
            // Querying children for a regular file is fine for non-directory since API 29, but for
            // older APIs we'll have to work around by observing all children of its parent.
            // @see com.android.internal.content.FileSystemProvider#queryChildDocuments(String,
            //      String[], String)
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
                val mimeType = DocumentResolver.getMimeType(this)
                if (mimeType != MimeType.DIRECTORY.value) {
                    parent?.let { return DocumentResolver.getDocumentChildrenUri(it) }
                }
            }
            return DocumentResolver.getDocumentChildrenUri(this)
        }

    companion object {
        private val activeObservables: MutableSet<DocumentPathObservable> =
            Collections.newSetFromMap(ConcurrentHashMap())

        /**
         * Many third-party SAF providers (such as Termux DocumentsProvider) do not call
         * ContentResolver.notifyChange() on directory mutations. Notify in-process observers
         * directly so file lists refresh immediately after copy/move/create/delete/rename.
         */
        fun notifyChanged(path: DocumentPath) {
            for (observable in activeObservables) {
                observable.onLocalChange(path)
            }
        }
    }
}
