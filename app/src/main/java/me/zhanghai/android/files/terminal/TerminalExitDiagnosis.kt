/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.terminal

import android.content.Context
import me.zhanghai.android.files.R

/**
 * Classifies common local script / binary failures from the terminal exit code, recent output and
 * script path so the terminal can print a concise CLI-kit style hint card telling the user *why*
 * it failed and *how* to fix it (missing root for `/data/adb/`, missing `755`/`777` execute
 * permissions, `noexec` internal storage, CRLF line endings, missing command/linker, bad ABI, etc.).
 */
object TerminalExitDiagnosis {

    enum class Kind {
        NEEDS_ROOT,
        MISSING_EXEC_PERM,
        NOEXEC_STORAGE,
        CRLF_OR_SHEBANG,
        BAD_ARCH,
        READ_ONLY_FS,
        NOT_FOUND,
        KILLED_SIGKILL,
        CRASHED_SIGSEGV
    }

    data class Result(val kind: Kind, val detailPath: String? = null)

    private val ANSI_CSI = Regex("""\u001b\[[0-9;?]*[A-Za-z]""")
    private val QUOTED_PATH = Regex("""['"](/[^'"\s]+)['"]""")
    private val BARE_PATH = Regex("""(?:^|[\s:])(/(?:data|storage|sdcard|system|vendor|product|sbin|proc|sys|mnt|apex|odm)/[^\s:'"]+)""")

    private val ROOT_ONLY_PREFIXES = listOf(
        "/data/adb/",
        "/data/data/",
        "/data/user/",
        "/data/user_de/",
        "/data/misc/",
        "/data/system/",
        "/data/app/",
        "/system/",
        "/vendor/",
        "/product/",
        "/system_ext/",
        "/odm/",
        "/sbin/",
        "/proc/",
        "/sys/"
    )

    private val NOEXEC_STORAGE_PREFIXES = listOf(
        "/storage/",
        "/sdcard/",
        "/mnt/sdcard/"
    )

    fun isRootOnlyPath(path: String?): Boolean {
        if (path.isNullOrBlank()) return false
        val normalized = if (path.endsWith("/")) path else "$path/"
        return ROOT_ONLY_PREFIXES.any { normalized.startsWith(it) }
    }

    fun isNoExecStoragePath(path: String?): Boolean {
        if (path.isNullOrBlank()) return false
        return NOEXEC_STORAGE_PREFIXES.any { path.startsWith(it) }
    }

    /**
     * Inspects the tail of [rawTranscript] together with [exitCode], [scriptPath] and [isRoot].
     * Returns `null` when the session succeeded (`exitCode == 0`) or no actionable pattern matches.
     */
    fun diagnose(
        exitCode: Int,
        rawTranscript: String,
        scriptPath: String? = null,
        isRoot: Boolean = false
    ): Result? {
        if (exitCode == 0) return null

        val tail = cleanTail(rawTranscript)
        val lower = tail.lowercase()
        val mentionedPath = extractPath(tail) ?: scriptPath
        val effectivePath = mentionedPath ?: scriptPath

        // Signal terminations (negative exit code from waitpid or 128 + signal from shell)
        if (exitCode == -9 || exitCode == 137) {
            return Result(Kind.KILLED_SIGKILL, effectivePath)
        }
        if (exitCode == -11 || exitCode == 139) {
            return Result(Kind.CRASHED_SIGSEGV, effectivePath)
        }

        // Read-only filesystem / DFRoot seatbelt
        if ("read-only file system" in lower) {
            return Result(Kind.READ_ONLY_FS, effectivePath)
        }

        // Incompatible CPU architecture
        if ("exec format error" in lower || "cannot execute binary file" in lower || "wrong architecture" in lower) {
            return Result(Kind.BAD_ARCH, effectivePath)
        }

        // Windows CRLF line endings or invalid shebang
        if ("bad interpreter" in lower || "^m" in lower || "\r: not found" in lower ||
            Regex("""(?m)\r\s*:\s*not found""").containsMatchIn(tail) ||
            Regex("""(?m)/bin/\w*sh\^m""").containsMatchIn(lower)
        ) {
            return Result(Kind.CRLF_OR_SHEBANG, effectivePath)
        }

        // Permission errors: distinguish root-only path vs noexec storage vs missing chmod 755/777
        val hasPermDenied = "permission denied" in lower ||
            "operation not permitted" in lower ||
            "cannot execute" in lower ||
            "can't open" in lower && "denied" in lower ||
            exitCode == 126

        if (hasPermDenied) {
            if (!isRoot && (isRootOnlyPath(mentionedPath) || isRootOnlyPath(scriptPath))) {
                return Result(Kind.NEEDS_ROOT, mentionedPath ?: scriptPath)
            }
            if (isNoExecStoragePath(mentionedPath ?: scriptPath) &&
                ("cannot execute" in lower || exitCode == 126 || "permission denied" in lower)
            ) {
                return Result(Kind.NOEXEC_STORAGE, mentionedPath ?: scriptPath)
            }
            return Result(Kind.MISSING_EXEC_PERM, mentionedPath ?: scriptPath)
        }

        // Missing command, file, or dynamic linker
        if (exitCode == 127 ||
            "not found" in lower ||
            "no such file or directory" in lower ||
            "inaccessible or not found" in lower
        ) {
            return Result(Kind.NOT_FOUND, effectivePath)
        }

        return null
    }

