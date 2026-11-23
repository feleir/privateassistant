package dev.privateassistant.casambi

import java.lang.Math.rint

/** Which firmware family a connection speaks. Detected automatically while connecting. */
enum class CasambiProtocol { EVOLUTION, CLASSIC }

/** The kinds of controls a fixture can expose (names match the cloud's fixture description). */
enum class UnitControlType {
    /** Brightness. */
    DIMMER,

    /** Amount of white. */
    WHITE,

    /** Colour (hue/saturation on Evolution, raw RGB on some Classic networks). */
    RGB,

    /** Plain on/off. */
    ONOFF,

    /** Colour temperature in Kelvin, see [UnitControl.min] / [UnitControl.max]. */
    TEMPERATURE,

    /** Balance between upper and lower light source. */
    VERTICAL,

    /** Selects between temperature / RGB / XY colour source. */
    COLORSOURCE,

    /** CIE xy colour. */
    XY,

    /** Generic slider. */
    SLIDER,

    /** A read-only sensor value. */
    SENSOR,

    /** Present in the fixture description but not understood by this module. */
    UNKNOWN,
}

enum class ColorSource(val value: Int) { TEMPERATURE(0), RGB(1), XY(2) }

/**
 * One control of a fixture type. [offset] and [length] are in bits inside the unit's state blob.
 * [min]/[max] are only set for controls that have a range (colour temperature in Kelvin).
 */
data class UnitControl(
    val type: UnitControlType,
    val offset: Int,
    val length: Int,
    val default: Int,
    val readonly: Boolean,
    val min: Int? = null,
    val max: Int? = null,
)

/** Fixture description fetched from the cloud (`/fixture/{id}`), cached in the [CasambiStore]. */
data class UnitType(
    val id: Int,
    val model: String,
    val manufacturer: String,
    val mode: String,
    val stateLength: Int,
    val controls: List<UnitControl>,
) {
    fun control(type: UnitControlType): UnitControl? = controls.firstOrNull { it.type == type }
    fun supports(type: UnitControlType): Boolean = control(type) != null
}

data class Rgb(val r: Int, val g: Int, val b: Int) {
    init {
        require(r in 0..255 && g in 0..255 && b in 0..255) { "RGB components must be in 0..255" }
    }

    /** Hue in [0,1) and saturation in [0,1]; black/white/grey map to hue 0.5 like the reference. */
    fun toHs(): Pair<Double, Double> {
        val (h0, s, _) = ColorMath.rgbToHsv(r / 255.0, g / 255.0, b / 255.0)
        var h = h0 % 1.0
        if (h == 0.0 && s == 0.0) h = 0.5
        return h to s
    }

    companion object {
        fun fromHs(h: Double, s: Double): Rgb {
            val (r, g, b) = ColorMath.hsvToRgb(h, s, 1.0)
            return Rgb(rint(r * 255).toInt(), rint(g * 255).toInt(), rint(b * 255).toInt())
        }
    }
}

data class Xy(val x: Double, val y: Double) {
    init {
        require(x in 0.0..1.0 && y in 0.0..1.0) { "xy coordinates must be in 0.0..1.0" }
    }
}

/** An unrecognised control value: bit [offset], bit [length] and the raw integer [value]. */
data class UnknownControlValue(val offset: Int, val length: Int, val value: Long)

/**
 * Parsed state of a unit. Every field is `null` when the unit's fixture has no such control.
 * All 8-bit values are scaled to 0..255 regardless of the on-wire resolution.
 */
data class UnitState(
    val dimmer: Int? = null,
    val vertical: Int? = null,
    val rgb: Rgb? = null,
    val white: Int? = null,
    /** Colour temperature in Kelvin. */
    val temperature: Int? = null,
    val colorSource: ColorSource? = null,
    val xy: Xy? = null,
    val slider: Int? = null,
    val onOff: Boolean? = null,
    /** Full-length raw state blob the fields were decoded from. */
    val raw: ByteArray? = null,
    val unknownControls: List<UnknownControlValue> = emptyList(),
) {
    override fun equals(other: Any?): Boolean =
        other is UnitState && dimmer == other.dimmer && vertical == other.vertical && rgb == other.rgb &&
            white == other.white && temperature == other.temperature && colorSource == other.colorSource &&
            xy == other.xy && slider == other.slider && onOff == other.onOff &&
            (raw?.contentEquals(other.raw) ?: (other.raw == null)) && unknownControls == other.unknownControls

    override fun hashCode(): Int =
        listOf(dimmer, vertical, rgb, white, temperature, colorSource, xy, slider, onOff, raw?.contentHashCode(), unknownControls).hashCode()
}

