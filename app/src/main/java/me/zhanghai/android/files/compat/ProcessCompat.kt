package me.zhanghai.android.files.compat

import android.os.Build
import android.os.SystemClock
import java.util.concurrent.TimeUnit

/** [Process.waitFor] with a time, which came with Android 8: before it, the call is a NoSuchMethodError. */
fun Process.waitForCompat(timeout: Long, unit: TimeUnit): Boolean {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
        return waitFor(timeout, unit)
    }
    val until = SystemClock.elapsedRealtime() + unit.toMillis(timeout)
    var pause = 5L
    while (true) {
        try {
            exitValue()
            return true
        } catch (_: IllegalThreadStateException) {
            // It goes on.
        }
        val left = until - SystemClock.elapsedRealtime()
        if (left <= 0) {
            return false
        }
        Thread.sleep(minOf(pause, left))
        pause = minOf(pause * 2, 100L)
    }
}

/** [Process.destroyForcibly], also of Android 8; before it, only destroy() can be asked. */
fun Process.destroyForciblyCompat() {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
        destroyForcibly()
    } else {
        destroy()
    }
}