    /** Formats a [Result] as a CLI-kit styled terminal hint card in the device's language. */
    fun formatCard(context: Context, result: Result, columns: Int): String {
        val (titleRes, causeRes, fixRes) = when (result.kind) {
            Kind.NEEDS_ROOT -> Triple(
                R.string.om_term_diag_title_permission,
                R.string.om_term_diag_needs_root_cause,
                R.string.om_term_diag_needs_root_fix
            )
            Kind.MISSING_EXEC_PERM -> Triple(
                R.string.om_term_diag_title_permission,
                R.string.om_term_diag_missing_perm_cause,
                R.string.om_term_diag_missing_perm_fix
            )
            Kind.NOEXEC_STORAGE -> Triple(
                R.string.om_term_diag_title_permission,
                R.string.om_term_diag_noexec_cause,
                R.string.om_term_diag_noexec_fix
            )
            Kind.CRLF_OR_SHEBANG -> Triple(
                R.string.om_term_diag_title_script,
                R.string.om_term_diag_crlf_cause,
                R.string.om_term_diag_crlf_fix
            )
            Kind.BAD_ARCH -> Triple(
                R.string.om_term_diag_title_binary,
                R.string.om_term_diag_arch_cause,
                R.string.om_term_diag_arch_fix
            )
            Kind.READ_ONLY_FS -> Triple(
                R.string.om_term_diag_title_protected,
                R.string.om_term_diag_rofs_cause,
                R.string.om_term_diag_rofs_fix
            )
            Kind.NOT_FOUND -> Triple(
                R.string.om_term_diag_title_not_found,
                R.string.om_term_diag_not_found_cause,
                R.string.om_term_diag_not_found_fix
            )
            Kind.KILLED_SIGKILL -> Triple(
                R.string.om_term_diag_title_stopped,
                R.string.om_term_diag_sigkill_cause,
                R.string.om_term_diag_sigkill_fix
            )
            Kind.CRASHED_SIGSEGV -> Triple(
                R.string.om_term_diag_title_crashed,
                R.string.om_term_diag_sigsegv_cause,
                R.string.om_term_diag_sigsegv_fix
            )
        }
        val mark = if (result.kind == Kind.CRASHED_SIGSEGV || result.kind == Kind.BAD_ARCH) {
            TerminalStatus.Mark.FAIL
        } else {
            TerminalStatus.Mark.WARN
        }
        return TerminalStatus.card(
            title = context.getString(titleRes),
            cause = context.getString(causeRes),
            fix = context.getString(fixRes),
            mark = mark,
            width = columns
        )
    }

    private fun cleanTail(raw: String): String {
        val stripped = ANSI_CSI.replace(raw, "")
        val lines = stripped.lines().filter { it.isNotBlank() }
        return lines.takeLast(24).joinToString("\n")
    }

    private fun extractPath(text: String): String? {
        for (line in text.lines().asReversed()) {
            QUOTED_PATH.find(line)?.groupValues?.getOrNull(1)?.let { return it }
            BARE_PATH.find(line)?.groupValues?.getOrNull(1)?.let { return it }
        }
        return null
    }
}
