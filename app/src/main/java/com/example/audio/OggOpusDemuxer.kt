package com.example.audio

import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.StandardCharsets
import java.util.Locale
import java.util.UUID

/**
 * Pure-Kotlin RFC 3533 / RFC 7845 / RFC 6716 Ogg Opus inspector & demuxer.
 * Supports BOTH:
 * 1. Multiplexed Ogg files with 2+ logical Opus bitstreams (multiple serial numbers).
 * 2. Multistream / multi-stem Opus files (mapping family 1 or 255, e.g., ConePlayer 6-stem 12ch Opus),
 *    losslessly splitting each coupled/mono sub-stream into a standalone standard stereo/mono .opus file
 *    (mapping family 0) so every Android device's MediaExtractor/MediaCodec can decode & mix each stem.
 */
object OggOpusDemuxer {

    data class OggOpusStreamInfo(
        val serialNumber: Int,
        val channelCount: Int,
        val mappingFamily: Int,
        val streamCount: Int,
        val coupledCount: Int,
        val preSkip: Int,
        val inputSampleRate: Int,
        val outputGainQ78: Int,
        val title: String?,
        val artist: String?,
        val language: String?,
        val stemLabels: List<String>,
        val durationMs: Long,
        val byteCount: Long,
    )

    data class DemuxedStem(
        val file: File,
        val displayName: String,
        val rawStemName: String,
        val channelCount: Int,
        val durationMs: Long,
        val byteCount: Long,
        val artist: String?,
        val language: String?,
    )

    private class OggPage(
        val headerBytes: ByteArray,
        val segmentTable: ByteArray,
        val bodyBytes: ByteArray,
        val headerType: Int,
        val granulePosition: Long,
        val serialNumber: Int,
    )

    private class OggPacket(
        val data: ByteArray,
        val granulePosition: Long,
        val isEos: Boolean,
    )

    private val OGG_CRC_TABLE: IntArray by lazy {
        IntArray(256) { i ->
            var r = i shl 24
            repeat(8) {
                r = if ((r and Int.MIN_VALUE) != 0) (r shl 1) xor 0x04C11DB7 else r shl 1
            }
            r
        }
    }

    fun isOggFile(file: File): Boolean {
        if (!file.exists() || file.length() < 28) return false
        FileInputStream(file).use { fis ->
            val magic = ByteArray(4)
            if (fis.read(magic) != 4) return false
            return magic[0] == 'O'.code.toByte() &&
                magic[1] == 'g'.code.toByte() &&
                magic[2] == 'g'.code.toByte() &&
                magic[3] == 'S'.code.toByte()
        }
    }

