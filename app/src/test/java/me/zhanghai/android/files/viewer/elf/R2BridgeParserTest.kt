/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.viewer.elf

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.IOException

class R2BridgeParserTest {
    private fun reasonOf(run: () -> Unit): R2Exception.Reason = assertThrows(R2Exception::class.java) { run() }.reason

    // region The six answers

    @Test
    fun `the structure of a library`() {
        val info = R2Parser.info(
            """{"ok":true,"file":"/storage/emulated/0/libx.so","arch":"arm","bits":64,"format":"elf64","endian":"little","entry":"0x1000",
            "sections":[{"name":".text","vaddr":"0x1000","size":4096,"perm":"r-x"},{"name":"","vaddr":"0x0","size":0,"perm":"---"}],
            "imports":[{"name":"malloc","plt":"0x900"},{"name":"environ","plt":null}],
            "exports":[{"name":"JNI_OnLoad","vaddr":"0x1200","size":248}]}"""
        )
        assertEquals("arm 64 elf64 little 0x1000", "${info.arch} ${info.bits} ${info.format} ${info.endian} ${info.entry}")
        assertEquals("/storage/emulated/0/libx.so", info.file)
        assertEquals(listOf(SoSection(".text", "0x1000", 4096, "r-x"), SoSection("", "0x0", 0, "---")), info.sections)
        assertEquals(listOf(SoImport("malloc", "0x900"), SoImport("environ", "")), info.imports)
        assertEquals(listOf(SoExport("JNI_OnLoad", "0x1200", 248)), info.exports)
    }

    @Test
    fun `functions and strings`() {
        val functions = R2Parser.functions("""{"ok":true,"total":900,"functions":[{"name":"sym.main","addr":"0x1200","size":248},{"name":"lost","size":1},{"name":"fcn","addr":4660,"size":2}]}""")
        assertEquals(900, functions.total)
        // Without an address it cannot be opened, and one as a number is an address too.
        assertEquals(listOf(SoFunction("sym.main", "0x1200", 248), SoFunction("fcn", "0x1234", 2)), functions.functions)

        val strings = R2Parser.strings("""{"ok":true,"total":1,"strings":[{"vaddr":"0x2000","paddr":"0x1000","section":".rodata","string":"a \"b\"\n日本 ; rm -rf /"}]}""")
        assertEquals(SoStrings(1, listOf(SoString("0x2000", "0x1000", ".rodata", "a \"b\"\n日本 ; rm -rf /"))), strings)
    }

    @Test
    fun `code and references`() {
        assertEquals(SoDisasm("0x1200", "main", "0x1200 ret\n"), R2Parser.disasm("""{"ok":true,"addr":"0x1200","name":"main","asm":"0x1200 ret\n"}"""))
        assertEquals(SoDecompile("0x1200", "main", "void main(void) {}"), R2Parser.decompile("""{"ok":true,"addr":"0x1200","name":"main","c":"void main(void) {}"}"""))
        assertEquals(
            SoXrefs("0x1200", listOf(SoXref("0x1500", "caller", "CALL")), listOf(SoXref("0x900", "", "DATA"))),
            R2Parser.xrefs("""{"ok":true,"addr":"0x1200","to":[{"from":"0x1500","func":"caller","type":"CALL"}],"from":[{"to":"0x900","func":null,"type":"DATA"}]}""")
        )
    }

    @Test
    fun `nothing found is not an error`() {
        val info = R2Parser.info("""{"ok":true,"file":"x","arch":"","bits":32,"format":"elf32","endian":"little","entry":"","sections":[],"imports":[],"exports":[]}""")
        assertTrue(info.sections.isEmpty() && info.imports.isEmpty() && info.exports.isEmpty() && info.entry.isEmpty())
        assertEquals(SoFunctions(0, emptyList()), R2Parser.functions("""{"ok":true,"total":0,"functions":[]}"""))
        assertEquals(SoStrings(0, emptyList()), R2Parser.strings("""{"ok":true,"total":0,"strings":[]}"""))
        assertEquals(SoXrefs("0x1", emptyList(), emptyList()), R2Parser.xrefs("""{"ok":true,"addr":"0x1","to":[],"from":[]}"""))
        assertEquals("", R2Parser.disasm("""{"ok":true,"addr":"0x1","name":"","asm":""}""").asm)
    }

    private val parsers = listOf<(String) -> Any>(R2Parser::info, R2Parser::functions, R2Parser::strings, R2Parser::disasm, R2Parser::decompile, R2Parser::xrefs)

    @Test
    fun `what cannot be read says so`() {
        val broken = listOf("", "Segmentation fault", "[]", "null", """{"ok":true,"functions":[""", "{}", """{"ok":true}""", """{"ok":"yes"}""")
        for (parse in parsers) for (text in broken) assertEquals(text, R2Exception.Reason.BAD_ANSWER, reasonOf { parse(text) })
    }

    @Test
    fun `an error of r2om comes with its words`() {
        for (parse in parsers) {
            val error = assertThrows(R2Exception::class.java) { parse("""{"ok":false,"error":"No function at 0x10"}""") }
            assertEquals(R2Exception.Reason.FAILED, error.reason)
            assertEquals("No function at 0x10", error.message)
            assertTrue(assertThrows(R2Exception::class.java) { parse("""{"ok":false,"error":null}""") }.message!!.isNotBlank())
        }
    }

