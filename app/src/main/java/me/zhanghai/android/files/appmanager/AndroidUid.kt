/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.appmanager

private const val PER_USER = 100_000
private const val FIRST_APP = 10_000
private const val FIRST_SDK_SANDBOX = 20_000
private const val FIRST_SHARED = 50_000
private const val FIRST_ISOLATED = 90_000
private const val FIRST_ZYGOTE_ISOLATED = 99_000

/** The names of Android for the users of the system: android_filesystem_config.h. */
private val SYSTEM_USERS = mapOf(
    0 to "root", 1 to "daemon", 2 to "bin", 1000 to "system", 1001 to "radio", 1002 to "bluetooth", 1003 to "graphics", 1004 to "input",
    1005 to "audio", 1006 to "camera", 1007 to "log", 1008 to "compass", 1009 to "mount", 1010 to "wifi", 1011 to "adb", 1012 to "install",
    1013 to "media", 1014 to "dhcp", 1015 to "sdcard_rw", 1016 to "vpn", 1017 to "keystore", 1018 to "usb", 1019 to "drm", 1020 to "mdnsr",
    1021 to "gps", 1023 to "media_rw", 1024 to "mtp", 1026 to "drmrpc", 1027 to "nfc", 1028 to "sdcard_r", 1029 to "clat", 1030 to "loop_radio",
    1031 to "mediadrm", 1032 to "package_info", 1036 to "logd", 1037 to "shared_relro", 1038 to "dbus", 1039 to "tlsdate", 1040 to "mediaex",
    1041 to "audioserver", 1042 to "metrics_coll", 1043 to "metricsd", 1044 to "webserv", 1045 to "debuggerd", 1046 to "mediacodec",
    1047 to "cameraserver", 1048 to "firewalld", 1049 to "trunks", 1050 to "nvram", 1051 to "dns", 1052 to "dns_tether", 1053 to "webview_zygote",
    1054 to "vehicle_network", 1058 to "tombstoned", 1060 to "ese", 1061 to "ota_update", 1062 to "automotive_evs", 1063 to "lowpan", 1064 to "hsm",
    1066 to "statsd", 1067 to "incidentd", 1068 to "secure_element", 1069 to "lmkd", 1070 to "llkd", 1071 to "iorapd", 1072 to "gpu_service",
    1073 to "network_stack", 1074 to "gsid", 1075 to "fsverity_cert", 1076 to "credstore", 1080 to "context_hub", 1081 to "virtualizationservice",
    1082 to "artd", 1083 to "uwb", 1084 to "thread_network", 2000 to "shell", 2001 to "cache", 2002 to "diag", 9998 to "misc", 9999 to "nobody"
)
private val SYSTEM_UIDS = SYSTEM_USERS.entries.associate { (uid, name) -> name to uid }

private val APP_NAME = Regex("u(\\d+)_(ai|a|i)(\\d+)(_shared|_sdksandbox)?")
private val USER_NAME = Regex("u(\\d+)_(\\w+)")

/** The user of the phone (0 is the first one, 10 is often the one for work) that [uid] belongs to. */
fun androidUserId(uid: Int): Int = uid / PER_USER

/** The same app has the same one in every user of the phone. */
fun androidAppId(uid: Int): Int = uid % PER_USER

/** As Android writes it: 10147 is `u0_a147`, 1010147 is `u10_a147`, 1000 is `system`. */
fun formatAndroidUid(uid: Int): String {
    if (uid < 0) return uid.toString()
    val user = "u${androidUserId(uid)}_"
    val app = androidAppId(uid)
    return when (app) {
        in FIRST_APP until FIRST_SDK_SANDBOX -> "${user}a${app - FIRST_APP}"
        in FIRST_SDK_SANDBOX until FIRST_SDK_SANDBOX + FIRST_APP -> "${user}a${app - FIRST_SDK_SANDBOX}_sdksandbox"
        in FIRST_SHARED until FIRST_SHARED + FIRST_APP -> "${user}a${app - FIRST_SHARED}_shared"
        in FIRST_ISOLATED until FIRST_ZYGOTE_ISOLATED -> "${user}i${app - FIRST_ISOLATED}"
        in FIRST_ZYGOTE_ISOLATED until PER_USER -> "${user}ai${app - FIRST_ZYGOTE_ISOLATED}"
        else -> (if (uid >= PER_USER) user else "") + (SYSTEM_USERS[app] ?: app)
    }
}

/**
 * The number of what [formatAndroidUid] and `ps` write, or null if it is not known. `ps` counts all
 * the isolated ones from 90000, so its `u0_i9001` is 99001 too.
 */
fun parseAndroidUid(user: String): Int? {
    val name = user.trim()
    name.toIntOrNull()?.let { return it.takeIf { uid -> uid >= 0 } }
    SYSTEM_UIDS[name]?.let { return it }
    APP_NAME.matchEntire(name)?.let { match ->
        val (userId, kind, number, end) = match.destructured
        val (first, count) = when {
            end == "_shared" -> FIRST_SHARED to FIRST_APP
            end == "_sdksandbox" -> FIRST_SDK_SANDBOX to FIRST_APP
            kind == "a" -> FIRST_APP to FIRST_APP
            kind == "i" -> FIRST_ISOLATED to PER_USER - FIRST_ISOLATED
            else -> FIRST_ZYGOTE_ISOLATED to PER_USER - FIRST_ZYGOTE_ISOLATED
        }
        if (end.isNotEmpty() && kind != "a") return null
        return number.toIntOrNull()?.takeIf { it < count }?.let { join(userId, first + it) }
    }
    val (userId, rest) = USER_NAME.matchEntire(name)?.destructured ?: return null
    return (SYSTEM_UIDS[rest] ?: rest.toIntOrNull()?.takeIf { it in 0 until PER_USER })?.let { join(userId, it) }
}

private fun join(userId: String, appId: Int): Int? =
    userId.toLongOrNull()?.let { it * PER_USER + appId }?.takeIf { it <= Int.MAX_VALUE }?.toInt()
