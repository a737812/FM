/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.viewer.markdown

import me.zhanghai.android.files.viewer.html.HtmlReadingTheme
import org.commonmark.Extension
import org.commonmark.ext.autolink.AutolinkExtension
import org.commonmark.ext.gfm.strikethrough.StrikethroughExtension
import org.commonmark.ext.gfm.tables.TablesExtension
import org.commonmark.ext.task.list.items.TaskListItemsExtension
import org.commonmark.node.Code
import org.commonmark.node.HardLineBreak
import org.commonmark.node.Heading
import org.commonmark.node.HtmlBlock
import org.commonmark.node.HtmlInline
import org.commonmark.node.Image
import org.commonmark.node.Link
import org.commonmark.node.Node
import org.commonmark.node.SoftLineBreak
import org.commonmark.node.Text
import org.commonmark.parser.Parser
import org.commonmark.renderer.html.CoreHtmlNodeRenderer
import org.commonmark.renderer.html.HtmlNodeRendererContext
import org.commonmark.renderer.html.HtmlRenderer
import java.net.URLDecoder
import java.util.Locale

/**
 * Turns Markdown (CommonMark with GitHub's tables, strikethrough, task lists and bare links) into
 * a page for the HTML viewer. The file is not trusted: the HTML in it is rebuilt from a list of
 * harmless tags without their attributes, anything else in it is shown as text, and the page's own
 * policy allows no scripts and no network. Pictures and Markdown files next to the document are
 * given as numbers under [Page.baseUrl], which only the viewer can turn into files.
 */
internal object MarkdownRenderer {
    /** Not a real site: nothing under it ever reaches the network (RFC 2606). */
    private const val ORIGIN = "https://openmanager.invalid"

    private const val ANCHOR_PREFIX = "user-content-"

    val EXTENSIONS = setOf("md", "markdown")

    /** What a link may open, in the app for it and only when tapped. */
    val LINK_SCHEMES = setOf("http", "https", "mailto", "tel")

    val IMAGE_MIME_TYPES = mapOf(
        "png" to "image/png", "jpg" to "image/jpeg", "jpeg" to "image/jpeg", "gif" to "image/gif",
        "webp" to "image/webp", "svg" to "image/svg+xml", "bmp" to "image/bmp",
        "ico" to "image/x-icon", "avif" to "image/avif"
    )

    private val DATA_IMAGE_PREFIXES =
        listOf("png", "jpeg", "jpg", "gif", "webp", "bmp").map { "data:image/$it;base64," }

    /** A page, and the files next to the document that it names, as paths from the document's folder. */
    class Page(
        val baseUrl: String,
        val html: String,
        private val images: List<List<String>>,
        private val documents: List<List<String>>
    ) {
        fun imageAt(url: String): List<String>? = find(url, IMAGE_DIRECTORY, images)

        fun documentAt(url: String): List<String>? = find(url, DOCUMENT_DIRECTORY, documents)

        private fun find(url: String, directory: String, files: List<List<String>>): List<String>? {
            val prefix = baseUrl + directory
            if (!url.startsWith(prefix)) return null
            return url.substring(prefix.length).toIntOrNull()?.let { files.getOrNull(it) }
        }
    }

    private const val IMAGE_DIRECTORY = "image/"
    private const val DOCUMENT_DIRECTORY = "document/"

    fun isMarkdown(fileName: String?): Boolean =
        fileName != null && extensionOf(fileName) in EXTENSIONS