/**
 * Immutable snapshot of a unit (luminaire, switch, sensor...) of the network.
 *
 * @property id the unit's id inside the network (`deviceID`), used as command target.
 * @property address the unit's own Bluetooth MAC address as reported by the cloud.
 * @property online whether the network currently reaches the unit. `false` until the first state
 *   notification arrives and again after a disconnect.
 * @property on the raw "on" flag of the last state notification. Prefer [isOn].
 * @property state last known state, `null` until the first state notification arrives.
 */
data class CasambiUnit(
    val id: Int,
    val uuid: String,
    val address: String,
    val name: String,
    val firmwareVersion: String,
    val type: UnitType,
    val state: UnitState? = null,
    val on: Boolean = false,
    val online: Boolean = false,
) {
    /** Whether the light is actually lit (takes dimmer / on-off controls into account). */
    val isOn: Boolean
        get() {
            val s = state
            if (type.supports(UnitControlType.ONOFF) && s != null) return on && s.onOff == true
            if (type.supports(UnitControlType.DIMMER) && s != null) return on && (s.dimmer ?: 0) > 0
            return on
        }

    val supportsDimmer: Boolean get() = type.supports(UnitControlType.DIMMER)
    val supportsOnOff: Boolean get() = type.supports(UnitControlType.ONOFF)
    val supportsWhite: Boolean get() = type.supports(UnitControlType.WHITE)
    val supportsColorTemperature: Boolean get() = type.supports(UnitControlType.TEMPERATURE)
    val supportsRgb: Boolean get() = type.supports(UnitControlType.RGB)
    val supportsXy: Boolean get() = type.supports(UnitControlType.XY)
    val supportsVertical: Boolean get() = type.supports(UnitControlType.VERTICAL)
    val supportsSlider: Boolean get() = type.supports(UnitControlType.SLIDER)

    /** Lowest supported colour temperature in Kelvin, if the unit has such a control. */
    val minColorTemperature: Int? get() = type.control(UnitControlType.TEMPERATURE)?.min

    /** Highest supported colour temperature in Kelvin, if the unit has such a control. */
    val maxColorTemperature: Int? get() = type.control(UnitControlType.TEMPERATURE)?.max
}

data class CasambiGroup(val id: Int, val name: String, val unitIds: List<Int>)

data class CasambiScene(val id: Int, val name: String)

/** Static description of a network as stored in the cloud. */
data class CasambiNetworkInfo(
    /** Lower-case MAC of the network without separators; the key under which everything is cached. */
    val uuid: String,
    /** Cloud id of the network. */
    val id: String,
    val name: String,
    val revision: Int,
    /** `protocolVersion` of the cloud profile. Below 10 means Classic firmware. */
    val protocolVersion: Int,
    val grade: Int?,
    val groups: List<CasambiGroup>,
    val scenes: List<CasambiScene>,
)

/** What a command is addressed to. */
sealed interface CasambiTarget {
    data class Unit(val id: Int) : CasambiTarget
    data class Group(val id: Int) : CasambiTarget

    /** Every unit of the network. */
    data object Network : CasambiTarget
}

internal object ColorMath {
    /** Port of Python's `colorsys.rgb_to_hsv`. */
    fun rgbToHsv(r: Double, g: Double, b: Double): Triple<Double, Double, Double> {
        val maxc = maxOf(r, g, b)
        val minc = minOf(r, g, b)
        val range = maxc - minc
        if (minc == maxc) return Triple(0.0, 0.0, maxc)
        val s = range / maxc
        val rc = (maxc - r) / range
        val gc = (maxc - g) / range
        val bc = (maxc - b) / range
        var h = when (maxc) {
            r -> bc - gc
            g -> 2.0 + rc - bc
            else -> 4.0 + gc - rc
        }
        h = (h / 6.0).mod(1.0)
        return Triple(h, s, maxc)
    }

