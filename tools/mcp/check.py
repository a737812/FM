#!/usr/bin/env python3
"""Checks that an APK of OpenManager has all that the code of a plugin uses.

R8 leaves out of the APK what the app itself does not use of its libraries, and a plugin
that calls it would only fail when it gets there.

    python3 tools/mcp/check.py <code.jar> <apk> <android.jar> [--rules]
    python3 tools/mcp/check.py <code.jar> <apk> <oldest android.jar> --oldest
    python3 tools/mcp/check.py
    python3 tools/mcp/check.py --docs

With --rules it writes the rules that keep what is missing, for app/proguard-plugins.pro.
With --oldest it checks instead what is called on Android itself, against its oldest version:
what is newer has to be in NEWER, which says where the code looks at the version first.
Alone, and before each of the others, it checks that the tools of the memory only read and that
they ask for what native/om-mem understands, and that the documentation has all the tools and is the
one that the server gives. With --docs it writes that one again, from docs/, in McpDocTexts.kt.
"""
import re
import struct
import sys
import zipfile
from collections import defaultdict
from pathlib import Path


class Dex:
    def __init__(self, data):
        self.data = data
        (self.n_string, self.string, self.n_type, self.type, self.n_proto, self.proto,
         self.n_field, self.field, self.n_method, self.method, self.n_class, self.classes) = struct.unpack_from("<12I", data, 0x38)
        self.strings = {}
        self.types = [self.text(self.u32(self.type + 4 * i)) for i in range(self.n_type)]

    def u32(self, at):
        return struct.unpack_from("<I", self.data, at)[0]

    def leb(self, at):
        value = shift = 0
        while True:
            byte = self.data[at]
            at += 1
            value |= (byte & 127) << shift
            if byte < 128:
                return value, at
            shift += 7

    def text(self, i):
        if i not in self.strings:
            _, at = self.leb(self.u32(self.string + 4 * i))
            self.strings[i] = self.data[at:self.data.index(0, at)].decode("utf-8", "replace")
        return self.strings[i]

    def list(self, at):
        if not at:
            return []
        return [self.types[i] for i in struct.unpack_from("<%dH" % self.u32(at), self.data, at + 4)]

    def protos(self):
        out = []
        for i in range(self.n_proto):
            _, result, parameters = struct.unpack_from("<3I", self.data, self.proto + 12 * i)
            out.append("(" + "".join(self.list(parameters)) + ")" + self.types[result])
        return out

    def members(self):
        """(class, name, type) of the fields and of the methods that it names."""
        protos = self.protos()
        fields = []
        for i in range(self.n_field):
            owner, kind, name = struct.unpack_from("<HHI", self.data, self.field + 8 * i)
            fields.append((self.types[owner], self.text(name), self.types[kind]))
        methods = []
        for i in range(self.n_method):
            owner, proto, name = struct.unpack_from("<HHI", self.data, self.method + 8 * i)
            methods.append((self.types[owner], self.text(name), protos[proto]))
        return fields, methods

    def definitions(self):
        """class -> (what it extends and implements, its fields and methods)"""
        fields, methods = self.members()
        for i in range(self.n_class):
            kind, _, parent, interfaces, _, _, at, _ = struct.unpack_from("<8I", self.data, self.classes + 32 * i)
            above = ([] if parent == 0xFFFFFFFF else [self.types[parent]]) + self.list(interfaces)
            members = set()
            if at:
                counts = []
                for _ in range(4):
                    n, at = self.leb(at)
                    counts.append(n)
                for part, n in enumerate(counts):
                    index = 0
                    for _ in range(n):
                        step, at = self.leb(at)
                        index += step
                        _, at = self.leb(at)
                        if part > 1:
                            _, at = self.leb(at)
                        members.add((fields if part < 2 else methods)[index][1:])
            yield self.types[kind], (above, members)


def dexes(path):
    with zipfile.ZipFile(path) as file:
        for name in sorted(file.namelist()):
            if name.startswith("classes") and name.endswith(".dex"):
                yield Dex(file.read(name))