    fun inspectStreams(file: File): List<OggOpusStreamInfo> {
        if (!isOggFile(file)) return emptyList()

        val streamOrder = mutableListOf<Int>()
        val opusHeaders = mutableMapOf<Int, ByteArray>()
        val opusTags = mutableMapOf<Int, ByteArray>()
        val lastGranule = mutableMapOf<Int, Long>()
        val byteCounts = mutableMapOf<Int, Long>()

        BufferedInputStream(FileInputStream(file), 64 * 1024).use { input ->
            while (true) {
                val page = readNextPage(input) ?: break
                val serial = page.serialNumber
                val isBos = (page.headerType and 0x02) != 0

                if (isBos && startsWithAscii(page.bodyBytes, "OpusHead")) {
                    if (serial !in opusHeaders) {
                        streamOrder.add(serial)
                        opusHeaders[serial] = page.bodyBytes
                    }
                }
                if (serial in opusHeaders) {
                    if (serial !in opusTags && startsWithAscii(page.bodyBytes, "OpusTags")) {
                        opusTags[serial] = page.bodyBytes
                    }
                    if (page.granulePosition >= 0L) {
                        lastGranule[serial] = page.granulePosition
                    }
                    byteCounts[serial] = (byteCounts[serial] ?: 0L) + page.bodyBytes.size.toLong()
                }
            }
        }

        return streamOrder.mapNotNull { serial ->
            val head = opusHeaders[serial] ?: return@mapNotNull null
            if (head.size < 19) return@mapNotNull null
            val buf = ByteBuffer.wrap(head).order(ByteOrder.LITTLE_ENDIAN)
            val channelCount = (buf.get(9).toInt() and 0xFF).coerceAtLeast(1)
            val preSkip = buf.getShort(10).toInt() and 0xFFFF
            val inputSampleRate = buf.getInt(12).let { if (it > 0) it else 48000 }
            val outputGain = buf.getShort(16).toInt()
            val mappingFamily = buf.get(18).toInt() and 0xFF
            val streamCount = if (mappingFamily != 0 && head.size >= 21) {
                (head[19].toInt() and 0xFF).coerceAtLeast(1)
            } else {
                1
            }
            val coupledCount = if (mappingFamily != 0 && head.size >= 21) {
                (head[20].toInt() and 0xFF).coerceIn(0, streamCount)
            } else {
                if (channelCount == 2) 1 else 0
            }

            val tagMap = opusTags[serial]?.let { parseOpusTags(it) } ?: emptyMap()
            val stemLabels = extractStemLabels(tagMap, streamCount)
            val maxGranule = (lastGranule[serial] ?: 0L) - preSkip.toLong()
            val durationMs = if (maxGranule > 0L) (maxGranule * 1000L) / 48000L else 0L

            OggOpusStreamInfo(
                serialNumber = serial,
                channelCount = channelCount,
                mappingFamily = mappingFamily,
                streamCount = streamCount,
                coupledCount = coupledCount,
                preSkip = preSkip,
                inputSampleRate = inputSampleRate,
                outputGainQ78 = outputGain,
                title = tagMap["title"],
                artist = tagMap["artist"],
                language = tagMap["language"],
                stemLabels = stemLabels,
                durationMs = durationMs,
                byteCount = byteCounts[serial] ?: 0L,
            )
        }
    }

    /**
     * Copies only the pages belonging to [targetSerial] into [outputFile].
     * Preserves original headers, granules, and CRC checksums verbatim.
     */
    fun demuxStream(inputFile: File, targetSerial: Int, outputFile: File): Boolean {
        var wrotePages = 0
        outputFile.parentFile?.mkdirs()
        BufferedInputStream(FileInputStream(inputFile), 64 * 1024).use { input ->
            BufferedOutputStream(FileOutputStream(outputFile), 64 * 1024).use { output ->
                while (true) {
                    val page = readNextPage(input) ?: break
                    if (page.serialNumber == targetSerial) {
                        output.write(page.headerBytes)
                        output.write(page.bodyBytes)
                        wrotePages++
                    }
                }
                output.flush()
            }
        }
        return wrotePages > 0 && outputFile.length() > 0L
    }

