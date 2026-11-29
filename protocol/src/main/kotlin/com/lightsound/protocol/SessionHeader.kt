package com.lightsound.protocol

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.CodingErrorAction
import java.nio.charset.StandardCharsets
import java.security.MessageDigest

data class SessionHeader(
    val sessionId: Long,
    val fileSize: Long,
    val symbolSize: Int,
    val sourceCount: Long,
    val fountainCodeId: Int,
    val codeParameterVersion: Int,
    val fountainSeed: Long,
    val compressionPresetId: Int,
    val gridColumns: Int,
    val gridRows: Int,
    val bitsPerCell: Int,
    val borderLayoutId: Int,
    val fileName: String,
    val mimeType: String,
    val sha256: ByteArray,
) {
    init {
        requireUnsigned(sessionId, U32_MAX, "sessionId")
        require(fileSize >= 0) { "fileSize must be non-negative" }
        require(symbolSize in 1..U16_MAX) { "symbolSize must be in 1..65535" }
        requireUnsigned(sourceCount, U32_MAX, "sourceCount")
        require(fountainCodeId == LT_CODE_ID) { "unsupported fountainCodeId" }
        require(codeParameterVersion == CODE_PARAMETER_VERSION) { "unsupported codeParameterVersion" }
        requireUnsigned(fountainSeed, U32_MAX, "fountainSeed")
        require(compressionPresetId in 0..U8_MAX) { "compressionPresetId must be in 0..255" }
        require(gridColumns in 0..U16_MAX) { "gridColumns must be in 0..65535" }
        require(gridRows in 0..U16_MAX) { "gridRows must be in 0..65535" }
        require(bitsPerCell in 0..U8_MAX) { "bitsPerCell must be in 0..255" }
        require(borderLayoutId in 0..U8_MAX) { "borderLayoutId must be in 0..255" }
        require(fileName.isNotEmpty()) { "fileName must not be empty" }
        require(!fileName.contains('/') && !fileName.contains('\\')) { "fileName must not contain path separators" }
        require(!fileName.contains('\u0000')) { "fileName must not contain NUL" }
        require(mimeType.isNotEmpty() && mimeType.all { it.code in 0x20..0x7E }) {
            "mimeType must contain printable ASCII characters"
        }
        require(sha256.size == SHA256_SIZE) { "sha256 must contain exactly 32 bytes" }
        val expectedCount = if (fileSize == 0L) 0L else (fileSize / symbolSize) +
            if (fileSize % symbolSize == 0L) 0L else 1L
        require(sourceCount == expectedCount) { "sourceCount must equal ceil(fileSize / symbolSize)" }
        require(fileName.encodeToByteArray().size <= MAX_FILE_NAME_BYTES) { "UTF-8 file name exceeds 1024 bytes" }
        require(mimeType.length <= MAX_MIME_BYTES) { "MIME type exceeds 127 bytes" }
    }

    fun encode(): ByteArray {
        val fileNameBytes = fileName.toByteArray(StandardCharsets.UTF_8)
        val mimeBytes = mimeType.toByteArray(StandardCharsets.US_ASCII)
        val totalLength = FIXED_PACKET_SIZE + fileNameBytes.size + mimeBytes.size
        require(totalLength <= U16_MAX) { "session header is too large" }

        val output = ByteBuffer.allocate(totalLength).order(ByteOrder.BIG_ENDIAN)
        output.put(MAGIC)
        output.put(PROTOCOL_VERSION.toByte())
        output.put(TYPE_SESSION_HEADER.toByte())
        output.putShort(totalLength.toShort())
        output.putInt(sessionId.toInt())
        output.putLong(fileSize)
        output.putShort(symbolSize.toShort())
        output.putInt(sourceCount.toInt())
        output.put(fountainCodeId.toByte())
        output.put(codeParameterVersion.toByte())
        output.putInt(fountainSeed.toInt())
        output.put(compressionPresetId.toByte())
        output.putShort(gridColumns.toShort())
        output.putShort(gridRows.toShort())
        output.put(bitsPerCell.toByte())
        output.put(borderLayoutId.toByte())
        output.putShort(fileNameBytes.size.toShort())
        output.put(mimeBytes.size.toByte())
        output.put(sha256)
        output.put(fileNameBytes)
        output.put(mimeBytes)
        output.putInt(Crc32.calculate(output.array().copyOfRange(0, totalLength - CRC_SIZE)).toInt())
        return output.array()
    }

    override fun equals(other: Any?): Boolean = other is SessionHeader &&
        sessionId == other.sessionId && fileSize == other.fileSize && symbolSize == other.symbolSize &&
        sourceCount == other.sourceCount && fountainCodeId == other.fountainCodeId &&
        codeParameterVersion == other.codeParameterVersion && fountainSeed == other.fountainSeed &&
        compressionPresetId == other.compressionPresetId && gridColumns == other.gridColumns &&
        gridRows == other.gridRows && bitsPerCell == other.bitsPerCell && borderLayoutId == other.borderLayoutId &&
        fileName == other.fileName && mimeType == other.mimeType && sha256.contentEquals(other.sha256)

    override fun hashCode(): Int = 31 * listOf(
        sessionId, fileSize, symbolSize, sourceCount, fountainCodeId, codeParameterVersion,
        fountainSeed, compressionPresetId, gridColumns, gridRows, bitsPerCell, borderLayoutId,
        fileName, mimeType,
    ).hashCode() + sha256.contentHashCode()

    companion object {
        const val LT_CODE_ID = 1
        const val CODE_PARAMETER_VERSION = 1
        const val SHA256_SIZE = 32
        const val MAX_FILE_NAME_BYTES = 1024
        const val MAX_MIME_BYTES = 127

        const val U8_MAX = 0xFF
        const val U16_MAX = 0xFFFF
        const val U32_MAX = 0xFFFF_FFFFL

        private const val FIXED_PACKET_SIZE = 78
        private const val CRC_SIZE = 4
        private const val PROTOCOL_VERSION = 1
        private const val TYPE_SESSION_HEADER = 0
        private val MAGIC = byteArrayOf('L'.code.toByte(), 'S'.code.toByte(), 'N'.code.toByte(), 'D'.code.toByte())

        fun forFile(
            sessionId: Long,
            fileName: String,
            mimeType: String,
            fileBytes: ByteArray,
            symbolSize: Int = 1024,
            fountainSeed: Long = 0,
        ): SessionHeader {
            require(symbolSize in 1..U16_MAX) { "symbolSize must be in 1..65535" }
            val sourceCount = if (fileBytes.isEmpty()) 0L else
                (fileBytes.size.toLong() / symbolSize) + if (fileBytes.size % symbolSize == 0) 0L else 1L
            return SessionHeader(
                sessionId = sessionId,
                fileSize = fileBytes.size.toLong(),
                symbolSize = symbolSize,
                sourceCount = sourceCount,
                fountainCodeId = LT_CODE_ID,
                codeParameterVersion = CODE_PARAMETER_VERSION,
                fountainSeed = fountainSeed,
                compressionPresetId = 0,
                gridColumns = 0,
                gridRows = 0,
                bitsPerCell = 0,
                borderLayoutId = 0,
                fileName = fileName,
                mimeType = mimeType,
                sha256 = MessageDigest.getInstance("SHA-256").digest(fileBytes),
            )
        }

        fun decode(packet: ByteArray): SessionHeader {
            if (packet.size < FIXED_PACKET_SIZE) throw PacketFormatException(PacketError.BAD_LENGTH)
            val input = ByteBuffer.wrap(packet).order(ByteOrder.BIG_ENDIAN)
            if (!matchesMagic(input)) throw PacketFormatException(PacketError.BAD_MAGIC)
            if (readU8(input) != PROTOCOL_VERSION) throw PacketFormatException(PacketError.UNSUPPORTED_VERSION)
            if (readU8(input) != TYPE_SESSION_HEADER) throw PacketFormatException(PacketError.WRONG_PACKET_TYPE)
            val declaredLength = readU16(input)
            if (declaredLength != packet.size) throw PacketFormatException(PacketError.BAD_LENGTH)
            val expectedCrc = readU32AtEnd(packet)
            val actualCrc = Crc32.calculate(packet.copyOfRange(0, packet.size - CRC_SIZE))
            if (expectedCrc != actualCrc) throw PacketFormatException(PacketError.BAD_CRC)

            val sessionId = readU32(input)
            val fileSize = input.long
            val symbolSize = readU16(input)
            val sourceCount = readU32(input)
            val fountainCodeId = readU8(input)
            val parameterVersion = readU8(input)
            val fountainSeed = readU32(input)
            val compressionPresetId = readU8(input)
            val gridColumns = readU16(input)
            val gridRows = readU16(input)
            val bitsPerCell = readU8(input)
            val borderLayoutId = readU8(input)
            val fileNameLength = readU16(input)
            val mimeLength = readU8(input)
            val digest = ByteArray(SHA256_SIZE)
            input.get(digest)

            val remainingBeforeCrc = packet.size - CRC_SIZE - input.position()
            if (fileNameLength + mimeLength != remainingBeforeCrc || fileNameLength > MAX_FILE_NAME_BYTES || mimeLength > MAX_MIME_BYTES) {
                throw PacketFormatException(PacketError.BAD_LENGTH)
            }
            val fileNameBytes = ByteArray(fileNameLength)
            input.get(fileNameBytes)
            val mimeBytes = ByteArray(mimeLength)
            input.get(mimeBytes)
            val fileName = decodeUtf8(fileNameBytes)
            val mimeType = decodeAscii(mimeBytes)

            return try {
                SessionHeader(
                    sessionId, fileSize, symbolSize, sourceCount, fountainCodeId, parameterVersion,
                    fountainSeed, compressionPresetId, gridColumns, gridRows, bitsPerCell,
                    borderLayoutId, fileName, mimeType, digest,
                )
            } catch (error: IllegalArgumentException) {
                throw PacketFormatException(PacketError.INVALID_FIELDS, error)
            }
        }

        private fun matchesMagic(buffer: ByteBuffer): Boolean {
            if (buffer.remaining() < MAGIC.size) return false
            return MAGIC.all { expected -> buffer.get() == expected }
        }

        private fun decodeUtf8(bytes: ByteArray): String = try {
            StandardCharsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(bytes)).toString()
        } catch (error: Exception) {
            throw PacketFormatException(PacketError.INVALID_FIELDS, error)
        }

        private fun decodeAscii(bytes: ByteArray): String {
            if (bytes.any { (it.toInt() and 0xFF) !in 0x20..0x7E }) {
                throw PacketFormatException(PacketError.INVALID_FIELDS)
            }
            return String(bytes, StandardCharsets.US_ASCII)
        }

        private fun readU8(buffer: ByteBuffer): Int = buffer.get().toInt() and 0xFF
        private fun readU16(buffer: ByteBuffer): Int = buffer.short.toInt() and 0xFFFF
        private fun readU32(buffer: ByteBuffer): Long = buffer.int.toLong() and U32_MAX
        private fun readU32AtEnd(packet: ByteArray): Long = ByteBuffer.wrap(packet, packet.size - CRC_SIZE, CRC_SIZE)
            .order(ByteOrder.BIG_ENDIAN).int.toLong() and U32_MAX
        private fun requireUnsigned(value: Long, max: Long, name: String) {
            require(value in 0..max) { "$name must be in 0..$max" }
        }
    }
}

enum class PacketError {
    BAD_LENGTH,
    BAD_MAGIC,
    UNSUPPORTED_VERSION,
    WRONG_PACKET_TYPE,
    WRONG_SESSION,
    BAD_CRC,
    INVALID_FIELDS,
}

class PacketFormatException(
    val error: PacketError,
    cause: Throwable? = null,
) : IllegalArgumentException("Invalid LightSound packet: $error", cause)
