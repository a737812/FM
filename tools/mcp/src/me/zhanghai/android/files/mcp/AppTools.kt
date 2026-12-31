/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.mcp

import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.os.Build
import me.zhanghai.android.files.appmanager.AppBackupManager
import me.zhanghai.android.files.appmanager.AppBackupScripts
import me.zhanghai.android.files.appmanager.AppInfoDetails
import me.zhanghai.android.files.appmanager.AppModel
import me.zhanghai.android.files.appmanager.PermissionToggle
import me.zhanghai.android.files.appmanager.PrivilegedCommand
import me.zhanghai.android.files.filelist.ApkInstallHelper
import me.zhanghai.android.files.provider.common.newInputStream
import me.zhanghai.android.files.provider.linux.isLinuxPath
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.CountDownLatch
import kotlin.coroutines.Continuation
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.coroutines.startCoroutine

/** The installed apps: what they are, what they can do, and their backups. */
class AppTools(private val context: Context, private val paths: McpPaths) {
    private val pm = context.packageManager
    private val packageName = McpSchema.Property("package", "string", "Package name, such as com.android.chrome", true)

    private fun info(name: String, flags: Int = 0): PackageInfo = try {
        pm.getPackageInfo(name, flags or PackageManager.MATCH_UNINSTALLED_PACKAGES)
    } catch (e: PackageManager.NameNotFoundException) {
        throw McpToolException("There is no app $name")
    }

    @Suppress("DEPRECATION")
    private fun versionCode(p: PackageInfo): Long = if (Build.VERSION.SDK_INT >= 28) p.longVersionCode else p.versionCode.toLong()

    private fun model(p: PackageInfo): AppModel {
        val app = p.applicationInfo ?: throw McpToolException("Android does not give the details of ${p.packageName}")
        val splits = app.splitSourceDirs?.toList().orEmpty()
        return AppModel(
            app.loadLabel(pm).toString(), p.packageName, p.versionName.orEmpty(), versionCode(p), app.sourceDir.orEmpty(), splits, app.dataDir.orEmpty(),
            app.targetSdkVersion, app.minSdkVersion, (splits + app.sourceDir.orEmpty()).sumOf { File(it).length() },
            app.flags and ApplicationInfo.FLAG_SYSTEM != 0, app.enabled, p.firstInstallTime, p.lastUpdateTime,
            app.flags and ApplicationInfo.FLAG_INSTALLED != 0
        )
    }

    /** With root or Shizuku; what went wrong is for who asked. */
    private fun run(command: String): String {
        val result = PrivilegedCommand.run(command)
        if (result.via == PrivilegedCommand.Via.NONE) throw McpToolException("It needs root or Shizuku, and OpenManager has none of them now")
        if (!result.isSuccess) throw McpToolException(result.output.ifBlank { "Android refused it" })
        return result.output
    }

    private fun notOurs(name: String): String {
        if (name == context.packageName) throw McpToolException("Not with OpenManager itself: this would end")
        // Also that it is a name and not something else for the shell.
        info(name)
        if (!NAME.matches(name)) throw McpToolException("That is not a package name")
        return name
    }