    /**
     * [id] makes the addresses of this page its own, so the WebView never shows a picture it kept
     * from another document.
     */
    fun render(markdown: String, id: String, title: String, theme: HtmlReadingTheme): Page {
        val references = References("$ORIGIN/$id/")
        val extensions: List<Extension> = listOf(
            TablesExtension.create(), StrikethroughExtension.create(),
            TaskListItemsExtension.create(), AutolinkExtension.create()
        )
        val document = Parser.builder().extensions(extensions).build().parse(markdown)
        val body = HtmlRenderer.builder()
            .extensions(extensions)
            .escapeHtml(true)
            .percentEncodeUrls(true)
            .nodeRendererFactory { context -> SafeNodeRenderer(context, references) }
            .build()
            .render(document)
        val html = buildString(body.length + 8192) {
            append("<!DOCTYPE html>\n<html><head><meta charset=\"utf-8\">")
            append("<meta http-equiv=\"Content-Security-Policy\" content=\"default-src 'none'; img-src ")
                .append(ORIGIN)
                .append(" data:; style-src 'unsafe-inline'; base-uri 'none'; form-action 'none'\">")
            append("<meta name=\"viewport\" content=\"width=device-width, initial-scale=1\">")
            append("<title>").append(escape(title)).append("</title>")
            append("<style>").append(PAGE_CSS).append("</style>")
            append("<style id=\"").append(HtmlReadingTheme.STYLE_ID).append("\">")
                .append(theme.css()).append("</style>")
            append("</head><body dir=\"auto\">\n").append(body).append("</body></html>")
        }
        return Page(references.baseUrl, html, references.images.toList(), references.documents.toList())
    }

    /** The files the page names. The same file named twice is one entry. */
    private class References(val baseUrl: String) {
        val images = LinkedHashSet<List<String>>()
        val documents = LinkedHashSet<List<String>>()
        private val imageUrls = HashMap<List<String>, String>()
        private val documentUrls = HashMap<List<String>, String>()

        fun imageUrl(file: List<String>): String = imageUrls.getOrPut(file) {
            images += file
            baseUrl + IMAGE_DIRECTORY + (images.size - 1)
        }

        fun documentUrl(file: List<String>): String = documentUrls.getOrPut(file) {
            documents += file
            baseUrl + DOCUMENT_DIRECTORY + (documents.size - 1)
        }
    }

