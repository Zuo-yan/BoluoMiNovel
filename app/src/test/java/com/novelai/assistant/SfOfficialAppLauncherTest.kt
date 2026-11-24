package com.novelai.assistant

import com.novelai.assistant.data.sf.SfOfficialAppLauncher
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SfOfficialAppLauncherTest {

    @Test
    fun buildOfficialNovelUrl_parsesSfPrefixedBookId() {
        assertEquals(
            "https://book.sfacg.com/Novel/632673/",
            SfOfficialAppLauncher.buildOfficialNovelUrl("sf:632673")
        )
    }

    @Test
    fun buildOfficialNovelUrl_parsesPlainNumericBookIdWithWhitespace() {
        assertEquals(
            "https://book.sfacg.com/Novel/12345/",
            SfOfficialAppLauncher.buildOfficialNovelUrl("  12345  ")
        )
        assertEquals(
            "https://book.sfacg.com/Novel/9988/",
            SfOfficialAppLauncher.buildOfficialNovelUrl(" sf: 9988 ")
        )
    }

    @Test
    fun buildOfficialNovelUrl_rejectsLocalAndInvalidIds() {
        assertNull(SfOfficialAppLauncher.buildOfficialNovelUrl(""))
        assertNull(SfOfficialAppLauncher.buildOfficialNovelUrl("   "))
        assertNull(SfOfficialAppLauncher.buildOfficialNovelUrl("sf:"))
        assertNull(SfOfficialAppLauncher.buildOfficialNovelUrl("550e8400-e29b-41d4-a716-446655440000"))
        assertNull(SfOfficialAppLauncher.buildOfficialNovelUrl("sf:123/evil"))
        assertNull(SfOfficialAppLauncher.buildOfficialNovelUrl("fq:123456"))
    }
}
