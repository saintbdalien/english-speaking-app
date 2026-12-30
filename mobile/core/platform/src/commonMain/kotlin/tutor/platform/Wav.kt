package tutor.platform

internal const val SAMPLE_RATE = 16_000
internal const val BYTES_PER_MS = SAMPLE_RATE * 2 / 1000
internal const val MAX_MS = 60_000L
internal const val HEADER = 44
internal const val MAX_BYTES = 1_920_044
internal const val MIME = "audio/wav"

internal fun wav(pcm: ByteArray): ByteArray {
    require(pcm.size in BYTES_PER_MS..(MAX_BYTES - HEADER) && pcm.size % 2 == 0)
    val result = ByteArray(HEADER + pcm.size)
    fun field(offset: Int, value: Int, width: Int = 4) {
        repeat(width) { result[offset + it] = (value ushr (8 * it)).toByte() }
    }
    "RIFF".encodeToByteArray().copyInto(result)
    field(4, result.size - 8)
    "WAVEfmt ".encodeToByteArray().copyInto(result, 8)
    field(16, 16)
    field(20, 1, 2)
    field(22, 1, 2)
    field(24, SAMPLE_RATE)
    field(28, SAMPLE_RATE * 2)
    field(32, 2, 2)
    field(34, 16, 2)
    "data".encodeToByteArray().copyInto(result, 36)
    field(40, pcm.size)
    pcm.copyInto(result, HEADER)
    return result
}

// AVAudioRecorder can add padding chunks. Strip them before publishing a draft.
internal fun pcmFromWav(input: ByteArray, sampleRate: Int = SAMPLE_RATE): ByteArray {
    require(sampleRate in 8_000..48_000)
    fun int(at: Int, width: Int = 4): Int {
        var result = 0
        repeat(width) { result = result or ((input[at + it].toInt() and 255) shl (8 * it)) }
        return result
    }
    fun name(at: Int) = input.decodeToString(at, at + 4)
    require(input.size >= HEADER && name(0) == "RIFF" && name(8) == "WAVE")
    require(int(4) == input.size - 8)
    var validFormat = false
    var index = 12
    while (index <= input.size - 8) {
        val chunk = name(index)
        val count = int(index + 4)
        index += 8
        require(count in 0..(input.size - index))
        when (chunk) {
            "fmt " -> {
                require(count >= 16 && int(index, 2) == 1 && int(index + 2, 2) == 1)
                require(int(index + 4) == sampleRate && int(index + 8) == 2 * sampleRate)
                require(int(index + 12, 2) == 2 && int(index + 14, 2) == 16)
                validFormat = true
            }
            "data" -> {
                require(validFormat && count in (sampleRate * 2 / 1000)..(sampleRate * 2 * 60) && count % 2 == 0)
                return input.copyOfRange(index, index + count)
            }
        }
        index += count + count % 2
    }
    error("Missing PCM data")
}

/** Validate bounded server PCM WAV without imposing the microphone sample rate. */
internal fun playbackDurationMs(bytes: ByteArray): Long {
    require(bytes.size in HEADER..5_760_512)
    // Locate fmt through the same bounded chunk layout used by the PCM validator.
    var at = 12
    while (at <= bytes.size - 8) {
        val size = (0..3).fold(0) { n, i -> n or ((bytes[at + 4 + i].toInt() and 255) shl (8 * i)) }
        require(size in 0..(bytes.size - at - 8))
        if (bytes.decodeToString(at, at + 4) == "fmt ") {
            require(size >= 16)
            val rate = (0..3).fold(0) { n, i -> n or ((bytes[at + 12 + i].toInt() and 255) shl (8 * i)) }
            val pcm = pcmFromWav(bytes, rate)
            return pcm.size.toLong() * 1000 / (rate * 2)
        }
        at += 8 + size + size % 2
    }
    error("Missing WAV format")
}