class Android:
    """The classes of android.jar, read when they are needed."""

    def __init__(self, path):
        self.file = zipfile.ZipFile(path)
        self.names = {"L" + n[:-6] + ";" for n in self.file.namelist() if n.endswith(".class")}
        self.known = {}

    def __contains__(self, kind):
        return kind in self.names

    def __getitem__(self, kind):
        if kind not in self.known:
            self.known[kind] = self.parse(self.file.read(kind[1:-1] + ".class"))
        return self.known[kind]

    @staticmethod
    def parse(data):
        count, at, pool, i = struct.unpack_from(">H", data, 8)[0], 10, {}, 1
        while i < count:
            tag = data[at]
            if tag == 1:
                size = struct.unpack_from(">H", data, at + 1)[0]
                pool[i] = data[at + 3:at + 3 + size].decode("utf-8", "replace")
                at += 3 + size
            else:
                if tag == 7:
                    pool[i] = struct.unpack_from(">H", data, at + 1)[0]
                at += {3: 5, 4: 5, 5: 9, 6: 9, 7: 3, 8: 3, 9: 5, 10: 5, 11: 5, 12: 5, 15: 4, 16: 3, 17: 5, 18: 5, 19: 3, 20: 3}[tag]
                i += tag in (5, 6)
            i += 1
        _, _, parent, n = struct.unpack_from(">4H", data, at)
        above = [x for x in (parent, *struct.unpack_from(">%dH" % n, data, at + 8)) if x]
        at += 8 + 2 * n
        members = set()
        for _ in range(2):
            n = struct.unpack_from(">H", data, at)[0]
            at += 2
            for _ in range(n):
                _, name, kind, attributes = struct.unpack_from(">4H", data, at)
                members.add((pool[name], pool[kind]))
                at += 8
                for _ in range(attributes):
                    at += 6 + struct.unpack_from(">I", data, at + 2)[0]
        return ["L" + pool[pool[x]] + ";" for x in above], members


def readable(kind):
    n = len(kind) - len(kind.lstrip("["))
    kind = kind[n:]
    basic = {"V": "void", "Z": "boolean", "B": "byte", "S": "short", "C": "char", "I": "int", "J": "long", "F": "float", "D": "double"}
    return (basic.get(kind) or kind[1:-1].replace("/", ".")) + "[]" * n


def parameters(proto):
    text, out, at = proto[1:proto.index(")")], [], 0
    while at < len(text):
        end = at
        while text[end] == "[":
            end += 1
        end = text.index(";", end) + 1 if text[end] == "L" else end + 1
        out.append(readable(text[at:end]))
        at = end
    return ", ".join(out)


def check_memory():
    """The tools of the memory against the engine, from their code: what is wrong with them."""
    here = Path(__file__).resolve().parent
    code = here / "src/me/zhanghai/android/files/mcp"
    tools, engine = (code / "MemoryTools.kt").read_text(), (here / "../../native/om-mem/src/main.rs").read_text()
    wrong = []

    def same(what, found, expected):
        if set(found) != set(expected):
            wrong.append("%s: %s, and not %s" % (what, sorted(found), sorted(expected)))

    # Each tool, until the next one: all are made by the same function, that only lets them read.
    parts = dict(re.findall(r'^        tool\(\s*"(\w+)"(.*?)(?=^        tool\(|^    \)$)', tools, re.S | re.M))
    same("The tools", parts, ["memory_" + name for name in MEMORY])
    same("What makes the tools", re.findall(r"McpTool\(([^\"]*?), title.*needsRoot = true", tools), ["name, McpGroup.MEMORY, McpAccess.READ"])
    same("Uses of McpTool", [str(tools.count("McpTool("))], ["1"])
    # Read-only kmod v0.2.0 / sysread CLI subcommands not yet exposed as MCP tools.
    cli_only = {"cgroups", "fds", "info", "kmsg", "mounts", "procs", "selinux", "sockets", "threads"}
    commands = dict(re.findall(r'^        "(\w+)" => cmd_\w+\(&args\),(.*)', engine, re.M))
    same("What the engine can do", set(commands) - cli_only, MEMORY)
    for name in MEMORY:
        body = engine[engine.index("fn cmd_%s(" % name):]
        body = body[:body.index("\n}")]
        known = set(re.findall(r'(?:need|num|get)\(\s*"(\w+)"', re.sub(r"\s*\n\s*", "", body)))
        part = parts.get("memory_" + name, "")
        if name == "dump":
            part = tools[tools.index("private fun dump("):tools.index("private fun publish(")]
        if not re.search(r'engine\(\s*call, "%s"' % name, part):
            wrong.append("memory_%s does not run %s" % (name, name))
        same("Options of %s" % name, re.findall(r'"(\w+)" to ', part), known)
    kinds = re.search(r"--type is one of ([\w ]+)", engine).group(1).split()
    same("Types of memory_value", re.findall(r'"(\w+)"', re.search(r"val TYPES = listOf\((.*)\)", tools).group(1)), kinds)
    if not re.search(r"ONLY_READ = setOf\(.*McpGroup\.MEMORY", (code / "McpScreen.kt").read_text()):
        wrong.append("The screen lets the memory be changed")
    if "MemoryTools(" not in (code / "McpService.kt").read_text():
        wrong.append("The server does not have the tools of the memory")
    texts = (code / "Texts.kt").read_text()
    for name in ("MEMORY", "MEMORY_D"):
        line = re.search(r"^    %s\((.*)\),$" % name, texts, re.M)
        if not line or len(re.findall(r'"[^"]+"', line.group(1))) != 7:
            wrong.append("The text %s is not in the 7 languages" % name)
    return wrong


