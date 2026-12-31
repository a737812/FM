/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.mcp

import android.content.Context
import java8.nio.file.Path
import java8.nio.file.Paths
import me.zhanghai.android.files.provider.archive.archiveRefresh
import me.zhanghai.android.files.provider.archive.createArchiveRootPath
import me.zhanghai.android.files.provider.linux.isLinuxPath
import me.zhanghai.android.files.provider.root.CommandGuard
import me.zhanghai.android.files.provider.root.DeadManProtectionManager
import java.io.File
import java.net.URI
import java.util.concurrent.ConcurrentHashMap

/**
 * What a client writes to say where: a path of the phone, `/x/a.zip!/folder` for what is inside an
 * archive, or the address of a saved server (`sftp://…`). All the tools go through here, so what is
 * not allowed is not allowed for any of them.
 */
class McpPaths(private val context: Context) {
    enum class Use { READ, WRITE, DELETE }

    private val archives = ConcurrentHashMap<String, String>()

    fun get(client: McpClient, text: String, use: Use): Path {
        val archive = text.indexOf("!/")
        if (archive > 0) {
            // Deleting something inside is a change of the archive.
            val file = get(client, text.substring(0, archive), if (use == Use.DELETE) Use.WRITE else use)
            val inside = text.substring(archive + 2).trim('/')
            val root = file.createArchiveRootPath()
            // What it had is remembered, and it may be another one by now.
            val state = if (file.isLinuxPath) file.toFile().run { "${lastModified()} ${length()}" } else ""
            if (archives.put(file.toString(), state).let { it != null && it != state }) root.archiveRefresh()
            return if (inside.isEmpty()) root else root.resolve(inside)
        }
        val scheme = text.substringBefore("://", "")
        if (scheme.isNotEmpty()) {
            if (scheme.lowercase() !in SERVERS) throw McpToolException("Unknown kind of address: $scheme")
            if ((client.access[McpGroup.NETWORK] ?: McpAccess.NONE) < (if (use == Use.READ) McpAccess.READ else McpAccess.CHANGE)) {
                throw McpToolException("This program is not allowed to use the servers. The person can change it in OpenManager.")
            }
            return Paths.get(URI.create(text))
        }
        if (!text.startsWith("/")) throw McpToolException("The path must be absolute: $text")
        val path = Paths.get(text).normalize()
        val file = path.toFile()
        checkLocal(client, file, use)
        if (use != Use.READ && DeadManProtectionManager.isProtectedFromModification(path) &&
            (DeadManProtectionManager.isDeadManProtectionActive(context) || DeadManProtectionManager.isDfrootProtectionActive(context))
        ) {
            throw McpToolException("$path is of the system and is protected (Dead Man / DFRoot)")
        }
        if (use == Use.DELETE && CommandGuard.classify(file.path) in NEVER_DELETED) {
            throw McpToolException("$path is not deleted whole")
        }
        return path
    }

    /** The same as a file, for what only works with the ones of the phone. */
    fun file(client: McpClient, text: String, use: Use): File {
        val path = get(client, text, use)
        if (!path.isLinuxPath) throw McpToolException("It must be a file of the phone: copy it first")
        return path.toFile()
    }

    /** The private folder of OpenManager: its keys, the passwords of the servers and the vault. */
    fun isPrivate(path: Path): Boolean = path.isLinuxPath && isPrivate(path.toString())

    private fun checkLocal(client: McpClient, file: File, use: Use) {
        val real = runCatching { file.canonicalFile }.getOrDefault(file)
        if (isPrivate(real.path) || isPrivate(file.path)) {
            throw McpToolException("The private folder of OpenManager is not available")
        }
        if (client.canUseRoot) return
        val isAccessible = when {
            use == Use.READ -> file.canRead() || !file.exists() && nearest(file).canRead()
            file.exists() && use == Use.WRITE -> file.canWrite()
            else -> nearest(file).canWrite()
        }
        if (!isAccessible) throw McpToolException("$file needs root, and this program is not allowed to use it")
    }

    private fun nearest(file: File): File = generateSequence(file.parentFile) { it.parentFile }.firstOrNull { it.exists() } ?: File("/")

    private fun isPrivate(path: String): Boolean {
        val parts = path.split('/').filter { it.isNotEmpty() }
        // Other ways to the same folders, that only root can follow: /proc/1/root, /proc/1/cwd, /proc/1/fd/3.
        if (parts.firstOrNull() == "proc" && parts.any { it in setOf("root", "cwd", "fd", "map_files") }) return true
        val isOfData = parts.firstOrNull() in setOf("data", "data_mirror") && parts.getOrNull(1) !in setOf("app", "media")
        return isOfData && context.packageName in parts ||
            path == context.applicationInfo.dataDir || path.startsWith(context.applicationInfo.dataDir + "/")
    }

    companion object {
        private val SERVERS = setOf("sftp", "ftp", "ftps", "ftpes", "smb", "dav", "davs")
        private val NEVER_DELETED = setOf(
            CommandGuard.Zone.ROOT, CommandGuard.Zone.ROOT_CHILD, CommandGuard.Zone.BOOT_CRITICAL, CommandGuard.Zone.USER_STORAGE_ROOT
        )
        val TEXT = "Absolute path. Inside an archive: /sdcard/a.zip!/folder/file. On a saved server: its address from storage_list plus the path"
    }
}
