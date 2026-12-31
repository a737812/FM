/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.viewer.dex

import com.android.tools.smali.dexlib2.Opcodes
import com.android.tools.smali.smali.Smali
import com.android.tools.smali.smali.SmaliOptions
import org.junit.AfterClass
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.BeforeClass
import org.junit.Test
import java.io.File
import java.nio.file.Files

/** Issue #37: deep search finds the constants and instructions of the method bodies. */
class DexCodeSearchTest {

    companion object {
        private const val DU = "Llibs/du;"

        /**
         * Methods of [DU] by name, all `static (I)V` with 4 registers (`v0`-`v2` and `p0`). Their
         * names have no opcode or number, so that a hit can only come from the code.
         */
        private val BODIES = linkedMapOf(
            "tiny" to "const/4 v0, 0x5",
            "narrow" to "const/16 v0, 0x3a98",
            "timeout" to "const-wide/16 v1, 0x3a98",
            "plain" to "const v0, 0x3a98",
            "high" to "const/high16 v0, 0x7f010000",
            "longer" to "const-wide/32 v1, 0x3a98",
            "longest" to "const-wide v1, 0x3a98L",
            "longHigh" to "const-wide/high16 v1, 0x4000000000000000L",
            "plusTiny" to "add-int/lit8 v0, v1, 0x5",
            "plusShort" to "add-int/lit16 v0, p0, 0x3a98",
            "negative" to "const/16 v0, -0x10",
            "caller" to "invoke-virtual {v0, v1}, Ljava/lang/String;->charAt(I)C",
            "reader" to "sget-object v0, Landroid/os/Build;->MODEL:Ljava/lang/String;",
            "maker" to "new-instance v2, Ljava/util/ArrayList;",
            "text" to "const-string v0, \"wait, now\"",
            "branch" to """
                if-eqz v0, :end
                nop
                :end
            """,
            "sparse" to """
                sparse-switch p0, :data
                return-void
                :one
                return-void
                :data
                .sparse-switch
                    0x7 -> :one
                    0x3a98 -> :one
                .end sparse-switch
            """,
            "packed" to """
                packed-switch p0, :data
                return-void
                :one
                nop
                :two
                return-void
                :data
                .packed-switch 0x3a97
                    :one
                    :two
                .end packed-switch
            """,
            "filled" to """
                fill-array-data v0, :data
                return-void
                :data
                .array-data 4
                    0x1
                    0x3a98
                .end array-data
            """
        )

        private val HOLDERS = setOf(
            "narrow", "timeout", "plain", "longer", "longest", "plusShort", "sparse", "packed", "filled"
        )

        private lateinit var dir: File
        private lateinit var dex: File

        private fun assemble(name: String, smali: List<String>): File {
            val sources = smali.mapIndexed { i, text ->
                File(dir, "$name$i.smali").apply { writeText(text) }.absolutePath
            }
            val output = File(dir, name)
            val options = SmaliOptions().apply {
                apiLevel = 28
                outputDexFile = output.absolutePath
            }
            assertTrue("Smali.assemble should succeed", Smali.assemble(options, sources))
            return output
        }

        private fun classSmali(descriptor: String, methods: Map<String, String>): String = buildString {
            append(".class public $descriptor\n.super Ljava/lang/Object;\n")
            for ((name, body) in methods) {
                append("\n.method public static $name(I)V\n.registers 4\n")
                append(body.trim()).append('\n')
                // A payload must be the last thing of its method.
                if (":data" !in body) append("return-void\n")
                append(".end method\n")
            }
        }

        @BeforeClass
        @JvmStatic
        fun setUp() {
            dir = Files.createTempDirectory("dex_code_search_test").toFile()
            dex = assemble(
                "classes.dex",
                listOf(
                    classSmali(DU, BODIES),
                    classSmali("Lorg/other/Far;", mapOf("away" to "const-wide/16 v1, 0x3a98"))
                )
            )
        }

        @AfterClass
        @JvmStatic
        fun tearDown() {
            dir.deleteRecursively()
        }
    }

    private fun search(query: String, packageName: String? = "libs"): List<DexSearchHit> =
        DexEngine.searchCodeAndMembers(dex, query, sourceDexName = "classes.dex", packageName = packageName)

    private fun methods(query: String): Set<String?> = search(query).mapTo(HashSet()) { it.memberName }