HERE = Path(__file__).resolve().parent
CODE = HERE / "src/me/zhanghai/android/files/mcp"
DOCS = {"GUIDE": HERE / "../../docs/MCP.md", "SKILL": HERE / "../../docs/mcp-agent/SKILL.md"}


def doc_texts():
    """McpDocTexts.kt: what the server gives, from the files of docs/."""
    out = ["/*\n * Copyright (c) 2026 OpenManager\n * All Rights Reserved.\n */\n\npackage me.zhanghai.android.files.mcp\n\n"
           "/** Written by tools/mcp/check.py --docs from docs/: change it there. */\ninternal object McpDocTexts {\n"]
    for name, path in DOCS.items():
        text = path.read_text(encoding="utf-8")
        # The most that fits in a constant, and that is good for the one that reads it.
        if '"""' in text or len(text.encode()) > 40_000:
            sys.exit("%s cannot be kept in the code" % path.name)
        out.append('    const val %s = """%s"""\n' % (name, text.replace("$", "${'$'}")))
    return "".join(out) + "}\n"


def check_docs():
    """The documentation against the code: all the tools, each with what it needs, and the same in the server."""
    wrong = []
    kept = CODE / "McpDocTexts.kt"
    if not kept.is_file() or kept.read_text(encoding="utf-8") != doc_texts():
        wrong.append("The server does not give the documentation of docs/: run tools/mcp/check.py --docs")
    tools = {}
    for file in sorted(CODE.glob("*Tools.kt")):
        text = file.read_text(encoding="utf-8")
        for part in re.split(r'(?=McpTool\(\s*"\w+", McpGroup)', text)[1:]:
            name, group, access = re.match(r'McpTool\(\s*"(\w+)", McpGroup\.(\w+), McpAccess\.(\w+)', part).groups()
            # What it is, before what it does.
            head = re.split(r"\) \{(?! it\.opt| json ->| \"| \(if)", part)[0]
            tools[name] = (group, access == "CHANGE", "needsRoot = true" in head, "isDestructive = true" in head)
        if file.name == "MemoryTools.kt":
            for name in re.findall(r'^        tool\(\s*"(\w+)"', text, re.M):
                tools[name] = ("MEMORY", False, True, False)
    guide = DOCS["GUIDE"].read_text(encoding="utf-8")
    said = {}
    for group, part in re.findall(r"^### ([A-Z]+)\n(.*?)(?=^##)", guide, re.S | re.M):
        for names, needs in re.findall(r"^\| ((?:`\w+`(?:, )?)+) \|.*\| ?([a-z, ]*)\|$", part, re.M):
            needs = set(needs.replace(",", " ").split())
            for name in re.findall(r"\w+", names):
                said[name] = (group, "change" in needs, "root" in needs, "asks" in needs)
    for name in sorted(tools.keys() | said.keys()):
        if tools.get(name) != said.get(name):
            wrong.append("docs/MCP.md, %s: %s, and in the code %s" % (name, said.get(name), tools.get(name)))
    # A tool that does not exist would be asked for by whoever reads it.
    prefixes = {name.split("_")[0] for name in tools}
    for path in (*DOCS.values(), HERE / "../../docs/mcp-agent/agent.md"):
        for name in sorted(set(re.findall(r"`([a-z]+_[a-z_]+)`", path.read_text(encoding="utf-8")))):
            if name.split("_")[0] in prefixes and name not in tools:
                wrong.append("%s names %s, that does not exist" % (path.name, name))
    for uri in re.findall(r'"(openmanager://\S+)"', (CODE / "McpDoc.kt").read_text(encoding="utf-8")):
        if uri not in guide:
            wrong.append("docs/MCP.md does not name %s" % uri)
    return wrong, len(tools)