    /** Port of Python's `colorsys.hsv_to_rgb`. */
    fun hsvToRgb(h: Double, s: Double, v: Double): Triple<Double, Double, Double> {
        if (s == 0.0) return Triple(v, v, v)
        val i0 = (h * 6.0).toInt()
        val f = h * 6.0 - i0
        val p = v * (1.0 - s)
        val q = v * (1.0 - s * f)
        val t = v * (1.0 - s * (1.0 - f))
        return when (i0.mod(6)) {
            0 -> Triple(v, t, p)
            1 -> Triple(q, v, p)
            2 -> Triple(p, v, t)
            3 -> Triple(p, q, v)
            4 -> Triple(t, p, v)
            else -> Triple(v, p, q)
        }
    }
}

/** Packs / unpacks the bit-packed unit state blob. Port of `Unit.getStateAsBytes` / `setStateFromBytes`. */
internal object UnitStateCodec {
    private const val RGB_RESOLUTION = 8

    fun scaleU8ToBits(valueU8: Int, bits: Int): Long {
        if (bits <= 0) return 0
        val mask = (1L shl bits) - 1
        if (mask == 0xFFL) return (valueU8 and 0xFF).toLong()
        return (valueU8 * mask + 127) / 255
    }

    fun scaleBitsToU8(valueBits: Long, bits: Int): Int {
        if (bits <= 0) return 0
        val mask = (1L shl bits) - 1
        val v = valueBits and mask
        if (mask == 0xFFL) return v.toInt()
        return ((v * 255 + mask / 2) / mask).toInt()
    }

    private fun rawRgbApplies(rawRgb: Boolean, c: UnitControl) =
        rawRgb && c.length % 3 == 0 && c.length / 3 <= RGB_RESOLUTION

    /**
     * @param rawRgb interpret RGB controls as packed R/G/B components instead of hue/saturation
     *   (Classic networks with grade 0).
     */
    fun encode(type: UnitType, state: UnitState, rawRgb: Boolean): ByteArray {
        val res = ByteArray(maxOf(type.stateLength, 0))
        for (c in type.controls) {
            val scaled: Long = when {
                c.type == UnitControlType.DIMMER && state.dimmer != null -> scaleU8ToBits(state.dimmer, c.length)
                c.type == UnitControlType.VERTICAL && state.vertical != null -> scaleU8ToBits(state.vertical, c.length)
                c.type == UnitControlType.RGB && state.rgb != null -> {
                    if (rawRgbApplies(rawRgb, c)) {
                        val compLen = c.length / 3
                        val mask = (1L shl compLen) - 1
                        val r = scaleU8ToBits(state.rgb.r, compLen) and mask
                        val g = scaleU8ToBits(state.rgb.g, compLen) and mask
                        val b = scaleU8ToBits(state.rgb.b, compLen) and mask
                        r or (g shl compLen) or (b shl (compLen * 2))
                    } else {
                        val hueLen = (c.length * 10) / 18
                        val hueMask = (1L shl hueLen) - 1
                        val satLen = c.length - hueLen
                        val satMask = (1L shl satLen) - 1
                        val (h, s) = state.rgb.toHs()
                        ((rint(h * hueMask).toLong() and hueMask) shl satLen) + (rint(s * satMask).toLong() and satMask)
                    }
                }
                c.type == UnitControlType.WHITE && state.white != null -> scaleU8ToBits(state.white, c.length)
                c.type == UnitControlType.TEMPERATURE && state.temperature != null &&
                    c.min != null && c.min != 0 && c.max != null && c.max != 0 && c.max != c.min -> {
                    val clamped = minOf(c.max, maxOf(c.min, state.temperature))
                    val mask = (1L shl c.length) - 1
                    Math.floorDiv(mask * (clamped - c.min), (c.max - c.min).toLong())
                }
                c.type == UnitControlType.COLORSOURCE && state.colorSource != null -> state.colorSource.value.toLong()
                c.type == UnitControlType.XY && state.xy != null -> {
                    val coordLen = c.length / 2
                    val mask = (1L shl coordLen) - 1
                    (rint(state.xy.x * mask).toLong() shl coordLen) or rint(state.xy.y * mask).toLong()
                }
                c.type == UnitControlType.SLIDER && state.slider != null -> scaleU8ToBits(state.slider, c.length)
                c.type == UnitControlType.ONOFF && state.onOff != null -> if (state.onOff) 1 else 0
                else -> c.default.toLong()
            }
            if (c.length <= 0 || c.length > 56 || c.offset < 0) continue
            val shifted = (scaled and ((1L shl c.length) - 1)) shl (c.offset % 8)
            val byteLen = (c.length + c.offset % 8 - 1) / 8 + 1
            for (i in 0 until byteLen) {
                val idx = c.offset / 8 + i
                if (idx >= res.size) break
                res[idx] = (res[idx].toInt() or ((shifted ushr (8 * i)) and 0xFF).toInt()).toByte()
            }
        }
        return res
    }

