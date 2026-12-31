/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.appmanager.firewall

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.Menu
import android.view.View
import android.view.ViewGroup
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.content.res.AppCompatResources
import androidx.appcompat.widget.SwitchCompat
import androidx.appcompat.widget.Toolbar
import androidx.core.graphics.ColorUtils
import androidx.core.view.WindowInsetsControllerCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.zhanghai.android.files.R
import me.zhanghai.android.files.appmanager.NativeAppIconLoader
import me.zhanghai.android.files.databinding.ItemHubTileBinding
import me.zhanghai.android.files.linux.OmToolUi
import me.zhanghai.android.files.theme.custom.OpenManagerPalette

/** What the firewall, the statistics and the hub draw in the same way, always from the palette. */
internal object FirewallUi {
    /** The two colors that the palette does not have: what is blocked and what is not. */
    fun blockedColor(palette: OpenManagerPalette): Int =
        if (palette.isDark) 0xFFFF5252.toInt() else 0xFFC62828.toInt()

    fun allowedColor(palette: OpenManagerPalette): Int =
        if (palette.isDark) 0xFF66BB6A.toInt() else 0xFF2E7D32.toInt()

    /** A word in a soft box of its own color. */
    fun showPill(view: TextView, palette: OpenManagerPalette, text: String, color: Int) {
        view.text = text
        view.setTextColor(color)
        view.background = GradientDrawable().apply {
            setColor(ColorUtils.setAlphaComponent(color, if (palette.isDark) 0x26 else 0x1A))
            cornerRadius = dp(view.context, 6).toFloat()
        }
    }

    /** The button that gives and takes one of the two networks to an app. */
    fun showToggle(
        button: ImageButton, palette: OpenManagerPalette, kind: NetworkKind, isAllowed: Boolean, isProtected: Boolean, label: String
    ) {
        val context = button.context
        val isWifi = kind == NetworkKind.WIFI
        val color = if (isAllowed) palette.accentColor else blockedColor(palette)
        button.setImageResource(
            when {
                isWifi && isAllowed -> R.drawable.ic_net_wifi_24dp
                isWifi -> R.drawable.ic_net_wifi_off_24dp
                isAllowed -> R.drawable.ic_net_mobile_24dp
                else -> R.drawable.ic_net_mobile_off_24dp
            }
        )
        button.imageTintList = ColorStateList.valueOf(color)
        button.background = box(
            context, palette, ColorUtils.setAlphaComponent(color, if (isAllowed) 0x14 else 0x26),
            if (isAllowed) palette.dividerLineColor else color, dp(context, 1).coerceAtLeast(1)
        )
        button.alpha = if (isProtected) 0.4f else 1f
        val description = when {
            isWifi && isAllowed -> R.string.om_fw_wifi_allowed
            isWifi -> R.string.om_fw_wifi_blocked
            isAllowed -> R.string.om_fw_mobile_allowed
            else -> R.string.om_fw_mobile_blocked
        }
        button.contentDescription = "$label: ${context.getString(description)}"
    }

    fun stateName(hasWifi: Boolean, hasMobile: Boolean): Int = when {
        hasWifi && hasMobile -> R.string.om_fw_state_allowed
        hasWifi -> R.string.om_fw_state_wifi
        hasMobile -> R.string.om_fw_state_mobile
        else -> R.string.om_fw_state_blocked
    }

    fun dp(context: Context, value: Int): Int = (value * context.resources.displayMetrics.density).toInt()

    /** A rounded box that answers to the finger. */
    fun box(context: Context, palette: OpenManagerPalette, fill: Int, stroke: Int, strokeWidth: Int = 1): Drawable {
        val radius = dp(context, 12).toFloat()
        val shape = GradientDrawable().apply {
            setColor(fill)
            cornerRadius = radius
            setStroke(strokeWidth, stroke)
        }
        val mask = GradientDrawable().apply {
            setColor(-1)
            cornerRadius = radius
        }
        return RippleDrawable(ColorStateList.valueOf(ColorUtils.setAlphaComponent(palette.textPrimary, 0x28)), shape, mask)
    }

    /** A text as a button. [icon]: 0 is none. [isMain]: filled with the color of the theme. */
    fun showButton(view: TextView, palette: OpenManagerPalette, icon: Int = 0, isMain: Boolean = false) {
        val context = view.context
        val color = if (isMain) palette.onAccentColor else palette.accentColor
        view.textSize = 13f
        view.typeface = Typeface.DEFAULT_BOLD
        view.gravity = Gravity.CENTER
        view.maxLines = 1
        view.ellipsize = TextUtils.TruncateAt.END
        view.setTextColor(color)
        view.setPadding(dp(context, 14), 0, dp(context, 14), 0)
        view.background = box(
            context, palette, if (isMain) palette.accentColor else ColorUtils.setAlphaComponent(palette.accentColor, 0x14),
            palette.accentColor, dp(context, 1).coerceAtLeast(1)
        )
        if (icon == 0) return
        val size = dp(context, 18)
        val drawable = AppCompatResources.getDrawable(context, icon)?.mutate()?.apply {
            setTint(color)
            setBounds(0, 0, size, size)
        }
        view.compoundDrawablePadding = dp(context, 8)
        view.setCompoundDrawablesRelative(drawable, null, null, null)
    }