    @Test
    fun `a constant is found in hexadecimal and decimal in every kind of instruction and payload`() {
        for (query in listOf("3a98", "0x3a98", "0X3A98", "15000", " 0x3a98 ", "0x3a98L")) {
            val hits = search(query)
            assertEquals(query, HOLDERS, hits.mapTo(HashSet()) { it.memberName })
            assertEquals("$query: one hit for each method", HOLDERS.size, hits.size)
            assertTrue(hits.all { it.classDescriptor == DU && it.simpleName == "du" && it.packageName == "libs" })
        }
        assertEquals(setOf("tiny", "plusTiny"), methods("0x5"))
        assertEquals(setOf("high"), methods("0x7f010000"))
        assertEquals(setOf("longHigh"), methods("0x4000000000000000"))
        // The value, not its text: 0x3a98 has these digits too.
        assertTrue(search("0x3a9").isEmpty())
        assertTrue(search("0x15000").isEmpty())
    }

    @Test
    fun `negative constants`() {
        for (query in listOf("-0x10", "-16", "0xfffffff0")) {
            assertEquals(query, setOf("negative"), methods(query))
        }
        assertFalse("negative" in methods("0x10"))
    }

    @Test
    fun `the preview is the line of Smali that the editor opens`() {
        val lines = DexEngine.disassembleClass(dex, DU).lines()
        val hits = search("0x3a98").associateBy { it.memberName }
        for ((method, hit) in hits) {
            val line = lines[hit.smaliLine - 1].trim()
            assertEquals(method, line, hit.snippet.substringBefore("    # 0x3a98"))
            val header = lines.take(hit.smaliLine).last { it.startsWith(".method ") }
            assertTrue(header, header.contains(" $method("))
        }
        assertEquals("const-wide/16 v1, 0x3a98", hits.getValue("timeout").snippet)
        assertEquals("const/16 v0, 0x3a98", hits.getValue("narrow").snippet)
        assertEquals("add-int/lit16 v0, p0, 0x3a98", hits.getValue("plusShort").snippet)
        assertTrue(hits.getValue("sparse").snippet.startsWith("0x3a98 -> :sswitch_"))
        // Only the first key of a packed switch is written: the others are told in a comment.
        assertTrue(hits.getValue("packed").snippet.matches(Regex(""":pswitch_\w+ {4}# 0x3a98""")))
        assertTrue(search("0x3a97").single().snippet.startsWith(".packed-switch 0x3a97"))
        assertTrue(hits.getValue("filled").snippet.startsWith("0x3a98"))
    }

    @Test
    fun `an instruction is found by its Smali`() {
        for (query in listOf(
            "const-wide/16 v1, 0x3a98",
            "const-wide/16   v1,0x3a98",
            "CONST-WIDE/16 V1, 0X3A98",
            "const-wide/16 v1, 15000"
        )) {
            val hit = search(query).single()
            assertEquals(query, "timeout", hit.memberName)
            assertEquals(query, "const-wide/16 v1, 0x3a98", hit.snippet)
        }
        assertTrue(search("const-wide/16 v2, 0x3a98").isEmpty())
        assertTrue(search("const-wide/16 v1, 0x3a99").isEmpty())
        assertEquals(setOf("timeout"), methods("const-wide/16 v1"))
        assertEquals(setOf("plusTiny"), methods("add-int/lit8 v0, v1, 0x5"))
        assertEquals(setOf("plusShort"), methods("add-int/lit16 v0, p0, 0x3a98"))
        // The register is called p0 in Smali.
        assertTrue(search("add-int/lit16 v0, v3, 0x3a98").isEmpty())
        // Copied from the editor, whatever number baksmali gives the label.
        val branch = search("if-eqz").single().snippet
        assertTrue(branch, branch.startsWith("if-eqz v0, :cond_"))
        assertEquals(setOf("branch"), methods(branch))
        assertEquals(setOf("branch"), methods("if-eqz v0"))
        assertTrue(search("if-eqz v1").isEmpty())
    }

    @Test
    fun `an instruction is found by what it refers to`() {
        assertEquals(setOf("caller"), methods("invoke-virtual {v0, v1}, Ljava/lang/String;->charAt(I)C"))
        assertEquals(setOf("caller"), methods("invoke-virtual {v0, v1}, Ljava/lang/Str"))
        assertTrue(search("invoke-virtual {v0, v2}, Ljava/lang/String;->charAt(I)C").isEmpty())
        assertTrue(search("invoke-virtual {v0, v1}, Ljava/lang/String;->length()I").isEmpty())
        assertEquals(setOf("reader"), methods("sget-object v0, Landroid/os/Build;->MODEL:Ljava/lang/String;"))
        assertEquals(setOf("maker"), methods("new-instance v2, Ljava/util/ArrayList;"))
        assertEquals(setOf("text"), methods("const-string v0, \"wait, now\""))
        assertTrue(search("const-string v0, \"wait, then\"").isEmpty())
    }

