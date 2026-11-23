package dev.privateassistant.casambi

internal fun hex(s: String): ByteArray = s.replace(" ", "").hexToBytesOrNull() ?: error("bad hex: $s")

internal fun bytes(vararg v: Int): ByteArray = ByteArray(v.size) { v[it].toByte() }
