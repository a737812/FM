/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.viewer.dex

import com.android.tools.smali.dexlib2.Opcode
import com.android.tools.smali.dexlib2.iface.ClassDef
import com.android.tools.smali.dexlib2.iface.instruction.ReferenceInstruction
import com.android.tools.smali.dexlib2.iface.reference.StringReference
import com.android.tools.smali.smali.Smali
import com.android.tools.smali.smali.SmaliOptions
import me.zhanghai.android.files.filelist.ApktoolEngine
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files

class DexTranslationEngineTest {

    private lateinit var dir: File

    @Before
    fun setUp() {
        dir = Files.createTempDirectory("dex_translation_test").toFile()
    }

    @After
    fun tearDown() {
        dir.deleteRecursively()
    }

    private fun assemble(name: String, apiLevel: Int, vararg classes: String): File {
        val files = classes.mapIndexed { i, smali ->
            File(dir, "$name.$i.smali").apply { writeText(smali.trimIndent()) }.absolutePath
        }
        val dex = File(dir, name)
        val options = SmaliOptions().apply {
            this.apiLevel = apiLevel
            outputDexFile = dex.absolutePath
        }
        assertTrue("Smali.assemble should succeed", Smali.assemble(options, files))
        return dex
    }

    /** "Settings" is a text of the code, a method, a field, its initial value and in an annotation. */
    private fun sampleDex(name: String = "classes.dex", apiLevel: Int = 28) = assemble(
        name, apiLevel,
        """
        .class public Lcom/example/Main;
        .super Ljava/lang/Object;
        .source "Settings"

        .annotation runtime Lcom/example/Tag;
            value = "Settings"
        .end annotation

        .field public static final Settings:Ljava/lang/String; = "Settings"

        .method public static Settings(I)Ljava/lang/String;
            .registers 3
            .param p0, "Settings"
            const-string v0, "Settings"
            const-string/jumbo v1, "Settings"
            if-nez p0, :other
            const-string v0, "Hello, %s!"
            :other
            :try_start
            invoke-static {v0}, Lcom/example/Other;->show(Ljava/lang/String;)V
            :try_end
            .catch Ljava/lang/Exception; {:try_start .. :try_end} :failed
            return-object v0
            :failed
            move-exception v1
            const-string v0, "user_name"
            return-object v0
        .end method
        """,
        """
        .class public Lcom/example/Other;
        .super Ljava/lang/Object;

        .method public static show(Ljava/lang/String;)V
            .registers 2
            const-string v0, "Settings"
            const-string v0, "\u041f\u0440\u0438\u0432\u0435\u0442"
            const-string v0, ""
            return-void
        .end method
        """
    )

    private fun classes(dex: File): Map<String, ClassDef> = ApktoolEngine.loadDexSafely(dex).classes.associateBy { it.type }

    private fun smali(dex: File): Map<String, String> = classes(dex).mapValues { DexEngine.disassembleClassDef(it.value) }

    private fun codeStrings(cls: ClassDef): List<Pair<Opcode, String>> = cls.methods
        .flatMap { it.implementation?.instructions?.toList().orEmpty() }
        .filter { it.opcode == Opcode.CONST_STRING || it.opcode == Opcode.CONST_STRING_JUMBO }
        .map { it.opcode to ((it as ReferenceInstruction).reference as StringReference).string }

    private fun version(dex: File) = String(dex.readBytes(), 4, 3, Charsets.US_ASCII)

