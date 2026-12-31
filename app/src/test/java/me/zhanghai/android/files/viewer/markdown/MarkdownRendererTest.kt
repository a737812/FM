/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.viewer.markdown

import me.zhanghai.android.files.viewer.html.HtmlReadingTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Issue #52: the Markdown preview, and what a file made to do harm gets out of it. */
class MarkdownRendererTest {

    private fun page(markdown: String, theme: HtmlReadingTheme = HtmlReadingTheme.LIGHT) =
        MarkdownRenderer.render(markdown, "id", "file.md", theme)

    private fun body(markdown: String): String =
        page(markdown).html.substringAfter("<body dir=\"auto\">").substringBeforeLast("</body>").trim()

    private fun assertContains(text: String, part: String) =
        assertTrue("<$part> not in: $text", part in text)

    @Test
    fun rendersTheUsualSyntax() {
        assertContains(body("# One *two*"), "<h1 id=\"user-content-one-two\">One <em>two</em></h1>")
        assertContains(body("- a\n- b"), "<li>a</li>")
        assertContains(body("1. a\n2. b"), "<ol>")
        assertContains(body("> quote"), "<blockquote>")
        assertContains(body("```kotlin\nval a = 1 < 2\n```"), "val a = 1 &lt; 2")
        assertContains(body("**b** `c` ~~d~~"), "<strong>b</strong> <code>c</code> <del>d</del>")
    }

    @Test
    fun rendersTablesAndTaskLists() {
        val table = body("| a | b |\n|---|:-:|\n| 1 | 2 |")
        assertContains(table, "<th>a</th>")
        assertContains(table, "<td>1</td>")
        val tasks = body("- [x] done\n- [ ] to do")
        assertEquals(2, Regex("<input[^>]*type=\"checkbox\"").findAll(tasks).count())
        assertEquals(1, Regex("<input[^>]*checked").findAll(tasks).count())
        assertEquals(2, Regex("<input[^>]*disabled").findAll(tasks).count())
    }

    @Test
    fun keepsLinksForOtherApps() {
        assertContains(body("[a](https://example.com/?a=1&b=2)"), "<a href=\"https://example.com/?a=1&amp;b=2\">a</a>")
        assertContains(body("See https://example.com."), "<a href=\"https://example.com\">https://example.com</a>.")
        assertContains(body("[a](mailto:a@example.com)"), "href=\"mailto:a@example.com\"")
    }

    @Test
    fun dropsLinksThatAreNotSafe() {
        val destinations = listOf(
            "javascript:alert(1)", "JaVaScRiPt:alert(1)", "java&#x73;cript:alert(1)", "java&#9;script:alert(1)",
            "&#1;javascript:alert(1)", "intent://x#Intent;scheme=http;end", "file:///sdcard/a.md",
            "content://settings/a.md", "data:text/html,x", "vbscript:x", "about:blank", "blob:x",
            "//example.com/a.md", "/etc/a.md", "../a.md", "a/../../b.md", "%2e%2e/a.md", "..%2Fa.md",
            "..%5Ca.md", "other.txt"
        )
        for (destination in destinations) {
            assertEquals(destination, "<p>x</p>", body("[x](<$destination>)"))
            val html = body("a <a href=\"$destination\">x</a>")
            assertFalse("$destination: $html", "href" in html)
        }
        assertFalse("href" in body("<javascript:alert(1)>"))
        assertFalse("href" in body("[x][r]\n\n[r]: javascript:alert(1)"))
    }

    @Test
    fun linksToMarkdownFilesNearby() {
        val page = page("[a](docs/Guide%20one.md#part) [b](./docs/../b.markdown)")
        assertContains(page.html, "href=\"https://openmanager.invalid/id/document/0\"")
        assertEquals(listOf("docs", "Guide one.md"), page.documentAt(page.baseUrl + "document/0"))
        assertEquals(listOf("b.markdown"), page.documentAt(page.baseUrl + "document/1"))
        assertNull(page.documentAt(page.baseUrl + "document/2"))
        assertNull(page.documentAt(page.baseUrl + "document/-1"))
        assertNull(page.imageAt(page.baseUrl + "document/0"))
        assertNull(page.documentAt("https://openmanager.invalid/other/document/0"))
    }

    @Test
    fun namesPicturesOfTheFolderOnly() {
        val page = page("![A \"b\"](img/a.png \"t\") ![](./img/a.png) ![](b.SVG?raw=true)")
        assertContains(page.html, "src=\"https://openmanager.invalid/id/image/0\" alt=\"A &quot;b&quot;\" title=\"t\"")
        assertEquals(listOf("img", "a.png"), page.imageAt(page.baseUrl + "image/0"))
        assertEquals(listOf("b.SVG"), page.imageAt(page.baseUrl + "image/1"))
        assertNull(page.imageAt(page.baseUrl + "image/2"))
        val outside = listOf(
            "https://example.com/a.png", "http://example.com/a.png", "//example.com/a.png", "/sdcard/a.png",
            "../a.png", "a/../../a.png", "file:///sdcard/a.png", "content://media/a.png", "%2e%2e/a.png",
            "..%2fa.png", "secret.txt", "data:text/html;base64,AAAA", "data:image/svg+xml;base64,AAAA"
        )
        for (destination in outside) {
            for (html in listOf(body("![alt]($destination)"), body("<img src='$destination' alt='alt'>"))) {
                assertFalse("$destination: $html", "<img" in html)
                assertContains(html, "<span class=\"om-image\">alt</span>")
            }
        }
        assertContains(body("![](data:image/png;base64,AAAA)"), "src=\"data:image/png;base64,AAAA\"")
    }