    private class SafeNodeRenderer(
        context: HtmlNodeRendererContext,
        private val references: References
    ) : CoreHtmlNodeRenderer(context) {
        private val writer = context.writer
        private val anchors = HashMap<String, Int>()
        private var brokenTags = 0

        override fun getNodeTypes(): Set<Class<out Node>> = setOf(
            Heading::class.java, Link::class.java, Image::class.java,
            HtmlBlock::class.java, HtmlInline::class.java
        )

        override fun visit(heading: Heading) {
            val tag = "h${heading.level}"
            writer.line()
            writer.tag(tag, mapOf("id" to ANCHOR_PREFIX + anchor(plainText(heading))))
            visitChildren(heading)
            writer.tag("/$tag")
            writer.line()
        }

        override fun visit(link: Link) {
            val url = linkUrl(link.destination)
            if (url == null) {
                visitChildren(link)
                return
            }
            val attributes = LinkedHashMap<String, String>()
            attributes["href"] = context.encodeUrl(url)
            link.title?.let { attributes["title"] = it }
            writer.tag("a", attributes)
            visitChildren(link)
            writer.tag("/a")
        }

        override fun visit(image: Image) {
            writer.raw(imageHtml(image.destination, plainText(image), image.title, emptyMap()))
        }

        override fun visit(htmlBlock: HtmlBlock) {
            writer.line()
            writer.raw(cleanHtml(htmlBlock.literal))
            writer.line()
        }

        override fun visit(htmlInline: HtmlInline) {
            writer.raw(cleanHtml(htmlInline.literal))
        }

        /** The name GitHub gives a heading, so a table of contents written for it works here too. */
        private fun anchor(text: String): String {
            val name = buildString {
                val lower = text.trim().lowercase(Locale.ROOT)
                var i = 0
                while (i < lower.length) {
                    val ch = lower.codePointAt(i)
                    i += Character.charCount(ch)
                    val type = Character.getType(ch)
                    when {
                        ch == ' '.code -> append('-')
                        ch == '-'.code || ch == '_'.code || Character.isLetterOrDigit(ch) ||
                            type == Character.NON_SPACING_MARK.toInt() ||
                            type == Character.COMBINING_SPACING_MARK.toInt() -> appendCodePoint(ch)
                    }
                }
            }
            val uses = anchors[name] ?: 0
            anchors[name] = uses + 1
            return if (uses == 0) name else "$name-$uses"
        }

        /** Where a link goes, or null when it is not one to follow. */
        private fun linkUrl(destination: String): String? {
            val url = destination.trim()
            if (url.startsWith("#")) return "#" + ANCHOR_PREFIX + url.substring(1)
            if (hasControlCharacter(url)) return null
            val scheme = schemeOf(url)
            if (scheme != null) return url.takeIf { scheme in LINK_SCHEMES }
            val file = relativeFile(url) ?: return null
            return if (isMarkdown(file.last())) references.documentUrl(file) else null
        }

        /** A picture kept in the document's folder or in the document itself; any other, its text. */
        private fun imageHtml(
            destination: String, description: String, title: String?, size: Map<String, String>
        ): String {
            val url = destination.trim()
            val source = if (DATA_IMAGE_PREFIXES.any { url.startsWith(it, ignoreCase = true) }) {
                url
            } else {
                relativeFile(url)
                    ?.takeIf { extensionOf(it.last()) in IMAGE_MIME_TYPES }
                    ?.let { references.imageUrl(it) }
            }
            return buildString {
                if (source == null) {
                    val text = description.ifBlank { url.substringBefore('?').substringAfterLast('/') }
                    append("<span class=\"om-image\">").append(escape(text)).append("</span>")
                    return@buildString
                }
                append("<img loading=\"lazy\" src=\"").append(escape(source))
                    .append("\" alt=\"").append(escape(description)).append('"')
                if (!title.isNullOrEmpty()) append(" title=\"").append(escape(title)).append('"')
                for ((name, value) in size) {
                    append(' ').append(name).append("=\"").append(escape(value)).append('"')
                }
                append('>')
            }
        }

        /**
         * HTML written in the document: the tags in [HTML_TAGS] without their attributes, links and
         * pictures under the same rules as Markdown's, and everything else as text.
         */
        private fun cleanHtml(html: String): String = buildString(html.length) {
            var i = 0
            while (i < html.length) {
                val ch = html[i]
                if (ch != '<') {
                    // An entity (&copy;) only ever is a character: it stays.
                    if (ch == '>') append("&gt;") else append(ch)
                    i++
                    continue
                }
                if (html.startsWith("<!--", i)) {
                    val end = html.indexOf("-->", i + 4)
                    i = if (end < 0) html.length else end + 3
                    continue
                }
                // A document full of tags that never end is not worth reading each of them.
                val tag = if (brokenTags < MAX_BROKEN_TAGS) HtmlTag.parse(html, i) else null
                if (tag == null) brokenTags++
                val clean = if (tag != null) cleanTag(tag) else null
                if (tag == null || clean == null) {
                    append("&lt;")
                    i++
                } else {
                    append(clean)
                    i = tag.end
                }
            }
        }

        private fun cleanTag(tag: HtmlTag): String? = when {
            tag.name in DROPPED_HTML_TAGS -> ""
            tag.name == "a" -> {
                val url = if (tag.isClosing) null else tag.attributes["href"]?.let { linkUrl(it) }
                when {
                    tag.isClosing -> "</a>"
                    url == null -> "<a>"
                    else -> "<a href=\"" + escape(context.encodeUrl(url)) + "\">"
                }
            }
            tag.name == "img" && !tag.isClosing -> imageHtml(
                tag.attributes["src"].orEmpty(), tag.attributes["alt"].orEmpty(), tag.attributes["title"],
                tag.attributes.filter { (name, value) ->
                    (name == "width" || name == "height") && SIZE.matches(value)
                }
            )
            tag.name !in HTML_TAGS -> null
            tag.isClosing -> "</${tag.name}>"
            else -> {
                val align = tag.attributes["align"]?.lowercase(Locale.ROOT)
                if (align in ALIGNMENTS) "<${tag.name} align=\"$align\">" else "<${tag.name}>"
            }
        }
    }

