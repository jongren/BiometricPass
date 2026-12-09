package com.biometricpass.app.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PcLoginAssistantTest {

    @Test
    fun `passphrase word list has over 500 distinct pure lowercase ASCII words`() {
        val words = PasswordGenerator.wordListForTest()
        assertTrue("Expected >= 500 words for strong passphrase entropy, got ${words.size}", words.size >= 500)
        assertEquals("Word list must contain zero duplicates", words.size, words.distinct().size)
        for (w in words) {
            assertTrue("Word '$w' must be 3..8 lowercase ASCII letters", w.length in 3..8 && w.all { it in 'a'..'z' })
        }
    }

    @Test
    fun `grouped and passphrase styles generate strong easy-to-type passwords across flag combinations`() {
        repeat(50) {
            val grouped = PasswordGenerator.generate(
                useUppercase = true,
                useLowercase = true,
                useDigits = true,
                style = PasswordGenStyle.GROUPED,
                groupOrWordCount = 4
            )
            // 4 groups of 4 chars separated by 3 hyphens -> 19 chars
            assertEquals(19, grouped.length)
            assertEquals(4, grouped.split('-').size)
            assertTrue(grouped.split('-').all { it.length == 4 })
            assertTrue(
                "Grouped password must avoid ambiguous chars: $grouped",
                PasswordGenerator.detectAmbiguousChars(grouped).isEmpty()
            )
            assertNull(
                "Grouped password must pass PasswordHealthAnalyzer",
                PasswordHealthAnalyzer.evaluateWeakReason(grouped)
            )

            // Fallback when all flags are false still generates a valid grouped password
            val minClampedGrouped = PasswordGenerator.generate(
                useUppercase = false,
                useLowercase = false,
                useDigits = false,
                style = PasswordGenStyle.GROUPED,
                groupOrWordCount = 1 // clamped to 3 -> 14 chars
            )
            assertEquals(14, minClampedGrouped.length)
            assertEquals(3, minClampedGrouped.split('-').size)

            val maxClampedGrouped = PasswordGenerator.generate(
                style = PasswordGenStyle.GROUPED,
                groupOrWordCount = 99 // clamped to 6 -> 29 chars
            )
            assertEquals(29, maxClampedGrouped.length)
            assertEquals(6, maxClampedGrouped.split('-').size)

            val phrase = PasswordGenerator.generate(
                useUppercase = true,
                useDigits = true,
                useSymbols = true,
                style = PasswordGenStyle.PASSPHRASE,
                groupOrWordCount = 4
            )
            assertTrue("Passphrase should have >= 18 chars: $phrase", phrase.length >= 18)
            assertTrue(phrase.any { it.isUpperCase() })
            assertTrue(phrase.any { it.isLowerCase() })
            assertTrue(phrase.any { it.isDigit() })
            assertTrue(phrase.any { !it.isLetterOrDigit() })
            assertNull(
                "Passphrase must pass PasswordHealthAnalyzer",
                PasswordHealthAnalyzer.evaluateWeakReason(phrase)
            )

            // Plain lowercase passphrase with minimum clamped word count (4 distinct words)
            val plainPhrase = PasswordGenerator.generate(
                useUppercase = false,
                useDigits = false,
                useSymbols = false,
                style = PasswordGenStyle.PASSPHRASE,
                groupOrWordCount = 2 // clamped to 4 distinct words
            )
            val phraseParts = plainPhrase.split('-')
            assertEquals(4, phraseParts.size)
            assertEquals("Passphrase words must not repeat", 4, phraseParts.distinct().size)
            assertNull(PasswordHealthAnalyzer.evaluateWeakReason(plainPhrase))
        }
    }

    @Test
    fun `splitIntoTypingChunks groups random strings by 4 and handles boundary inputs safely`() {
        assertTrue(PasswordGenerator.splitIntoTypingChunks("").isEmpty())
        assertEquals(
            listOf("k9#P", "vB8@", "qW2!", "mZ7$"),
            PasswordGenerator.splitIntoTypingChunks("k9#PvB8@qW2!mZ7$", chunkSize = 4)
        )
        assertEquals(
            listOf("a", "b", "c"),
            PasswordGenerator.splitIntoTypingChunks("abc", chunkSize = 0) // clamped to 1
        )
        assertEquals(
            listOf("k9pv-", "b8qw-", "2mz7-", "x4rt"),
            PasswordGenerator.splitIntoTypingChunks("k9pv-b8qw-2mz7-x4rt")
        )
        assertEquals(
            listOf("Maple-", "Tiger-", "Rocket-", "River-", "74!"),
            PasswordGenerator.splitIntoTypingChunks("Maple-Tiger-Rocket-River-74!")
        )
        // Edge-case hyphens (leading, trailing, consecutive, or >10 char segments) fall back to 4-char chunks
        assertEquals(listOf("-abc", "defg"), PasswordGenerator.splitIntoTypingChunks("-abcdefg", 4))
        assertEquals(listOf("abcd", "efg-"), PasswordGenerator.splitIntoTypingChunks("abcdefg-", 4))
        assertEquals(listOf("ab--", "cdef"), PasswordGenerator.splitIntoTypingChunks("ab--cdef", 4))
        assertEquals(
            listOf("1234", "5678", "9012", "-abc"),
            PasswordGenerator.splitIntoTypingChunks("123456789012-abc", 4)
        )
    }

    @Test
    fun `detectAmbiguousChars identifies all 6 look-alike characters including pipe`() {
        assertEquals(
            listOf('0', 'O', '1', 'l', 'I', '|'),
            PasswordGenerator.detectAmbiguousChars("a0bO1clId|0")
        )
        assertTrue(PasswordGenerator.detectAmbiguousChars("k9#PvB8@qW2!").isEmpty())
    }

    @Test
    fun `HidKeyMapper maps all 95 printable US-ASCII characters plus tab and enter without collision`() {
        assertEquals(63, HidKeyMapper.REPORT_DESCRIPTOR.size)

        val seenPairs = HashSet<HidKeyMapper.HidKeyStroke>()
        for (code in 0x20..0x7E) {
            val ch = code.toChar()
            val stroke = HidKeyMapper.mapChar(ch)
            assertNotNull("Printable ASCII '$ch' (0x${code.toString(16)}) must map to HID stroke", stroke)
            assertTrue(
                "Duplicate HID stroke for '$ch': $stroke",
                seenPairs.add(stroke!!)
            )
            val report = HidKeyMapper.buildInputReport(stroke)
            assertEquals(8, report.size)
            assertEquals(stroke.modifier, report[0])
            assertEquals(0.toByte(), report[1])
            assertEquals(stroke.usageId, report[2])
        }
        assertEquals(95, seenPairs.size)
        assertEquals(HidKeyMapper.HidKeyStroke(HidKeyMapper.MOD_NONE, 0x2B), HidKeyMapper.mapChar('\t'))
        assertEquals(HidKeyMapper.HidKeyStroke(HidKeyMapper.MOD_NONE, 0x28), HidKeyMapper.mapChar('\n'))
        assertEquals(HidKeyMapper.mapChar('z'), HidKeyMapper.MAC_ANSI_IDENTIFY_Z)
        assertEquals(HidKeyMapper.mapChar('/'), HidKeyMapper.MAC_ANSI_IDENTIFY_SLASH)
    }

    @Test
    fun `HidKeyMapper rejects non-ASCII characters cleanly and supports optional Enter`() {
        val sample = "Maple-Tiger-74!@#[]"
        val withoutEnter = HidKeyMapper.mapText(sample, appendEnter = false)
        val withEnter = HidKeyMapper.mapText(sample, appendEnter = true)
        assertNotNull(withoutEnter)
        assertNotNull(withEnter)
        assertEquals(sample.length, withoutEnter!!.size)
        assertEquals(sample.length + 1, withEnter!!.size)
        assertEquals(0x28.toByte(), withEnter.last().usageId)

        assertEquals(listOf('密', '！'), HidKeyMapper.findUnsupportedChars("abc密123！"))
        assertNull(HidKeyMapper.mapText("abc密123！"))
    }
}
