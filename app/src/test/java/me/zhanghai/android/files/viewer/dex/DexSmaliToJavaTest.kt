/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.viewer.dex

import android.content.ContextWrapper
import java.io.File
import kotlinx.coroutines.runBlocking
import me.zhanghai.android.files.javatools.JavaToolsImpl
import me.zhanghai.android.files.viewer.classfile.JavaToolsPlugin
import me.zhanghai.android.files.viewer.text.SyntaxLanguage
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** Issue #42: one class of a DEX, or a loose `.smali`, as Java. */
class DexSmaliToJavaTest {
    @get:Rule
    val temporary = TemporaryFolder()

    private class FakeContext(private val cache: File) : ContextWrapper(null) {
        override fun getCacheDir(): File = cache
    }

    @Before
    fun useThePlugin() = JavaToolsPlugin.useForTests(JavaToolsImpl())

    @After
    fun forgetIt() = JavaToolsPlugin.useForTests(null)

    private val init = """
        .method public constructor <init>()V
            .registers 1
            invoke-direct {p0}, Ljava/lang/Object;-><init>()V
            return-void
        .end method
    """.trimIndent()

    private val greeter = """
        .class public Lcom/openmanager/test/Greeter;
        .super Ljava/lang/Object;

        .annotation system Ldalvik/annotation/MemberClasses;
            value = { Lcom/openmanager/test/Greeter${'$'}Inner; }
        .end annotation

        .field public static final NAME:Ljava/lang/String; = "OpenManager"

        $init

        .method public add(II)I
            .registers 4
            add-int v0, p1, p2
            return v0
        .end method
    """.trimIndent()

    private val inner = """
        .class public Lcom/openmanager/test/Greeter${'$'}Inner;
        .super Ljava/lang/Object;

        .annotation system Ldalvik/annotation/EnclosingClass;
            value = Lcom/openmanager/test/Greeter;
        .end annotation

        .annotation system Ldalvik/annotation/InnerClass;
            accessFlags = 0x9
            name = "Inner"
        .end annotation

        $init

        .method public insideInner()I
            .registers 2
            const/16 v0, 0x2a
            return v0
        .end method
    """.trimIndent()

    private val other = """
        .class public Lcom/openmanager/test/GreeterOther;
        .super Ljava/lang/Object;

        $init
    """.trimIndent()

    /** A DEX with [greeter], its inner class and another one whose name starts the same. */
    private fun parentDex(): File {
        val dex = File(temporary.root, "classes.dex")
        val work = temporary.newFolder()
        val classes = DexEngine.assembleClasses(
            mapOf(
                "Lcom/openmanager/test/Greeter;" to greeter,
                "Lcom/openmanager/test/Greeter\$Inner;" to inner,
                "Lcom/openmanager/test/GreeterOther;" to other
            ),
            work
        )
        assertEquals(3, classes.size)
        val all = File(work, "all.dex")
        assertTrue(DexEngine.extractClasses(all, dex) { true })
        return dex
    }

    private fun target(descriptor: String = "Lcom/openmanager/test/Greeter;") =
        DexSmaliEditing.Target(parentDex(), descriptor)

    @Test
    fun looseSmaliBecomesJava() = runBlocking {
        val cache = temporary.newFolder()
        val java = DexSmaliToJava.decompileSmaliToJava(FakeContext(cache), greeter, "Greeter.smali").getOrThrow()
        assertTrue(java, java.contains("package com.openmanager.test;"))
        assertTrue(java, java.contains("class Greeter"))
        assertTrue(java, java.contains("NAME = \"OpenManager\""))
        assertTrue(java, java.contains("add(int"))
        assertTrue(java, Regex("return \\w+ \\+ \\w+;").containsMatchIn(java))
        assertEquals("The work folder is left behind", 0, cache.list().orEmpty().size)
    }

    @Test
    fun smaliThatDoesNotCompileSaysTheLine() = runBlocking {
        val cache = temporary.newFolder()
        val broken = greeter.replace("add-int v0, p1, p2", "add-integer v0, p1, p2")
        val line = broken.lines().indexOfFirst { "add-integer" in it } + 1
        val error = DexSmaliToJava.decompileSmaliToJava(FakeContext(cache), broken, "Greeter.smali").exceptionOrNull()
        assertTrue("$error", error is DexSmaliEditing.CompileException)
        assertEquals(error?.message, line, (error as DexSmaliEditing.CompileException).line)
        assertEquals(0, cache.list().orEmpty().size)
    }

    @Test
    fun theTextOfTheEditorWinsAndTheInnerClassComesFromTheDex() {
        val edited = greeter.replace("add-int v0", "mul-int v0")
        val target = target()
        val java = DexSmaliToJava.convertSmali(temporary.newFolder(), edited, "Greeter.smali", target)
        assertEquals("Lcom/openmanager/test/Greeter;", java.descriptor)
        assertTrue(java.source, Regex("return \\w+ \\* \\w+;").containsMatchIn(java.source))
        assertTrue(java.source, java.source.contains("insideInner()"))
    }

    @Test
    fun theClassStillComesOutWhenItsDexIsGone() {
        val gone = DexSmaliEditing.Target(File(temporary.root, "gone.dex"), "Lcom/openmanager/test/Greeter;")
        val java = DexSmaliToJava.convertSmali(temporary.newFolder(), greeter, "Greeter.smali", gone)
        assertTrue(java.source, java.source.contains("class Greeter"))
    }

    @Test
    fun aClassOfTheDexBecomesJavaWithItsInnerOnesOnly() {
        val folder = temporary.newFolder()
        val target = target()
        val java = DexSmaliToJava.convertClass(folder, target).source
        assertTrue(java, java.contains("add(int"))
        assertTrue(java, java.contains("insideInner()"))
        val types = me.zhanghai.android.files.filelist.ApktoolEngine.loadDexSafely(File(folder, "class.dex"))
            .classes.map { it.type }.toSet()
        assertEquals(setOf("Lcom/openmanager/test/Greeter;", "Lcom/openmanager/test/Greeter\$Inner;"), types)
    }

    @Test
    fun anInnerClassIsConvertedByItself() {
        val java = DexSmaliToJava.convertClass(temporary.newFolder(), target("Lcom/openmanager/test/Greeter\$Inner;"))
        assertTrue(java.source, java.source.contains("insideInner()"))
        assertFalse(java.source, java.source.contains("add(int"))
    }

    @Test
    fun aClassThatIsNotInTheDexIsAnError() {
        val result = runCatching { DexSmaliToJava.convertClass(temporary.newFolder(), target("Lcom/openmanager/No;")) }
        assertTrue(result.exceptionOrNull()?.message.orEmpty().contains("com/openmanager/No"))
    }

    @Test
    fun assemblingReturnsNoProblemForGoodSmali() {
        val folder = temporary.newFolder()
        assertNull(DexEngine.assembleToDex(other, File(folder, "a.smali"), File(folder, "a.dex")))
    }

    @Test
    fun onlySmaliIsOffered() {
        assertTrue(DexSmaliToJava.canConvert(null, SyntaxLanguage.SMALI))
        assertFalse(DexSmaliToJava.canConvert(null, SyntaxLanguage.JAVA))
    }
}
