package dev.privateassistant.casambi

/** Evolution INVOCATION opcodes used for outgoing operations. */
internal enum class OpCode(val code: Int) {
    Response(0),
    SetLevel(1),
    SetTemperature(3),
    SetVertical(4),
    SetWhite(5),
    SetColor(7),
    SetSlider(12),
    SetParameter(26),
    AcquireSwitchSession(42),
    ExtPacketSend(43),
    SetState(48),
    SetColorXY(54),
}

/** Builds Evolution operation packets: `flags:u16 opcode:u8 origin:u16 target:u16 age:u16 payload` (big endian). */
internal class OperationsContext {
    var origin: Int = 1
    var lifetime: Int = 5

    @Synchronized
    fun prepareOperation(op: OpCode, target: Int, payload: ByteArray, lifetime: Int? = null): ByteArray {
        require(payload.size <= 63) { "Payload too long" }
        val lt = lifetime ?: this.lifetime
        val flags = ((lt and 15) shl 11) or payload.size
        val o = origin and 0xFFFF
        origin += 1
        return byteArrayOf(
            (flags ushr 8).toByte(), flags.toByte(),
            op.code.toByte(),
            (o ushr 8).toByte(), o.toByte(),
            (target ushr 8).toByte(), target.toByte(),
            0, 0,
        ) + payload
    }

    companion object {
        const val TARGET_UNIT = 0x01
        const val TARGET_GROUP = 0x02
        const val TARGET_SCENE = 0x04

        fun targetCode(target: CasambiTarget): Int = when (target) {
            is CasambiTarget.Unit -> { require(target.id in 0..0xFF) { "unit id out of range" }; (target.id shl 8) or TARGET_UNIT }
            is CasambiTarget.Group -> { require(target.id in 0..0xFF) { "group id out of range" }; (target.id shl 8) or TARGET_GROUP }
            CasambiTarget.Network -> 0
        }

        fun sceneCode(sceneId: Int): Int {
            require(sceneId in 0..0xFF) { "scene id out of range" }
            return (sceneId shl 8) or TARGET_SCENE
        }
    }
}

/**
 * Classic command ordinals (the reference's "EnumC1754f" table):
 * each logical operation has a different ordinal for network / unit / group targets.
 */
internal object ClassicOrdinal {
    const val SCENE_LEVEL = 1
    const val ALL_LEVEL = 4
    const val ALL_TEMPERATURE = 5
    const val ALL_COLOR = 6
    const val UNIT_LEVEL = 7
    const val UNIT_TEMPERATURE = 8
    const val UNIT_COLOR = 9
    const val ALL_VERTICAL = 22
    const val ALL_WHITE = 23
    const val UNIT_VERTICAL = 24
    const val UNIT_WHITE = 25
    const val GROUP_LEVEL = 26
    const val GROUP_TEMPERATURE = 27
    const val GROUP_COLOR = 28
    const val GROUP_VERTICAL = 29
    const val GROUP_WHITE = 30
}

/**
 * Builds Classic command records:
 * `[len+239][ordinal | 0x40 (div present) | 0x80 (target present)][div][target?][lifetime][payload...]`.
 */
internal class ClassicCommandBuilder(initialDiv: Int = 0) {
    /** 8-bit per-command id; the official app starts at a random value and counts 1..255. */
    var div: Int = initialDiv

    @Synchronized
    fun nextDiv(): Int {
        div += 1
        if (div == 0 || div > 255) div = 1
        return div
    }

    fun build(ordinal: Int, payload: ByteArray, targetId: Int? = null, lifetime: Int = 200, div: Int? = null): ByteArray {
        val d = div ?: nextDiv()
        require(d in 0..255) { "div must fit in one byte" }
        require(lifetime in 0..255) { "lifetime must fit in one byte" }
        require(targetId == null || targetId in 0..255) { "target_id must fit in one byte" }

        val hasTarget = targetId != null && targetId > 0
        val out = ByteArray(2 + 1 + (if (hasTarget) 1 else 0) + 1 + payload.size)
        var typeFlags = (ordinal and 0x3F) or 0x40
        var p = 2
        out[p++] = d.toByte()
        if (hasTarget) {
            out[p++] = targetId!!.toByte()
            typeFlags = typeFlags or 0x80
        }
        out[p++] = lifetime.toByte()
        System.arraycopy(payload, 0, out, p, payload.size)
        out[0] = (out.size + 239).toByte()
        out[1] = typeFlags.toByte()
        return out
    }

