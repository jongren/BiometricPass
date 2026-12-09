package com.biometricpass.app.util

/**
 * Pure US-QWERTY USB HID Boot Keyboard report descriptor and ASCII-to-HID keycode mapper.
 * Kept Android-framework-free so every printable ASCII character mapping can be verified in JVM unit tests.
 */
object HidKeyMapper {

    const val MOD_NONE: Byte = 0x00
    const val MOD_LEFT_SHIFT: Byte = 0x02

    data class HidKeyStroke(
        val modifier: Byte,
        val usageId: Byte
    )

    /** Standard 8-byte key-up (all keys released) input report. */
    val KEY_UP_REPORT: ByteArray = ByteArray(8)

    /** Step 1 key demanded by macOS Keyboard Setup Assistant ("key to the right of Left Shift" = `'z'`). */
    val MAC_ANSI_IDENTIFY_Z: HidKeyStroke = HidKeyStroke(MOD_NONE, 0x1D)

    /** Step 2 key demanded by macOS Keyboard Setup Assistant ("key to the left of Right Shift" = `'/'`). */
    val MAC_ANSI_IDENTIFY_SLASH: HidKeyStroke = HidKeyStroke(MOD_NONE, 0x38)

    /**
     * Standard 63-byte USB HID Boot Keyboard Report Descriptor (Report ID = 0):
     * - Byte 0: 8 modifier bits (Left Ctrl .. Right GUI)
     * - Byte 1: Reserved (`0x00`)
     * - Bytes 2..7: Up to 6 simultaneous Keyboard/Keypad usage IDs (`0x00`..`0x65`)
     * - 1-byte LED output report (Num Lock .. Kana + 3-bit padding) so macOS & Windows recognize it as a full keyboard.
     */
    val REPORT_DESCRIPTOR: ByteArray = byteArrayOf(
        0x05.toByte(), 0x01.toByte(), // Usage Page (Generic Desktop)
        0x09.toByte(), 0x06.toByte(), // Usage (Keyboard)
        0xA1.toByte(), 0x01.toByte(), // Collection (Application)
        0x05.toByte(), 0x07.toByte(), //   Usage Page (Key Codes)
        0x19.toByte(), 0xE0.toByte(), //   Usage Minimum (224 - Left Control)
        0x29.toByte(), 0xE7.toByte(), //   Usage Maximum (231 - Right GUI)
        0x15.toByte(), 0x00.toByte(), //   Logical Minimum (0)
        0x25.toByte(), 0x01.toByte(), //   Logical Maximum (1)
        0x75.toByte(), 0x01.toByte(), //   Report Size (1)
        0x95.toByte(), 0x08.toByte(), //   Report Count (8)
        0x81.toByte(), 0x02.toByte(), //   Input (Data, Variable, Absolute) - Modifier byte
        0x95.toByte(), 0x01.toByte(), //   Report Count (1)
        0x75.toByte(), 0x08.toByte(), //   Report Size (8)
        0x81.toByte(), 0x01.toByte(), //   Input (Constant) - Reserved byte
        0x95.toByte(), 0x05.toByte(), //   Report Count (5)
        0x75.toByte(), 0x01.toByte(), //   Report Size (1)
        0x05.toByte(), 0x08.toByte(), //   Usage Page (LEDs)
        0x19.toByte(), 0x01.toByte(), //   Usage Minimum (1 - Num Lock)
        0x29.toByte(), 0x05.toByte(), //   Usage Maximum (5 - Kana)
        0x91.toByte(), 0x02.toByte(), //   Output (Data, Variable, Absolute) - LED report
        0x95.toByte(), 0x01.toByte(), //   Report Count (1)
        0x75.toByte(), 0x03.toByte(), //   Report Size (3)
        0x91.toByte(), 0x01.toByte(), //   Output (Constant) - LED padding
        0x95.toByte(), 0x06.toByte(), //   Report Count (6)
        0x75.toByte(), 0x08.toByte(), //   Report Size (8)
        0x15.toByte(), 0x00.toByte(), //   Logical Minimum (0)
        0x25.toByte(), 0x65.toByte(), //   Logical Maximum (101)
        0x05.toByte(), 0x07.toByte(), //   Usage Page (Key Codes)
        0x19.toByte(), 0x00.toByte(), //   Usage Minimum (0)
        0x29.toByte(), 0x65.toByte(), //   Usage Maximum (101)
        0x81.toByte(), 0x00.toByte(), //   Input (Data, Array) - Key arrays (6 bytes)
        0xC0.toByte()                 // End Collection
    )

    fun buildInputReport(stroke: HidKeyStroke): ByteArray = byteArrayOf(
        stroke.modifier,
        0x00,
        stroke.usageId,
        0x00,
        0x00,
        0x00,
        0x00,
        0x00
    )

