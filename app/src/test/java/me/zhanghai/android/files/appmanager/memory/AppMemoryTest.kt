package me.zhanghai.android.files.appmanager.memory

import me.zhanghai.android.files.appmanager.memory.AppMemory.Problem
import me.zhanghai.android.files.appmanager.memory.AppMemory.Search
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class AppMemoryTest {
    private fun answer(line: String) = AppMemory.parseAnswer(listOf(line), emptyList())

    private fun assertProblem(problem: Problem, block: () -> Unit) {
        try {
            block()
        } catch (e: AppMemory.MemoryException) {
            assertEquals(problem, e.problem)
            return
        }
        fail("no $problem")
    }

    private fun region(start: Long, end: Long, perms: String, offset: Long, path: String) =
        AppMemory.Region(start.toULong(), end.toULong(), perms, offset.toULong(), path)

    private val modules = listOf(
        AppMemory.Module("libc.so", "/system/lib64/libc.so", 0x7000UL, 0x9000UL, true),
        AppMemory.Module("libc++_shared.so", "/data/app/x/libc++_shared.so", 0xa000UL, 0xb000UL, true)
    )

    // region Commands

    @Test
    fun `a command only runs while the process is of that app`() {
        assertEquals(
            "if grep -q '^Uid:[[:space:]]*10123[[:space:]]' /proc/77/status 2>/dev/null; then " +
                "'/data/app/a b/libommem.so' 'read' '--pid' '77' '--addr' '0x10'; else echo '{\"gone\":true}'; fi",
            AppMemory.command("/data/app/a b/libommem.so", 10123, 77, listOf("read", "--addr", "0x10"))
        )
    }

    @Test
    fun `nothing written reaches the shell as code`() {
        val command = AppMemory.command("/lib", 10123, 77, listOf("dump", "--out", "/a'; reboot; '\$(id)`id`"))
        assertTrue(command.contains("'--out' '/a'\\''; reboot; '\\''\$(id)`id`'; else"))
    }

    @Test
    fun `neither root nor impossible numbers`() {
        for (pid in listOf(-1, 0, 1, 4_194_305)) {
            assertProblem(Problem.NOT_RUNNING) { AppMemory.command("/lib", 10123, pid, listOf("maps")) }
        }
        for (uid in listOf(-1, 0)) {
            assertProblem(Problem.NOT_RUNNING) { AppMemory.command("/lib", uid, 77, listOf("maps")) }
        }
    }

    // endregion

    // region What the person writes

    @Test
    fun `numbers are read like the engine does`() {
        assertEquals(4096UL, AppMemory.parseNumber("0x1000"))
        assertEquals(4096UL, AppMemory.parseNumber(" 4096 "))
        assertEquals(0x7f00a0UL, AppMemory.parseNumber("7F00a0"))
        assertEquals(ULong.MAX_VALUE, AppMemory.parseNumber("0xffffffffffffffff"))
        for (bad in listOf("", "0x", "-1", "+1", "0x10000000000000000", "12 34", "xyz", "0x1;id")) {
            assertNull(bad, AppMemory.parseNumber(bad))
        }
    }

    @Test
    fun `addresses may be counted from a library`() {
        assertEquals(0x7010UL, AppMemory.resolveAddress("libc.so+0x10", modules))
        assertEquals(0x7010UL, AppMemory.resolveAddress("/system/lib64/libc.so!0x10", modules))
        assertEquals(0x7000UL, AppMemory.resolveAddress("libc.so", modules))
        // It has a plus in its name.
        assertEquals(0xa000UL, AppMemory.resolveAddress("libc++_shared.so", modules))
        assertEquals(0xa020UL, AppMemory.resolveAddress("libc++_shared.so+0x20", modules))
        assertEquals(0x20UL, AppMemory.resolveAddress("0x20", emptyList()))
        assertProblem(Problem.NO_MODULE) { AppMemory.resolveAddress("libm.so+0x10", modules) }
        assertProblem(Problem.NO_MODULE) { AppMemory.resolveAddress("libm.so", modules) }
        for (bad in listOf("", "  ", "hello", "libc.so+", "libc.so+zz", "+0x10", "libc.so+0xffffffffffffffff")) {
            assertProblem(Problem.BAD_ADDRESS) { AppMemory.resolveAddress(bad, modules) }
        }
    }

    @Test
    fun `sizes and offsets have limits`() {
        assertEquals(1, AppMemory.parseSize("1"))
        assertEquals(AppMemory.MAX_READ, AppMemory.parseSize("0x10000"))
        for (bad in listOf("", "0", "-1", "65537", "0xffffffffffffffff", "many")) {
            assertProblem(Problem.BAD_SIZE) { AppMemory.parseSize(bad) }
        }
        assertEquals(listOf(0x10L, -8L, 20L), AppMemory.parseOffsets("0x10, -0x8,20"))
        assertEquals(AppMemory.MAX_OFFSETS, AppMemory.parseOffsets(List(AppMemory.MAX_OFFSETS) { "1" }.joinToString(",")).size)
        for (bad in listOf("", "1,,2", "1,", "--1", "1;2", "0xffffffffffffffff", List(AppMemory.MAX_OFFSETS + 1) { "1" }.joinToString(","))) {
            assertProblem(Problem.BAD_OFFSETS) { AppMemory.parseOffsets(bad) }
        }
    }

    @Test
    fun `patterns of bytes`() {
        assertEquals("48 8b ?? c0", AppMemory.pattern(Search.BYTES, "48 8B ?? C0"))
        assertEquals("48 8b ?? c0", AppMemory.pattern(Search.BYTES, "488b?c0"))
        val longest = "ab".repeat(AppMemory.MAX_PATTERN)
        assertEquals(AppMemory.MAX_PATTERN, AppMemory.pattern(Search.BYTES, longest).split(' ').size)
        for (bad in listOf("", " ", "??", "? ?", "48 8", "zz", "4?", "48 --pid 1", longest + "ab")) {
            assertProblem(Problem.BAD_PATTERN) { AppMemory.pattern(Search.BYTES, bad) }
        }
    }

    @Test
    fun `values and texts become the bytes they have in memory`() {
        assertEquals("e8 03 00 00", AppMemory.pattern(Search.I32, "1000"))
        assertEquals("ff ff ff ff", AppMemory.pattern(Search.I32, "-1"))
        assertEquals("ff ff ff ff", AppMemory.pattern(Search.I32, "4294967295"))
        assertEquals("00 80", AppMemory.pattern(Search.I16, "-32768"))
        assertEquals("ff ff ff ff ff ff ff ff", AppMemory.pattern(Search.I64, "0xffffffffffffffff"))
        assertEquals("00 00 00 00 00 00 00 80", AppMemory.pattern(Search.I64, "-9223372036854775808"))
        assertEquals("00 00 c0 3f", AppMemory.pattern(Search.F32, "1,5"))
        assertEquals("00 00 00 00 00 00 f8 3f", AppMemory.pattern(Search.F64, "1.5"))
        assertEquals("c3 b1 20", AppMemory.pattern(Search.UTF8, "ñ "))
        assertEquals("61 00 f1 00", AppMemory.pattern(Search.UTF16, "añ"))
        for (bad in listOf("", "-", "4294967296", "-2147483649", "1.5", "ff", "+1")) {
            assertProblem(Problem.BAD_VALUE) { AppMemory.pattern(Search.I32, bad) }
        }
        for (bad in listOf("", "1e40", "NaN", "Infinity", "x")) {
            assertProblem(Problem.BAD_VALUE) { AppMemory.pattern(Search.F32, bad) }
        }
        assertProblem(Problem.BAD_TEXT) { AppMemory.pattern(Search.UTF8, "") }
        assertProblem(Problem.BAD_TEXT) { AppMemory.pattern(Search.UTF16, "a".repeat(AppMemory.MAX_PATTERN / 2 + 1)) }
    }

    // endregion

    // region What the engine answers

    @Test
    fun `numbers keep their 64 bits and texts stay as they are`() {
        assertEquals("""{"a":"-1","b":["1.5e3",true,null],"c":"x \"9\" \\","d":"2"}""",
            AppMemory.exactNumbers("""{"a":-1,"b":[1.5e3,true,null],"c":"x \"9\" \\","d":2}"""))
        // A pointer with the mark Android puts in the highest bits.
        val value = AppMemory.parseValue(answer("""{"address":13010403061358592000,"type":"ptr","value":12970367426458714112,"hex":"000000fe780000b4"}"""))
        assertEquals(13010403061358592000UL, value.address)
        assertEquals("12970367426458714112", value.text)
        assertEquals(8, value.bytes.size)
    }

    @Test
    fun `maps and modules`() {
        val maps = AppMemory.parseMaps(answer("""{"summary":{"regions":2,"total":12288,"anonymous":4096,"writable":4096},"shown":2,"regions":[{"start":4096,"end":8192,"size":4096,"perms":"rw-p","offset":0,"path":"[heap]"},{"start":547608330240,"end":547608338432,"size":8192,"perms":"r-xp","offset":4096,"path":"/a \"b\"/libñ.so"}]}"""))
        assertEquals(2, maps.count)
        assertEquals(12288UL, maps.total)
        assertEquals("/a \"b\"/libñ.so", maps.regions[1].path)
        assertEquals(8192UL, maps.regions[1].size)
        assertTrue(maps.is64Bit)
        assertFalse(AppMemory.Maps(1, 0UL, 0UL, maps.regions.take(1)).is64Bit)
        assertEquals("[heap]", maps.regionAt(8191UL)?.path)
        assertNull(maps.regionAt(8192UL))
        val module = AppMemory.parseModules(answer("""{"count":1,"modules":[{"name":"libc.so","path":"/system/lib64/libc.so","base":4096,"end":8192,"size":4096,"executable":true}]}""")).single()
        assertEquals("libc.so", module.name)
        assertEquals(4096UL, module.size)
        assertTrue(module.isExecutable)
    }

    @Test
    fun `the size of a module is what is mapped and not its holes`() {
        // The JIT cache of ART: two parts of 32 MB, with more than 500 GB between them.
        val module = AppMemory.parseModules(answer("""{"count":1,"modules":[{"name":"memfd:jit-cache (deleted)","path":"/memfd:jit-cache (deleted)","base":1342177280,"end":545494401024,"size":67108864,"executable":true}]}""")).single()
        assertEquals(545494401024UL, module.end)
        assertEquals(67108864UL, module.size)
        // To extract, each part counts on its own, with all that would be saved of it.
        val path = "/memfd:jit-cache (deleted)"
        val found = AppMemory.libraries(
            listOf(region(0x50000000, 0x52000000, "r-xs", 0, path), region(0x7f00000000, 0x7f02000000, "r-xs", 0x2000000, path))
        )
        assertEquals(listOf(0x2000000UL, 0x2000000UL), found.map { it.size })
    }

    @Test
    fun `bytes, texts, hits, chains and dumps`() {
        assertArrayEquals(byteArrayOf(0, 0x7f, -1), AppMemory.parseBytes(answer("""{"address":16,"read":3,"hex":"007fff","how":"process_vm_readv"}""")).bytes)
        val text = AppMemory.parseText(answer("""{"address":16,"length":3,"text":"a\u000ab","hex":"610a62"}"""))
        assertEquals("a\nb", text.text)
        assertEquals(3, text.length)
        val hits = AppMemory.parseHits(answer("""{"found":2,"hits":[{"address":32},{"address":48,"module":"libc.so","offset":16}],"how":"x"}"""))
        assertNull(hits[0].module)
        assertEquals("libc.so 16", "${hits[1].module} ${hits[1].offset}")
        val chain = AppMemory.parseChain(answer("""{"resolved":true,"address":64,"steps":[{"read_at":32,"pointer":48}]}"""))
        assertEquals(64UL, chain.address)
        assertEquals(48UL, chain.steps.single().pointer)
        val broken = AppMemory.parseChain(answer("""{"resolved":false,"steps":[{"read_at":32,"pointer":null}]}"""))
        assertNull(broken.address)
        assertNull(broken.steps.single().pointer)
        assertEquals(8192L, AppMemory.parseDump(answer("""{"base":4096,"module":"libc.so","size":8192,"skipped_bytes":4096,"out":"/x"}""")).size)
    }

    @Test
    fun `what goes wrong is told`() {
        assertProblem(Problem.NOT_RUNNING) { answer("""{"gone":true}""") }
        assertProblem(Problem.UNREADABLE) { answer("""{"error":"nothing could be read there (the page is not present)"}""") }
        assertProblem(Problem.UNREADABLE) { answer("""{"error":"the value could not be read there"}""") }
        assertProblem(Problem.NOT_LIBRARY) { answer("""{"error":"there is no ELF at that address"}""") }
        assertProblem(Problem.ENGINE) { answer("""{"error":"another thing"}""") }
        assertProblem(Problem.ENGINE) { answer("""{"address":1,"hex":"00""") }
        assertProblem(Problem.ENGINE) { AppMemory.parseAnswer(emptyList(), listOf("Permission denied")) }
        for (bad in listOf("""{"address":1}""", """{"address":-1,"hex":"00"}""", """{"address":1,"hex":"0"}""", """{"address":1,"hex":"zz"}""")) {
            assertProblem(Problem.ENGINE) { AppMemory.parseBytes(answer(bad)) }
        }
        assertProblem(Problem.ENGINE) { AppMemory.parseBytes(answer("""{"address":1,"hex":"${"00".repeat(AppMemory.MAX_READ + 1)}"}""")) }
    }

    @Test
    fun `the processes of an app, the main one first`() {
        val lines = listOf("300 com.a:remote ", "200 com.a   ", "100 /system/bin/sh -c x ", "400 com.b ", "500 ", "1 init", "x y", "")
        assertEquals(
            listOf("com.a 200", "com.a:remote 300", "/system/bin/sh 100", "com.b 400"),
            AppMemory.parseProcesses(lines, "com.a", 10123, false).map { "${it.name} ${it.pid}" }
        )
        // With the user of others, only what is surely its own.
        assertEquals(listOf(200, 300), AppMemory.parseProcesses(lines, "com.a", 10123, true).map { it.pid })
    }

    // endregion

    @Test
    fun `libraries begin where they were loaded, also inside an APK`() {
        val apk = "/data/app/x/base.apk"
        val found = AppMemory.libraries(
            listOf(
                region(0x1000, 0x2000, "r--p", 0, "/fonts/a.ttf"),
                region(0x10000, 0x11000, "r--p", 0, "/lib/liba.so"),
                region(0x11000, 0x14000, "---p", 0, ""),
                region(0x14000, 0x15000, "r-xp", 0x1000, "/lib/liba.so"),
                region(0x15000, 0x16000, "rw-p", 0, "[anon:.bss]"),
                region(0x20000, 0x30000, "r--p", 0x9000, apk),
                region(0x40000, 0x41000, "r--p", 0x100000, apk),
                region(0x41000, 0x42000, "r-xp", 0x101000, apk),
                region(0x42000, 0x43000, "r--p", 0x80000, apk),
                region(0x43000, 0x44000, "r-xp", 0x81000, apk)
            )
        )
        assertEquals(
            listOf("liba.so 10000-15000", "base.apk 40000-42000", "base.apk 42000-44000"),
            found.map { "${it.name} ${it.base.toString(16)}-${it.end.toString(16)}" }
        )
    }
}
