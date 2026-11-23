package dev.privateassistant.androidtv.proto

// Remote session messages, see androidtv/proto/remotemessage.proto (proto3: scalar fields
// with default values are not written; sub-messages have explicit presence).

private inline fun ProtoReader.forEachField(block: (Int) -> Unit) {
    while (true) {
        val f = nextField()
        if (f == 0) return
        block(f)
    }
}

data class RemoteDeviceInfo(
    val model: String = "",
    val vendor: String = "",
    val unknown1: Int = 0,
    val unknown2: String = "",
    val packageName: String = "",
    val appVersion: String = "",
) {
    fun encode(): ByteArray = ProtoWriter().apply {
        stringNonDefault(1, model)
        stringNonDefault(2, vendor)
        int32NonDefault(3, unknown1)
        stringNonDefault(4, unknown2)
        stringNonDefault(5, packageName)
        stringNonDefault(6, appVersion)
    }.toByteArray()

    companion object {
        fun decode(bytes: ByteArray): RemoteDeviceInfo {
            var m = RemoteDeviceInfo()
            val r = ProtoReader(bytes)
            r.forEachField {
                when (it) {
                    1 -> m = m.copy(model = r.readString())
                    2 -> m = m.copy(vendor = r.readString())
                    3 -> m = m.copy(unknown1 = r.readInt32())
                    4 -> m = m.copy(unknown2 = r.readString())
                    5 -> m = m.copy(packageName = r.readString())
                    6 -> m = m.copy(appVersion = r.readString())
                    else -> r.skip()
                }
            }
            return m
        }
    }
}

data class RemoteConfigure(val code1: Int = 0, val deviceInfo: RemoteDeviceInfo? = null) {
    fun encode(): ByteArray = ProtoWriter().apply {
        int32NonDefault(1, code1)
        deviceInfo?.let { message(2, it.encode()) }
    }.toByteArray()

    companion object {
        fun decode(bytes: ByteArray): RemoteConfigure {
            var m = RemoteConfigure()
            val r = ProtoReader(bytes)
            r.forEachField {
                when (it) {
                    1 -> m = m.copy(code1 = r.readInt32())
                    2 -> m = m.copy(deviceInfo = RemoteDeviceInfo.decode(r.readBytes()))
                    else -> r.skip()
                }
            }
            return m
        }
    }
}

data class RemoteSetActive(val active: Int = 0) {
    fun encode(): ByteArray = ProtoWriter().apply { int32NonDefault(1, active) }.toByteArray()

    companion object {
        fun decode(bytes: ByteArray): RemoteSetActive {
            var m = RemoteSetActive()
            val r = ProtoReader(bytes)
            r.forEachField { if (it == 1) m = m.copy(active = r.readInt32()) else r.skip() }
            return m
        }
    }
}

data class RemoteError(val value: Boolean = false, val message: RemoteMessage? = null) {
    fun encode(): ByteArray = ProtoWriter().apply {
        boolNonDefault(1, value)
        message?.let { message(2, it.encode()) }
    }.toByteArray()

    companion object {
        fun decode(bytes: ByteArray): RemoteError {
            var m = RemoteError()
            val r = ProtoReader(bytes)
            r.forEachField {
                when (it) {
                    1 -> m = m.copy(value = r.readBool())
                    2 -> m = m.copy(message = RemoteMessage.decode(r.readBytes()))
                    else -> r.skip()
                }
            }
            return m
        }
    }
}

data class RemotePingRequest(val val1: Int = 0, val val2: Int = 0) {
    fun encode(): ByteArray = ProtoWriter().apply {
        int32NonDefault(1, val1)
        int32NonDefault(2, val2)
    }.toByteArray()

    companion object {
        fun decode(bytes: ByteArray): RemotePingRequest {
            var m = RemotePingRequest()
            val r = ProtoReader(bytes)
            r.forEachField {
                when (it) {
                    1 -> m = m.copy(val1 = r.readInt32())
                    2 -> m = m.copy(val2 = r.readInt32())
                    else -> r.skip()
                }
            }
            return m
        }
    }
}

data class RemotePingResponse(val val1: Int = 0) {
    fun encode(): ByteArray = ProtoWriter().apply { int32NonDefault(1, val1) }.toByteArray()