    /** One tag, read as a browser would: a `>` inside quotes does not end it. */
    private class HtmlTag(
        val name: String,
        val isClosing: Boolean,
        val attributes: Map<String, String>,
        val end: Int
    ) {
        companion object {
            /** Longer than any real one. */
            private const val MAX_LENGTH = 4096

            fun parse(html: String, start: Int): HtmlTag? {
                val limit = minOf(html.length, start + MAX_LENGTH)
                var i = start + 1
                val isClosing = i < limit && html[i] == '/'
                if (isClosing) i++
                val nameStart = i
                while (i < limit && isAsciiLetterOrDigit(html[i])) i++
                if (i == nameStart || !isAsciiLetter(html[nameStart])) return null
                val name = html.substring(nameStart, i).lowercase(Locale.ROOT)
                if (i < limit && !html[i].isWhitespace() && html[i] != '/' && html[i] != '>') return null
                val attributes = LinkedHashMap<String, String>()
                while (i < limit) {
                    val ch = html[i]
                    if (ch == '>') return HtmlTag(name, isClosing, attributes, i + 1)
                    if (ch.isWhitespace() || ch == '/') {
                        i++
                        continue
                    }
                    val attributeStart = i
                    i++
                    while (i < limit && !html[i].isWhitespace() && html[i] !in "/>=") i++
                    val attribute = html.substring(attributeStart, i).lowercase(Locale.ROOT)
                    while (i < limit && html[i].isWhitespace()) i++
                    var value = ""
                    if (i < limit && html[i] == '=') {
                        i++
                        while (i < limit && html[i].isWhitespace()) i++
                        if (i >= limit) return null
                        val quote = html[i]
                        if (quote == '"' || quote == '\'') {
                            val close = html.indexOf(quote, i + 1)
                            if (close < 0 || close >= limit) return null
                            value = html.substring(i + 1, close)
                            i = close + 1
                        } else {
                            val valueStart = i
                            while (i < limit && !html[i].isWhitespace() && html[i] != '>') i++
                            value = html.substring(valueStart, i)
                        }
                    }
                    if (attribute !in attributes) attributes[attribute] = value.replace("&amp;", "&")
                }
                return null
            }
        }
    }

    /**
     * The file a relative address names, as the names to follow from the document's folder; null
     * when it is not relative or leaves that folder.
     */
    fun relativeFile(url: String): List<String>? {
        if (hasControlCharacter(url) || schemeOf(url) != null) return null
        val path = url.substringBefore('#').substringBefore('?')
        if (path.isEmpty() || path.startsWith("/")) return null
        val names = ArrayList<String>()
        for (part in path.split('/')) {
            val name = percentDecode(part)
            when {
                name.isEmpty() || name == "." -> {}
                name == ".." -> {
                    if (names.isEmpty()) return null
                    names.removeAt(names.size - 1)
                }
                // Hidden separators: "..%2F", and the backslash of a Windows share.
                '/' in name || '\\' in name || hasControlCharacter(name) -> return null
                else -> names += name
            }
        }
        return names.takeIf { it.isNotEmpty() && !path.endsWith("/") }
    }

    /**
     * The scheme of an absolute address in lowercase, null for a relative one. Whatever comes
     * before a colon counts, even when it is not a valid scheme, so that it is never let through.
     */
    fun schemeOf(url: String): String? {
        val end = url.indexOfFirst { it == ':' || it == '/' || it == '?' || it == '#' }
        return if (end >= 0 && url[end] == ':') url.substring(0, end).lowercase(Locale.ROOT) else null
    }

    private fun plainText(node: Node): String = buildString { appendText(node) }

    private fun StringBuilder.appendText(node: Node) {
        when (node) {
            is Text -> append(node.literal)
            is Code -> append(node.literal)
            is SoftLineBreak, is HardLineBreak -> append(' ')
            else -> {
                var child = node.firstChild
                while (child != null) {
                    appendText(child)
                    child = child.next
                }
            }
        }
    }