    @Test
    fun `an opcode finds every method with it`() {
        assertEquals(setOf("narrow", "negative"), methods("const/16"))
        assertEquals(setOf("plusTiny"), methods("add-int/lit8"))
        assertEquals(setOf("caller"), methods("invoke-virtual"))
        assertEquals(setOf("branch"), methods("if-eqz"))
        assertEquals(setOf("reader"), methods("sget-object"))
        assertEquals(setOf("timeout", "longer", "longest", "longHigh"), methods("const-wide"))
        assertEquals(
            setOf(
                "tiny", "narrow", "timeout", "plain", "high", "longer", "longest", "longHigh", "negative", "text"
            ),
            methods("const")
        )
        assertEquals(BODIES.keys, methods("return-void"))
        assertTrue(search("const-method-handle").isEmpty())
    }

    @Test
    fun `the code search keeps to the package and the limit and stops once cancelled`() {
        assertEquals(setOf(DU, "Lorg/other/Far;"), search("0x3a98", null).mapTo(HashSet()) { it.classDescriptor })
        assertEquals(listOf("away"), search("0x3a98", "org").map { it.memberName })
        assertEquals(3, DexEngine.searchCodeAndMembers(dex, "0x3a98", limit = 3).size)
        assertTrue(DexEngine.searchCodeAndMembers(dex, "0x3a98") { true }.isEmpty())
    }

    @Test
    fun `names come first in all the DEX files and are not repeated for an opcode`() {
        val named = assemble(
            "named.dex",
            listOf(
                classSmali(
                    "La/Constants;",
                    mapOf("constant" to "const/4 v0, 0x1", "other" to "const/4 v0, 0x1", "id15000" to "const/16 v0, 0x3a98")
                )
            )
        )
        val files = listOf(dex to "classes.dex", named to "classes2.dex")
        val hits = DexEngine.deepSearch(files, "const", limit = 400)
        val firstCode = hits.indexOfFirst { it.smaliLine > 0 }
        assertTrue(firstCode > 0)
        assertTrue("Names of the second DEX before the code of the first", hits.take(firstCode).any { it.memberName == "constant" })
        assertTrue(hits.drop(firstCode).all { it.smaliLine > 0 })
        assertEquals(1, hits.count { it.memberName == "constant" })
        assertEquals(1, hits.count { it.memberName == "other" })

        // A number in a name says nothing of the code: both are given.
        val numbers = DexEngine.searchCodeAndMembers(named, "15000").filter { it.memberName == "id15000" }
        assertEquals(listOf("id15000(...)", "const/16 v0, 0x3a98"), numbers.map { it.snippet })
        // The names cannot leave the code without room.
        assertEquals(1, DexEngine.searchCodeAndMembers(named, "15000", limit = 2).count { it.smaliLine > 0 })
    }

    @Test
    fun `only numbers and instructions are looked for in the code`() {
        for (query in listOf("", "com.example", "com/example/Foo", "getName", "get", "ad", "add", "move to", "1.5", "v1", "héllo")) {
            val parsed = DexCodeQuery.parse(query)
            // "add" is how add-int starts, not 0xadd.
            if (query == "add") assertTrue(parsed is DexCodeQuery.OpcodeWord) else assertNull(query, parsed)
        }
        assertEquals(setOf(0x3a98L), DexCodeQuery.numberValues("3a98", digitsAlsoHex = true))
        assertEquals(setOf(15000L, 0x15000L), DexCodeQuery.numberValues("15000", digitsAlsoHex = true))
        assertEquals(setOf(15000L), DexCodeQuery.numberValues("15000", digitsAlsoHex = false))
        assertEquals(setOf(0xcafeL), DexCodeQuery.numberValues("cafe", digitsAlsoHex = true))
        assertEquals(setOf(0xffffffffL, -1L), DexCodeQuery.numberValues("0xffffffff", digitsAlsoHex = true))
        assertEquals(setOf(-1L), DexCodeQuery.numberValues("0xffffffffffffffff", digitsAlsoHex = true))
        assertEquals(setOf(Long.MIN_VALUE), DexCodeQuery.numberValues("-0x8000000000000000", digitsAlsoHex = true))
        assertNull(DexCodeQuery.numberValues("0x11112222333344445", digitsAlsoHex = true))
    }

    @Test
    fun `the opcode names are those of Smali`() {
        val opcodes = Opcodes.forApi(28)
        for (name in listOf(
            "nop", "move/from16", "move-wide/16", "move-result-object", "const/4", "const/high16", "const-wide",
            "const-wide/high16", "const-string/jumbo", "goto/32", "cmpl-float", "if-gez", "aput-boolean",
            "invoke-static/range", "add-int/2addr", "rsub-int", "rsub-int/lit8", "ushr-int/lit8", "div-int/lit16",
            "filled-new-array/range", "invoke-polymorphic/range", "invoke-custom"
        )) {
            assertNotNull(name, opcodes.getOpcodeByName(name))
            assertTrue(name, DexCodeQuery.isOpcodeName(name))
        }
    }
}