    companion object {
        fun decode(bytes: ByteArray): RemotePingResponse {
            var m = RemotePingResponse()
            val r = ProtoReader(bytes)
            r.forEachField { if (it == 1) m = m.copy(val1 = r.readInt32()) else r.skip() }
            return m
        }
    }
}

/** [keyCode] is a RemoteKeyCode value, [direction] a RemoteDirection value. */
data class RemoteKeyInject(val keyCode: Int = 0, val direction: Int = 0) {
    fun encode(): ByteArray = ProtoWriter().apply {
        int32NonDefault(1, keyCode)
        int32NonDefault(2, direction)
    }.toByteArray()

    companion object {
        fun decode(bytes: ByteArray): RemoteKeyInject {
            var m = RemoteKeyInject()
            val r = ProtoReader(bytes)
            r.forEachField {
                when (it) {
                    1 -> m = m.copy(keyCode = r.readInt32())
                    2 -> m = m.copy(direction = r.readInt32())
                    else -> r.skip()
                }
            }
            return m
        }
    }
}

data class RemoteAppInfo(
    val counter: Int = 0,
    val int2: Int = 0,
    val int3: Int = 0,
    val int4: String = "",
    val int7: Int = 0,
    val int8: Int = 0,
    val label: String = "",
    val appPackage: String = "",
    val int13: Int = 0,
) {
    fun encode(): ByteArray = ProtoWriter().apply {
        int32NonDefault(1, counter)
        int32NonDefault(2, int2)
        int32NonDefault(3, int3)
        stringNonDefault(4, int4)
        int32NonDefault(7, int7)
        int32NonDefault(8, int8)
        stringNonDefault(10, label)
        stringNonDefault(12, appPackage)
        int32NonDefault(13, int13)
    }.toByteArray()

    companion object {
        fun decode(bytes: ByteArray): RemoteAppInfo {
            var m = RemoteAppInfo()
            val r = ProtoReader(bytes)
            r.forEachField {
                when (it) {
                    1 -> m = m.copy(counter = r.readInt32())
                    2 -> m = m.copy(int2 = r.readInt32())
                    3 -> m = m.copy(int3 = r.readInt32())
                    4 -> m = m.copy(int4 = r.readString())
                    7 -> m = m.copy(int7 = r.readInt32())
                    8 -> m = m.copy(int8 = r.readInt32())
                    10 -> m = m.copy(label = r.readString())
                    12 -> m = m.copy(appPackage = r.readString())
                    13 -> m = m.copy(int13 = r.readInt32())
                    else -> r.skip()
                }
            }
            return m
        }
    }
}

data class RemoteTextFieldStatus(
    val counterField: Int = 0,
    val value: String = "",
    val start: Int = 0,
    val end: Int = 0,
    val int5: Int = 0,
    val label: String = "",
) {
    fun encode(): ByteArray = ProtoWriter().apply {
        int32NonDefault(1, counterField)
        stringNonDefault(2, value)
        int32NonDefault(3, start)
        int32NonDefault(4, end)
        int32NonDefault(5, int5)
        stringNonDefault(6, label)
    }.toByteArray()

    companion object {
        fun decode(bytes: ByteArray): RemoteTextFieldStatus {
            var m = RemoteTextFieldStatus()
            val r = ProtoReader(bytes)
            r.forEachField {
                when (it) {
                    1 -> m = m.copy(counterField = r.readInt32())
                    2 -> m = m.copy(value = r.readString())
                    3 -> m = m.copy(start = r.readInt32())
                    4 -> m = m.copy(end = r.readInt32())
                    5 -> m = m.copy(int5 = r.readInt32())
                    6 -> m = m.copy(label = r.readString())
                    else -> r.skip()
                }
            }
            return m
        }
    }
}

data class RemoteImeKeyInject(val appInfo: RemoteAppInfo? = null, val textFieldStatus: RemoteTextFieldStatus? = null) {
    fun encode(): ByteArray = ProtoWriter().apply {
        appInfo?.let { message(1, it.encode()) }
        textFieldStatus?.let { message(2, it.encode()) }
    }.toByteArray()

    companion object {
        fun decode(bytes: ByteArray): RemoteImeKeyInject {
            var m = RemoteImeKeyInject()
            val r = ProtoReader(bytes)
            r.forEachField {
                when (it) {
                    1 -> m = m.copy(appInfo = RemoteAppInfo.decode(r.readBytes()))
                    2 -> m = m.copy(textFieldStatus = RemoteTextFieldStatus.decode(r.readBytes()))
                    else -> r.skip()
                }
            }
            return m
        }
    }
}

