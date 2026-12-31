/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.extensions

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** Issue #35: Arabic and more languages to translate to. */
class OmTranslateLanguagesTest {
    private val languages = OmTranslateLanguages

    @Test
    fun arabicAndTheOtherRequestedLanguagesAreOffered() {
        val requested = listOf(
            "ar", "tr", "it", "pl", "uk", "hi", "th", "fa", "nl", "vi", "id", "ja", "ko", "fr", "de", "pt", "ru",
            "zh-CN", "es", "en"
        )
        assertEquals(requested.toSet(), languages.CODES.toSet())
        assertEquals("a language is offered twice", languages.CODES.size, languages.CODES.toSet().size)
        assertTrue("ar" in languages.optionsFor(null))
    }

    @Test
    fun aPhoneInArabicTranslatesToArabic() {
        assertEquals("ar", languages.resolve(null, "en", "ar"))
        assertEquals("ar", languages.resolve(null, "en", "ar-EG"))
        assertEquals("ar", languages.resolve("ar", "en", "es-ES"))
    }

    @Test
    fun eachOneIsShownWithItsOwnName() {
        assertEquals("العربية", languages.displayName("ar"))
        assertEquals("Türkçe", languages.displayName("tr"))
        assertEquals("Italiano", languages.displayName("it"))
        for (code in languages.CODES) assertTrue(code, languages.displayName(code).let { it.isNotEmpty() && it != code })
    }

    @Test
    fun theSettingsAddWhatThePackageDoesNotList() {
        val options = languages.settingOptions(listOf("en", "pt-BR", "sv"))
        // The package's own codes first and as they are, without a second Portuguese.
        assertEquals(listOf("en", "pt-BR", "sv"), options.take(3))
        assertTrue("ar" in options)
        assertTrue("pt" !in options)
        assertEquals(options.size, options.toSet().size)
    }

    @Test
    fun theBundledTranslatorOffersArabicInItsSettings() {
        val assets = listOf(File("src/main/assets"), File("app/src/main/assets")).first { it.isDirectory }
        val bundled = OmBundledPlugins.ALL.first { it.id == OmBundledPlugins.TRANSLATOR }
        val manifest = OmPackageSecurity.readPackage(File(assets, bundled.asset).readBytes(), bundled.sha256).plugin!!
        assertTrue(manifest.isTranslator)
        val setting = manifest.settings.first { it.key == "default_lang" }
        assertEquals(OmSettingType.SELECT, setting.type)
        assertTrue("ar" in languages.settingOptions(setting.options))
    }
}
