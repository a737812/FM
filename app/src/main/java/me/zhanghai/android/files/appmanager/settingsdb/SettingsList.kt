/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.appmanager.settingsdb

/** The text side of Android's `settings` command, apart from the phone so that it can be tested. */
object SettingsList {

    val NAMESPACES = listOf("system", "secure", "global")

    /**
     * What `settings list` prints: one `name=value` per line. A value with several lines goes on
     * in lines that have no name; [known] has the exact values that could be read another way.
     */
    fun parse(output: String, known: Map<String, String?> = emptyMap()): Map<String, String?> {
        val values = sortedMapOf<String, String?>()
        var last: String? = null
        for (line in output.lineSequence()) {
            val equals = line.indexOf('=')
            val name = if (equals > 0) line.substring(0, equals) else ""
            if (name.isNotEmpty() && isValidName(name)) {
                last = name
                values[name] = line.substring(equals + 1)
            } else if (last != null) {
                values[last] = values[last] + "\n" + line
            }
        }
        // The output ends in a new line, which is of no value.
        last?.let { values[it] = values[it]?.removeSuffix("\n") }
        for ((name, value) in known) if (name in values) values[name] = value
        return values
    }

    /** Android itself accepts any name; one that the command would take apart cannot be written. */
    fun isValidName(name: String): Boolean =
        name.isNotEmpty() && !name.startsWith("-") && name.none { it.isWhitespace() || it == '=' || it.isISOControl() }

    fun quote(text: String): String = "'" + text.replace("'", "'\\''") + "'"

    fun getCommand(namespace: String, name: String): String = "settings get ${checked(namespace)} ${quote(name)}"

    fun putCommand(namespace: String, name: String, value: String): String =
        "settings put ${checked(namespace)} ${quote(name)} ${quote(value)}"

    fun deleteCommand(namespace: String, name: String): String =
        "settings delete ${checked(namespace)} ${quote(name)}"

    fun listCommand(namespace: String): String = "settings list ${checked(namespace)}"

    private fun checked(namespace: String): String = namespace.also { require(it in NAMESPACES) }

    /** Every word of [query] in the name or in the value, in any order. */
    fun matches(name: String, value: String?, query: String): Boolean =
        query.split(' ').all { it.isEmpty() || name.contains(it, true) || value.orEmpty().contains(it, true) }
}
