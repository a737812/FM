/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.appmanager.firewall

import android.content.res.ColorStateList
import android.text.format.DateUtils
import android.util.Log
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.isVisible
import androidx.lifecycle.lifecycleScope
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import me.zhanghai.android.files.R
import me.zhanghai.android.files.theme.custom.OpenManagerPalette
import me.zhanghai.android.files.ui.bindToLifecycle

/**
 * The trackers that an app has inside. They are looked for in the phone; only the list of all of them
 * comes from Internet, and only when the person asks for it with its button.
 */
internal class TrackerPanel(
    private val activity: AppCompatActivity, private val palette: OpenManagerPalette, private val packageName: String
) {
    val view = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
    private val tvResult = line(13f, palette.textPrimary)
    private val tvDate = line(11.5f, palette.textSecondary)
    private val progressBar = ProgressBar(activity, null, android.R.attr.progressBarStyleHorizontal).apply {
        isIndeterminate = true
        indeterminateTintList = ColorStateList.valueOf(palette.accentColor)
        isVisible = false
    }
    private val btnScan = TextView(activity).apply { setText(R.string.om_net_trackers_scan) }
    private val btnUpdate = TextView(activity)
    private var job: Job? = null

    /** When the list of trackers was downloaded. 0: there is none. */
    private var date = 0L

    /** What was found, to be copied. Empty: nobody looked yet. */
    var text = ""
        private set

    init {
        FirewallUi.showButton(btnScan, palette, isMain = true)
        FirewallUi.showButton(btnUpdate, palette, R.drawable.download_icon_white_24dp)
        btnScan.setOnClickListener { work { scan() } }
        btnUpdate.setOnClickListener { work { update() } }
        val wide = ViewGroup.LayoutParams.MATCH_PARENT
        view.addView(line(11.5f, palette.textSecondary).apply { setText(R.string.om_net_trackers_hint) })
        view.addView(progressBar, LinearLayout.LayoutParams(wide, FirewallUi.dp(activity, 12)))
        view.addView(tvResult)
        view.addView(tvDate)
        for (button in listOf(btnScan, btnUpdate)) {
            button.isVisible = false
            view.addView(button, LinearLayout.LayoutParams(wide, FirewallUi.dp(activity, 40)).apply {
                topMargin = FirewallUi.dp(activity, 8)
            })
        }
        tvResult.setTextIsSelectable(true)
    }

    private fun line(size: Float, color: Int) = TextView(activity).apply {
        textSize = size
        setTextColor(color)
        setPadding(0, FirewallUi.dp(activity, 3), 0, FirewallUi.dp(activity, 3))
    }

    /** Shows what can be done. With [mustScan] it looks at once, if there is a list of trackers. */
    fun start(mustScan: Boolean) = work {
        date = ExodusTrackerScanner.databaseDate(activity)
        if (date == 0L) tvResult.setText(R.string.om_net_trackers_missing) else if (mustScan) scan()
    }

    private suspend fun scan() {
        val result = ExodusTrackerScanner.scan(activity, packageName, mayDownload = false)
        date = result.dbUpdatedAt
        if (result.signatureCount == 0) {
            tvResult.setText(R.string.om_net_trackers_missing)
            return
        }
        val title = if (result.trackers.isEmpty()) activity.getString(R.string.om_net_trackers_none)
        else activity.getString(R.string.om_net_trackers_found, result.trackers.size)
        val found = result.trackers.sortedBy { it.name.lowercase() }.map { tracker ->
            "• ${tracker.name}" + if (tracker.categories.isEmpty()) "" else " (${tracker.categories.joinToString(", ")})"
        }
        text = (listOf(title) + found).joinToString("\n")
        tvResult.text = text
        tvResult.setTextColor(if (result.trackers.isEmpty()) FirewallUi.allowedColor(palette) else palette.textPrimary)
        val day = DateUtils.formatDateTime(activity, date, DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_ABBREV_ALL)
        tvDate.text = activity.getString(R.string.om_net_trackers_date, result.signatureCount, day)
    }

    private suspend fun update() {
        if (NetworkIntelClient.isOfflineMode(activity)) {
            toast(activity.getString(R.string.om_net_intel_offline))
            return
        }
        val old = date
        date = ExodusTrackerScanner.updateDatabase(activity)
        // It goes on with the one that there was.
        if (date == old) toast(activity.getString(R.string.om_net_intel_failed, "Exodus Privacy"))
        scan()
    }

    /** One thing at a time. */
    private fun work(action: suspend () -> Unit) {
        if (job?.isActive == true) return
        job = activity.lifecycleScope.launch {
            showBusy(true)
            try {
                action()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w("OMFirewall", "The trackers of $packageName could not be looked for", e)
                tvResult.text = activity.getString(R.string.om_net_trackers_failed, e.message ?: e.javaClass.simpleName)
            }
            showBusy(false)
        }
    }

    private fun showBusy(isBusy: Boolean) {
        progressBar.isVisible = isBusy
        btnScan.isVisible = !isBusy && date != 0L
        btnUpdate.isVisible = !isBusy
        btnUpdate.setText(if (date == 0L) R.string.om_net_trackers_download else R.string.om_net_trackers_update)
        tvResult.isVisible = tvResult.text.isNotEmpty()
        tvDate.isVisible = tvDate.text.isNotEmpty()
    }

    private fun toast(text: String) = Toast.makeText(activity, text, Toast.LENGTH_LONG).show()

    companion object {
        fun showDialog(activity: AppCompatActivity, palette: OpenManagerPalette, packageName: String, name: String) {
            val panel = TrackerPanel(activity, palette, packageName)
            val side = FirewallUi.dp(activity, 24)
            panel.view.setPadding(side, FirewallUi.dp(activity, 8), side, 0)
            val dialog = MaterialAlertDialogBuilder(activity)
                .setTitle(name)
                .setView(ScrollView(activity).apply { addView(panel.view) })
                .setPositiveButton(R.string.close, null)
                .create()
            dialog.bindToLifecycle(activity)
            // Closed, nobody waits for the answer.
            dialog.setOnDismissListener { panel.job?.cancel() }
            dialog.show()
            panel.start(true)
        }
    }
}
