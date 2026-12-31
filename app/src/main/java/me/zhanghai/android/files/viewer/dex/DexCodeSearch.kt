/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.viewer.dex

import com.android.tools.smali.dexlib2.AccessFlags
import com.android.tools.smali.dexlib2.Opcode
import com.android.tools.smali.dexlib2.iface.ClassDef
import com.android.tools.smali.dexlib2.iface.Method
import com.android.tools.smali.dexlib2.iface.instruction.FiveRegisterInstruction
import com.android.tools.smali.dexlib2.iface.instruction.Instruction
import com.android.tools.smali.dexlib2.iface.instruction.OneRegisterInstruction
import com.android.tools.smali.dexlib2.iface.instruction.ReferenceInstruction
import com.android.tools.smali.dexlib2.iface.instruction.RegisterRangeInstruction
import com.android.tools.smali.dexlib2.iface.instruction.SwitchPayload
import com.android.tools.smali.dexlib2.iface.instruction.ThreeRegisterInstruction
import com.android.tools.smali.dexlib2.iface.instruction.TwoRegisterInstruction
import com.android.tools.smali.dexlib2.iface.instruction.WideLiteralInstruction
import com.android.tools.smali.dexlib2.iface.instruction.formats.ArrayPayload
import com.android.tools.smali.dexlib2.iface.reference.FieldReference
import com.android.tools.smali.dexlib2.iface.reference.MethodReference
import com.android.tools.smali.dexlib2.iface.reference.StringReference
import com.android.tools.smali.dexlib2.iface.reference.TypeReference
import java.io.File
import java.util.EnumSet
import java.util.Locale

/**
 * A deep search query that asks for code: a number (`0x3a98`, `3a98`, `15000`), an opcode
 * (`const/16`, `invoke-virtual`) or an instruction (`const-wide/16 v1, 0x3a98`).
 *
 * [mayMatch] looks at the decoded instruction and makes no text; [matchesLine] confirms it on the
 * line of Smali that the editor shows.
 */
internal sealed class DexCodeQuery {

    /** [firstParameter] is the register that Smali calls `p0`. */
    abstract fun mayMatch(insn: Instruction, firstParameter: Int, strings: DexEngine.StringMatcher?): Boolean

    /** Whether [line] (trimmed), an instruction whose opcode is [opcodeName], is what was asked for. */
    abstract fun matchesLine(line: String, opcodeName: String): Boolean

    /** The constants equal to one of [values], wherever an instruction or a payload holds them. */
    class Literal(val values: Set<Long>) : DexCodeQuery() {
        override fun mayMatch(insn: Instruction, firstParameter: Int, strings: DexEngine.StringMatcher?): Boolean =
            when (insn) {
                is WideLiteralInstruction -> insn.wideLiteral in values
                is SwitchPayload -> insn.switchElements.any { it.key.toLong() in values }
                is ArrayPayload -> insn.arrayElements.any { it.toLong() in values }
                else -> false
            }

        override fun matchesLine(line: String, opcodeName: String): Boolean =
            lastLiteral(line)?.let { it in values } == true
    }

    /** Every instruction with one of these opcodes. */
    class OpcodeWord(private val names: Set<String>) : DexCodeQuery() {
        private val opcodes = opcodesNamed(names)

        override fun mayMatch(insn: Instruction, firstParameter: Int, strings: DexEngine.StringMatcher?): Boolean =
            insn.opcode in opcodes

        override fun matchesLine(line: String, opcodeName: String): Boolean = opcodeName in names
    }

    /** An opcode and at least the start of its operands. */
    class Operands(private val names: Set<String>, token: String, operands: String) : DexCodeQuery() {
        private val opcodes = opcodesNamed(names)
        private val braced = operands.startsWith("{")
        private val registers: List<Register>
        private val isRange: Boolean

        /** What follows the registers: a constant, a label or a reference. */
        private val target: String

        private val literals: Set<Long>?
        private val definingClass: String?
        private val memberName: String?
        private val typeName: String?

        /** The string that a const-string must contain. */
        val stringValue: String?

        /** The query as [normalize] leaves it, without the constant when [literals] checks it. */
        private val text: String
        private val endsWithWord: Boolean

