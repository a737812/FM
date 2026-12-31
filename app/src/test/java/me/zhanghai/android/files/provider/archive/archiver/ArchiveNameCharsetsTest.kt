/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.provider.archive.archiver

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.nio.charset.Charset
import java.util.Locale

class ArchiveNameCharsetsTest {
    private fun assertReads(charset: String, vararg names: String, locales: List<String>) {
        val bytes = names.map { it.toByteArray(Charset.forName(charset)) }
        for (locale in locales) {
            val detected = ArchiveNameCharsets.detect(bytes, Locale.forLanguageTag(locale))!!
            assertEquals("$charset in $locale", names.toList(), bytes.map { it.toString(detected) })
        }
    }

    @Test
    fun chinese() {
        // The one of #50.
        assertReads("GBK", "2026年下半年全国大学英语四级考试准考证.pdf", locales = listOf("zh-CN", "en", "es", "ru"))
        assertReads("GBK", "新建文件夹/说明.txt", "新建文件夹/图片 1.png", locales = listOf("zh-CN", "en", "es"))
        assertReads("Big5", "繁體中文檔案/說明文件.txt", "繁體中文檔案/圖片.png", locales = listOf("zh-TW", "en"))
    }

    @Test
    fun japaneseAndKorean() {
        assertReads("Shift_JIS", "新しいフォルダー/テスト.txt", "写真のデータ.png", locales = listOf("ja", "en", "es"))
        assertReads("EUC-KR", "새 폴더/한국어 문서 파일.txt", locales = listOf("ko", "en"))
    }

    @Test
    fun russian() {
        val names = arrayOf("Новая папка/Документ.txt", "Новая папка/ПРОЧТИ МЕНЯ.txt")
        assertReads("IBM866", *names, locales = listOf("ru", "en", "zh-CN"))
        assertReads("windows-1251", *names, locales = listOf("ru", "en"))
    }

    @Test
    fun western() {
        val names = arrayOf("Canción española.mp3", "Año nuevo.txt")
        assertReads("IBM850", *names, locales = listOf("es", "en"))
        assertReads("windows-1252", *names, locales = listOf("es", "en"))
    }

    @Test
    fun utf8IsLeftAlone() {
        assertNull(ArchiveNameCharsets.detect(listOf("准考证.pdf".toByteArray(), "a.txt".toByteArray()), Locale.CHINA))
        assertNull(ArchiveNameCharsets.detect(emptyList(), Locale.CHINA))
    }
}