    val tools = listOf(
        McpTool(
            "app_list", McpGroup.APPS, McpAccess.READ, "Installed apps", "The apps of the phone with their name, version and size.",
            McpSchema(
                McpSchema.Property("query", "string", "Part of the name or the package"),
                McpSchema.Property("kind", "string", "user by default", values = listOf("user", "system", "all"))
            ), summary = { it.optString("query") }
        ) { call ->
            val query = call.stringOrNull("query").orEmpty()
            val kind = call.stringOrNull("kind") ?: "user"
            val list = JSONArray()
            pm.getInstalledPackages(0).mapNotNull { runCatching { model(it) }.getOrNull() }
                .filter { kind == "all" || it.isSystem == (kind == "system") }
                .filter { it.label.contains(query, true) || it.packageName.contains(query, true) }
                .sortedBy { it.label.lowercase() }
                .forEach {
                    list.put(
                        JSONObject().put("package", it.packageName).put("name", it.label).put("version", it.versionName)
                            .put("size", it.sizeBytes).apply { if (!it.isEnabled) put("isDisabled", true) }
                    )
                }
            McpResult.json(JSONObject().put("total", list.length()).put("apps", list))
        },
        McpTool(
            "app_info", McpGroup.APPS, McpAccess.READ, "Details of an app",
            "Versions, folders and APKs (that file_copy can take), who installed it, signature, native code, permissions with whether they are granted, and its components.",
            McpSchema(packageName, McpSchema.Property("components", "boolean", "Also its activities, services, receivers and providers")),
            summary = { it.optString("package") }
        ) { call ->
            val withComponents = call.boolean("components")
            val parts = PackageManager.GET_ACTIVITIES or PackageManager.GET_SERVICES or PackageManager.GET_RECEIVERS or PackageManager.GET_PROVIDERS
            // Those of a big app do not fit in the answer of Android together with the rest.
            val p = info(call.string("package"), PackageManager.GET_PERMISSIONS)
            val app = model(p)
            val more = AppInfoDetails.load(context, app)
            val json = JSONObject().put("package", app.packageName).put("name", app.label).put("version", app.versionName).put("versionCode", app.versionCode)
                .put("targetSdk", app.targetSdkVersion).put("minSdk", app.minSdkVersion).put("isSystem", app.isSystem).put("isEnabled", app.isEnabled)
                .put("isDebuggable", p.applicationInfo!!.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0)
                .put("apks", JSONArray(listOf(app.sourceDir) + app.splitSourceDirs)).put("size", app.sizeBytes).put("dataFolder", app.dataDir)
            more?.let { json.put("uid", it.uid).put("installer", it.installerPackage).put("process", it.processName).put("nativeCode", JSONArray(it.abis)).put("signatureSha256", it.sha256) }
            val permissions = JSONArray()
            p.requestedPermissions?.forEachIndexed { i, name ->
                val isGranted = (p.requestedPermissionsFlags?.getOrNull(i) ?: 0) and PackageInfo.REQUESTED_PERMISSION_GRANTED != 0
                permissions.put(JSONObject().put("name", name).put("isGranted", isGranted))
            }
            json.put("permissions", permissions)
            if (withComponents) {
                val c = info(app.packageName, parts)
                fun list(all: Array<out android.content.pm.ComponentInfo>?) = JSONArray().apply {
                    all?.forEach { put(JSONObject().put("name", it.name).put("isExported", it.exported)) }
                }
                json.put("activities", list(c.activities)).put("services", list(c.services)).put("receivers", list(c.receivers)).put("providers", list(c.providers))
            }
            McpResult.json(json)
        },
        McpTool(
            "app_control", McpGroup.APPS, McpAccess.CHANGE, "Open, stop or disable an app",
            "open shows it on the phone; force_stop closes it; disable and enable; suspend and unsuspend leave it installed without being able to open. All but open need root or Shizuku.",
            McpSchema(packageName, McpSchema.Property("action", "string", "What to do", true, listOf("open", "force_stop", "disable", "enable", "suspend", "unsuspend"))),
            summary = { "${it.optString("action")} ${it.optString("package")}" }
        ) { call ->
            val name = notOurs(call.string("package"))
            when (val action = call.string("action")) {
                "open" -> {
                    val intent = pm.getLaunchIntentForPackage(name) ?: throw McpToolException("$name has no screen to open")
                    context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                    McpResult.text("Asked. Android may not show it if OpenManager is not on the screen.")
                }
                else -> {
                    if (!call.client.canUseRoot) throw McpToolException("This program is not allowed to use root or Shizuku")
                    McpResult.text(run(
                        when (action) {
                            "force_stop" -> "am force-stop $name"
                            "disable" -> "pm disable-user --user 0 $name"
                            "enable" -> "pm enable $name"
                            else -> "pm $action $name"
                        }
                    ).ifBlank { "Done" })
                }
            }
        },
        McpTool(
            "app_permission", McpGroup.APPS, McpAccess.CHANGE, "Grant or take a permission", "Gives a permission to an app or takes it away.",
            McpSchema(packageName, McpSchema.Property("permission", "string", "Such as android.permission.CAMERA", true), McpSchema.Property("grant", "boolean", "true gives it", true)),
            needsRoot = true, summary = { "${it.optString("package")} ${it.optString("permission")} ${it.optString("grant")}" }
        ) { call ->
            val name = notOurs(call.string("package"))
            val command = PermissionToggle.command(name, PermissionToggle.classify(pm, call.string("permission")), call.boolean("grant"))
                ?: throw McpToolException("Android does not let anybody change that permission")
            McpResult.text(run(command).ifBlank { "Done" })
        },
        McpTool(
            "app_remove", McpGroup.APPS, McpAccess.CHANGE, "Uninstall or clear an app",
            "clear_cache; clear_data leaves it as just installed; uninstall removes it (a system app, only for this user: it can come back with restore).",
            McpSchema(packageName, McpSchema.Property("what", "string", "What to do", true, listOf("clear_cache", "clear_data", "uninstall", "restore"))),
            isDestructive = true, needsRoot = true, summary = { "${it.optString("what")} ${it.optString("package")}" }
        ) { call ->
            val name = notOurs(call.string("package"))
            McpResult.text(run(
                when (call.string("what")) {
                    "clear_cache" -> "pm clear --cache-only $name"
                    "clear_data" -> "pm clear $name"
                    "restore" -> "cmd package install-existing $name"
                    else -> if (model(info(name)).isSystem) "pm uninstall --user 0 $name" else "pm uninstall $name"
                }
            ).ifBlank { "Done" })
        },
        McpTool(
            "app_install", McpGroup.APPS, McpAccess.CHANGE, "Install an app", "Installs or updates from an APK, or from an APKS, XAPK or APKM bundle.",
            McpSchema(McpSchema.Property("path", "string", McpPaths.TEXT, true)), isDestructive = true, needsRoot = true, summary = { it.optString("path") }
        ) { call ->
            val path = paths.get(call.client, call.string("path"), McpPaths.Use.READ)
            val installer = ApkInstallHelper.preferredInstaller()
            if (installer == ApkInstallHelper.Installer.SYSTEM) throw McpToolException("It needs root or Shizuku; without them the person can install it from OpenManager")
            val direct = if (path.isLinuxPath) path.toFile().takeIf { it.canRead() } else null
            val file = direct ?: File(context.cacheDir, "mcp_install_${System.nanoTime()}_${path.fileName}").also { copy ->
                path.newInputStream().use { input -> copy.outputStream().use { input.copyTo(it) } }
            }
            try {
                val (isDone, message) = await {
                    if (installer == ApkInstallHelper.Installer.ROOT) ApkInstallHelper.installApkWithRoot(context, file) else ApkInstallHelper.installApkWithShizuku(context, file)
                }
                if (isDone) McpResult.text(message) else McpResult.error(message)
            } finally {
                if (direct == null) file.delete()
            }
        },
        McpTool(
            "app_backup", McpGroup.APPS, McpAccess.CHANGE, "Back up an app", "Saves the APKs and the data of an app in OM2/Backups. Without root, only through Shizuku, the private data is not in it.",
            McpSchema(packageName), needsRoot = true, summary = { it.optString("package") }
        ) { call ->
            val via = PrivilegedCommand.available()
            if (via == PrivilegedCommand.Via.NONE) throw McpToolException("It needs root or Shizuku")
            val result = AppBackupManager.backup(model(info(call.string("package"))), via)
            if (!result.isSuccess) throw McpToolException(result.message)
            McpResult.json(JSONObject().put("folder", result.message).put("hasPrivateData", result.privateData))
        },
        McpTool(
            "app_backups", McpGroup.APPS, McpAccess.READ, "Backups of apps", "The backups there are, of one app or of all.",
            McpSchema(McpSchema.Property("package", "string", "Only of this one")), summary = { it.optString("package") }
        ) { call ->
            val name = call.stringOrNull("package")
            val list = JSONArray()
            for (b in AppBackupManager.listAll(context).flatMap { it.backups }.filter { name == null || it.packageName == name }) {
                list.put(
                    JSONObject().put("package", b.packageName).put("name", b.label).put("version", b.versionName).put("folder", b.dir.path)
                        .put("date", b.date).put("size", b.sizeBytes).put("hasPrivateData", b.hasPrivateData)
                )
            }
            McpResult.json(JSONObject().put("backups", list))
        },
        McpTool(
            "app_restore", McpGroup.APPS, McpAccess.CHANGE, "Restore a backup", "Puts a backup back: the data the app has now is replaced. It needs root.",
            McpSchema(
                McpSchema.Property("folder", "string", "The folder that app_backups gives", true),
                McpSchema.Property("version", "string", "Which version of the app stays: installed by default", values = listOf("installed", "backup"))
            ), isDestructive = true, needsRoot = true, summary = { it.optString("folder") }
        ) { call ->
            val backup = AppBackupManager.listAll(context).flatMap { it.backups }.firstOrNull { it.dir.path == call.string("folder") }
                ?: throw McpToolException("There is no backup there: see app_backups")
            val mode = if (call.stringOrNull("version") == "backup") AppBackupScripts.Mode.BACKUP_VERSION else AppBackupScripts.Mode.KEEP_INSTALLED
            val result = AppBackupManager.restore(context, backup, mode)
            if (result.isSuccess) McpResult.text("Restored") else McpResult.error(result.message)
        }
    )

    /** Waits for [block]; whoever is waiting can be interrupted. */
    private fun <T> await(block: suspend () -> T): T {
        val latch = CountDownLatch(1)
        var result: Result<T>? = null
        block.startCoroutine(object : Continuation<T> {
            override val context = EmptyCoroutineContext

            override fun resumeWith(value: Result<T>) {
                result = value
                latch.countDown()
            }
        })
        latch.await()
        return result!!.getOrThrow()
    }

    companion object {
        private val NAME = Regex("[A-Za-z0-9_.]+")
    }
}