        init {
            val code = if ('"' in operands) operands else operands.substringBefore('#').trimEnd()
            val registerText = if (braced) {
                code.substringBefore('}')
            } else {
                LEADING_REGISTERS.find(code)?.value.orEmpty()
            }
            registers = REGISTER.findAll(registerText)
                .map { Register(it.value[0].equals('p', ignoreCase = true), it.value.drop(1).toIntOrNull() ?: -1) }
                .toList()
            isRange = braced && ".." in registerText
            target = if (braced) {
                code.substringAfter('}', "").trimStart(',', ' ', '\t')
            } else {
                code.substring(registerText.length)
            }

            literals = if (registers.isEmpty()) null else numberValues(target, digitsAlsoHex = false)
            val isMember = !target.startsWith("\"") && "->" in target
            definingClass = if (isMember) target.substringBefore("->").trim() else null
            memberName = if (isMember) {
                target.substringAfter("->").takeWhile { it != '(' && it != ':' && !it.isWhitespace() }.trim('`')
            } else {
                null
            }
            typeName = if (!isMember && (target.startsWith("L") || target.startsWith("["))) target else null
            stringValue = if (target.startsWith("\"")) unescape(target.drop(1).removeSuffix("\"")) else null

            text = normalize(token + " " + if (literals != null) code.dropLast(target.length) else code)
            endsWithWord = isWordPart(text.last()) && (target.isEmpty() || target.startsWith(":"))
        }

        override fun mayMatch(insn: Instruction, firstParameter: Int, strings: DexEngine.StringMatcher?): Boolean {
            if (insn.opcode !in opcodes) return false
            if (literals != null && (insn !is WideLiteralInstruction || insn.wideLiteral !in literals)) return false
            return registersMatch(insn, firstParameter) && referenceMatches(insn, strings)
        }

        private fun registersMatch(insn: Instruction, firstParameter: Int): Boolean {
            if (registers.isEmpty()) return true
            val wanted = registers.map { register ->
                when {
                    register.isParameter -> firstParameter + register.number
                    // Smali calls it by its parameter name.
                    register.number >= firstParameter -> return false
                    else -> register.number
                }
            }
            if (insn is RegisterRangeInstruction) return insn.startRegister == wanted[0]
            if (isRange) return false
            if (insn is FiveRegisterInstruction) {
                if (wanted.size > insn.registerCount) return false
                return wanted.withIndex().all { (i, register) ->
                    register == when (i) {
                        0 -> insn.registerC
                        1 -> insn.registerD
                        2 -> insn.registerE
                        3 -> insn.registerF
                        else -> insn.registerG
                    }
                }
            }
            if (insn !is OneRegisterInstruction || insn.registerA != wanted[0]) return false
            if (wanted.size > 1 && (insn !is TwoRegisterInstruction || insn.registerB != wanted[1])) return false
            return wanted.size <= 2 || (insn is ThreeRegisterInstruction && insn.registerC == wanted[2])
        }

        private fun referenceMatches(insn: Instruction, strings: DexEngine.StringMatcher?): Boolean {
            if (memberName == null && typeName == null && stringValue == null) return true
            val reference = (insn as? ReferenceInstruction)?.reference ?: return false
            return when (reference) {
                is StringReference -> stringValue != null &&
                    (strings?.matches(reference) ?: reference.string.contains(stringValue, ignoreCase = true))
                is MethodReference -> memberMatches(reference.definingClass, reference.name)
                is FieldReference -> memberMatches(reference.definingClass, reference.name)
                is TypeReference -> typeName != null && reference.type.contains(typeName, ignoreCase = true)
                // Call sites, prototypes and method handles: only their Smali tells.
                else -> true
            }
        }

        private fun memberMatches(owner: String, name: String): Boolean = when {
            memberName != null && definingClass != null ->
                name.contains(memberName, ignoreCase = true) && owner.contains(definingClass, ignoreCase = true)
            // Only the start of the class was typed.
            typeName != null -> owner.contains(typeName, ignoreCase = true)
            else -> false
        }

