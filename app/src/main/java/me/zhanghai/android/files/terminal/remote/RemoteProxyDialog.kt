/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.terminal.remote

import android.content.DialogInterface
import android.content.res.ColorStateList
import android.text.InputType
import android.util.TypedValue
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.annotation.StringRes
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.SwitchCompat
import androidx.core.widget.NestedScrollView
import androidx.lifecycle.lifecycleScope
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.zhanghai.android.files.R
import me.zhanghai.android.files.theme.custom.OpenManagerPalette
import me.zhanghai.android.files.ui.bindToLifecycle
import java.io.IOException

/** The settings of the SOCKS5 proxy of the remote connections, with a button to try them. */
class RemoteProxyDialog private constructor(private val activity: AppCompatActivity) {
    private val palette = OpenManagerPalette.from(activity)
    private val density = activity.resources.displayMetrics.density

    private val enabledSwitch = SwitchCompat(activity).apply {
        setText(R.string.om_remote_proxy_enable)
        setTextColor(palette.textPrimary)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
        minHeight = dp(48)
        val states = arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf())
        thumbTintList = ColorStateList(states, intArrayOf(palette.accentColor, palette.iconTint))
        trackTintList = ColorStateList(
            states, intArrayOf(palette.accentColor.withAlpha(0x66), palette.iconTint.withAlpha(0x40))
        )
    }
    private val hostField = field(
        R.string.om_remote_field_host, InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
    )
    private val portField = field(R.string.om_remote_field_port, InputType.TYPE_CLASS_NUMBER)
    private val usernameField = field(
        R.string.om_remote_proxy_username, InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
    )
    private val passwordField = field(
        R.string.om_remote_proxy_password, InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
    ).apply {
        endIconMode = TextInputLayout.END_ICON_PASSWORD_TOGGLE
        helperText = activity.getString(R.string.om_remote_proxy_password_helper)
    }
    private val resultText = TextView(activity).apply {
        setTextColor(palette.textSecondary)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
        setPadding(0, dp(12), 0, 0)
        accessibilityLiveRegion = TextView.ACCESSIBILITY_LIVE_REGION_POLITE
    }

    private var testJob: Job? = null

    private fun show() {
        val config = RemoteProxy.get(activity)
        enabledSwitch.isChecked = config.enabled
        hostField.editText?.setText(config.host)
        portField.editText?.setText(config.port.toString())
        usernameField.editText?.setText(config.username)
        passwordField.editText?.setText(config.password)

        val content = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(24), dp(8), dp(24), dp(8))
            addView(TextView(activity).apply {
                setText(R.string.om_remote_proxy_summary)
                setTextColor(palette.textSecondary)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            })
            addView(enabledSwitch, rowParams(topMarginDp = 8))
            for (field in listOf(hostField, portField, usernameField, passwordField)) {
                addView(field, rowParams(topMarginDp = 8))
            }
            addView(resultText, rowParams(topMarginDp = 0))
        }
        val dialog = MaterialAlertDialogBuilder(activity)
            .setTitle(R.string.om_remote_proxy_title)
            .setView(NestedScrollView(activity).apply { addView(content) })
            .setPositiveButton(R.string.om_remote_proxy_save, null)
            .setNeutralButton(R.string.om_remote_proxy_test, null)
            .setNegativeButton(android.R.string.cancel, null)
            .create()
            .bindToLifecycle(activity)
        dialog.setOnDismissListener { testJob?.cancel() }
        dialog.show()
        // Set here because the buttons of a dialog close it otherwise.
        dialog.getButton(DialogInterface.BUTTON_POSITIVE).setOnClickListener {
            if (save()) dialog.dismiss()
        }
        dialog.getButton(DialogInterface.BUTTON_NEUTRAL).setOnClickListener { test() }
    }

    /** What is typed in the fields; a port that is no number is left for the validation to refuse. */
    private fun typedConfig() = RemoteProxyConfig(
        enabled = enabledSwitch.isChecked,
        host = hostField.text().trim().removePrefix("[").removeSuffix("]"),
        port = portField.text().trim().toIntOrNull() ?: 0,
        username = usernameField.text().ifEmpty { null },
        password = passwordField.text().ifEmpty { null }
    )

    private fun validate(config: RemoteProxyConfig): Boolean {
        val error = config.validationError()
        hostField.showError(R.string.om_remote_error_host, error == RemoteProxyConfig.ValidationError.HOST)
        portField.showError(R.string.om_remote_error_port, error == RemoteProxyConfig.ValidationError.PORT)
        usernameField.showError(
            R.string.om_remote_proxy_error_credentials, error == RemoteProxyConfig.ValidationError.CREDENTIALS
        )
        return error == null
    }

    private fun save(): Boolean {
        val typed = typedConfig()
        // Turned off and with no host there is nothing to check: the proxy is being removed.
        val config = if (!typed.enabled && typed.host.isEmpty()) RemoteProxyConfig() else typed
        if (config.host.isNotEmpty() || config.enabled) {
            if (!validate(config)) return false
        }
        RemoteProxy.save(activity, config)
        val message = if (config.enabled) {
            activity.getString(R.string.om_remote_proxy_saved_on, config.endpoint)
        } else {
            activity.getString(R.string.om_remote_proxy_saved_off)
        }
        Toast.makeText(activity, message, Toast.LENGTH_LONG).show()
        return true
    }

    private fun test() {
        val config = typedConfig()
        if (!validate(config)) return
        testJob?.cancel()
        showResult(activity.getString(R.string.om_remote_proxy_testing), palette.textSecondary)
        val factory = RemoteProxy.socketFactory(activity.applicationContext, config, TEST_TIMEOUT_MS)
        testJob = activity.lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) {
                try {
                    Result.success(factory.probe())
                } catch (e: IOException) {
                    Result.failure(e)
                }
            }
            result.onSuccess {
                showResult(activity.getString(R.string.om_remote_proxy_test_ok, it.toInt()), palette.accentColor)
            }.onFailure {
                showResult(it.message ?: it.javaClass.simpleName, if (palette.isDark) ERROR_DARK else ERROR_LIGHT)
            }
        }
    }

    private fun showResult(text: String, color: Int) {
        resultText.text = text
        resultText.setTextColor(color)
    }

    private fun field(@StringRes hint: Int, inputType: Int): TextInputLayout {
        val layout = TextInputLayout(activity)
        layout.hint = activity.getString(hint)
        layout.boxBackgroundMode = TextInputLayout.BOX_BACKGROUND_OUTLINE
        layout.setBoxStrokeColor(palette.accentColor)
        layout.hintTextColor = ColorStateList.valueOf(palette.accentColor)
        layout.defaultHintTextColor = ColorStateList.valueOf(palette.textSecondary)
        layout.setHelperTextColor(ColorStateList.valueOf(palette.textSecondary))
        layout.setEndIconTintList(ColorStateList.valueOf(palette.iconTint))
        val edit = TextInputEditText(layout.context)
        // It also makes it single-line. setSingleLine() would show the password.
        edit.inputType = inputType
        edit.setTextColor(palette.textPrimary)
        layout.addView(edit)
        return layout
    }

    private fun TextInputLayout.text(): String = editText?.text?.toString().orEmpty()

    private fun TextInputLayout.showError(@StringRes text: Int, isShown: Boolean) {
        error = if (isShown) activity.getString(text) else null
    }

    private fun rowParams(topMarginDp: Int) = LinearLayout.LayoutParams(
        LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
    ).apply { topMargin = dp(topMarginDp) }

    private fun dp(value: Int): Int = (value * density).toInt()

    private fun Int.withAlpha(alpha: Int): Int = (this and 0x00FFFFFF) or (alpha shl 24)

    companion object {
        private const val TEST_TIMEOUT_MS = 10_000
        private const val ERROR_DARK = 0xFFFF8A80.toInt()
        private const val ERROR_LIGHT = 0xFFB3261E.toInt()

        fun show(activity: AppCompatActivity) {
            RemoteProxyDialog(activity).show()
        }
    }
}
