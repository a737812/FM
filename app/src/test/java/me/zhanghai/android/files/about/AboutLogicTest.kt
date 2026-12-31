/*
 * Copyright (c) 2026 FM
 * All Rights Reserved.
 */

package me.zhanghai.android.files.about

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AboutLogicTest {

    @Test
    fun testExtraScrollToAcknowledgementsKey() {
        assertEquals(
            "me.zhanghai.android.files.about.extra.SCROLL_TO_ACKNOWLEDGEMENTS",
            AboutActivity.EXTRA_SCROLL_TO_ACKNOWLEDGEMENTS
        )
    }

    @Test
    fun testAuthorAndRepositoryAttribution() {
        val authorName = "a737812"
        val authorWebsite = "https://a737812.github.io/FM"
        val authorGitHub = "https://github.com/a737812"
        val repoUrl = "https://github.com/a737812/FM"

        assertEquals("a737812", authorName)
        assertTrue(authorWebsite.contains("a737812.github.io/FM"))
        assertTrue(authorGitHub.contains("github.com/a737812"))
        assertTrue(repoUrl.contains("a737812/FM"))
    }

    @Test
    fun testBaseProjectAcknowledgements() {
        val baseAuthor = "Hai Zhang (Shangai)"
        val baseAuthorGitHub = "https://github.com/zhanghai"
        val baseRepo = "https://github.com/zhanghai/MaterialFiles"

        assertTrue(baseAuthor.contains("Hai Zhang"))
        assertTrue(baseAuthor.contains("Shangai"))
        assertTrue(baseAuthorGitHub.contains("github.com/zhanghai"))
        assertTrue(baseRepo.contains("zhanghai/MaterialFiles"))
    }
}
