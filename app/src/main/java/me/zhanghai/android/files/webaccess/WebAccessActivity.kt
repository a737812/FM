/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.webaccess

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.view.ViewGroup
import android.widget.Button
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.widget.Toolbar
import androidx.core.view.isVisible
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import me.zhanghai.android.files.R
import me.zhanghai.android.files.app.AppActivity
import me.zhanghai.android.files.ftpserver.FtpServerQrPreference
import me.zhanghai.android.files.theme.custom.OpenManagerPalette
import me.zhanghai.android.files.ui.applyEdgeToEdgeInsets
import me.zhanghai.android.files.util.startActivitySafe

/** Start/stop browser access and show the address and code to type on the computer. */
class WebAccessActivity : AppActivity() {

    private lateinit var tvState: TextView
    private lateinit var tvUrl: TextView
    private lateinit var tvCode: TextView
    private lateinit var btnToggle: Button
    private lateinit var btnCopy: Button
    private lateinit var ivQr: ImageView
    private lateinit var tvHow: TextView
    private lateinit var tvSafety: TextView
    private lateinit var linksLayout: LinearLayout
    private lateinit var btnChat: Button
    private lateinit var hotspotCard: LinearLayout
    private lateinit var tvHotspot: TextView
    private lateinit var tvHotspotName: TextView
    private lateinit var ivHotspotQr: ImageView
    private lateinit var btnHotspot: Button
    private lateinit var palette: OpenManagerPalette
    /** Only these files, or null for all the storage. Kept, so that starting again never shares more. */
    private var shared: ArrayList<String>? = null
    private var shownLink: String? = null
    /** The address the user chose from the ones of the phone, while it is there. */
    private var chosenUrl: String? = null
    private var shownLinks: Pair<List<WebAccessService.Link>, String?>? = null
    private var shownHotspot: String? = null