        override fun matchesLine(line: String, opcodeName: String): Boolean {
            if (opcodeName !in names) return false
            if (literals != null && lastLiteral(line)?.let { it in literals } != true) return false
            val normalized = normalize(line)
            var start = normalized.indexOf(text, ignoreCase = true)
            while (start >= 0) {
                val next = normalized.getOrNull(start + text.length)
                // `v1` is not the start of `v12`, nor `:cond_1` of `:cond_1a`.
                if (!endsWithWord || next == null || !isWordPart(next)) return true
                start = normalized.indexOf(text, start + 1, ignoreCase = true)
            }
            return false
        }
    }

    private class Register(val isParameter: Boolean, val number: Int)

    companion object {
        private val REGISTER = Regex("""[vp]\d+""", RegexOption.IGNORE_CASE)
        private val LEADING_REGISTERS = Regex("""^(?:[vp]\d+(?:\s*,\s*|\s*$))+""", RegexOption.IGNORE_CASE)
        private val OPERANDS_START = Regex("""^(?:[{:]|[vp]\d)""", RegexOption.IGNORE_CASE)
        private val NUMBER = Regex("""([+-]?)(0x)?([0-9a-f]+)([lst]?)""", RegexOption.IGNORE_CASE)
        private val SMALI_LITERAL = Regex("""(-?)0x([0-9a-f]+)[Lst]?""")
        private val OPCODE_SUFFIX = Regex("""-(jumbo|range|2addr|lit8|lit16|4|16|32|high16|from16)$""")
        private val SPACES = Regex("""\s+""")
        private val COMMA = Regex("""\s*,\s*""")
        private val SMALI_ESCAPE = Regex("""\\(['"\\])""")

        /** Smali's names of the instructions; payloads are written as directives. */
        private val opcodesByName: Map<String, Opcode> by lazy {
            Opcode.values().associateBy { smaliName(it) }.filterKeys { !it.endsWith("payload") }
        }

        fun isOpcodeName(name: String): Boolean = name in opcodesByName

        /** `CONST_WIDE_16` → `const-wide/16`. Takes an [Enum]: [Opcode] has a `name` field of its own. */
        private fun smaliName(opcode: Enum<*>): String =
            opcode.name.lowercase(Locale.ROOT).replace('_', '-').replace(OPCODE_SUFFIX, "/$1")

        private fun opcodesNamed(names: Set<String>): Set<Opcode> =
            EnumSet.noneOf(Opcode::class.java).apply { names.forEach { add(opcodesByName.getValue(it)) } }

        /** What [query] asks of the code, or null when it can only be a name or a text. */
        fun parse(query: String): DexCodeQuery? {
            val trimmed = query.trim()
            numberValues(trimmed, digitsAlsoHex = true)?.let { return Literal(it) }

            val rawToken = trimmed.takeWhile { !it.isWhitespace() }
            val operands = trimmed.substring(rawToken.length).trim()
            val token = rawToken.lowercase(Locale.ROOT)
            if (token.length < 2 || token[0] !in 'a'..'z') return null
            val isPartial = token.length >= 3 && ('-' in token || '/' in token)
            if (operands.isEmpty()) {
                // A plain word is only the start of an opcode (`const`, `invoke`), so that looking
                // for a name such as "get" does not bring every iget and aget.
                val names = opcodesByName.keys.filterTo(HashSet()) {
                    it == token || it.startsWith("$token-") || it.startsWith("$token/") ||
                        (isPartial && it.contains(token))
                }
                return if (names.isEmpty()) null else OpcodeWord(names)
            }
            if (!OPERANDS_START.containsMatchIn(operands)) return null
            val names = opcodesByName.keys.filterTo(HashSet()) {
                it == token || (isPartial && it.endsWith(token))
            }
            return if (names.isEmpty()) null else Operands(names, token, operands)
        }

        /**
         * The values that [text] can stand for, or null if it is not a number. Without `0x`, digits
         * alone are decimal, and hexadecimal too with [digitsAlsoHex] (0x3098 copied without its
         * prefix). Letters alone need four of them: "ad" is a word before it is a constant.
         */
        internal fun numberValues(text: String, digitsAlsoHex: Boolean): Set<Long>? {
            val (sign, prefix, digits, suffix) = NUMBER.matchEntire(text)?.destructured ?: return null
            val hasPrefix = prefix.isNotEmpty()
            val hasDigit = digits.any { it in '0'..'9' }
            val isDecimal = digits.all { it in '0'..'9' }
            if (suffix.isNotEmpty() && !hasPrefix && !hasDigit) return null
            val values = LinkedHashSet<Long>()
            if (isDecimal && !hasPrefix) {
                signedValue(sign == "-", digits.toULongOrNull())?.let { values += it }
            }
            val isHex = hasPrefix || (if (isDecimal) digitsAlsoHex else hasDigit || digits.length >= 4)
            if (isHex) {
                signedValue(sign == "-", digits.toULongOrNull(16))?.let {
                    values += it
                    // An int written without its sign: 0xffffffff is -0x1 in Smali.
                    if (it in 0x80000000L..0xFFFFFFFFL) values += it.toInt().toLong()
                }
            }
            return values.ifEmpty { null }
        }

        private fun signedValue(negative: Boolean, magnitude: ULong?): Long? = when {
            magnitude == null -> null
            !negative -> magnitude.toLong()
            magnitude > Long.MAX_VALUE.toULong() + 1UL -> null
            else -> -magnitude.toLong()
        }

        /** The value of a constant as baksmali writes it (`-0x10`, `0x1L`, `0x1t`), or null. */
        internal fun smaliLiteral(text: String): Long? {
            val (sign, digits) = SMALI_LITERAL.matchEntire(text)?.destructured ?: return null
            return signedValue(sign == "-", digits.toULongOrNull(16))
        }

        /** The constant at the end of an instruction, before the comment baksmali may add. */
        private fun lastLiteral(line: String): Long? {
            if ('"' in line) return null
            return smaliLiteral(line.substringBefore('#').trimEnd().substringAfterLast(',', "").trim())
        }

        private fun normalize(code: String): String = code.trim().replace(SPACES, " ").replace(COMMA, ",")

        private fun isWordPart(c: Char): Boolean = c.isLetterOrDigit() || c == '_'

        /** The text of a Smali string, or null if it has escapes other than quotes. */
        private fun unescape(text: String): String? {
            if (text.isEmpty() || text.any { it !in ' '..'~' }) return null
            if ('\\' in text.replace(SMALI_ESCAPE, "")) return null
            return text.replace(SMALI_ESCAPE, "$1")
        }
    }
}

