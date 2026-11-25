package com.blinkchase.arc

/** Bounded wire reader for AOSP debuggerd tombstone.proto. Unknown fields are skipped.
 * Original protobuf is retained separately; this parser does not symbolicate frames.
 */
object TombstoneSummary {
    private data class Field(val id: Int, val number: Long = 0, val bytes: ByteArray = byteArrayOf())
    private fun fields(data: ByteArray): List<Field> {
        var pos = 0
        fun varint(): Long {
            var value = 0L
            for (shift in 0..63 step 7) {
                require(pos < data.size)
                val b = data[pos++].toInt() and 255
                value = value or ((b and 127).toLong() shl shift)
                if (b and 128 == 0) return value
            }
            error("Invalid protobuf")
        }
        val out = mutableListOf<Field>()
        while (pos < data.size && out.size < 10000) {
            val key = varint().toInt()
            val id = key ushr 3
            require(id != 0)
            when (key and 7) {
                0 -> out += Field(id, varint())
                1 -> { require(pos + 8 <= data.size); pos += 8 }
                2 -> { val n = varint(); require(n >= 0 && n <= data.size - pos)
                    out += Field(id, bytes = data.copyOfRange(pos, pos + n.toInt())); pos += n.toInt() }
                5 -> { require(pos + 4 <= data.size); pos += 4 }
                else -> error("Unsupported protobuf wire type")
            }
        }
        return out
    }
    fun describe(data: ByteArray): String = runCatching {
        val top = fields(data)
        val signal = top.firstOrNull { it.id == 10 }?.bytes?.let(::fields).orEmpty()
        val signalName = signal.firstOrNull { it.id == 2 }?.bytes?.toString(Charsets.UTF_8).orEmpty()
        val number = signal.firstOrNull { it.id == 1 }?.number
        val tid = top.firstOrNull { it.id == 6 }?.number
        val hasAddress = signal.firstOrNull { it.id == 8 }?.number == 1L
        val address = signal.firstOrNull { it.id == 9 }?.number
        val frames = top.filter { it.id == 16 }.flatMap { mapEntry ->
            val entry = fields(mapEntry.bytes)
            if (entry.firstOrNull { it.id == 1 }?.number != tid) emptyList() else {
                val thread = entry.firstOrNull { it.id == 2 }?.bytes?.let(::fields).orEmpty()
                thread.filter { it.id == 4 }.take(24).map { raw ->
                    val f = fields(raw.bytes)
                    fun str(id: Int) = f.firstOrNull { it.id == id }?.bytes?.toString(Charsets.UTF_8).orEmpty()
                    val pc = f.firstOrNull { it.id == 1 }?.number ?: 0
                    "pc ${java.lang.Long.toHexString(pc)} ${str(6).substringAfterLast('/')} ${str(4)} build_id=${str(8)}"
                }
            }
        }
        "Signal $number $signalName; thread $tid" +
            (if (hasAddress) "; fault 0x${java.lang.Long.toHexString(address ?: 0)}" else "") +
            "\nUnsymbolicated Android frames:\n${frames.joinToString("\n")}" +
            (if (frames.isEmpty()) "No decoded frames; inspect original protobuf using matching schema/symbols." else "")
    }.getOrDefault("Native tombstone protobuf retained; summary unavailable. No symbolication performed.")
}