    // endregion

    // region What is asked

    private val asked = ArrayList<List<String>>()

    private fun session(answer: String) = R2Session("/storage/emulated/0/it's \$(id).so", { arguments, _ -> asked += arguments; answer }) {}

    @Test
    fun `the arguments are the ones of the contract`() {
        val file = "/storage/emulated/0/it's \$(id).so"
        session("""{"ok":true,"total":0,"functions":[]}""").run {
            functions()
            functions("java_; rm", 5)
        }
        session("""{"ok":true,"addr":"0x1","name":"","asm":""}""").disasm("0x1A", 20)
        session("""{"ok":true,"addr":"0x1","name":"","c":""}""").decompile("sym.Java_com_a_B_c")
        session("""{"ok":true,"addr":"0x1","to":[],"from":[]}""").xrefs("_ZN3fooEv")
        assertEquals(
            listOf(
                listOf("functions", file), listOf("functions", file, "--filter", "java_; rm", "--limit", "5"), listOf("disasm", file, "0x1A", "--lines", "20"),
                listOf("decompile", file, "sym.Java_com_a_B_c"), listOf("xrefs", file, "_ZN3fooEv")
            ), asked
        )
    }

    @Test
    fun `a target cannot be anything else than one`() {
        for (good in listOf("0x0", "0xFFFFFFFFffffffff", "main", "sym.imp.malloc", "fcn.00001234", "_ZN4core3fmt17h0123E", "\$s4main", "std::sort")) assertTrue(good, R2Bridge.isTarget(good))
        val bad = listOf(
            "", " ", "0x", "0xZZ", "0x11111111111111111", "12", "-c", "--lines", "a b", "a;id", "a|id", "a&id", "a`id`", "\$(id)", "a@0x10", "a~b", "!id", "a>b", "a\nid", "main\n",
            "'", "\"", "a\u0000", "../x", "a/b", "*", "a".repeat(1025)
        )
        for (target in bad) {
            assertFalse(target, R2Bridge.isTarget(target))
            for (ask in listOf<(R2Session) -> Any>({ it.disasm(target) }, { it.decompile(target) }, { it.xrefs(target) })) {
                assertEquals(target, R2Exception.Reason.BAD_ARGUMENT, reasonOf { ask(session("{}")) })
            }
        }
        for (filter in listOf("", " ", "-rf", "--limit", "a\nb", "a\u0000", "a".repeat(201))) {
            assertEquals(filter, R2Exception.Reason.BAD_ARGUMENT, reasonOf { session("{}").functions(filter) })
            assertEquals(filter, R2Exception.Reason.BAD_ARGUMENT, reasonOf { session("{}").strings(filter) })
        }
        assertEquals(R2Exception.Reason.BAD_ARGUMENT, reasonOf { session("{}").functions(limit = 0) })
        assertEquals(R2Exception.Reason.BAD_ARGUMENT, reasonOf { session("{}").disasm("main", -1) })
        // Nothing of it got to run.
        assertTrue(asked.isEmpty())
    }

    @Test
    fun `the shell takes each argument as it is`() {
        assertEquals("'r2om' 'info' '/sdcard/a b.so'", R2Bridge.commandLine(listOf("info", "/sdcard/a b.so")))
        val hostile = listOf("it's", "\$(id)", "`id`", "a; id", "a\" \$HOME", "x' ; id ; '", "\\", "*", "--")
        // With a real one: what it gets is what was given.
        val command = R2Bridge.commandLine(hostile).replaceFirst("'r2om'", "printf '%s\\n'")
        val process = ProcessBuilder("sh", "-c", command).redirectErrorStream(true).start()
        val output = process.inputStream.bufferedReader().use { it.readText() }
        assertEquals(0, process.waitFor())
        assertEquals(hostile, output.trimEnd('\n').split('\n'))
    }

    @Test
    fun `an answer of a program that failed`() {
        val file = File.createTempFile("r2om", ".json")
        try {
            file.writeText("""{"ok":false,"error":"Not an ELF file"}""")
            assertEquals("Not an ELF file", assertThrows(R2Exception::class.java) { R2Parser.info(R2Bridge.answer(file, IOException("Exit code 1"))) }.message)
            file.writeText("")
            val error = assertThrows(R2Exception::class.java) { R2Bridge.answer(file, IOException("r2om: not found")) }
            assertEquals("FAILED r2om: not found", "${error.reason} ${error.message}")
            java.io.RandomAccessFile(file, "rw").use { it.setLength(17L * 1024 * 1024) }
            assertEquals(R2Exception.Reason.TOO_BIG, reasonOf { R2Bridge.answer(file, null) })
        } finally {
            file.delete()
        }
    }

    // endregion

    @Test
    fun `a reference leads to the function it is in`() {
        val functions = SoFunctions(3, listOf(SoFunction("a", "0x1000", 16), SoFunction("b", "0x1010", 0), SoFunction("c", "0xffffffffffffff00", 32)))
        assertEquals("a", functions.find("0x100f", "")?.name)
        assertEquals("b", functions.find("0x1010", "a")?.name)
        assertEquals("c", functions.find("0xffffffffffffff10", "")?.name)
        assertEquals("a", functions.find("0x5000", "a")?.name)
        assertNull(functions.find("0x5000", ""))
        assertNull(functions.find("", "z"))
    }
}