    /**
     * Maps any printable US-ASCII character (`0x20`..`0x7E`), `\t`, or `\n` to its USB HID keystroke,
     * or returns `null` if the character cannot be typed directly on a US QWERTY layout.
     */
    fun mapChar(ch: Char): HidKeyStroke? = when (ch) {
        in 'a'..'z' -> HidKeyStroke(MOD_NONE, (0x04 + (ch - 'a')).toByte())
        in 'A'..'Z' -> HidKeyStroke(MOD_LEFT_SHIFT, (0x04 + (ch - 'A')).toByte())
        in '1'..'9' -> HidKeyStroke(MOD_NONE, (0x1E + (ch - '1')).toByte())
        '0' -> HidKeyStroke(MOD_NONE, 0x27)
        '\n' -> HidKeyStroke(MOD_NONE, 0x28) // Enter
        '\t' -> HidKeyStroke(MOD_NONE, 0x2B) // Tab
        ' ' -> HidKeyStroke(MOD_NONE, 0x2C)  // Space
        '!' -> HidKeyStroke(MOD_LEFT_SHIFT, 0x1E) // Shift + 1
        '@' -> HidKeyStroke(MOD_LEFT_SHIFT, 0x1F) // Shift + 2
        '#' -> HidKeyStroke(MOD_LEFT_SHIFT, 0x20) // Shift + 3
        '$' -> HidKeyStroke(MOD_LEFT_SHIFT, 0x21) // Shift + 4
        '%' -> HidKeyStroke(MOD_LEFT_SHIFT, 0x22) // Shift + 5
        '^' -> HidKeyStroke(MOD_LEFT_SHIFT, 0x23) // Shift + 6
        '&' -> HidKeyStroke(MOD_LEFT_SHIFT, 0x24) // Shift + 7
        '*' -> HidKeyStroke(MOD_LEFT_SHIFT, 0x25) // Shift + 8
        '(' -> HidKeyStroke(MOD_LEFT_SHIFT, 0x26) // Shift + 9
        ')' -> HidKeyStroke(MOD_LEFT_SHIFT, 0x27) // Shift + 0
        '-' -> HidKeyStroke(MOD_NONE, 0x2D)
        '_' -> HidKeyStroke(MOD_LEFT_SHIFT, 0x2D)
        '=' -> HidKeyStroke(MOD_NONE, 0x2E)
        '+' -> HidKeyStroke(MOD_LEFT_SHIFT, 0x2E)
        '[' -> HidKeyStroke(MOD_NONE, 0x2F)
        '{' -> HidKeyStroke(MOD_LEFT_SHIFT, 0x2F)
        ']' -> HidKeyStroke(MOD_NONE, 0x30)
        '}' -> HidKeyStroke(MOD_LEFT_SHIFT, 0x30)
        '\\' -> HidKeyStroke(MOD_NONE, 0x31)
        '|' -> HidKeyStroke(MOD_LEFT_SHIFT, 0x31)
        ';' -> HidKeyStroke(MOD_NONE, 0x33)
        ':' -> HidKeyStroke(MOD_LEFT_SHIFT, 0x33)
        '\'' -> HidKeyStroke(MOD_NONE, 0x34)
        '"' -> HidKeyStroke(MOD_LEFT_SHIFT, 0x34)
        '`' -> HidKeyStroke(MOD_NONE, 0x35)
        '~' -> HidKeyStroke(MOD_LEFT_SHIFT, 0x35)
        ',' -> HidKeyStroke(MOD_NONE, 0x36)
        '<' -> HidKeyStroke(MOD_LEFT_SHIFT, 0x36)
        '.' -> HidKeyStroke(MOD_NONE, 0x37)
        '>' -> HidKeyStroke(MOD_LEFT_SHIFT, 0x37)
        '/' -> HidKeyStroke(MOD_NONE, 0x38)
        '?' -> HidKeyStroke(MOD_LEFT_SHIFT, 0x38)
        else -> null
    }

    fun findUnsupportedChars(text: String): List<Char> {
        val unsupported = LinkedHashSet<Char>()
        for (ch in text) {
            if (mapChar(ch) == null) unsupported.add(ch)
        }
        return unsupported.toList()
    }

    fun mapText(text: String, appendEnter: Boolean = false): List<HidKeyStroke>? {
        if (text.isEmpty()) return emptyList()
        val strokes = ArrayList<HidKeyStroke>(text.length + if (appendEnter) 1 else 0)
        for (ch in text) {
            val mapped = mapChar(ch) ?: return null
            strokes.add(mapped)
        }
        if (appendEnter) {
            strokes.add(HidKeyStroke(MOD_NONE, 0x28))
        }
        return strokes
    }
}
