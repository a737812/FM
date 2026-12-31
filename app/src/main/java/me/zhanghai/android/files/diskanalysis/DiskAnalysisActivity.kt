/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.diskanalysis

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.widget.FrameLayout
import androidx.fragment.app.commit
import me.zhanghai.android.files.R
import me.zhanghai.android.files.app.AppActivity

/** Where the space of a storage or folder goes (#46). */
class DiskAnalysisActivity : AppActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(FrameLayout(this).apply { id = R.id.diskAnalysisContainer })
        if (savedInstanceState == null) {
            supportFragmentManager.commit {
                add(R.id.diskAnalysisContainer, DiskAnalysisFragment().apply { arguments = intent.extras })
            }
        }
    }

    companion object {
        internal const val EXTRA_PATH = "me.zhanghai.android.files.diskanalysis.extra.PATH"
        internal const val EXTRA_CURRENT_FOLDER = "me.zhanghai.android.files.diskanalysis.extra.CURRENT_FOLDER"

        /** [currentFolder]: the one open in the file list, offered next to the storages. */
        fun createIntent(context: Context, path: String, currentFolder: String? = null): Intent =
            Intent(context, DiskAnalysisActivity::class.java)
                .putExtra(EXTRA_PATH, path)
                .putExtra(EXTRA_CURRENT_FOLDER, currentFolder)
    }
}
