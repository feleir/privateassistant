package dev.privateassistant.casambi

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class UnitStateCodecTest {
    private fun control(type: UnitControlType, offset: Int, length: Int, default: Int = 0, min: Int? = null, max: Int? = null) =
        UnitControl(type, offset, length, default, readonly = false, min = min, max = max)

    private fun unit(type: UnitType) = CasambiUnit(1, "uuid", "00:00:00:00:00:00", "dummy", "0", type)

    @Test
    fun unknownControlsArePreserved() {
        // wireless switch from the reference tests: state d5 00 15, both controls unknown
        val type = UnitType(13180, "switch", "unknown", "", 3, listOf(control(UnitControlType.UNKNOWN, 0, 8), control(UnitControlType.UNKNOWN, 8, 16)))
        val state = UnitStateCodec.decode(type, UnitStateCodec.merge(type, null, hex("d50015")), false)
        assertEquals(listOf(UnknownControlValue(0, 8, 0xD5), UnknownControlValue(8, 16, 0x1500)), state.unknownControls)
        assertEquals("d50015", state.raw!!.toHex())
    }

    @Test
    fun partialUpdatesMergeIntoPreviousState() {
        val type = UnitType(1, "test", "test", "", 2, listOf(control(UnitControlType.DIMMER, 0, 8), control(UnitControlType.WHITE, 8, 8)))
        var raw = UnitStateCodec.merge(type, null, bytes(0x33), 0)
        var s = UnitStateCodec.decode(type, raw, false)
        assertEquals(0x33, s.dimmer)
        assertEquals(0x00, s.white)

        raw = UnitStateCodec.merge(type, raw, bytes(0x99), 1)
        s = UnitStateCodec.decode(type, raw, false)
        assertEquals(0x33, s.dimmer)
        assertEquals(0x99, s.white)

        raw = UnitStateCodec.merge(type, raw, bytes(0x10), 0)
        s = UnitStateCodec.decode(type, raw, false)
        assertEquals(0x10, s.dimmer)
        assertEquals(0x99, s.white)
    }

    @Test
    fun firstPartialUpdateStartsFromFixtureDefaults() {
        val type = UnitType(1, "t", "t", "", 2, listOf(control(UnitControlType.DIMMER, 0, 8), control(UnitControlType.WHITE, 8, 8, default = 0x7F)))
        assertEquals("337f", UnitStateCodec.merge(type, null, bytes(0x33)).toHex())
        // over-long updates are clipped to the state length
        assertEquals("0102", UnitStateCodec.merge(type, null, bytes(1, 2, 3, 4)).toHex())
    }

    @Test
    fun rawRgbOnClassicGradeZero() {
        // 12 bit packed RGB, 4 bits per component, lowest bits = R: 0x00F -> pure red
        val type = UnitType(2, "rgb-test", "test", "", 2, listOf(control(UnitControlType.RGB, 0, 12)))
        assertEquals(Rgb(255, 0, 0), UnitStateCodec.decode(type, hex("0f00"), rawRgb = true).rgb)
        assertEquals("0f00", UnitStateCodec.encode(type, UnitState(rgb = Rgb(255, 0, 0)), rawRgb = true).toHex())
        assertEquals("f000", UnitStateCodec.encode(type, UnitState(rgb = Rgb(0, 255, 0)), rawRgb = true).toHex())
        assertEquals("000f", UnitStateCodec.encode(type, UnitState(rgb = Rgb(0, 0, 255)), rawRgb = true).toHex())
    }

    @Test
    fun hueSaturationRgb() {
        // 18 bits: 10 bit hue (upper), 8 bit saturation (lower)
        val type = UnitType(3, "hs", "t", "", 3, listOf(control(UnitControlType.RGB, 0, 18)))
        // green: hue 1/3 -> round(1023/3) = 341 = 0x155, sat 255 -> (0x155 << 8) | 0xff = 0x155ff, little endian
        val raw = UnitStateCodec.encode(type, UnitState(rgb = Rgb(0, 255, 0)), rawRgb = false)
        assertEquals("ff5501", raw.toHex())
        assertEquals(Rgb(0, 255, 0), UnitStateCodec.decode(type, raw, false).rgb)
        // white has no hue: the reference encodes hue 0.5
        assertEquals("000002", UnitStateCodec.encode(type, UnitState(rgb = Rgb(255, 255, 255)), false).toHex())
        assertEquals(Rgb(255, 255, 255), UnitStateCodec.decode(type, hex("000002"), false).rgb)
    }

    @Test
    fun hsValuesMatchPythonColorsys() {
        // (hue * 1023, sat * 255) rounded, computed with Python's colorsys
        fun hs(rgb: Rgb) = rgb.toHs().let { (h, s) -> Math.rint(h * 1023).toInt() to Math.rint(s * 255).toInt() }
        assertEquals(86 to 255, hs(Rgb(255, 128, 0)))
        assertEquals(341 to 255, hs(Rgb(0, 255, 0)))
        assertEquals(512 to 0, hs(Rgb(255, 255, 255)))
        assertEquals(597 to 170, hs(Rgb(10, 20, 30)))
        assertEquals(852 to 255, hs(Rgb(255, 0, 255)))
    }

    @Test
    fun temperatureUsesControlRange() {
        val type = UnitType(4, "tw", "t", "", 2, listOf(control(UnitControlType.DIMMER, 0, 8), control(UnitControlType.TEMPERATURE, 8, 8, min = 2700, max = 6000)))
        assertEquals("80ff", UnitStateCodec.encode(type, UnitState(dimmer = 0x80, temperature = 9000), false).toHex()) // clamped
        assertEquals("0000", UnitStateCodec.encode(type, UnitState(dimmer = 0, temperature = 1000), false).toHex())
        val mid = UnitStateCodec.encode(type, UnitState(temperature = 4350), false)
        assertEquals(127, mid[1].toInt()) // 255 * 1650 // 3300
        val s = UnitStateCodec.decode(type, hex("ff7f"), false)
        assertEquals(255, s.dimmer)
        assertEquals(4343, s.temperature) // int(127 / 255 * 3300 + 2700)
        assertEquals(2700, unit(type).minColorTemperature)
        assertEquals(6000, unit(type).maxColorTemperature)
        // without a range the temperature cannot be decoded
        val noRange = UnitType(5, "tw", "t", "", 1, listOf(control(UnitControlType.TEMPERATURE, 0, 8)))
        assertNull(UnitStateCodec.decode(noRange, hex("80"), false).temperature)
    }

    @Test
    fun controlsThatAreNotByteAligned() {
        // 4 bit dimmer at bit 0, on/off at bit 4, 10 bit vertical at bit 6 (spans bytes 0..1), xy 2x11 bits at bit 16
        val type = UnitType(
            6, "odd", "t", "", 5,
            listOf(
                control(UnitControlType.DIMMER, 0, 4),
                control(UnitControlType.ONOFF, 4, 1),
                control(UnitControlType.VERTICAL, 6, 10),
                control(UnitControlType.XY, 16, 22),
                control(UnitControlType.COLORSOURCE, 38, 2),
            ),
        )
        val state = UnitState(dimmer = 255, onOff = true, vertical = 255, xy = Xy(1.0, 0.0), colorSource = ColorSource.XY)
        val raw = UnitStateCodec.encode(type, state, false)
        // dimmer 0xF | onoff 1<<4 | vertical 0x3FF << 6 ; xy = 0x7FF << 11 at bit 16; colour source 2 at bit 38
        assertEquals("dfff00f8bf", raw.toHex())
        val back = UnitStateCodec.decode(type, raw, false)
        assertEquals(255, back.dimmer)
        assertEquals(true, back.onOff)
        assertEquals(255, back.vertical)
        assertEquals(Xy(1.0, 0.0), back.xy)
        assertEquals(ColorSource.XY, back.colorSource)
    }

    @Test
    fun scaling() {
        assertEquals(15, UnitStateCodec.scaleU8ToBits(255, 4))
        assertEquals(8, UnitStateCodec.scaleU8ToBits(128, 4))
        assertEquals(200, UnitStateCodec.scaleU8ToBits(200, 8))
        assertEquals(255, UnitStateCodec.scaleBitsToU8(15, 4))
        assertEquals(255, UnitStateCodec.scaleBitsToU8(1023, 10))
        assertEquals(0, UnitStateCodec.scaleBitsToU8(0, 10))
    }

    @Test
    fun isOnTakesControlsIntoAccount() {
        val dimmable = UnitType(1, "d", "t", "", 1, listOf(control(UnitControlType.DIMMER, 0, 8)))
        val onOff = UnitType(2, "o", "t", "", 1, listOf(control(UnitControlType.ONOFF, 0, 1)))
        val other = UnitType(3, "x", "t", "", 1, emptyList())
        assertFalse(unit(dimmable).copy(on = true, state = UnitState(dimmer = 0)).isOn)
        assertTrue(unit(dimmable).copy(on = true, state = UnitState(dimmer = 1)).isOn)
        assertFalse(unit(dimmable).copy(on = false, state = UnitState(dimmer = 200)).isOn)
        assertTrue(unit(onOff).copy(on = true, state = UnitState(onOff = true)).isOn)
        assertFalse(unit(onOff).copy(on = true, state = UnitState(onOff = false)).isOn)
        assertTrue(unit(other).copy(on = true).isOn)
        assertTrue(unit(dimmable).supportsDimmer)
        assertFalse(unit(dimmable).supportsRgb)
    }
}