    @Test
    fun `scan lists only what the code loads with where and how many times`() {
        val scan = DexTranslationEngine.scan(listOf(sampleDex() to "classes.dex"))
        val byText = scan.entries.associateBy { it.original }
        assertEquals(setOf("Settings", "Hello, %s!", "user_name", "Привет"), byText.keys)
        assertEquals(scan.entries.size, byText.size)

        val settings = byText.getValue("Settings")
        assertEquals(3, settings.usageCount)
        assertEquals("com.example.Main", settings.sampleClass)
        assertEquals("Settings", settings.sampleMethod)
        assertEquals("classes.dex", settings.sampleDexName)
        assertEquals(1, byText.getValue("Привет").usageCount)

        assertTrue(settings.isTranslatable)
        assertTrue(byText.getValue("Hello, %s!").isTranslatable)
        assertTrue(byText.getValue("Привет").isTranslatable)
        assertFalse(byText.getValue("user_name").isTranslatable)
    }

    @Test
    fun `the same text in two DEX files is one entry`() {
        val second = assemble(
            "classes2.dex", 28,
            """
            .class public Lcom/example/Second;
            .super Ljava/lang/Object;
            .method public static a()V
                .registers 1
                const-string v0, "Settings"
                const-string v0, "Only here"
                return-void
            .end method
            """
        )
        val scan = DexTranslationEngine.scan(listOf(sampleDex() to "classes.dex", second to "classes2.dex"))
        assertEquals(4, scan.entries.single { it.original == "Settings" }.usageCount)
        assertEquals("classes2.dex", scan.entries.single { it.original == "Only here" }.sampleDexName)
        assertFalse("Only here" in scan.dexes[0].strings)
        assertEquals(setOf("Settings", "Only here"), scan.dexes[1].strings)
    }

    @Test
    fun `translate changes the code and nothing else that has the same text`() {
        val dex = sampleDex()
        val before = dex.readBytes()
        val output = File(dir, "out.dex")
        val result = DexTranslationEngine.translate(dex, mapOf("Settings" to "Ajustes ⚙", "Hello, %s!" to "¡Hola, %s!"), output)
        assertEquals(DexTranslationEngine.ReplaceResult(instructions = 4, classes = 2), result)
        assertTrue("The original is not touched", before.contentEquals(dex.readBytes()))

        val written = classes(output)
        val main = written.getValue("Lcom/example/Main;")
        assertEquals(
            listOf(
                Opcode.CONST_STRING to "Ajustes ⚙",
                Opcode.CONST_STRING_JUMBO to "Ajustes ⚙",
                Opcode.CONST_STRING to "¡Hola, %s!",
                Opcode.CONST_STRING to "user_name"
            ),
            codeStrings(main)
        )
        assertEquals(listOf("Ajustes ⚙", "Привет", ""), codeStrings(written.getValue("Lcom/example/Other;")).map { it.second })

        // Everything but those operands reads the same: names, value, annotation, jumps and catch.
        val expected = smali(dex).mapValues { (_, text) ->
            text.lines().joinToString("\n") { line ->
                if ("const-string" !in line) line else line
                    .replace("\"Settings\"", "\"Ajustes \\u2699\"")
                    .replace("\"Hello, %s!\"", "\"\\u00a1Hola, %s!\"")
            }
        }
        assertEquals(expected, smali(output).mapValues { it.value.lines().joinToString("\n") })
        val text = smali(output).getValue("Lcom/example/Main;")
        assertTrue(text.contains(".method public static Settings(I)Ljava/lang/String;"))
        assertTrue(text.contains(".field public static final Settings:Ljava/lang/String; = \"Settings\""))
        assertTrue(text.contains("value = \"Settings\""))
        assertTrue(text.contains(".source \"Settings\""))
    }

    @Test
    fun `two texts can be exchanged and the DEX format is kept`() {
        for ((api, version) in listOf(23 to "035", 28 to "039", 30 to "040")) {
            val dex = sampleDex("v$api.dex", api)
            val output = File(dir, "v$api.out.dex")
            DexTranslationEngine.translate(dex, mapOf("Settings" to "Привет", "Привет" to "Settings"), output)
            assertEquals(version, version(output))
            val strings = codeStrings(classes(output).getValue("Lcom/example/Other;")).map { it.second }
            assertEquals(listOf("Привет", "Settings", ""), strings)
        }
    }

