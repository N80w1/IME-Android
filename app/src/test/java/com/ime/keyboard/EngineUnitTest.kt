package com.ime.keyboard

import com.ime.keyboard.data.DictionaryDbHelper
import com.ime.keyboard.data.WordEntry
import com.ime.keyboard.engine.PinyinSyllableTable
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.ByteArrayInputStream

class EngineUnitTest {

    @Test
    fun testPinyinSegmentationAndManualApostrophe() {
        assertEquals(listOf("zhong", "guo"), PinyinSyllableTable.segment("zhongguo"))
        assertEquals(listOf("ni", "hao"), PinyinSyllableTable.segment("nihao"))
        assertEquals(listOf("xi", "an"), PinyinSyllableTable.segment("xi'an"))
        assertEquals(listOf("z", "g"), PinyinSyllableTable.segment("zg"))
        assertEquals(listOf("n", "h"), PinyinSyllableTable.segment("nh"))
        assertEquals(listOf("zh", "g"), PinyinSyllableTable.segment("zhg"))
        assertEquals(listOf("zhong", "g"), PinyinSyllableTable.segment("zhongg"))
        assertEquals(listOf("z", "guo"), PinyinSyllableTable.segment("zguo"))
        assertEquals(listOf("n", "hao"), PinyinSyllableTable.segment("nhao"))
        assertEquals(listOf("lve"), PinyinSyllableTable.segment("lue"))
        assertEquals(listOf("nve"), PinyinSyllableTable.segment("nue"))
        assertEquals("zhong'guo", PinyinSyllableTable.formatDisplay("zhongguo"))
    }

    @Test
    fun testInitialsAndMixedPinyinPattern() {
        assertEquals("zg", PinyinSyllableTable.extractInitialsFromSegments(listOf("zh", "g")))
        assertEquals("zg", PinyinSyllableTable.extractInitialsFromSegments(listOf("zhong", "g")))
        assertEquals("zg", PinyinSyllableTable.extractInitialsFromSegments(listOf("z", "guo")))
        assertEquals("nh", PinyinSyllableTable.extractInitialsFromSegments(listOf("n", "hao")))

        assertEquals("zhong g%", PinyinSyllableTable.buildMixedPinyinLikePattern(listOf("zhong", "g")))
        assertEquals("z% guo%", PinyinSyllableTable.buildMixedPinyinLikePattern(listOf("z", "guo")))
        assertEquals("zh% g%", PinyinSyllableTable.buildMixedPinyinLikePattern(listOf("zh", "g")))
        assertEquals("n% hao%", PinyinSyllableTable.buildMixedPinyinLikePattern(listOf("n", "hao")))
    }

    @Test
    fun testRawLengthForLettersWithApostrophe() {
        assertEquals(5, PinyinSyllableTable.rawLengthForLetters("zhongguo", 5))
        assertEquals(6, PinyinSyllableTable.rawLengthForLetters("zhong'guo", 5))
        assertEquals(3, PinyinSyllableTable.rawLengthForLetters("xi'an", 2))
    }

    @Test
    fun testSourcePriorityProtectsUserWords() {
        val userPri = DictionaryDbHelper.sourcePriority(WordEntry.SOURCE_USER)
        val importedPri = DictionaryDbHelper.sourcePriority(WordEntry.SOURCE_IMPORTED)
        val packPri = DictionaryDbHelper.sourcePriority(WordEntry.SOURCE_STOCK)
        val basePri = DictionaryDbHelper.sourcePriority(WordEntry.SOURCE_BASE)
        assertTrue(userPri > importedPri)
        assertTrue(importedPri > packPri)
        assertTrue(packPri > basePri)
    }

    @Test
    fun testFreqClampingAndLikeEscaping() {
        assertEquals(DictionaryDbHelper.MIN_FREQ, DictionaryDbHelper.clampFreq(-50))
        assertEquals(DictionaryDbHelper.MAX_FREQ, DictionaryDbHelper.clampFreq(999999))
        assertEquals(500, DictionaryDbHelper.clampFreq(500))
        assertEquals("100\\%\\_\\\\", DictionaryDbHelper.escapeLike("100%_\\"))
    }

    @Test
    fun testBoundedBytesRejectsOversizedInput() {
        val data = ByteArray(2048) { 'a'.code.toByte() }
        try {
            DictionaryDbHelper.readBoundedBytes(ByteArrayInputStream(data), maxBytes = 1024)
            fail("Expected IllegalArgumentException for oversized stream")
        } catch (expected: IllegalArgumentException) {
            assertTrue(expected.message.orEmpty().contains("大小限制"))
        }
    }

    @Test
    fun testWordLengthValidation() {
        assertTrue(DictionaryDbHelper.isValidWordAndPinyin("量化交易", "liang hua jiao yi"))
        assertFalse(DictionaryDbHelper.isValidWordAndPinyin("一二三四五六七八九十一二三四五六七", "yi"))
        assertFalse(DictionaryDbHelper.isValidWordAndPinyin("", "ni"))
    }
}
