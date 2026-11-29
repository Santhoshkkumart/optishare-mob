package com.lightsound.codec

import com.lightsound.protocol.LtFountainDecoder
import com.lightsound.protocol.SessionHeader
import com.lightsound.protocol.SymbolReception
import java.io.File
import java.io.FileInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Locale
import java.util.zip.GZIPInputStream

/** Offline regression harness for Stage 4 luma recordings. */
fun main(args: Array<String>) {
    val options = parseOptions(args)
    val input = File(options.getValue("input"))
    require(input.isDirectory) { "input must be a Stage 4 recording directory" }
    val roi = options.getValue("roi").split(',').map(String::toInt)
    require(roi.size == 4) { "--roi must be x,y,width,height in source-frame pixels" }
    val config = CodecConfig(
        columns = options["columns"]?.toInt() ?: 44,
        rows = options["rows"]?.toInt() ?: 44,
        cellPixels = options["cell-pixels"]?.toInt() ?: 12,
        quietZoneCells = 2,
    )
    val outputDirectory = File(options["output"] ?: File(input, "decoded").path).apply { mkdirs() }
    val csv = File(input, "frames.csv")
    require(csv.isFile) { "frames.csv is missing from the recording" }
    val capacityBytes = FrameRenderer.dataCells(config).size / 8
    var header: SessionHeader? = null
    var decoder: LtFountainDecoder? = null
    var accepted = 0
    var crcOrFormatFailures = 0
    var frameFailures = 0
    var cleanFrames = 0
    var totalDecodeMs = 0.0
    var firstTimestamp = 0L
    var lastTimestamp = 0L
    var output: File? = null

    val frames = readFrameRows(csv)
    require(frames.isNotEmpty()) { "the recording contains no luma frames" }
    for ((index, row) in frames.withIndex()) {
        if (output != null) break
        val started = System.nanoTime()
        try {
            val sourceWidth = row.width
            val sourceHeight = row.height
            require(roi[0] >= 0 && roi[1] >= 0 && roi[2] > 0 && roi[3] > 0 &&
                roi[0] + roi[2] <= sourceWidth && roi[1] + roi[3] <= sourceHeight) {
                "ROI $roi is outside ${sourceWidth}x$sourceHeight source frame"
            }
            val packed = readGrayFrame(File(input, row.fileName), sourceWidth, sourceHeight)
            val cropped = resizeRoi(packed, roi, config)
            val frame = FrameDecoder.decode(cropped, capacityBytes, config)
            cleanFrames++
            val bytes = frame.payload
            val sessionHeader = readHeaderPacket(bytes)
            if (sessionHeader != null) {
                header = sessionHeader
                decoder = LtFountainDecoder(sessionHeader)
                println("session_header session=${sessionHeader.sessionId} name=${sessionHeader.fileName} size=${sessionHeader.fileSize} grid=${sessionHeader.gridColumns}x${sessionHeader.gridRows} symbol_size=${sessionHeader.symbolSize} K=${sessionHeader.sourceCount}")
            } else {
                val currentHeader = header
                val currentDecoder = decoder
                if (currentHeader != null && currentDecoder != null && isDataPacket(bytes)) {
                    when (currentDecoder.addPacket(bytes.copyOf(currentHeader.symbolSize + DATA_PACKET_OVERHEAD))) {
                        SymbolReception.ACCEPTED -> accepted++
                        SymbolReception.CRC_FAILED, SymbolReception.REJECTED -> crcOrFormatFailures++
                        SymbolReception.DUPLICATE -> Unit
                    }
                    if (currentDecoder.isComplete) {
                        val decoded = currentDecoder.decodedFileBytes()
                        val target = File(outputDirectory, currentHeader.fileName)
                        target.writeBytes(decoded)
                        output = target
                        println("file_hash=OK output=${target.absolutePath} bytes=${decoded.size}")
                    }
                }
            }
            if (firstTimestamp == 0L) firstTimestamp = row.sensorTimestampNs
            lastTimestamp = row.sensorTimestampNs
            totalDecodeMs += (System.nanoTime() - started) / 1_000_000.0
            if (index % 30 == 0) {
                println("decode_progress frames=${index + 1}/${frames.size} clean=$cleanFrames symbols=${decoder?.acceptedSymbols ?: 0}/${header?.sourceCount ?: 0} finder_score=${String.format(Locale.US, "%.3f", frame.averageFinderScore)} threshold=${frame.threshold}")
            }
        } catch (error: Exception) {
            frameFailures++
            totalDecodeMs += (System.nanoTime() - started) / 1_000_000.0
            if (frameFailures <= 5) System.err.println("frame_decode_failed file=${row.fileName} error=${error.message}")
        }
    }

    val durationSeconds = if (lastTimestamp > firstTimestamp) (lastTimestamp - firstTimestamp) / 1_000_000_000.0 else 0.0
    val fps = if (durationSeconds > 0.0) (frames.size - 1) / durationSeconds else 0.0
    println("recording_metrics frames=${frames.size} decoded_frames=$cleanFrames frame_failures=$frameFailures symbol_crc_or_format_failures=$crcOrFormatFailures accepted_unique_symbols=${decoder?.acceptedSymbols ?: 0} K=${header?.sourceCount ?: 0} camera_fps=${String.format(Locale.US, "%.3f", fps)} avg_offline_decode_ms=${String.format(Locale.US, "%.3f", totalDecodeMs / frames.size)}")
    if (output == null) error("decode incomplete: no file hash verification; adjust --roi or record more clean frames")
}