    fun forTarget(target: CasambiTarget, unitOrdinal: Int, groupOrdinal: Int, allOrdinal: Int, payload: ByteArray): ByteArray =
        when (target) {
            is CasambiTarget.Unit -> build(unitOrdinal, payload, targetId = target.id)
            is CasambiTarget.Group -> build(groupOrdinal, payload, targetId = target.id)
            CasambiTarget.Network -> build(allOrdinal, payload)
        }
}

/** Classic header framing. */
internal enum class ClassicHeaderMode {
    /** `[auth level][signature 4|16][seq:u16 BE][command]` (firmware exposing the FE4D service). */
    CONFORMANT,

    /** `[signature 4][command]` (firmware exposing CA51/CA52). */
    LEGACY,
}

internal enum class ClassicKeyPreference { AUTO, VISITOR, MANAGER }

internal class ClassicSigner(
    private val visitorKey: ByteArray?,
    private val managerKey: ByteArray?,
    private val cloudSessionIsManager: Boolean,
) {
    private var txSeq = 0

    @Synchronized
    fun nextSeq(): Int {
        txSeq = (txSeq + 1) and 0xFFFF
        if (txSeq == 0) txSeq = 1
        return txSeq
    }

    /** Port of `_sendClassic`: frames and signs one command. Unsigned (zero signature) when no key is known. */
    fun frame(command: ByteArray, connHash8: ByteArray, mode: ClassicHeaderMode, preference: ClassicKeyPreference): ByteArray {
        var authLevel = 0x02
        var key: ByteArray? = null
        when (preference) {
            ClassicKeyPreference.VISITOR -> when {
                visitorKey != null -> { authLevel = 0x02; key = visitorKey }
                managerKey != null -> { authLevel = 0x03; key = managerKey }
            }
            ClassicKeyPreference.MANAGER -> when {
                managerKey != null -> { authLevel = 0x03; key = managerKey }
                visitorKey != null -> { authLevel = 0x02; key = visitorKey }
                else -> authLevel = 0x03
            }
            ClassicKeyPreference.AUTO -> when {
                managerKey != null && cloudSessionIsManager -> { authLevel = 0x03; key = managerKey }
                visitorKey != null -> { authLevel = 0x02; key = visitorKey }
                managerKey != null -> { authLevel = 0x03; key = managerKey }
            }
        }
        return when (mode) {
            ClassicHeaderMode.CONFORMANT -> {
                val sigLen = if (authLevel == 0x03) 16 else 4
                val seq = nextSeq()
                val pkt = ByteArray(1 + sigLen + 2 + command.size)
                pkt[0] = authLevel.toByte()
                val seqOff = 1 + sigLen
                pkt[seqOff] = (seq ushr 8).toByte()
                pkt[seqOff + 1] = seq.toByte()
                System.arraycopy(command, 0, pkt, seqOff + 2, command.size)
                if (key != null) {
                    val sig = ClassicCrypto.cmacPrefix(key, connHash8, pkt.copyOfRange(seqOff, pkt.size), sigLen)
                    System.arraycopy(sig, 0, pkt, 1, sigLen)
                }
                pkt
            }
            ClassicHeaderMode.LEGACY -> {
                val pkt = ByteArray(4 + command.size)
                System.arraycopy(command, 0, pkt, 4, command.size)
                if (key != null) System.arraycopy(ClassicCrypto.cmacPrefix(key, connHash8, command, 4), 0, pkt, 0, 4)
                pkt
            }
        }
    }
}