def main():
    if sys.argv[1:] == ["--docs"]:
        (CODE / "McpDocTexts.kt").write_text(doc_texts(), encoding="utf-8")
        return
    wrong, count = check_docs()
    if not wrong:
        # Also when what follows is wrong: they are two different things.
        print("The documentation has the %d tools, and is the one that the server gives" % count, file=sys.stderr)
    wrong += check_memory()
    if wrong:
        sys.exit("\n".join(wrong))
    if len(sys.argv) == 1:
        print("The %d tools of the memory only read, and match native/om-mem" % len(MEMORY))
        return
    plugin, apk, android = sys.argv[1:4]
    with zipfile.ZipFile(apk) as file:
        # Without it these tools say so, and the others work: not an error.
        if not any(name.startswith("lib/") and name.endswith("/libommem.so") for name in file.namelist()):
            print("The APK does not have libommem.so: the tools of the memory will not work", file=sys.stderr)
    has = {}
    for dex in dexes(apk):
        has.update(dex.definitions())
    system = Android(android)
    own, types, fields, methods = set(), set(), set(), set()
    for dex in dexes(plugin):
        own.update(name for name, _ in dex.definitions())
        types.update(t.lstrip("[") for t in dex.types if not t.startswith(ANNOTATIONS))
        f, m = dex.members()
        fields.update(f)
        methods.update(m)

    def find(kind, member, seen):
        if kind in seen or kind not in has and kind not in system:
            return False
        seen.add(kind)
        above, members = has[kind] if kind in has else system[kind]
        return member in members or any(find(k, member, seen) for k in above)

    if "--oldest" in sys.argv:
        newer = {f"{readable(owner)}.{name}" for owner, name, kind in fields | methods
                 if owner.startswith("L") and owner not in own and owner not in has and not find(owner, (name, kind), set())}
        print("\n".join(sorted(newer - NEWER)))
        sys.exit("The oldest Android does not have this, that the plugin uses" if newer - NEWER else 0)
    missing = defaultdict(set)
    for kind in types:
        if kind.startswith("L") and kind not in own and kind not in system and kind not in has:
            missing[kind]
    for owner, name, kind in fields | methods:
        # What is called on Android itself was already checked by the compiler.
        if owner.startswith("L") and owner not in own and owner not in system and not find(owner, (name, kind), set()):
            missing[owner].add((name, kind))
    if "--rules" in sys.argv:
        missing = {k: v for k, v in missing.items() if not k.startswith("Lme/zhanghai/")}
    for owner in sorted(missing):
        name = readable(owner)
        # What is in several files is in classes that this one, empty, extends.
        print("-keep class %s {" % (name + "*" if name.startswith("kotlin.") and name.endswith("Kt") else name))
        for name, kind in sorted(missing[owner]):
            if kind.startswith("("):
                print("    %s(%s);" % (name if name == "<init>" else readable(kind[kind.index(")") + 1:]) + " " + name, parameters(kind)))
            else:
                print("    %s %s;" % (readable(kind), name))
        print("}")
    if missing and "--rules" not in sys.argv:
        sys.exit("The APK does not have this, that the plugin uses: see app/proguard-plugins.pro")


# What native/om-mem does, and there is a tool for: all of it only looks.
MEMORY = ("maps", "modules", "read", "value", "string", "scan", "chain", "dump")

NEWER = {"android.content.pm.PackageInfo.getLongVersionCode"}

# Only for tools that read the code: Android goes on without them.
ANNOTATIONS = ("Ldalvik/annotation/", "Lorg/jetbrains/annotations/", "Lkotlin/jvm/internal/SourceDebugExtension;")
main()