/**
 * Looks for a [DexCodeQuery] in the method bodies of a DEX. The index of the editor has no code, to
 * stay small; the DEX is read again here, class by class, and nothing of it is kept afterwards.
 * Only a class with an instruction that may match is turned into Smali.
 */
internal object DexCodeSearch {

    /**
     * One hit for each method, at its first matching line, but for the methods (class and name) that
     * [isListed] already. Stops with what it has once [isCancelled].
     */
    fun search(
        dexFile: File,
        query: DexCodeQuery,
        sourceDexName: String,
        limit: Int,
        packageName: String?,
        isListed: (String, String) -> Boolean,
        isCancelled: () -> Boolean
    ): List<DexSearchHit> {
        val hits = ArrayList<DexSearchHit>()
        if (limit <= 0) return hits
        val dex = me.zhanghai.android.files.filelist.ApktoolEngine.loadDexSafely(dexFile)
        val strings = (query as? DexCodeQuery.Operands)?.stringValue?.let { value ->
            DexEngine.StringMatcher(dex) { it.contains(value, ignoreCase = true) }
        }
        for (cls in dex.classes) {
            if (isCancelled()) break
            val descriptor = cls.type
            val classPackage = DexEngine.getPackageName(descriptor)
            if (packageName != null && !DexEngine.isInPackage(classPackage, packageName)) continue
            if (!mayMatch(cls, query, strings, isCancelled)) continue
            val smali = try {
                DexEngine.disassembleClassDef(cls)
            } catch (e: Exception) {
                // The editor could not show this class either.
                e.printStackTrace()
                continue
            }
            val simpleName = DexEngine.getSimpleClassName(descriptor)
            for (match in matchingLines(smali, query)) {
                if (isListed(descriptor, match.methodName)) continue
                hits += DexSearchHit(
                    sourceDexName = sourceDexName,
                    classDescriptor = descriptor,
                    simpleName = simpleName,
                    packageName = classPackage,
                    memberName = match.methodName,
                    isField = false,
                    snippet = match.text.take(MAX_SNIPPET_CHARS),
                    smaliLine = match.line
                )
                if (hits.size >= limit) return hits
            }
        }
        return hits
    }