private data class RecordedFrame(val sensorTimestampNs: Long, val width: Int, val height: Int, val fileName: String)

private fun readFrameRows(csv: File): List<RecordedFrame> = csv.bufferedReader().useLines { lines ->
    lines.drop(1).filter { it.isNotBlank() }.map { line ->
        val columns = line.split(',')
        require(columns.size >= 11) { "bad frames.csv row: $line" }
        RecordedFrame(
            sensorTimestampNs = columns[1].toLong(),
            width = columns[3].toInt(),
            height = columns[4].toInt(),
            fileName = columns[10],
        )
    }.toList()
}

private fun readGrayFrame(file: File, width: Int, height: Int): GrayImage {
    val expected = width.toLong() * height
    require(expected in 1..64_000_000) { "frame dimensions exceed the offline decoder's 64 MP cap" }
    val bytes = GZIPInputStream(FileInputStream(file)).use { it.readBytes() }
    require(bytes.size.toLong() == expected) { "${file.name} has ${bytes.size} bytes; expected $expected" }
    return GrayImage(width, height, bytes)
}

private fun resizeRoi(source: GrayImage, roi: List<Int>, config: CodecConfig): GrayImage {
    val left = roi[0]
    val top = roi[1]
    val width = roi[2]
    val height = roi[3]
    val pixels = ByteArray(config.imageWidth * config.imageHeight)
    for (y in 0 until config.imageHeight) {
        val sampleY = top + (y + 0.5) * height / config.imageHeight - 0.5
        for (x in 0 until config.imageWidth) {
            val sampleX = left + (x + 0.5) * width / config.imageWidth - 0.5
            pixels[y * config.imageWidth + x] = source.sampleBilinear(sampleX, sampleY).toInt().coerceIn(0, 255).toByte()
        }
    }
    return GrayImage(config.imageWidth, config.imageHeight, pixels)
}

private fun readHeaderPacket(frameBytes: ByteArray): SessionHeader? {
    if (frameBytes.size < HEADER_LENGTH_OFFSET + 2 || !frameBytes.copyOfRange(0, MAGIC.size).contentEquals(MAGIC)) return null
    if ((frameBytes[4].toInt() and 0xFF) != 1 || (frameBytes[5].toInt() and 0xFF) != 0) return null
    val packetSize = ByteBuffer.wrap(frameBytes, HEADER_LENGTH_OFFSET, 2).order(ByteOrder.BIG_ENDIAN).short.toInt() and 0xFFFF
    if (packetSize !in HEADER_MIN_SIZE..frameBytes.size) return null
    return runCatching { SessionHeader.decode(frameBytes.copyOf(packetSize)) }.getOrNull()
}

private fun isDataPacket(bytes: ByteArray): Boolean = bytes.size >= 6 &&
    bytes.copyOfRange(0, MAGIC.size).contentEquals(MAGIC) &&
    (bytes[4].toInt() and 0xFF) == 1 && (bytes[5].toInt() and 0xFF) == 1

private fun parseOptions(args: Array<String>): Map<String, String> {
    val result = mutableMapOf<String, String>()
    var index = 0
    while (index < args.size) {
        val key = args[index].removePrefix("--")
        require(index + 1 < args.size) { "missing value for --$key" }
        result[key] = args[index + 1]
        index += 2
    }
    require("input" in result && "roi" in result) { "usage: --input RECORDING_DIR --roi x,y,width,height [--output DIR] [--columns 44 --rows 44 --cell-pixels 12]" }
    return result
}

private const val HEADER_LENGTH_OFFSET = 6
private const val HEADER_MIN_SIZE = 78
private const val DATA_PACKET_OVERHEAD = 18
private val MAGIC = byteArrayOf('L'.code.toByte(), 'S'.code.toByte(), 'N'.code.toByte(), 'D'.code.toByte())
