/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.viewer.dex

import org.junit.Assert.assertEquals
import org.junit.Test

class DexTranslationFilterTest {

    private fun assertText(vararg texts: String) =
        assertEquals("Hidden, but they are texts", emptyList<String>(), texts.filterNot { DexTranslationFilter.isTranslatable(it) })

    private fun assertTechnical(vararg texts: String) =
        assertEquals("Shown, but they are not texts", emptyList<String>(), texts.filter { DexTranslationFilter.isTranslatable(it) })

    @Test
    fun `phrases and labels of the interface are kept`() = assertText(
        "Save changes?",
        "Cancel",
        "Settings",
        "OK",
        "Loading...",
        "loading…",
        "Done!",
        "Email:",
        "Don't",
        "Sign-in",
        "Wi-Fi",
        "On/Off",
        "Play/Pause",
        "CREATE ACCOUNT",
        "The file could not be opened",
        "Turn on Wi-Fi to continue",
        "Visit https://example.org for more information",
        "Go to Settings -> Apps",
        "Really!?",
        "Line one\nLine two",
        "Delete from history",
        "Select a file from the list",
        "Audio/Video",
        "File:"
    )

    @Test
    fun `texts with format marks and inline HTML are kept`() = assertText(
        "Hello, %s!",
        "Error: %s",
        "%d items",
        "%1\$s of %2\$s copied",
        "{0} files deleted",
        "100% free",
        "<b>Warning:</b> this deletes everything",
        "<font color=\"#ff0000\">Expired</font>"
    )

    @Test
    fun `pieces that the code joins to a value are kept`() = assertText(" items", " files selected", "Version ", "Downloading ")

    @Test
    fun `other languages are kept`() = assertText(
        "设置",
        "确定要删除吗？",
        "%d天",
        "設定を保存しました",
        "저장",
        "Настройки",
        "отмена",
        "Сохранить изменения?",
        "¿Guardar los cambios?",
        "Configuración",
        "añadir",
        "Guardar cambios",
        "Não foi possível abrir",
        "Đã lưu",
        "الإعدادات",
        "การตั้งค่า",
        "да/нет"
    )

    @Test
    fun `empty strings symbols and numbers are hidden`() = assertTechnical(
        "", " ", "\n", "a", "X", "-", "...", " - ", ": ", "123", "3.14", "+34 600 000 000", "#FF00AA", "0x1F", "✓", "\u0001\u0002ab"
    )

    @Test
    fun `strings with only format marks are hidden`() = assertTechnical(
        "%s", "%1\$s: %2\$d", "{0}", "{0}, {1}", "%s/%s", "%d%%", "%02d:%02d", "\${name}", "%dx%d", "<b>%s</b>", "%.2f"
    )

    @Test
    fun `descriptors and names with dots are hidden`() = assertTechnical(
        "Lcom/example/Main;",
        "[Ljava/lang/String;",
        "(ILjava/lang/String;)V",
        "[I",
        "com.example.app",
        "com.example.app.MainActivity",
        "java.lang.String",
        "android.permission.CAMERA",
        "android.intent.action.VIEW",
        "android.hardware.camera2",
        "config.json"
    )

    @Test
    fun `addresses paths and MIME types are hidden`() = assertTechnical(
        "https://example.org/api",
        "http://",
        "content://com.example.provider/items",
        "file:///sdcard/a.txt",
        "market://details?id=com.example",
        "https://example.org/%s?q=%s",
        "mailto:a@example.org",
        "www.example.org",
        "/system/bin/su",
        "/system/bin/sh -c id",
        "/data/local/tmp/",
        "res/layout/main.xml",
        "assets/fonts",
        "../lib",
        "%s/files",
        "Europe/Madrid",
        "image/*",
        "application/json",
        "application/json; charset=utf-8",
        "text/plain"
    )

    @Test
    fun `tokens and identifiers are hidden`() = assertTechnical(
        "123e4567-e89b-12d3-a456-426614174000",
        "d41d8cd98f00b204e9800998ecf8427e",
        "SGVsbG8gV29ybGQhIFRoaXM=",
        "MIIBIjANBgkqhkiG9w0BAQEFAAOCAQ8AMIIBCgKCAQEA",
        "-----BEGIN PUBLIC KEY-----",
        "DE AD BE EF 01",
        "user_name",
        "API_KEY",
        "TIMEOUT",
        "userName",
        "MainActivity",
        "name",
        "getInstance",
        "read-only",
        "Content-Type",
        "AES/CBC/PKCS5Padding",
        "SHA-256",
        "utf-8",
        "user_%s"
    )

    @Test
    fun `SQL JSON XML and code are hidden`() = assertTechnical(
        "SELECT * FROM users WHERE id = ?",
        "select * from users",
        "CREATE TABLE IF NOT EXISTS items (_id INTEGER)",
        "DELETE FROM items",
        "UPDATE items SET name = 'a'",
        "PRAGMA foreign_keys = ON",
        "_id = ? AND type = ?",
        "id INTEGER PRIMARY KEY",
        "name LIKE ?",
        "{\"name\":\"value\"}",
        "[{\"a\":1}]",
        "<?xml version=\"1.0\" encoding=\"utf-8\"?>",
        "<string name=\"a\">Hello</string>",
        "</div>",
        "<br/>",
        "yyyy-MM-dd HH:mm:ss",
        "EEE, dd MMM yyyy HH:mm:ss 'GMT'",
        "[a-zA-Z0-9]+",
        "[а-яА-Я]+",
        "\\d+ \\w+",
        "precision mediump float;\nvoid main() {}",
        "User(name=",
        ", age=",
        "su -c",
        "pm install -r",
        "null cannot be cast to non-null type kotlin.String",
        "Mozilla/5.0 (Linux; Android 10) AppleWebKit/537.36 (KHTML, like Gecko)"
    )

    @Test
    fun `phrases made of identifiers are hidden and one identifier is allowed`() {
        assertTechnical("user_id created_at", "getName setName", "first_name, last_name, age")
        assertText("Could not open config.json, try again")
    }

    @Test
    fun `long and strange strings do not break it`() {
        assertTechnical("a".repeat(6000), "QUJD".repeat(1000), "'".repeat(60) + "yyX!Q", "\ud800abc def", "à".repeat(100))
        assertText("A long help text. ".repeat(200), "很".repeat(500))
    }
}
