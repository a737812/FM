/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.viewer.dex

import android.app.Activity
import android.content.Context
import androidx.fragment.app.FragmentActivity
import com.android.tools.smali.dexlib2.DexFileFactory
import java.io.File
import java.io.IOException
import java8.nio.file.Path
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import me.zhanghai.android.files.BuildConfig
import me.zhanghai.android.files.R
import me.zhanghai.android.files.app.CrashHandler
import me.zhanghai.android.files.ui.runWithProgressDialog
import me.zhanghai.android.files.ui.showSafeDialog
import me.zhanghai.android.files.viewer.classfile.ClassFileEditing
import me.zhanghai.android.files.viewer.classfile.JavaToolsPlugin
import me.zhanghai.android.files.viewer.classfile.onBigStack
import me.zhanghai.android.files.viewer.text.SyntaxLanguage

/**
 * "Convert to Java" for one class, as in MT Manager (issue #42): from the smali in the editor or
 * from a class of an open DEX. Only that class, with its inner ones, goes through dex2jar and CFR
 * ([JavaToolsPlugin]) in a small DEX of its own: the rest of a big DEX is not translated.
 */
object DexSmaliToJava {
    private const val DIR = "smali_java"
    private const val MAX_AGE_MS = 3L * 24 * 60 * 60 * 1000
    private const val MAX_NAME_LENGTH = 100

    internal class JavaClass(val descriptor: String, val source: String)

    fun canConvert(path: Path?, language: SyntaxLanguage): Boolean =
        language == SyntaxLanguage.SMALI || path?.fileName?.toString()?.endsWith(".smali", ignoreCase = true) == true

    /**
     * The Java of the class written in [smaliText]. With the [target] it was opened from, its inner
     * classes are taken from that DEX. It fails with [DexSmaliEditing.CompileException] when the
     * smali does not compile. The [JavaToolsPlugin] has to be there already.
     */
    suspend fun decompileSmaliToJava(
        context: Context,
        smaliText: String,
        fileName: String,
        target: DexSmaliEditing.Target? = null
    ): Result<String> = inWorkFolder(context) { convertSmali(it, smaliText, fileName, target).source }

    /** Converts [smaliText], the text of [path] as it is in the editor, and opens the Java. */
    fun showConvertToJava(activity: Activity, path: Path?, smaliText: String) {
        val fileName = path?.fileName?.toString() ?: "Class.smali"
        convertAndOpen(activity, fileName) { folder ->
            convertSmali(folder, smaliText, fileName, path?.let { DexSmaliEditing.targetFor(it) })
        }
    }

    /** Converts a class of a DEX, as it is there or as edited in [smaliText], and opens the Java. */
    fun showConvertToJava(activity: Activity, target: DexSmaliEditing.Target, smaliText: String? = null) {
        val name = DexSmaliEditing.simpleName(target.classDescriptor)
        convertAndOpen(activity, name) { folder ->
            if (smaliText == null) convertClass(folder, target) else convertSmali(folder, smaliText, name, target)
        }
    }

    private fun convertAndOpen(activity: Activity, name: String, convert: (File) -> JavaClass) {
        val host = activity as? FragmentActivity ?: return
        JavaToolsPlugin.require(host) {
            host.runWithProgressDialog(
                title = host.getString(R.string.om_dex_converting_to_java), initialMessage = name, cancelButton = true
            ) {
                inWorkFolder(host) { writeForEditor(host, convert(it)) }
                    .onSuccess { host.startActivity(ClassFileEditing.editorIntent(host, it)) }
                    .onFailure { showError(host, it) }
            }
        }
    }

    /** Runs [work] off the main thread with a folder that is gone afterwards. */
    private suspend fun <T> inWorkFolder(context: Context, work: (File) -> T): Result<T> =
        runInterruptible(Dispatchers.IO) {
            val folder = File(context.cacheDir, "smali_java_work_${System.nanoTime()}").apply { mkdirs() }
            try {
                runCatching { work(folder) }
            } finally {
                folder.deleteRecursively()
            }
        }