    @Test
    fun `without anything to translate the DEX is copied as it is`() {
        val dex = sampleDex()
        val output = File(dir, "out.dex")
        val result = DexTranslationEngine.translate(dex, mapOf("Not there" to "No está", "Settings" to "Settings"), output)
        assertEquals(DexTranslationEngine.ReplaceResult(0, 0), result)
        assertTrue(dex.readBytes().contentEquals(output.readBytes()))
        assertTrue(runCatching { DexTranslationEngine.translate(dex, mapOf("Settings" to "Ajustes"), dex) }.isFailure)
    }

    @Test
    fun `a translation past the 65536th string becomes jumbo`() {
        // Loaded with jumbo, except "aaa", which is the first of the pool until it is translated.
        val methods = (0 until 70).joinToString("\n") { m ->
            ".method public static m$m()V\n.registers 1\n" +
                (0 until 1000).joinToString("\n") { "const-string/jumbo v0, \"s%05d\"".format(m * 1000 + it) } +
                "\nreturn-void\n.end method"
        }
        val dex = assemble(
            "classes.dex", 28,
            ".class public Lb/Big;\n.super Ljava/lang/Object;\n$methods",
            ".class public La/Small;\n.super Ljava/lang/Object;\n.method public static a()V\n.registers 1\n" +
                "const-string v0, \"aaa\"\nreturn-void\n.end method"
        )
        assertEquals(listOf(Opcode.CONST_STRING to "aaa"), codeStrings(classes(dex).getValue("La/Small;")))
        val output = File(dir, "out.dex")
        assertEquals(1, DexTranslationEngine.translate(dex, mapOf("aaa" to "zzz"), output).instructions)
        assertEquals(listOf(Opcode.CONST_STRING_JUMBO to "zzz"), codeStrings(classes(output).getValue("La/Small;")))
        assertEquals(70_000, codeStrings(classes(output).getValue("Lb/Big;")).size)
    }

    @Test
    fun `format marks must stay the same and in the same order`() {
        assertFalse(DexTranslationEngine.changesFormat("Hello, %s!", "¡Hola, %s!"))
        assertFalse(DexTranslationEngine.changesFormat("%1\$s of %2\$d", "%2\$d de %1\$s"))
        assertFalse(DexTranslationEngine.changesFormat("Done", ""))
        assertFalse(DexTranslationEngine.changesFormat("50%% off", "50%% menos"))
        assertTrue(DexTranslationEngine.changesFormat("Hello, %s!", "¡Hola!"))
        assertTrue(DexTranslationEngine.changesFormat("Hello, %s!", "¡Hola, % s!"))
        assertTrue(DexTranslationEngine.changesFormat("%s of %d", "%d de %s"))
        assertTrue(DexTranslationEngine.changesFormat("50%% off", "50% menos"))
        assertTrue(DexTranslationEngine.changesFormat("{0} files", "{1} archivos"))
    }

    @Test
    fun `the spaces around a text are kept`() {
        assertEquals("Hola, ", DexTranslationEngine.keepEdges("Hello, ", "Hola,"))
        assertEquals("\n archivos", DexTranslationEngine.keepEdges("\n files", " archivos "))
        assertEquals("Listo", DexTranslationEngine.keepEdges("Done", "Listo "))
        assertEquals("", DexTranslationEngine.keepEdges("Done ", ""))
    }

    @Test
    fun `an entry knows whether it is translated and saved`() {
        val entry = DexTranslationEngine.scan(listOf(sampleDex() to "classes.dex")).entries.first { it.original == "Settings" }
        assertFalse(entry.isTranslated || entry.isEdited)
        entry.translation = "Ajustes"
        assertTrue(entry.isTranslated && entry.isEdited)
        entry.savedTranslation = "Ajustes"
        assertTrue(entry.isTranslated && !entry.isEdited)
        entry.translation = ""
        assertTrue(!entry.isTranslated && entry.isEdited)
    }
}