    private fun mayMatch(
        cls: ClassDef,
        query: DexCodeQuery,
        strings: DexEngine.StringMatcher?,
        isCancelled: () -> Boolean
    ): Boolean {
        for (method in cls.methods) {
            if (isCancelled()) return false
            try {
                val implementation = method.implementation ?: continue
                val firstParameter = implementation.registerCount - parameterRegisters(method)
                for (insn in implementation.instructions) {
                    if (query.mayMatch(insn, firstParameter, strings)) return true
                }
            } catch (_: Exception) {
                // Obfuscators leave methods with broken code: the others are still searched.
            }
        }
        return false
    }

    private fun parameterRegisters(method: Method): Int {
        var count = if (AccessFlags.STATIC.isSet(method.accessFlags)) 0 else 1
        for (type in method.parameterTypes) {
            count += if (type.length == 1 && (type[0] == 'J' || type[0] == 'D')) 2 else 1
        }
        return count
    }

    internal class LineMatch(val methodName: String, val line: Int, val text: String)

    private enum class Block { CODE, ANNOTATION, ARRAY, SPARSE_SWITCH, PACKED_SWITCH }

    /** The first matching line of each method of the Smali of a class. */
    internal fun matchingLines(smali: String, query: DexCodeQuery): List<LineMatch> {
        val matches = ArrayList<LineMatch>()
        val values = (query as? DexCodeQuery.Literal)?.values.orEmpty()
        var methodName: String? = null
        var block = Block.CODE
        var packedKey = 0L
        var number = 0
        for (rawLine in smali.lineSequence()) {
            number++
            val line = rawLine.trim()
            if (line.startsWith(".method ")) {
                methodName = line.substringBefore('(').substringAfterLast(' ').trim('`')
                block = Block.CODE
                continue
            }
            // Outside a method, or in one already found.
            val name = methodName ?: continue
            if (line.isEmpty()) continue
            var text = line
            val matched = when {
                line == ".end method" -> {
                    methodName = null
                    false
                }
                line.startsWith(".end ") -> {
                    block = Block.CODE
                    false
                }
                line.startsWith(".annotation ") -> {
                    block = Block.ANNOTATION
                    false
                }
                line.startsWith(".array-data ") -> {
                    block = Block.ARRAY
                    false
                }
                line.startsWith(".sparse-switch") -> {
                    block = Block.SPARSE_SWITCH
                    false
                }
                line.startsWith(".packed-switch ") -> {
                    // Only the first key is written; each line that follows is the next one.
                    block = Block.PACKED_SWITCH
                    val first = DexCodeQuery.smaliLiteral(
                        line.removePrefix(".packed-switch ").substringBefore('#').trim()
                    )
                    packedKey = first ?: 0L
                    first != null && first in values
                }
                block == Block.CODE -> {
                    val opcodeName = line.substringBefore(' ')
                    DexCodeQuery.isOpcodeName(opcodeName) && query.matchesLine(line, opcodeName)
                }
                block == Block.ARRAY ->
                    DexCodeQuery.smaliLiteral(line.substringBefore('#').trim())?.let { it in values } == true
                block == Block.SPARSE_SWITCH ->
                    DexCodeQuery.smaliLiteral(line.substringBefore("->").trim())?.let { it in values } == true
                block == Block.PACKED_SWITCH -> {
                    val key = packedKey++
                    text = "$line    # ${hex(key)}"
                    key in values
                }
                else -> false
            }
            if (matched) {
                matches += LineMatch(name, number, text)
                methodName = null
            }
        }
        return matches
    }

    private fun hex(value: Long): String =
        if (value < 0) "-0x" + (-value).toString(16) else "0x" + value.toString(16)

    private const val MAX_SNIPPET_CHARS = 200
}
