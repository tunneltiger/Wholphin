@file:OptIn(UnstableApi::class)

package com.github.damontecres.wholphin.util.hdr10plus

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.ColorInfo
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import com.github.damontecres.wholphin.preferences.ExperimentalPreferences
import com.github.damontecres.wholphin.preferences.enabled
import com.github.damontecres.wholphin.util.profile.MediaCodecCapabilitiesTest
import java.nio.ByteBuffer
import java.nio.ByteOrder

object Hdr10PlusToDv81Conversion {
    const val MAX_EARLY_SAMPLES_TO_SCAN = 2

    fun isWanted(
        experimental: ExperimentalPreferences,
        mediaTest: MediaCodecCapabilitiesTest,
    ): Boolean =
        experimental.enabled { convertHdr10PlusToDolbyVision } &&
            mediaTest.supportsHevcDolbyVisionProfile8()

    fun isHdr10Candidate(format: Format): Boolean {
        if (format.drmInitData != null) return false
        val mime = format.sampleMimeType
        val codecs = format.codecs.orEmpty()
        val isHevc =
            mime == MimeTypes.VIDEO_H265 ||
                codecs.startsWith("hev1", ignoreCase = true) ||
                codecs.startsWith("hvc1", ignoreCase = true)
        if (!isHevc) return false

        val color = format.colorInfo
        if (color != null && color.colorTransfer > 0 && color.colorTransfer != C.COLOR_TRANSFER_ST2084) {
            return false
        }
        return resolveLevel(format) in 1..13
    }

    fun resolveLevel(format: Format): Int {
        val frameDurationNs =
            if (format.frameRate > 0f) {
                Math.round(1_000_000_000.0 / format.frameRate.toDouble())
            } else {
                41_666_667L
            }
        return DolbyVisionLevelResolver.resolveLevel(
            width = format.width.coerceAtLeast(0),
            height = format.height.coerceAtLeast(0),
            frameDurationNs = frameDurationNs,
        )
    }

    fun advertiseAsProfile81(format: Format): Format {
        if (!isHdr10Candidate(format)) return format
        val level = resolveLevel(format)
        if (level !in 1..13) return format

        val existingColor = format.colorInfo
        val colorInfo =
            ColorInfo
                .Builder()
                .setColorSpace(
                    existingColor?.colorSpace?.takeIf { it != Format.NO_VALUE } ?: C.COLOR_SPACE_BT2020,
                ).setColorRange(
                    existingColor?.colorRange?.takeIf { it != Format.NO_VALUE } ?: C.COLOR_RANGE_LIMITED,
                ).setColorTransfer(C.COLOR_TRANSFER_ST2084)
                .setHdrStaticInfo(existingColor?.hdrStaticInfo)
                .setLumaBitdepth(10)
                .setChromaBitdepth(10)
                .build()

        val cleanedCsd =
            try {
                format.initializationData.map { HevcHdr10PlusStripper.stripSt2094_40AnnexBStrict(it) ?: it }
            } catch (_: IllegalArgumentException) {
                format.initializationData
            }

        return format
            .buildUpon()
            .setSampleMimeType(MimeTypes.VIDEO_DOLBY_VISION)
            .setCodecs(DolbyVisionLevelResolver.codecsString(level))
            .setInitializationData(cleanedCsd)
            .setColorInfo(colorInfo)
            .build()
    }

    internal fun parseStaticMetadataFromFormat(format: Format): Hdr10StaticMetadataInput {
        val raw = format.colorInfo?.hdrStaticInfo ?: return Hdr10StaticMetadataInput()
        if (raw.size < 25 || raw[0] != 0.toByte()) return Hdr10StaticMetadataInput()
        val buf = ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN)
        val maxMastering = (buf.getShort(17).toInt() and 0xFFFF).takeIf { it > 0 }?.toFloat()
        val minMasteringRaw = buf.getShort(19).toInt() and 0xFFFF
        val minMastering = if (minMasteringRaw > 0) minMasteringRaw / 10_000f else null
        val maxCll = (buf.getShort(21).toInt() and 0xFFFF).toLong().takeIf { it > 0L }
        val maxFall = (buf.getShort(23).toInt() and 0xFFFF).toLong().takeIf { it > 0L }
        return Hdr10StaticMetadataInput(
            ebmlMaxMasteringLuminance = maxMastering,
            ebmlMinMasteringLuminance = minMastering,
            ebmlMaxCll = maxCll,
            ebmlMaxFall = maxFall,
        )
    }

    internal fun containsHdr10PlusInCsd(
        format: Format,
        rbspScratch: ByteArray,
        scanOut: SeiEnvelopeScan,
    ): Boolean {
        for (csd in format.initializationData) {
            if (containsHdr10PlusSei(csd, 0, csd.size, rbspScratch, scanOut)) {
                return true
            }
        }
        return false
    }

    internal fun containsHdr10PlusSei(
        data: ByteArray,
        offset: Int,
        length: Int,
        rbspScratch: ByteArray,
        scanOut: SeiEnvelopeScan,
    ): Boolean {
        val end = offset + length
        var pos = offset
        while (pos + 4 <= end) {
            val scLen = startCodeLength(data, pos, end)
            if (scLen == 0) {
                pos++
                continue
            }
            val nalStart = pos + scLen
            if (nalStart >= end) break
            val nalEnd = findNextStartCode(data, nalStart, end)
            val nalType = (data[nalStart].toInt() ushr 1) and 0x3F
            if (nalType <= 31) break
            if (nalType == Hdr10PlusSeiParser.NAL_TYPE_PREFIX_SEI || nalType == Hdr10PlusSeiParser.NAL_TYPE_SUFFIX_SEI) {
                val nalLen = nalEnd - nalStart
                if (nalLen <= rbspScratch.size) {
                    val rbspLen = Hdr10PlusSeiParser.unescapeNal(data, nalStart, nalLen, rbspScratch)
                    if (Hdr10PlusSeiParser.scanSeiRbsp(rbspScratch, rbspLen, scanOut) && scanOut.validDynamicCount > 0) {
                        return true
                    }
                }
            }
            pos = nalEnd
        }
        return false
    }

    internal fun startCodeLength(
        data: ByteArray,
        pos: Int,
        end: Int,
    ): Int {
        if (pos + 3 <= end && data[pos] == 0.toByte() && data[pos + 1] == 0.toByte()) {
            if (data[pos + 2] == 1.toByte()) return 3
            if (pos + 4 <= end && data[pos + 2] == 0.toByte() && data[pos + 3] == 1.toByte()) return 4
        }
        return 0
    }

    internal fun findNextStartCode(
        data: ByteArray,
        from: Int,
        end: Int,
    ): Int {
        var i = from
        while (i + 2 < end) {
            if (data[i] == 0.toByte() && data[i + 1] == 0.toByte() && data[i + 2] == 1.toByte()) {
                return if (i > from && data[i - 1] == 0.toByte()) i - 1 else i
            }
            i++
        }
        return end
    }
}