    /**
     * Merges a (possibly partial) state update into the previous full-length blob. Without a previous
     * blob the fixture defaults are used as a base, as the reference does.
     */
    fun merge(type: UnitType, previous: ByteArray?, value: ByteArray, byteOffset: Int = 0, rawRgb: Boolean = false): ByteArray {
        val fullLen = maxOf(type.stateLength, 0)
        val off = byteOffset.coerceIn(0, fullLen)
        val merged = if (previous != null && previous.size == fullLen) previous.copyOf() else encode(type, UnitState(), rawRgb)
        val end = minOf(off + value.size, fullLen)
        if (end > off) System.arraycopy(value, 0, merged, off, end - off)
        return merged
    }

    fun decode(type: UnitType, raw: ByteArray, rawRgb: Boolean): UnitState {
        var dimmer: Int? = null
        var vertical: Int? = null
        var rgb: Rgb? = null
        var white: Int? = null
        var temperature: Int? = null
        var colorSource: ColorSource? = null
        var xy: Xy? = null
        var slider: Int? = null
        var onOff: Boolean? = null
        val unknown = ArrayList<UnknownControlValue>()

        for (c in type.controls) {
            if (c.length <= 0 || c.length > 56 || c.offset < 0) continue
            val byteLen = (c.length + c.offset % 8 - 1) / 8 + 1
            var v = 0L
            for (i in 0 until byteLen) {
                val idx = c.offset / 8 + i
                if (idx >= raw.size) break
                v = v or ((raw[idx].toLong() and 0xFF) shl (8 * i))
            }
            v = (v ushr (c.offset % 8)) and ((1L shl c.length) - 1)

            when (c.type) {
                UnitControlType.DIMMER -> dimmer = scaleBitsToU8(v, c.length)
                UnitControlType.VERTICAL -> vertical = scaleBitsToU8(v, c.length)
                UnitControlType.RGB -> {
                    rgb = if (rawRgbApplies(rawRgb, c)) {
                        val compLen = c.length / 3
                        val mask = (1L shl compLen) - 1
                        Rgb(
                            scaleBitsToU8(v and mask, compLen),
                            scaleBitsToU8((v ushr compLen) and mask, compLen),
                            scaleBitsToU8((v ushr (2 * compLen)) and mask, compLen),
                        )
                    } else {
                        val hueLen = (c.length * 10) / 18
                        val hueMask = (1L shl hueLen) - 1
                        val satLen = c.length - hueLen
                        val satMask = (1L shl satLen) - 1
                        if (hueMask == 0L || satMask == 0L) null
                        else Rgb.fromHs((v ushr satLen).toDouble() / hueMask, (v and satMask).toDouble() / satMask)
                    }
                }
                UnitControlType.WHITE -> white = scaleBitsToU8(v, c.length)
                UnitControlType.TEMPERATURE -> {
                    if (c.min != null && c.min != 0 && c.max != null && c.max != 0) {
                        val range = c.max - c.min
                        val mask = (1L shl c.length) - 1
                        temperature = ((v.toDouble() / mask) * range + c.min).toInt()
                    }
                }
                UnitControlType.COLORSOURCE -> colorSource = ColorSource.entries.firstOrNull { it.value.toLong() == v }
                UnitControlType.XY -> {
                    val coordLen = c.length / 2
                    val mask = (1L shl coordLen) - 1
                    if (mask != 0L) xy = Xy(((v ushr coordLen) and mask).toDouble() / mask, (v and mask).toDouble() / mask)
                }
                UnitControlType.SLIDER -> slider = scaleBitsToU8(v, c.length)
                UnitControlType.ONOFF -> onOff = v != 0L
                UnitControlType.UNKNOWN -> unknown.add(UnknownControlValue(c.offset, c.length, v))
                UnitControlType.SENSOR -> Unit
            }
        }
        return UnitState(dimmer, vertical, rgb, white, temperature, colorSource, xy, slider, onOff, raw.copyOf(), unknown)
    }
}