    fun applyBars(activity: AppCompatActivity, palette: OpenManagerPalette, root: View, appBar: View, toolbar: Toolbar) {
        val window = activity.window
        @Suppress("DEPRECATION")
        window.statusBarColor = palette.appBarBg
        @Suppress("DEPRECATION")
        window.navigationBarColor = palette.screenBg
        WindowInsetsControllerCompat(window, window.decorView).apply {
            isAppearanceLightStatusBars = palette.isLightStatusBar
            isAppearanceLightNavigationBars = palette.isLightStatusBar
        }
        root.setBackgroundColor(palette.screenBg)
        appBar.setBackgroundColor(palette.appBarBg)
        toolbar.setTitleTextColor(palette.textPrimary)
        toolbar.navigationIcon?.mutate()?.setTint(palette.iconTint)
        toolbar.overflowIcon?.mutate()?.setTint(palette.iconTint)
        tintMenu(toolbar.menu, palette)
    }

    fun tintMenu(menu: Menu, palette: OpenManagerPalette) {
        for (i in 0 until menu.size()) menu.getItem(i).icon?.mutate()?.setTint(palette.iconTint)
    }

    fun tintSwitch(view: SwitchCompat, palette: OpenManagerPalette) {
        val states = arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf())
        view.thumbTintList = ColorStateList(states, intArrayOf(palette.accentColor, palette.textSecondary))
        view.trackTintList = ColorStateList(
            states,
            intArrayOf(ColorUtils.setAlphaComponent(palette.accentColor, 0x66), ColorUtils.setAlphaComponent(palette.textSecondary, 0x55))
        )
    }

    /** The row of filters: only one is chosen. */
    fun showChips(container: LinearLayout, palette: OpenManagerPalette, labels: List<String>, chosen: Int, onChosen: (Int) -> Unit) {
        val context = container.context
        container.removeAllViews()
        labels.forEachIndexed { i, label ->
            val pill = OmToolUi.pill(context, palette, label, i == chosen) { if (i != chosen) onChosen(i) }
            pill.isSelected = i == chosen
            container.addView(pill, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                if (i > 0) marginStart = dp(context, 8)
            })
        }
    }

    /** Shows the icon of [app] in [view], and returns the work that brings it if it was not at hand. */
    fun showIcon(scope: CoroutineScope, view: ImageView, app: NetworkApp?): Job? {
        view.imageTintList = null
        view.tag = app?.packageName
        val cached = app?.let { NativeAppIconLoader.getCached(it.packageName) }
        if (cached != null) {
            view.setImageDrawable(cached)
            return null
        }
        view.setImageResource(R.drawable.file_apk_icon)
        if (app == null) return null
        val context = view.context.applicationContext
        return scope.launch {
            val icon = withContext(Dispatchers.IO) { NativeAppIconLoader.loadIcon(context, app.packageName, app.version) }
            if (icon != null && view.tag == app.packageName) view.setImageDrawable(icon)
        }
    }

    /** One square of the hub. */
    fun showTile(
        tile: ItemHubTileBinding,
        palette: OpenManagerPalette,
        accent: Int,
        icon: Int,
        label: Int,
        isSelected: Boolean,
        onClick: () -> Unit
    ) {
        val context = tile.root.context
        val color = if (isSelected) accent else palette.iconTint
        tile.root.background = if (isSelected) {
            box(context, palette, ColorUtils.setAlphaComponent(accent, 0x1F), accent, dp(context, 1).coerceAtLeast(1))
        } else {
            box(context, palette, palette.cardBg, palette.dividerLineColor, dp(context, 1).coerceAtLeast(1))
        }
        tile.root.isSelected = isSelected
        tile.tileIcon.setImageResource(icon)
        tile.tileIcon.imageTintList = ColorStateList.valueOf(color)
        tile.tileLabel.setText(label)
        tile.tileLabel.setTextColor(if (isSelected) accent else palette.textPrimary)
        tile.root.setOnClickListener { onClick() }
        // With the phone lying down, a row of squares would leave no room for the list.
        if (context.resources.configuration.screenHeightDp < LOW_SCREEN_DP) {
            tile.root.orientation = LinearLayout.HORIZONTAL
            tile.root.layoutParams = tile.root.layoutParams.apply { height = dp(context, 40) }
        }
    }

    fun showBadge(tile: ItemHubTileBinding, text: String, color: Int) {
        if (tile.tileBadge.text.toString() != text) tile.tileBadge.text = text
        tile.tileBadge.setTextColor(color)
    }

    private const val LOW_SCREEN_DP = 480
}