    private fun percentDecode(text: String): String =
        if ('%' !in text) {
            text
        } else {
            try {
                URLDecoder.decode(text.replace("+", "%2B"), "UTF-8")
            } catch (_: IllegalArgumentException) {
                // "100%.png": a name with a percent sign of its own.
                text
            }
        }

    private fun hasControlCharacter(text: String) = text.any { it < ' ' || it == '\u007F' }

    private fun isAsciiLetter(ch: Char) = ch in 'a'..'z' || ch in 'A'..'Z'

    private fun isAsciiLetterOrDigit(ch: Char) = isAsciiLetter(ch) || ch in '0'..'9'

    private fun extensionOf(fileName: String) = fileName.substringAfterLast('.', "").lowercase(Locale.ROOT)

    private fun escape(text: String): String = buildString(text.length) {
        for (ch in text) {
            when (ch) {
                '&' -> append("&amp;")
                '<' -> append("&lt;")
                '>' -> append("&gt;")
                '"' -> append("&quot;")
                else -> append(ch)
            }
        }
    }

    /** Text and layout only: nothing here loads, runs or sends anything. */
    private val HTML_TAGS = setOf(
        "p", "div", "span", "center", "br", "hr", "blockquote", "pre", "code", "kbd", "samp", "var", "tt",
        "b", "strong", "i", "em", "u", "s", "strike", "del", "ins", "sub", "sup", "small", "big", "mark",
        "q", "cite", "abbr", "h1", "h2", "h3", "h4", "h5", "h6", "ul", "ol", "li", "dl", "dt", "dd",
        "table", "caption", "thead", "tbody", "tfoot", "tr", "th", "td", "details", "summary",
        "figure", "figcaption"
    )

    /** Wrappers whose content matters and they do not. */
    private val DROPPED_HTML_TAGS = setOf("picture", "source", "font", "section", "article")

    private val ALIGNMENTS = setOf("left", "center", "right")
    private const val MAX_BROKEN_TAGS = 1000
    private val SIZE = Regex("[0-9]{1,4}(px|%)?")

    /** The shape of the page; its colors come from the reading theme. */
    private const val PAGE_CSS =
        "body{font-family:sans-serif;line-height:1.6;margin:0 auto;padding:16px;max-width:48em;" +
            "overflow-wrap:break-word;word-wrap:break-word;}" +
            "h1,h2,h3,h4,h5,h6{line-height:1.3;margin:1.4em 0 .6em;}" +
            "body>:first-child{margin-top:0;}" +
            "h1{font-size:1.8em;}h2{font-size:1.45em;}h3{font-size:1.2em;}h4,h5,h6{font-size:1em;}" +
            "h1,h2{border-bottom:1px solid;padding-bottom:.25em;}" +
            "p,ul,ol,pre,table,blockquote{margin:0 0 1em;}ul,ol{padding-inline-start:1.6em;}" +
            "li>ul,li>ol{margin-bottom:0;}li>input[type=checkbox]{margin:0 .4em 0 0;}" +
            "img{max-width:100%;height:auto;vertical-align:middle;}" +
            "pre,code,kbd,samp,tt{font-family:monospace;font-size:.92em;}" +
            "code,kbd{padding:.1em .3em;border-radius:4px;}" +
            "pre{padding:12px;border-radius:8px;overflow-x:auto;line-height:1.45;}" +
            "pre code{padding:0;font-size:1em;}" +
            "blockquote{border-left:4px solid;padding:0 0 0 12px;}" +
            "table{display:block;overflow-x:auto;border-collapse:collapse;}" +
            "th,td{border:1px solid;padding:6px 10px;}" +
            "hr{border:0;height:1px;margin:1.6em 0;}" +
            ".om-image{border:1px dashed;border-radius:4px;padding:0 .4em;font-size:.9em;}"
}