    /**
     * Losslessly splits a single-logical-bitstream multistream Opus file (mapping family 1 or 255)
     * into individual standalone mapping-family-0 Ogg/Opus files (stereo for coupled streams, mono otherwise).
     */
    fun splitMultistreamOpus(inputFile: File, outputDir: File): List<DemuxedStem> {
        val info = inspectStreams(inputFile).firstOrNull() ?: return emptyList()
        if (info.streamCount < 2) return emptyList()

        outputDir.mkdirs()
        val streamCount = info.streamCount
        val coupledCount = info.coupledCount
        val baseTitle = info.title?.takeIf { it.isNotBlank() }

        val stemFiles = Array(streamCount) { idx ->
            File(outputDir, "stem_${idx}_${UUID.randomUUID()}.opus")
        }
        val writers = Array(streamCount) { idx ->
            OggStreamWriter(
                output = BufferedOutputStream(FileOutputStream(stemFiles[idx]), 32 * 1024),
                serialNumber = 0x50530000 + idx + 1,
            )
        }
        val payloadBytes = LongArray(streamCount)
        var finalGranule = 0L
        var packetIndex = 0L
        var splitSucceeded = false

        try {
            BufferedInputStream(FileInputStream(inputFile), 64 * 1024).use { input ->
                var headerParsed = false
                readPackets(input, info.serialNumber) { packet ->
                    when (packetIndex) {
                        0L -> {
                            // OpusHead: emit clean 19-byte mapping-family-0 header per stem
                            for (s in 0 until streamCount) {
                                val ch = if (s < coupledCount) 2 else 1
                                val head = buildSimpleOpusHead(
                                    channels = ch,
                                    preSkip = info.preSkip,
                                    inputSampleRate = info.inputSampleRate,
                                    outputGainQ78 = info.outputGainQ78,
                                )
                                writers[s].writeSinglePacketPage(head, granule = 0L, isBos = true, isEos = false)
                            }
                            headerParsed = true
                        }
                        1L -> {
                            // OpusTags: emit clean metadata per stem
                            for (s in 0 until streamCount) {
                                val rawName = info.stemLabels.getOrNull(s) ?: "track_${s + 1}"
                                val friendly = localizeStemName(rawName, s)
                                val fullTitle = if (baseTitle != null) "$baseTitle · $friendly" else friendly
                                val tags = buildOpusTagsPacket(
                                    title = fullTitle,
                                    artist = info.artist,
                                    language = info.language,
                                )
                                writers[s].writeSinglePacketPage(tags, granule = 0L, isBos = false, isEos = false)
                            }
                        }
                        else -> {
                            if (!headerParsed) return@readPackets
                            val subPackets = splitMultistreamPacket(packet.data, streamCount)
                            if (subPackets == null) {
                                throw IllegalStateException("無法解析 multistream Opus 封包 #$packetIndex (len=${packet.data.size})")
                            }
                            if (packet.granulePosition >= 0L) {
                                finalGranule = packet.granulePosition
                            }
                            for (s in 0 until streamCount) {
                                val sp = subPackets[s]
                                payloadBytes[s] += sp.size.toLong()
                                writers[s].queueAudioPacket(sp, packet.granulePosition, packet.isEos)
                            }
                        }
                    }
                    packetIndex++
                }
            }
            writers.forEach { it.finish() }
            splitSucceeded = packetIndex > 2L
        } catch (_: Exception) {
            writers.forEach { runCatching { it.closeQuietly() } }
            stemFiles.forEach { runCatching { it.delete() } }
            return emptyList()
        }

        if (!splitSucceeded) {
            stemFiles.forEach { runCatching { it.delete() } }
            return emptyList()
        }

        val effectiveSamples = (finalGranule - info.preSkip.toLong()).coerceAtLeast(0L)
        val durationMs = if (effectiveSamples > 0L) (effectiveSamples * 1000L) / 48000L else info.durationMs

        return List(streamCount) { s ->
            val rawName = info.stemLabels.getOrNull(s) ?: "track_${s + 1}"
            val friendly = localizeStemName(rawName, s)
            val display = if (baseTitle != null) "$baseTitle · $friendly" else friendly
            DemuxedStem(
                file = stemFiles[s],
                displayName = display,
                rawStemName = rawName,
                channelCount = if (s < coupledCount) 2 else 1,
                durationMs = durationMs,
                byteCount = payloadBytes[s],
                artist = info.artist,
                language = info.language,
            )
        }
    }