    @Test
    fun rebuildsTheHtmlInTheFile() {
        assertEquals("<p>a<br>b</p>", body("a<br/>b"))
        assertEquals("<p>a  b</p>", body("a <!-- hidden --> b"))
        assertContains(
            body("<p align=\"center\" style=\"x\" onclick=\"alert(1)\">\n<img src=\"logo.png\" width=\"120\" onerror='alert(1)'>\n</p>"),
            "<p align=\"center\">\n<img loading=\"lazy\" src=\"https://openmanager.invalid/id/image/0\" alt=\"\" width=\"120\">\n</p>"
        )
        assertContains(body("<details>\n<summary>S</summary>\n\ntext\n\n</details>"), "<details>\n<summary>S</summary>")
        assertContains(body("<a href='https://example.com'>x</a>"), "<a href=\"https://example.com\">x</a>")
    }

    @Test
    fun showsHarmfulHtmlAsText() {
        val harmful = listOf(
            "<script>alert(1)</script>", "<iframe src=\"https://example.com\"></iframe>",
            "<style>body{display:none}</style>", "<svg onload=alert(1)>", "<object data=x></object>",
            "<form action=\"https://example.com\"><input name=a></form>", "<base href=\"https://example.com/\">",
            "<meta http-equiv=\"refresh\" content=\"0;url=https://example.com\">", "<link rel=stylesheet href=x>",
            "<video src=x></video>", "</body>", "<math><mi>", "<scr<script>ipt>", "<ScRiPt>x</sCrIpT>"
        )
        val name = Regex("<(/?)(script|iframe|style|svg|object|form|input|base|meta|link|video|body|math|mi)", RegexOption.IGNORE_CASE)
        for (html in harmful) {
            for (markdown in listOf(html, "text $html")) {
                assertFalse("$markdown: ${body(markdown)}", name.containsMatchIn(body(markdown)))
            }
        }
        // No event handler survives on a tag that does.
        for (tag in listOf("p", "b", "details open ontoggle=alert(1)", "div", "img src=a.png")) {
            assertFalse(Regex("<[^>]*\\son\\w+=").containsMatchIn(body("$ <$tag onclick=\"alert(1)\" onmouseover=alert(1)>")))
        }
    }

    @Test
    fun theTitleAndCodeAreText() {
        val html = MarkdownRenderer.render("```<b>\n</code><script>\n```", "id", "</title><script>.md", HtmlReadingTheme.DARK).html
        assertFalse("<script" in html)
        assertContains(html, "<title>&lt;/title&gt;&lt;script&gt;.md</title>")
    }

    @Test
    fun thePageAllowsNoScriptsAndNoNetwork() {
        val html = page("x", HtmlReadingTheme.AMOLED).html
        assertContains(html, "default-src 'none'; img-src https://openmanager.invalid data:; style-src 'unsafe-inline'")
        assertTrue(html.indexOf("Content-Security-Policy") < html.indexOf("<style"))
        assertContains(html, "<style id=\"om-reading-theme\">")
        assertContains(html, "background-color:#000000!important")
    }

    @Test
    fun headingsHaveTheNamesTheirLinksUse() {
        val html = body("# Hello, World!\n# Hello, World!\n# \uD83D\uDE80 Features\n# Árbol ñ\n\n[a](#hello-world)")
        assertContains(html, "id=\"user-content-hello-world\"")
        assertContains(html, "id=\"user-content-hello-world-1\"")
        assertContains(html, "id=\"user-content--features\"")
        assertContains(html, "id=\"user-content-árbol-ñ\"")
        assertContains(html, "<a href=\"#user-content-hello-world\">a</a>")
    }

    @Test
    fun knowsMarkdownByItsName() {
        for (name in listOf("a.md", "README.MD", "b.markdown")) assertTrue(name, MarkdownRenderer.isMarkdown(name))
        for (name in listOf("md", "a.mdx", "a.md.txt", "a.html", "", null)) assertFalse("$name", MarkdownRenderer.isMarkdown(name))
    }

    /** Input made to be slow or to overflow the stack ends, and soon. */
    @Test(timeout = 60_000)
    fun hostileInputEnds() {
        val n = 20_000
        val inputs = listOf(
            "> ".repeat(n) + "x", "*a ".repeat(n), "[".repeat(n) + "x" + "](u)".repeat(n), "![".repeat(n),
            "<a ".repeat(n), "<a b=\"".repeat(n), "<!--".repeat(n), "a <b ".repeat(n), "<p>" + "<a b='".repeat(n),
            "- ".repeat(n), "`".repeat(n), "# a\n".repeat(n), "&#1;".repeat(n)
        )
        for (input in inputs) assertTrue(page(input).html.endsWith("</body></html>"))
    }
}