    internal fun convertSmali(
        folder: File,
        smali: String,
        fileName: String,
        target: DexSmaliEditing.Target?
    ): JavaClass {
        val compiled = File(folder, "class.dex")
        DexEngine.assembleToDex(smali, File(folder, "class.smali"), compiled)?.let {
            throw DexSmaliEditing.CompileException(it, DexEngine.firstErrorLine(it))
        }
        val descriptor = DexFileFactory.loadDexFile(compiled, DexEngine.defaultOpcodes).classes.firstOrNull()?.type
            ?: throw DexSmaliEditing.CompileException("$fileName: no class", 0)
        // Without them (the DEX may be gone by now) the class itself still comes out.
        val inner = File(folder, "inner.dex")
        val hasInner = target != null && runCatching {
            DexEngine.extractClasses(target.dex, inner) { isInnerOf(it, descriptor) }
        }.getOrDefault(false)
        return decompile(descriptor, if (hasInner) listOf(compiled, inner) else listOf(compiled))
    }

    /** The class as it is in the DEX: its smali is not needed. */
    internal fun convertClass(folder: File, target: DexSmaliEditing.Target): JavaClass {
        val descriptor = target.classDescriptor
        val dex = File(folder, "class.dex")
        if (!DexEngine.extractClasses(target.dex, dex) { it == descriptor || isInnerOf(it, descriptor) }) {
            throw IOException("$descriptor is not in ${target.dex.name}")
        }
        return decompile(descriptor, listOf(dex))
    }

    /** `Lcom/foo/Bar$1;` is inside `Lcom/foo/Bar;`. */
    private fun isInnerOf(descriptor: String, outer: String): Boolean =
        descriptor.startsWith(outer.removeSuffix(";") + "$")

    private fun decompile(descriptor: String, dexFiles: List<File>): JavaClass {
        val tools = JavaToolsPlugin.tools()
        val name = descriptor.removePrefix("L").removeSuffix(";")
        val source = onBigStack {
            val classes = tools.openDex(dexFiles)
            val classFile = classes.translate(name) ?: throw IOException("dex2jar cannot translate $descriptor")
            tools.decompile(name) { if (it == name) classFile else classes.translate(it) }
        }
        return JavaClass(descriptor, source)
    }

    /**
     * The Java in a file for the editor. The folder depends on the text: an editor that already has
     * this class open would show again what it read before the smali changed.
     */
    private fun writeForEditor(context: Context, java: JavaClass): File {
        val root = File(context.cacheDir, DIR)
        val now = System.currentTimeMillis()
        root.listFiles()?.forEach { if (now - it.lastModified() > MAX_AGE_MS) it.deleteRecursively() }
        val key = 31 * java.descriptor.hashCode() + java.source.hashCode()
        val folder = File(root, Integer.toHexString(key)).apply { mkdirs() }
        val name = DexSmaliEditing.simpleName(java.descriptor).take(MAX_NAME_LENGTH)
        val file = File(folder, "$name.java").apply { writeText(java.source) }
        folder.setLastModified(now)
        if (BuildConfig.DEBUG) {
            android.util.Log.i("OMDex", "Converted ${java.descriptor} to Java, chars=${java.source.length}")
        }
        return file
    }

    private fun showError(activity: FragmentActivity, error: Throwable) {
        val reason = error.message ?: error.javaClass.simpleName
        val isSmaliWrong = error is DexSmaliEditing.CompileException
        if (!isSmaliWrong) CrashHandler.logHandledException(error, "SmaliToJava")
        activity.showSafeDialog {
            setTitle(R.string.om_dex_convert_to_java_failed)
            setMessage(if (isSmaliWrong) "${activity.getString(R.string.dex_compile_failed)}\n\n$reason" else reason)
            setPositiveButton(android.R.string.ok, null)
        }
    }
}
