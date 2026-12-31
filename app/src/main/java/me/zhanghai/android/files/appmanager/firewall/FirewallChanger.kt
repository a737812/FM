/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.appmanager.firewall

import android.app.Activity
import android.os.Process
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.zhanghai.android.files.R
import me.zhanghai.android.files.ui.bindToLifecycle
import me.zhanghai.android.files.ui.isUiAlive

/**
 * The rules as a screen shows and changes them, with the questions that come with that. A property
 * of the [activity], because it has to be there before it starts. [onChanged]: there is something
 * new to show.
 */
internal class FirewallChanger(private val activity: AppCompatActivity, private val onChanged: () -> Unit) {
    var state = FirewallState()

    /** Null: not known yet. */
    var status: FirewallEngine.Status? = null

    var isApplying = false
        private set

    private val selfUid = Process.myUid()

    private val vpnQuestion = activity.registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode == Activity.RESULT_OK) apply() else turnOff(activity.getString(R.string.om_fw_vpn_denied))
    }

    /** Gives the network to an app, or takes it away. */
    fun toggle(uid: Int, packageName: String, kind: NetworkKind) {
        if (state.isProtected(uid, selfUid)) {
            toast(
                if (uid == selfUid) activity.getString(R.string.om_fw_protected_self)
                else activity.getString(R.string.om_fw_protected_system, activity.getString(R.string.om_fw_essential))
            )
            return
        }
        change { it.withAllowed(uid, packageName, listOf(kind), !it.isAllowed(uid, kind, selfUid)) }
    }

    private var wasAskedToTurnOn = false

    /** [toggle] from a screen where it cannot be seen that the firewall is off: it offers to turn it on, once. */
    fun toggleAndOffer(uid: Int, packageName: String, kind: NetworkKind) {
        toggle(uid, packageName, kind)
        if (state.enabled || wasAskedToTurnOn || state.isProtected(uid, selfUid)) return
        wasAskedToTurnOn = true
        MaterialAlertDialogBuilder(activity)
            .setTitle(R.string.om_fw_off)
            .setMessage(R.string.om_net_fw_off_question)
            .setPositiveButton(android.R.string.ok) { _, _ -> setEnabled(true) }
            .setNegativeButton(android.R.string.cancel, null)
            .create().bindToLifecycle(activity).show()
    }

    fun setEnabled(isEnabled: Boolean) {
        FirewallEngine.retryRoot()
        change(true) { it.copy(enabled = isEnabled) }
    }

    /** Only the rules of the kernel tell what they let through: who turns it on without them has to know. */
    fun setLogConnections(isOn: Boolean) {
        change { it.copy(logConnections = isOn) }
        if (isOn && (!state.enabled || status?.backend == FirewallEngine.Backend.VPN)) {
            toast(activity.getString(R.string.om_net_log_background_summary))
        }
    }

    /** Keeps the change, shows it at once and, with the firewall on, puts it in place. */
    fun change(isAlwaysApplied: Boolean = false, change: (FirewallState) -> FirewallState) {
        activity.lifecycleScope.launch {
            val context = activity.applicationContext
            val saved = withContext(Dispatchers.IO) { runCatching { FirewallEngine.update(context, change) } }
            saved.onSuccess { state = it }.onFailure { toast(activity.getString(R.string.om_fw_save_failed)) }
            if (saved.isSuccess && (state.enabled || isAlwaysApplied)) apply()
            onChanged()
        }
    }

    fun apply() {
        isApplying = true
        FirewallEngine.applySoon(activity.applicationContext) { result ->
            activity.runOnUiThread { if (activity.isUiAlive) onApplied(result) }
        }
    }

    private fun onApplied(result: FirewallEngine.Result) {
        isApplying = false
        when (result) {
            is FirewallEngine.Result.Done -> if (result.backend != FirewallEngine.Backend.NONE) {
                val old = status
                status = FirewallEngine.Status(result.backend, true, old?.hasKernelModule == true, old?.tellsBlocked != false)
            }
            is FirewallEngine.Result.NeedsVpnPermission -> askVpn(result)
            is FirewallEngine.Result.Failed -> turnOff(activity.getString(R.string.om_fw_failed, result.message))
        }
        onChanged()
    }

    private fun askVpn(result: FirewallEngine.Result.NeedsVpnPermission) {
        var isAccepted = false
        val dialog = MaterialAlertDialogBuilder(activity)
            .setTitle(R.string.om_fw_title)
            .setMessage(R.string.om_fw_vpn_message)
            .setPositiveButton(android.R.string.ok) { _, _ ->
                isAccepted = true
                runCatching { vpnQuestion.launch(result.question) }
                    .onFailure { turnOff(activity.getString(R.string.om_fw_vpn_denied)) }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .create()
            .bindToLifecycle(activity)
        dialog.setOnDismissListener {
            if (!isAccepted && activity.isUiAlive) turnOff(activity.getString(R.string.om_fw_vpn_denied))
        }
        dialog.show()
    }

    /** It cannot block: it must not look as if it did. */
    private fun turnOff(reason: String) {
        toast(reason)
        change(true) { it.copy(enabled = false) }
    }

    private fun toast(text: String) = Toast.makeText(activity, text, Toast.LENGTH_LONG).show()
}