    /**
     * Splits a single RFC 7845 / RFC 6716 multistream Opus packet into [streamCount]
     * standard non-self-delimited single-stream Opus packets.
     */
    internal fun splitMultistreamPacket(packet: ByteArray, streamCount: Int): Array<ByteArray>? {
        if (streamCount <= 0 || packet.isEmpty()) return null
        if (streamCount == 1) return arrayOf(packet)

        val out = Array(streamCount) { ByteArray(0) }
        var pos = 0

        for (s in 0 until streamCount - 1) {
            if (pos >= packet.size) return null
            val toc = packet[pos++].toInt() and 0xFF
            val code = toc and 0x03
            val subOut = ByteArrayOutputStream(64)
            subOut.write(toc)

            when (code) {
                0 -> {
                    // 1 frame, self-delimited length precedes frame data
                    val lenRes = readOpusLen(packet, pos) ?: return null
                    val frameLen = lenRes.first
                    pos = lenRes.second
                    if (pos + frameLen > packet.size) return null
                    subOut.write(packet, pos, frameLen)
                    pos += frameLen
                }
                1 -> {
                    // 2 equal-length frames, single self-delimited length
                    val lenRes = readOpusLen(packet, pos) ?: return null
                    val frameLen = lenRes.first
                    pos = lenRes.second
                    val totalLen = frameLen * 2
                    if (pos + totalLen > packet.size) return null
                    subOut.write(packet, pos, totalLen)
                    pos += totalLen
                }
                2 -> {
                    // 2 variable-length frames: self-delimited len0, self-delimited len1
                    val len0Res = readOpusLen(packet, pos) ?: return null
                    val len0 = len0Res.first
                    pos = len0Res.second
                    val len1Res = readOpusLen(packet, pos) ?: return null
                    val len1 = len1Res.first
                    pos = len1Res.second
                    if (pos + len0 + len1 > packet.size) return null
                    // Non-self-delimited code 2 keeps only len0
                    writeOpusLen(subOut, len0)
                    subOut.write(packet, pos, len0 + len1)
                    pos += len0 + len1
                }
                3 -> {
                    // M frames (CBR or VBR) with optional padding
                    if (pos >= packet.size) return null
                    val countByte = packet[pos++].toInt() and 0xFF
                    val isVbr = (countByte and 0x80) != 0
                    val hasPadding = (countByte and 0x40) != 0
                    val frameCount = countByte and 0x3F
                    if (frameCount <= 0 || frameCount > 48) return null

                    var padLen = 0
                    if (hasPadding) {
                        while (true) {
                            if (pos >= packet.size) return null
                            val b = packet[pos++].toInt() and 0xFF
                            if (b == 255) {
                                padLen += 254
                            } else {
                                padLen += b
                                break
                            }
                        }
                    }

                    // Strip padding flag from emitted standalone packet so frames fill packet cleanly
                    subOut.write(countByte and 0xBF)

                    if (isVbr) {
                        val frameLens = IntArray(frameCount)
                        var sumLens = 0
                        for (i in 0 until frameCount) {
                            val r = readOpusLen(packet, pos) ?: return null
                            frameLens[i] = r.first
                            pos = r.second
                            sumLens += frameLens[i]
                        }
                        if (pos + sumLens + padLen > packet.size) return null
                        // Non-self-delimited VBR keeps only first (frameCount - 1) lengths
                        for (i in 0 until frameCount - 1) {
                            writeOpusLen(subOut, frameLens[i])
                        }
                        subOut.write(packet, pos, sumLens)
                        pos += sumLens + padLen
                    } else {
                        val r = readOpusLen(packet, pos) ?: return null
                        val frameLen = r.first
                        pos = r.second
                        val sumLens = frameLen * frameCount
                        if (pos + sumLens + padLen > packet.size) return null
                        // Non-self-delimited CBR omits explicit length byte
                        subOut.write(packet, pos, sumLens)
                        pos += sumLens + padLen
                    }
                }
            }
            out[s] = subOut.toByteArray()
        }

        // Last stream uses standard non-self-delimited framing spanning remaining bytes
        if (pos >= packet.size) return null
        out[streamCount - 1] = packet.copyOfRange(pos, packet.size)
        return out
    }