data class RemoteImeObject(val start: Int = 0, val end: Int = 0, val value: String = "") {
    fun encode(): ByteArray = ProtoWriter().apply {
        int32NonDefault(1, start)
        int32NonDefault(2, end)
        stringNonDefault(3, value)
    }.toByteArray()

    companion object {
        fun decode(bytes: ByteArray): RemoteImeObject {
            var m = RemoteImeObject()
            val r = ProtoReader(bytes)
            r.forEachField {
                when (it) {
                    1 -> m = m.copy(start = r.readInt32())
                    2 -> m = m.copy(end = r.readInt32())
                    3 -> m = m.copy(value = r.readString())
                    else -> r.skip()
                }
            }
            return m
        }
    }
}

data class RemoteEditInfo(val insert: Int = 0, val textFieldStatus: RemoteImeObject? = null) {
    fun encode(): ByteArray = ProtoWriter().apply {
        int32NonDefault(1, insert)
        textFieldStatus?.let { message(2, it.encode()) }
    }.toByteArray()

    companion object {
        fun decode(bytes: ByteArray): RemoteEditInfo {
            var m = RemoteEditInfo()
            val r = ProtoReader(bytes)
            r.forEachField {
                when (it) {
                    1 -> m = m.copy(insert = r.readInt32())
                    2 -> m = m.copy(textFieldStatus = RemoteImeObject.decode(r.readBytes()))
                    else -> r.skip()
                }
            }
            return m
        }
    }
}

data class RemoteImeBatchEdit(
    val imeCounter: Int = 0,
    val fieldCounter: Int = 0,
    val editInfo: List<RemoteEditInfo> = emptyList(),
) {
    fun encode(): ByteArray = ProtoWriter().apply {
        int32NonDefault(1, imeCounter)
        int32NonDefault(2, fieldCounter)
        editInfo.forEach { message(3, it.encode()) }
    }.toByteArray()

    companion object {
        fun decode(bytes: ByteArray): RemoteImeBatchEdit {
            var imeCounter = 0
            var fieldCounter = 0
            val edits = ArrayList<RemoteEditInfo>()
            val r = ProtoReader(bytes)
            r.forEachField {
                when (it) {
                    1 -> imeCounter = r.readInt32()
                    2 -> fieldCounter = r.readInt32()
                    3 -> edits += RemoteEditInfo.decode(r.readBytes())
                    else -> r.skip()
                }
            }
            return RemoteImeBatchEdit(imeCounter, fieldCounter, edits)
        }
    }
}

data class RemoteImeShowRequest(val remoteTextFieldStatus: RemoteTextFieldStatus? = null) {
    fun encode(): ByteArray = ProtoWriter().apply {
        remoteTextFieldStatus?.let { message(2, it.encode()) }
    }.toByteArray()

    companion object {
        fun decode(bytes: ByteArray): RemoteImeShowRequest {
            var m = RemoteImeShowRequest()
            val r = ProtoReader(bytes)
            r.forEachField {
                if (it == 2) m = m.copy(remoteTextFieldStatus = RemoteTextFieldStatus.decode(r.readBytes())) else r.skip()
            }
            return m
        }
    }
}

data class RemoteVoiceBegin(val sessionId: Int = 0, val packageName: String = "") {
    fun encode(): ByteArray = ProtoWriter().apply {
        int32NonDefault(1, sessionId)
        stringNonDefault(2, packageName)
    }.toByteArray()

    companion object {
        fun decode(bytes: ByteArray): RemoteVoiceBegin {
            var m = RemoteVoiceBegin()
            val r = ProtoReader(bytes)
            r.forEachField {
                when (it) {
                    1 -> m = m.copy(sessionId = r.readInt32())
                    2 -> m = m.copy(packageName = r.readString())
                    else -> r.skip()
                }
            }
            return m
        }
    }
}

class RemoteVoicePayload(val sessionId: Int = 0, val samples: ByteArray = ByteArray(0)) {
    fun encode(): ByteArray = ProtoWriter().apply {
        int32NonDefault(1, sessionId)
        bytesNonDefault(2, samples)
    }.toByteArray()

