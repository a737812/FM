/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.provider.remote

/**
 * The most bytes one read or write sends through Binder. All the transactions of a process share a
 * buffer of 1 MB minus 8 KB, and the reply of a read carries the whole array that was asked for:
 * asking the root service for 1 MB at once always failed, whatever the size of the file.
 */
internal const val MAX_REMOTE_TRANSFER_BYTES = 128 * 1024

/** How much of [requested] goes in one transaction. Reads and writes are allowed to be partial. */
internal fun remoteTransferSize(requested: Int): Int = requested.coerceAtMost(MAX_REMOTE_TRANSFER_BYTES)