    private fun readOpusLen(data: ByteArray, start: Int): Pair<Int, Int>? {
        if (start >= data.size) return null
        val first = data[start].toInt() and 0xFF
        return if (first < 252) {
            first to (start + 1)
        } else {
            if (start + 1 >= data.size) return null
            val second = data[start + 1].toInt() and 0xFF
            (first + second * 4) to (start + 2)
        }
    }

    private fun writeOpusLen(out: ByteArrayOutputStream, len: Int) {
        if (len < 252) {
            out.write(len)
        } else {
            val high = (len - 252) / 4
            val first = len - high * 4
            out.write(first)
            out.write(high)
        }
    }

    private fun readPackets(
        input: InputStream,
        targetSerial: Int,
        onPacket: (OggPacket) -> Unit,
    ) {
        val currentPacket = ByteArrayOutputStream(1024)
        while (true) {
            val page = readNextPage(input) ?: break
            if (page.serialNumber != targetSerial) continue
            val isEosPage = (page.headerType and 0x04) != 0
            val segs = page.segmentTable
            val body = page.bodyBytes

            var bodyOffset = 0
            var completedOnPage = 0
            val totalComplete = segs.count { (it.toInt() and 0xFF) < 255 }

            for (segIdx in segs.indices) {
                val segLen = segs[segIdx].toInt() and 0xFF
                if (bodyOffset + segLen > body.size) break
                currentPacket.write(body, bodyOffset, segLen)
                bodyOffset += segLen

                if (segLen < 255) {
                    completedOnPage++
                    val isLastCompleteOnPage = completedOnPage == totalComplete
                    val granule = if (isLastCompleteOnPage) page.granulePosition else -1L
                    val isEosPacket = isEosPage && isLastCompleteOnPage && segIdx == segs.lastIndex
                    onPacket(OggPacket(currentPacket.toByteArray(), granule, isEosPacket))
                    currentPacket.reset()
                }
            }
        }
        if (currentPacket.size() > 0) {
            onPacket(OggPacket(currentPacket.toByteArray(), -1L, true))
        }
    }