    private val hotspotPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
            if (WebAccessHotspotSupport.hasPermission(this)) {
                startHotspot()
            } else {
                Toast.makeText(this, R.string.om_web_hotspot_denied, Toast.LENGTH_LONG).show()
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        shared = savedInstanceState?.getStringArrayList(STATE_SHARED) ?: intent.getStringArrayListExtra(EXTRA_SHARED)
        palette = OpenManagerPalette.from(this)
        chosenUrl = savedInstanceState?.getString(STATE_CHOSEN_URL)
        val density = resources.displayMetrics.density
        fun dp(v: Int) = (v * density).toInt()

        val toolbar = Toolbar(this).apply {
            setBackgroundColor(palette.toolbarBg)
            setTitleTextColor(palette.textPrimary)
            title = getString(R.string.om_web_access_title)
            setNavigationIcon(R.drawable.arrow_back_icon_white_24dp)
            navigationIcon?.setTint(palette.iconTint)
            setNavigationOnClickListener { finish() }
            minimumHeight = dp(56)
        }
        tvState = TextView(this).apply {
            setTextColor(palette.textSecondary)
            gravity = Gravity.CENTER
        }
        tvUrl = TextView(this).apply {
            setTextColor(palette.textPrimary)
            textSize = 22f
            setTypeface(typeface, Typeface.BOLD)
            gravity = Gravity.CENTER
            setTextIsSelectable(true)
            setPadding(0, dp(12), 0, dp(4))
        }
        tvCode = TextView(this).apply {
            setTextColor(palette.accentColor)
            textSize = 30f
            typeface = Typeface.MONOSPACE
            letterSpacing = 0.25f
            gravity = Gravity.CENTER
            setTextIsSelectable(true)
        }
        btnToggle = Button(this).apply {
            setOnClickListener {
                if (WebAccessService.status.value?.running == true) {
                    WebAccessService.stop(this@WebAccessActivity)
                } else {
                    WebAccessService.start(this@WebAccessActivity, shared)
                }
            }
        }
        btnCopy = Button(this).apply {
            setText(R.string.om_web_access_copy_link)
            setOnClickListener {
                val link = shownLink ?: return@setOnClickListener
                val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                clipboard.setPrimaryClip(ClipData.newPlainText("OpenManager", link))
                Toast.makeText(this@WebAccessActivity, R.string.om_web_access_link_copied, Toast.LENGTH_SHORT).show()
            }
        }
        ivQr = ImageView(this).apply {
            contentDescription = getString(R.string.om_web_share_qr)
            isVisible = false
        }
        linksLayout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            isVisible = false
        }
        btnChat = Button(this).apply {
            setOnClickListener { startActivity(Intent(this@WebAccessActivity, WebChatActivity::class.java)) }
        }
        fun card() = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(20), dp(20), dp(20))
            background = GradientDrawable().apply {
                cornerRadius = dp(16).toFloat()
                setColor(palette.cardBg)
                setStroke(dp(1), palette.dividerLineColor)
            }
        }
        val card = card().apply {
            addView(tvState)
            addView(tvUrl)
            addView(linksLayout)
            addView(TextView(this@WebAccessActivity).apply {
                setText(R.string.om_web_access_code_label)
                setTextColor(palette.textSecondary)
                gravity = Gravity.CENTER
                setPadding(0, dp(12), 0, 0)
            })
            addView(tvCode)
            addView(ivQr, LinearLayout.LayoutParams(dp(208), dp(208)).apply {
                gravity = Gravity.CENTER_HORIZONTAL
                topMargin = dp(16)
            })
            addView(btnToggle, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(16)
            })
            addView(btnCopy, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            addView(btnChat, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        tvHotspot = TextView(this).apply {
            setTextColor(palette.textSecondary)
            setLineSpacing(0f, 1.15f)
        }
        tvHotspotName = TextView(this).apply {
            setTextColor(palette.textPrimary)
            textSize = 17f
            setTextIsSelectable(true)
            setPadding(0, dp(10), 0, 0)
        }
        ivHotspotQr = ImageView(this).apply {
            contentDescription = getString(R.string.om_web_hotspot_qr)
            isVisible = false
        }
        btnHotspot = Button(this).apply { setOnClickListener { toggleHotspot() } }
        hotspotCard = card().apply {
            isVisible = false
            addView(TextView(this@WebAccessActivity).apply {
                setText(R.string.om_web_hotspot_title)
                setTextColor(palette.textPrimary)
                textSize = 17f
                setTypeface(typeface, Typeface.BOLD)
                setPadding(0, 0, 0, dp(6))
            })
            addView(tvHotspot)
            addView(tvHotspotName)
            addView(ivHotspotQr, LinearLayout.LayoutParams(dp(208), dp(208)).apply {
                gravity = Gravity.CENTER_HORIZONTAL
                topMargin = dp(16)
            })
            addView(btnHotspot, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(12)
            })
        }
        fun note(res: Int) = TextView(this).apply {
            setText(res)
            setTextColor(palette.textSecondary)
            setPadding(dp(4), dp(14), dp(4), 0)
            setLineSpacing(0f, 1.15f)
        }
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(16), dp(16), dp(24))
            addView(card)
            addView(hotspotCard, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(16)
            })
            tvHow = note(R.string.om_web_access_how).also { addView(it) }
            tvSafety = note(R.string.om_web_access_safety).also { addView(it) }
        }
        val scroll = ScrollView(this).apply { addView(content) }
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(palette.screenBg)
            addView(toolbar, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        }
        setContentView(root)
        toolbar.applyEdgeToEdgeInsets(applyTop = true, applyHorizontal = true)
        scroll.applyEdgeToEdgeInsets(applyBottom = true, applyHorizontal = true)

        WebAccessService.status.observe(this) { render(it) }
        if (savedInstanceState == null && shared != null) {
            WebAccessService.start(this, shared)
        } else if (savedInstanceState == null && intent.getBooleanExtra(EXTRA_START, false)) {
            WebAccessService.start(this)
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putStringArrayList(STATE_SHARED, shared)
        outState.putString(STATE_CHOSEN_URL, chosenUrl)
    }

    private fun toggleHotspot() {
        val hotspot = WebAccessService.status.value?.hotspot ?: return
        if (hotspot.name != null || hotspot.isStarting) {
            WebAccessService.stopHotspot()
            return
        }
        val needsPermission = !WebAccessHotspotSupport.hasPermission(this)
        val note = when {
            !needsPermission -> 0
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU -> R.string.om_web_hotspot_permission_nearby
            else -> R.string.om_web_hotspot_permission_location
        }
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.om_web_hotspot_title)
            .setMessage(getString(R.string.om_web_hotspot_explanation) + if (note == 0) "" else "\n\n" + getString(note))
            .setPositiveButton(R.string.om_web_hotspot_create) { _, _ ->
                if (needsPermission) hotspotPermissionLauncher.launch(WebAccessHotspotSupport.permissions)
                else startHotspot()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun startHotspot() {
        if (!WebAccessHotspotSupport.needsLocationOn(this)) {
            WebAccessService.startHotspot()
            return
        }
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.om_web_hotspot_title)
            .setMessage(R.string.om_web_hotspot_location_off)
            .setPositiveButton(R.string.om_web_hotspot_open_settings) { _, _ ->
                startActivitySafe(Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS))
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    /** The other addresses of the phone; tapping one makes it the one of the QR code. */
    private fun renderLinks(links: List<WebAccessService.Link>, url: String?) {
        if (shownLinks == links to url) return
        shownLinks = links to url
        linksLayout.removeAllViews()
        linksLayout.isVisible = links.size > 1
        if (links.size < 2) return
        val padding = (8 * resources.displayMetrics.density).toInt()
        for (link in links) {
            linksLayout.addView(TextView(this).apply {
                text = getString(R.string.om_web_link_format, getString(nameOf(link.kind)), link.url)
                setTextColor(if (link.url == url) palette.accentColor else palette.textSecondary)
                gravity = Gravity.CENTER
                setPadding(padding, padding, padding, padding)
                isSelected = link.url == url
                setOnClickListener {
                    chosenUrl = link.url
                    WebAccessService.status.value?.let { render(it) }
                }
            })
        }
    }

    private fun nameOf(kind: WebAccessAddresses.Kind): Int = when (kind) {
        WebAccessAddresses.Kind.WIFI -> R.string.om_web_link_wifi
        WebAccessAddresses.Kind.ETHERNET -> R.string.om_web_link_ethernet
        WebAccessAddresses.Kind.HOTSPOT -> R.string.om_web_link_hotspot
        WebAccessAddresses.Kind.USB -> R.string.om_web_link_usb
        WebAccessAddresses.Kind.BLUETOOTH -> R.string.om_web_link_bluetooth
        WebAccessAddresses.Kind.OTHER -> R.string.om_web_link_other
    }

    private fun renderHotspot(status: WebAccessService.Status) {
        val hotspot = status.hotspot
        hotspotCard.isVisible = status.running && WebAccessHotspotSupport.isSupported
        tvHotspot.setText(
            when {
                hotspot.name != null -> R.string.om_web_hotspot_on
                hotspot.isStarting -> R.string.om_web_access_starting
                hotspot.hasFailed -> R.string.om_web_hotspot_failed
                else -> R.string.om_web_hotspot_summary
            }
        )
        tvHotspotName.isVisible = hotspot.name != null
        tvHotspotName.text = hotspot.name?.let {
            getString(R.string.om_web_hotspot_network_format, it, hotspot.password.orEmpty())
        }
        val qr = hotspot.name?.let { WebAccessAddresses.wifiQrText(it, hotspot.password) }
        if (qr != shownHotspot) {
            shownHotspot = qr
            ivHotspotQr.setImageBitmap(qr?.let { FtpServerQrPreference.render(it, (208 * resources.displayMetrics.density).toInt()) })
            ivHotspotQr.isVisible = qr != null
        }
        btnHotspot.setText(
            if (hotspot.name != null || hotspot.isStarting) R.string.om_web_hotspot_stop else R.string.om_web_hotspot_create
        )
    }

    private fun render(status: WebAccessService.Status) {
        if (status.running) shared = status.shared?.let { ArrayList(it) }
        val names = shared?.let { WebAccessService.sharedNames(it) }
        tvHow.setText(if (names == null) R.string.om_web_access_how else R.string.om_web_share_how)
        tvSafety.setText(if (names == null) R.string.om_web_access_safety else R.string.om_web_share_safety)
        val url = chosenUrl?.takeIf { chosen -> status.links.any { it.url == chosen } } ?: status.url
        val link = url?.let { status.directLink(it) }
        renderLinks(status.links, url)
        renderHotspot(status)
        val unread = WebAccessService.unreadMessages
        btnChat.isEnabled = status.running && !status.locked
        btnChat.text = getString(R.string.om_web_chat_title) + if (unread > 0) " ($unread)" else ""
        if (link != shownLink) {
            shownLink = link
            ivQr.setImageBitmap(link?.let { FtpServerQrPreference.render(it, (208 * resources.displayMetrics.density).toInt()) })
            ivQr.isVisible = link != null
        }
        tvState.text = getString(
            when {
                status.locked -> R.string.om_web_access_locked
                status.running && names != null -> R.string.om_web_share_running_format
                status.running -> R.string.om_web_access_running
                status.error != null -> R.string.om_web_access_failed
                else -> R.string.om_web_access_stopped
            }, names
        ) + (status.error?.let { "\n$it" } ?: "")
        tvUrl.text = when {
            url != null -> url
            status.running -> getString(R.string.om_web_access_no_network)
            else -> "—"
        }
        tvCode.text = status.code ?: "— — — —"
        btnToggle.setText(if (status.running) R.string.om_web_access_stop else R.string.om_web_access_start)
        btnCopy.isEnabled = link != null
    }

    companion object {
        private const val EXTRA_SHARED = "me.zhanghai.android.files.webaccess.extra.SHARED"
        private const val STATE_SHARED = "shared"
        private const val STATE_CHOSEN_URL = "chosenUrl"

        /** Shares only [files], all of the same folder. */
        fun createShareIntent(context: Context, files: List<String>): Intent =
            Intent(context, WebAccessActivity::class.java).putStringArrayListExtra(EXTRA_SHARED, ArrayList(files))

        const val EXTRA_START = "me.zhanghai.android.files.webaccess.extra.START"
    }
}