    override fun equals(other: Any?) =
        other is RemoteVoicePayload && sessionId == other.sessionId && samples.contentEquals(other.samples)
    override fun hashCode() = 31 * sessionId + samples.contentHashCode()
    override fun toString() = "RemoteVoicePayload(sessionId=$sessionId, ${samples.size} bytes)"

    companion object {
        fun decode(bytes: ByteArray): RemoteVoicePayload {
            var id = 0
            var samples = ByteArray(0)
            val r = ProtoReader(bytes)
            r.forEachField {
                when (it) {
                    1 -> id = r.readInt32()
                    2 -> samples = r.readBytes()
                    else -> r.skip()
                }
            }
            return RemoteVoicePayload(id, samples)
        }
    }
}

data class RemoteVoiceEnd(val sessionId: Int = 0) {
    fun encode(): ByteArray = ProtoWriter().apply { int32NonDefault(1, sessionId) }.toByteArray()

    companion object {
        fun decode(bytes: ByteArray): RemoteVoiceEnd {
            var m = RemoteVoiceEnd()
            val r = ProtoReader(bytes)
            r.forEachField { if (it == 1) m = m.copy(sessionId = r.readInt32()) else r.skip() }
            return m
        }
    }
}

data class RemoteStart(val started: Boolean = false) {
    fun encode(): ByteArray = ProtoWriter().apply { boolNonDefault(1, started) }.toByteArray()

    companion object {
        fun decode(bytes: ByteArray): RemoteStart {
            var m = RemoteStart()
            val r = ProtoReader(bytes)
            r.forEachField { if (it == 1) m = m.copy(started = r.readBool()) else r.skip() }
            return m
        }
    }
}

data class RemoteSetVolumeLevel(
    val unknown1: Int = 0,
    val unknown2: Int = 0,
    val playerModel: String = "",
    val unknown4: Int = 0,
    val unknown5: Int = 0,
    val volumeMax: Int = 0,
    val volumeLevel: Int = 0,
    val volumeMuted: Boolean = false,
) {
    fun encode(): ByteArray = ProtoWriter().apply {
        uint32NonDefault(1, unknown1)
        uint32NonDefault(2, unknown2)
        stringNonDefault(3, playerModel)
        uint32NonDefault(4, unknown4)
        uint32NonDefault(5, unknown5)
        uint32NonDefault(6, volumeMax)
        uint32NonDefault(7, volumeLevel)
        boolNonDefault(8, volumeMuted)
    }.toByteArray()

    companion object {
        fun decode(bytes: ByteArray): RemoteSetVolumeLevel {
            var m = RemoteSetVolumeLevel()
            val r = ProtoReader(bytes)
            r.forEachField {
                when (it) {
                    1 -> m = m.copy(unknown1 = r.readInt32())
                    2 -> m = m.copy(unknown2 = r.readInt32())
                    3 -> m = m.copy(playerModel = r.readString())
                    4 -> m = m.copy(unknown4 = r.readInt32())
                    5 -> m = m.copy(unknown5 = r.readInt32())
                    6 -> m = m.copy(volumeMax = r.readInt32())
                    7 -> m = m.copy(volumeLevel = r.readInt32())
                    8 -> m = m.copy(volumeMuted = r.readBool())
                    else -> r.skip()
                }
            }
            return m
        }
    }
}

data class RemoteAppLinkLaunchRequest(val appLink: String = "") {
    fun encode(): ByteArray = ProtoWriter().apply { stringNonDefault(1, appLink) }.toByteArray()

    companion object {
        fun decode(bytes: ByteArray): RemoteAppLinkLaunchRequest {
            var m = RemoteAppLinkLaunchRequest()
            val r = ProtoReader(bytes)
            r.forEachField { if (it == 1) m = m.copy(appLink = r.readString()) else r.skip() }
            return m
        }
    }
}

/**
 * Envelope of every remote session message. At most one field is normally set.
 * The empty messages (adjust volume level, set/reset preferred audio device) are modelled
 * as presence flags.
 */