    private fun buildSimpleOpusHead(
        channels: Int,
        preSkip: Int,
        inputSampleRate: Int,
        outputGainQ78: Int,
    ): ByteArray {
        return ByteBuffer.allocate(19).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("OpusHead".toByteArray(StandardCharsets.US_ASCII))
            put(1) // version
            put(channels.coerceIn(1, 2).toByte())
            putShort(preSkip.toShort())
            putInt(inputSampleRate)
            putShort(outputGainQ78.toShort())
            put(0) // mapping family 0 (standard mono/stereo)
        }.array()
    }

    private fun buildOpusTagsPacket(
        title: String,
        artist: String?,
        language: String?,
    ): ByteArray {
        val vendor = "MediaConverter".toByteArray(StandardCharsets.UTF_8)
        val comments = mutableListOf<ByteArray>()
        comments.add("TITLE=$title".toByteArray(StandardCharsets.UTF_8))
        if (!artist.isNullOrBlank()) {
            comments.add("ARTIST=$artist".toByteArray(StandardCharsets.UTF_8))
        }
        if (!language.isNullOrBlank()) {
            comments.add("LANGUAGE=$language".toByteArray(StandardCharsets.UTF_8))
        }
        val size = 8 + 4 + vendor.size + 4 + comments.sumOf { 4 + it.size }
        return ByteBuffer.allocate(size).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("OpusTags".toByteArray(StandardCharsets.US_ASCII))
            putInt(vendor.size)
            put(vendor)
            putInt(comments.size)
            comments.forEach {
                putInt(it.size)
                put(it)
            }
        }.array()
    }

    private fun extractStemLabels(tagMap: Map<String, String>, streamCount: Int): List<String> {
        val raw = tagMap["cone_stem_layout"]
            ?: tagMap["stem_layout"]
            ?: tagMap["stem_names"]
            ?: tagMap["track_names"]
            ?: return emptyList()
        val parsed = raw.split(',', ';', '|')
            .map { it.trim() }
            .filter { it.isNotEmpty() }
        return if (parsed.size >= streamCount) parsed.take(streamCount) else parsed
    }

    private fun localizeStemName(raw: String, index: Int): String {
        val lower = raw.lowercase(Locale.US)
        return when (lower) {
            "vocal", "vocals", "voice" -> "人聲 ($raw)"
            "drums", "drum", "percussion" -> "鼓組 ($raw)"
            "bass" -> "貝斯 ($raw)"
            "guitar", "guitars" -> "吉他 ($raw)"
            "piano", "keys", "keyboard" -> "鋼琴 ($raw)"
            "synth", "synthesizer" -> "合成器 ($raw)"
            "other", "others", "accompaniment" -> "其他伴奏 ($raw)"
            "instrumental", "inst", "no_vocals" -> "純伴奏 ($raw)"
            else -> raw.ifBlank { "軌道 ${index + 1}" }
        }
    }

    private fun computeOggCrc(header: ByteArray, body: ByteArray): Int {
        var crc = 0
        for (b in header) {
            crc = (crc shl 8) xor OGG_CRC_TABLE[((crc ushr 24) xor (b.toInt() and 0xFF)) and 0xFF]
        }
        for (b in body) {
            crc = (crc shl 8) xor OGG_CRC_TABLE[((crc ushr 24) xor (b.toInt() and 0xFF)) and 0xFF]
        }
        return crc
    }

    private class OggStreamWriter(
        private val output: OutputStream,
        private val serialNumber: Int,
    ) {
        private var sequenceNumber = 0
        private val pendingPackets = mutableListOf<ByteArray>()
        private val pendingSegs = mutableListOf<Byte>()
        private var lastGranule = -1L
        private var finished = false

        fun writeSinglePacketPage(data: ByteArray, granule: Long, isBos: Boolean, isEos: Boolean) {
            flushPending(isEos = false)
            val segs = encodeSegments(data.size)
            val headerType = (if (isBos) 0x02 else 0) or (if (isEos) 0x04 else 0)
            writePage(data, segs, granule, headerType)
        }

        fun queueAudioPacket(data: ByteArray, granule: Long, isEos: Boolean) {
            val segs = encodeSegments(data.size)
            // Keep page segment table <= 255 entries
            if (pendingPackets.isNotEmpty() && pendingSegs.size + segs.size > 250) {
                flushPending(isEos = false)
            }
            pendingPackets.add(data)
            for (s in segs) pendingSegs.add(s)
            if (granule >= 0L) lastGranule = granule
            if (isEos || pendingPackets.size >= 24) {
                flushPending(isEos = isEos)
            }
        }

        fun finish() {
            if (!finished) {
                flushPending(isEos = true)
                output.flush()
                output.close()
                finished = true
            }
        }

        fun closeQuietly() {
            if (!finished) {
                runCatching { output.close() }
                finished = true
            }
        }

        private fun flushPending(isEos: Boolean) {
            if (pendingPackets.isEmpty()) return
            val totalSize = pendingPackets.sumOf { it.size }
            val body = ByteArray(totalSize)
            var p = 0
            pendingPackets.forEach { pkt ->
                System.arraycopy(pkt, 0, body, p, pkt.size)
                p += pkt.size
            }
            val segArray = pendingSegs.toByteArray()
            pendingPackets.clear()
            pendingSegs.clear()
            writePage(body, segArray, lastGranule, if (isEos) 0x04 else 0x00)
        }

        private fun writePage(body: ByteArray, segs: ByteArray, granule: Long, headerType: Int) {
            val header = ByteArray(27 + segs.size)
            val bb = ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN)
            bb.put("OggS".toByteArray(StandardCharsets.US_ASCII))
            bb.put(0) // version
            bb.put(headerType.toByte())
            bb.putLong(granule)
            bb.putInt(serialNumber)
            bb.putInt(sequenceNumber++)
            bb.putInt(0) // CRC placeholder
            bb.put(segs.size.toByte())
            bb.put(segs)

            val crc = computeOggCrc(header, body)
            bb.putInt(22, crc)

            output.write(header)
            output.write(body)
        }

        private fun encodeSegments(packetSize: Int): ByteArray {
            val list = ArrayList<Byte>(packetSize / 255 + 1)
            var rem = packetSize
            while (rem >= 255) {
                list.add(255.toByte())
                rem -= 255
            }
            list.add(rem.toByte())
            return list.toByteArray()
        }
    }

    private fun readNextPage(input: InputStream): OggPage? {
        val fixed = ByteArray(27)
        if (!readFullyOrStop(input, fixed, 27)) return null
        if (fixed[0] != 'O'.code.toByte() ||
            fixed[1] != 'g'.code.toByte() ||
            fixed[2] != 'g'.code.toByte() ||
            fixed[3] != 'S'.code.toByte()
        ) {
            return null
        }
        val headerType = fixed[5].toInt() and 0xFF
        val bb = ByteBuffer.wrap(fixed).order(ByteOrder.LITTLE_ENDIAN)
        val granulePosition = bb.getLong(6)
        val serialNumber = bb.getInt(14)
        val pageSegments = fixed[26].toInt() and 0xFF

        val segTable = ByteArray(pageSegments)
        if (pageSegments > 0 && !readFullyOrStop(input, segTable, pageSegments)) return null

        var bodySize = 0
        for (b in segTable) {
            bodySize += b.toInt() and 0xFF
        }
        val body = ByteArray(bodySize)
        if (bodySize > 0 && !readFullyOrStop(input, body, bodySize)) return null

        val header = ByteArray(27 + pageSegments)
        System.arraycopy(fixed, 0, header, 0, 27)
        System.arraycopy(segTable, 0, header, 27, pageSegments)

        return OggPage(
            headerBytes = header,
            segmentTable = segTable,
            bodyBytes = body,
            headerType = headerType,
            granulePosition = granulePosition,
            serialNumber = serialNumber,
        )
    }

    private fun readFullyOrStop(input: InputStream, buffer: ByteArray, length: Int): Boolean {
        var offset = 0
        while (offset < length) {
            val read = input.read(buffer, offset, length - offset)
            if (read <= 0) return false
            offset += read
        }
        return true
    }

    private fun startsWithAscii(bytes: ByteArray, prefix: String): Boolean {
        if (bytes.size < prefix.length) return false
        for (i in prefix.indices) {
            if (bytes[i] != prefix[i].code.toByte()) return false
        }
        return true
    }

    private fun parseOpusTags(body: ByteArray): Map<String, String> {
        val result = mutableMapOf<String, String>()
        if (body.size < 16) return result
        val buf = ByteBuffer.wrap(body).order(ByteOrder.LITTLE_ENDIAN)
        var pos = 8 // skip "OpusTags"
        val vendorLen = buf.getInt(pos)
        pos += 4
        if (vendorLen < 0 || pos + vendorLen + 4 > body.size) return result
        pos += vendorLen
        val commentCount = buf.getInt(pos)
        pos += 4
        for (i in 0 until commentCount.coerceAtMost(64)) {
            if (pos + 4 > body.size) break
            val len = buf.getInt(pos)
            pos += 4
            if (len < 0 || pos + len > body.size) break
            val text = String(body, pos, len, StandardCharsets.UTF_8)
            pos += len
            val eq = text.indexOf('=')
            if (eq > 0) {
                val key = text.substring(0, eq).lowercase(Locale.US)
                val value = text.substring(eq + 1).trim()
                if (value.isNotEmpty() && key !in result) {
                    result[key] = value
                }
            }
        }
        return result
    }
}
