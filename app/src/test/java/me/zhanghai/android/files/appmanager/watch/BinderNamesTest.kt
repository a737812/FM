/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.appmanager.watch

import com.android.tools.smali.dexlib2.AccessFlags
import com.android.tools.smali.dexlib2.Opcodes
import com.android.tools.smali.dexlib2.immutable.ImmutableClassDef
import com.android.tools.smali.dexlib2.immutable.ImmutableField
import com.android.tools.smali.dexlib2.immutable.value.ImmutableEncodedValue
import com.android.tools.smali.dexlib2.immutable.value.ImmutableIntEncodedValue
import com.android.tools.smali.dexlib2.immutable.value.ImmutableStringEncodedValue
import com.android.tools.smali.dexlib2.writer.io.MemoryDataStore
import com.android.tools.smali.dexlib2.writer.pool.DexPool
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class BinderNamesTest {
    private fun dexOf(type: String, vararg fields: Pair<String, ImmutableEncodedValue?>): ImmutableClassDef =
        ImmutableClassDef(
            type, AccessFlags.PUBLIC.value, "Ljava/lang/Object;", null, null, null,
            fields.map { (name, value) ->
                val valueType = if (value is ImmutableStringEncodedValue) "Ljava/lang/String;" else "I"
                ImmutableField(type, name, valueType, AccessFlags.STATIC.value or AccessFlags.FINAL.value, value, null, null)
            },
            null
        )

    private fun int(value: Int) = ImmutableIntEncodedValue(value)

    private val dex: ByteArray by lazy {
        val pool = DexPool(Opcodes.getDefault())
        pool.internClass(
            dexOf(
                "Landroid/app/IActivityManager\$Stub;",
                "DESCRIPTOR" to ImmutableStringEncodedValue("android.app.IActivityManager"),
                "TRANSACTION_startActivity" to int(1), "TRANSACTION_getTasks" to int(200),
                "TRANSACTION_shellCommand" to int(0x5F434D44), "OTHER" to int(7)
            )
        )
        pool.internClass(
            dexOf(
                "Landroid/content/IContentProvider;",
                "QUERY_TRANSACTION" to int(1), "GET_TYPE_TRANSACTION" to int(2),
                "descriptor" to ImmutableStringEncodedValue("android.content.IContentProvider")
            )
        )
        pool.internClass(dexOf("Landroid/app/Activity;", "QUERY_TRANSACTION" to int(1)))
        MemoryDataStore().also { pool.writeTo(it) }.data
    }

    private fun jar(method: Int): ByteBuffer {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zip ->
            for ((name, bytes) in listOf("META-INF/MANIFEST.MF" to ByteArray(10), "classes2.dex" to dex)) {
                zip.putNextEntry(ZipEntry(name).also {
                    it.method = method
                    it.size = bytes.size.toLong()
                    it.crc = CRC32().apply { update(bytes) }.value
                    if (method == ZipEntry.STORED) it.compressedSize = it.size
                })
                zip.write(bytes)
                zip.closeEntry()
            }
        }
        return ByteBuffer.wrap(out.toByteArray())
    }

    private val expected = mapOf(
        "android.app.IActivityManager" to mapOf(1 to "startActivity", 200 to "getTasks", 0x5F434D44 to "shellCommand"),
        "android.content.IContentProvider" to mapOf(1 to "query", 2 to "getType")
    )

    @Test
    fun `names are read from a jar, compressed or not`() {
        for (method in listOf(ZipEntry.STORED, ZipEntry.DEFLATED)) {
            val found = HashMap<String, Map<Int, String>>()
            BinderNames.readJar(jar(method), found)
            assertEquals(expected, found)
        }
    }
}