data class RemoteMessage(
    val remoteConfigure: RemoteConfigure? = null,
    val remoteSetActive: RemoteSetActive? = null,
    val remoteError: RemoteError? = null,
    val remotePingRequest: RemotePingRequest? = null,
    val remotePingResponse: RemotePingResponse? = null,
    val remoteKeyInject: RemoteKeyInject? = null,
    val remoteImeKeyInject: RemoteImeKeyInject? = null,
    val remoteImeBatchEdit: RemoteImeBatchEdit? = null,
    val remoteImeShowRequest: RemoteImeShowRequest? = null,
    val remoteVoiceBegin: RemoteVoiceBegin? = null,
    val remoteVoicePayload: RemoteVoicePayload? = null,
    val remoteVoiceEnd: RemoteVoiceEnd? = null,
    val remoteStart: RemoteStart? = null,
    val remoteSetVolumeLevel: RemoteSetVolumeLevel? = null,
    val remoteAdjustVolumeLevel: Boolean = false,
    val remoteSetPreferredAudioDevice: Boolean = false,
    val remoteResetPreferredAudioDevice: Boolean = false,
    val remoteAppLinkLaunchRequest: RemoteAppLinkLaunchRequest? = null,
) {
    fun encode(): ByteArray = ProtoWriter().apply {
        remoteConfigure?.let { message(1, it.encode()) }
        remoteSetActive?.let { message(2, it.encode()) }
        remoteError?.let { message(3, it.encode()) }
        remotePingRequest?.let { message(8, it.encode()) }
        remotePingResponse?.let { message(9, it.encode()) }
        remoteKeyInject?.let { message(10, it.encode()) }
        remoteImeKeyInject?.let { message(20, it.encode()) }
        remoteImeBatchEdit?.let { message(21, it.encode()) }
        remoteImeShowRequest?.let { message(22, it.encode()) }
        remoteVoiceBegin?.let { message(30, it.encode()) }
        remoteVoicePayload?.let { message(31, it.encode()) }
        remoteVoiceEnd?.let { message(32, it.encode()) }
        remoteStart?.let { message(40, it.encode()) }
        remoteSetVolumeLevel?.let { message(50, it.encode()) }
        if (remoteAdjustVolumeLevel) message(51, ByteArray(0))
        if (remoteSetPreferredAudioDevice) message(60, ByteArray(0))
        if (remoteResetPreferredAudioDevice) message(61, ByteArray(0))
        remoteAppLinkLaunchRequest?.let { message(90, it.encode()) }
    }.toByteArray()

    companion object {
        fun decode(bytes: ByteArray): RemoteMessage {
            var m = RemoteMessage()
            val r = ProtoReader(bytes)
            r.forEachField {
                when (it) {
                    1 -> m = m.copy(remoteConfigure = RemoteConfigure.decode(r.readBytes()))
                    2 -> m = m.copy(remoteSetActive = RemoteSetActive.decode(r.readBytes()))
                    3 -> m = m.copy(remoteError = RemoteError.decode(r.readBytes()))
                    8 -> m = m.copy(remotePingRequest = RemotePingRequest.decode(r.readBytes()))
                    9 -> m = m.copy(remotePingResponse = RemotePingResponse.decode(r.readBytes()))
                    10 -> m = m.copy(remoteKeyInject = RemoteKeyInject.decode(r.readBytes()))
                    20 -> m = m.copy(remoteImeKeyInject = RemoteImeKeyInject.decode(r.readBytes()))
                    21 -> m = m.copy(remoteImeBatchEdit = RemoteImeBatchEdit.decode(r.readBytes()))
                    22 -> m = m.copy(remoteImeShowRequest = RemoteImeShowRequest.decode(r.readBytes()))
                    30 -> m = m.copy(remoteVoiceBegin = RemoteVoiceBegin.decode(r.readBytes()))
                    31 -> m = m.copy(remoteVoicePayload = RemoteVoicePayload.decode(r.readBytes()))
                    32 -> m = m.copy(remoteVoiceEnd = RemoteVoiceEnd.decode(r.readBytes()))
                    40 -> m = m.copy(remoteStart = RemoteStart.decode(r.readBytes()))
                    50 -> m = m.copy(remoteSetVolumeLevel = RemoteSetVolumeLevel.decode(r.readBytes()))
                    51 -> { r.readBytes(); m = m.copy(remoteAdjustVolumeLevel = true) }
                    60 -> { r.readBytes(); m = m.copy(remoteSetPreferredAudioDevice = true) }
                    61 -> { r.readBytes(); m = m.copy(remoteResetPreferredAudioDevice = true) }
                    90 -> m = m.copy(remoteAppLinkLaunchRequest = RemoteAppLinkLaunchRequest.decode(r.readBytes()))
                    else -> r.skip()
                }
            }
            return m
        }
    }
}
