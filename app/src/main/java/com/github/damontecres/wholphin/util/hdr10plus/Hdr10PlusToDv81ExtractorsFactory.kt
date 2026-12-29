@file:OptIn(markerClass = [UnstableApi::class])

package com.github.damontecres.wholphin.util.hdr10plus

import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.DataReader
import androidx.media3.common.Format
import androidx.media3.common.util.ParsableByteArray
import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.ExtractorsFactory
import androidx.media3.extractor.ForwardingExtractor
import androidx.media3.extractor.ForwardingExtractorOutput
import androidx.media3.extractor.ForwardingExtractorsFactory
import androidx.media3.extractor.ForwardingTrackOutput
import androidx.media3.extractor.TrackOutput
import timber.log.Timber
import java.io.ByteArrayOutputStream
import java.io.EOFException

class Hdr10PlusToDv81ExtractorsFactory(
    delegate: ExtractorsFactory,
) : ForwardingExtractorsFactory(delegate) {
    override fun createExtractors(): Array<Extractor> = wrap(super.createExtractors())

    override fun createExtractors(
        uri: Uri,
        responseHeaders: Map<String, List<String>>,
    ): Array<Extractor> = wrap(super.createExtractors(uri, responseHeaders))

    private fun wrap(extractors: Array<Extractor>): Array<Extractor> =
        Array(extractors.size) { Hdr10PlusPromotingExtractor(extractors[it]) }
}

private class Hdr10PlusPromotingExtractor(
    delegate: Extractor,
) : ForwardingExtractor(delegate) {
    override fun init(output: ExtractorOutput) {
        super.init(Hdr10PlusPromotingExtractorOutput(output))
    }
}

private class Hdr10PlusPromotingExtractorOutput(
    output: ExtractorOutput,
) : ForwardingExtractorOutput(output) {
    private val videoTracks = ArrayList<Hdr10PlusConvertingTrackOutput>(1)
    private var upstreamEndedTracks = false
    private var downstreamEndedTracks = false
    private var pendingSeekMap: androidx.media3.extractor.SeekMap? = null

    override fun track(
        id: Int,
        type: Int,
    ): TrackOutput {
        val trackOutput = super.track(id, type)
        return if (type == C.TRACK_TYPE_VIDEO) {
            Hdr10PlusConvertingTrackOutput(trackOutput) { maybeFinishTracks() }.also { videoTracks.add(it) }
        } else {
            trackOutput
        }
    }

    override fun endTracks() {
        upstreamEndedTracks = true
        maybeFinishTracks()
    }

    override fun seekMap(seekMap: androidx.media3.extractor.SeekMap) {
        if (downstreamEndedTracks) {
            super.seekMap(seekMap)
        } else {
            pendingSeekMap = seekMap
        }
    }

    private fun maybeFinishTracks() {
        if (downstreamEndedTracks || !upstreamEndedTracks) return
        if (videoTracks.all { it.isDecisionReady }) {
            downstreamEndedTracks = true
            super.endTracks()
            pendingSeekMap?.let {
                pendingSeekMap = null
                super.seekMap(it)
            }
        }
    }
}

private class Hdr10PlusConvertingTrackOutput(
    delegate: TrackOutput,
    private val onDecisionReady: () -> Unit = {},
) : ForwardingTrackOutput(delegate) {
    val isDecisionReady: Boolean
        get() = state != State.PROBING
    private enum class State { PASSTHROUGH, PROBING, PROMOTED }

    private data class BufferedSample(
        val data: ByteArray,
        val timeUs: Long,
        val flags: Int,
        val cryptoData: TrackOutput.CryptoData?,
    )

    private var state = State.PASSTHROUGH
    private var baseFormat: Format? = null
    private val currentSampleStream = ByteArrayOutputStream()
    private val probeQueue = ArrayList<BufferedSample>(Hdr10PlusToDv81Conversion.MAX_EARLY_SAMPLES_TO_SCAN)

    private val encoder = DolbyVisionProfile81RpuEncoder()
    private val rbspScratch = ByteArray(Hdr10PlusSeiParser.MAX_SEI_NAL_BYTES)
    private var strippedScratch = ByteArray(8 * 1024)
    private var outputScratch = ByteArray(512 * 1024)
    private val scanOut = SeiEnvelopeScan()

    private var staticInput = Hdr10StaticMetadataInput()
    private var staticMetadata: Dv81StaticMetadata? = null
    private var staticFallbackRpu: ByteArray? = null
    private var lastDynamicL1: DolbyVisionL1? = null
    private var lastEncodedL1: DolbyVisionL1? = null
    private var lastEncodedRpu: ByteArray? = null

    override fun format(format: Format) {
        if (state == State.PROBING) flushProbe(promote = false)
        resetConversionState()
        if (!Hdr10PlusToDv81Conversion.isHdr10Candidate(format)) {
            state = State.PASSTHROUGH
            baseFormat = null
            super.format(format)
            return
        }
        onDecisionReady()
        baseFormat = format
        staticInput = Hdr10PlusToDv81Conversion.parseStaticMetadataFromFormat(format)
        if (Hdr10PlusToDv81Conversion.containsHdr10PlusInCsd(format, rbspScratch, scanOut)) {
            state = State.PROMOTED
            val promoted = Hdr10PlusToDv81Conversion.advertiseAsProfile81(format)
            Timber.i("Promoting HDR10+ video track (CSD evidence) to %s", promoted.codecs)
            super.format(promoted)
            return
        }
            onDecisionReady()
        state = State.PROBING
    }

    override fun sampleData(
        input: DataReader,
        length: Int,
        allowEndOfInput: Boolean,
    ): Int = sampleData(input, length, allowEndOfInput, TrackOutput.SAMPLE_DATA_PART_MAIN)

    override fun sampleData(
        input: DataReader,
        length: Int,
        allowEndOfInput: Boolean,
        sampleDataPart: Int,
    ): Int {
        if (state == State.PASSTHROUGH) return super.sampleData(input, length, allowEndOfInput, sampleDataPart)
        val temp = ByteArray(length)
        val read = input.read(temp, 0, length)
        if (read == C.RESULT_END_OF_INPUT) {
            if (allowEndOfInput) return C.RESULT_END_OF_INPUT
            throw EOFException()
        }
        currentSampleStream.write(temp, 0, read)
        return read
    }

    override fun sampleData(
        data: ParsableByteArray,
        length: Int,
        sampleDataPart: Int,
    ) {
        if (state == State.PASSTHROUGH) {
            super.sampleData(data, length, sampleDataPart)
            return
        }
        currentSampleStream.write(data.data, data.position, length)
        data.skipBytes(length)
    }

    override fun sampleMetadata(
        timeUs: Long,
        flags: Int,
        size: Int,
        offset: Int,
        cryptoData: TrackOutput.CryptoData?,
    ) {
        if (state == State.PASSTHROUGH) {
            super.sampleMetadata(timeUs, flags, size, offset, cryptoData)
            return
        }
        val sampleBytes = extractSampleBytes(size, offset)
        if (state == State.PROBING) {
            probeQueue.add(BufferedSample(sampleBytes, timeUs, flags, cryptoData))
            val hasHdr10Plus =
                Hdr10PlusToDv81Conversion.containsHdr10PlusSei(sampleBytes, 0, sampleBytes.size, rbspScratch, scanOut)
            if (hasHdr10Plus) {
                flushProbe(promote = true)
            } else if (probeQueue.size >= Hdr10PlusToDv81Conversion.MAX_EARLY_SAMPLES_TO_SCAN) {
                flushProbe(promote = false)
            }
            return
        }
        emitConvertedSample(sampleBytes, timeUs, flags, cryptoData)
    }

    private fun extractSampleBytes(
        size: Int,
        offset: Int,
    ): ByteArray {
        val raw = currentSampleStream.toByteArray()
        currentSampleStream.reset()
        val end = (raw.size - offset).coerceAtLeast(0)
        val start = (end - size).coerceAtLeast(0)
        return if (start == 0 && end == raw.size) raw else raw.copyOfRange(start, end)
    }

    private fun flushProbe(promote: Boolean) {
        val format = baseFormat
        if (format != null) {
            if (promote) {
                state = State.PROMOTED
                val promoted = Hdr10PlusToDv81Conversion.advertiseAsProfile81(format)
                Timber.i("Promoting HDR10+ video track to %s", promoted.codecs)
                super.format(promoted)
            } else {
                state = State.PASSTHROUGH
                super.format(format)
            }
        } else {
            state = if (promote) State.PROMOTED else State.PASSTHROUGH
        }
        onDecisionReady()
        for (sample in probeQueue) {
            if (promote) {
                emitConvertedSample(sample.data, sample.timeUs, sample.flags, sample.cryptoData)
            } else {
                super.sampleData(ParsableByteArray(sample.data), sample.data.size, TrackOutput.SAMPLE_DATA_PART_MAIN)
                super.sampleMetadata(sample.timeUs, sample.flags, sample.data.size, 0, sample.cryptoData)
            }
        }
        probeQueue.clear()
    }

    private fun emitConvertedSample(
        src: ByteArray,
        timeUs: Long,
        flags: Int,
        cryptoData: TrackOutput.CryptoData?,
    ) {
        if ((flags and C.BUFFER_FLAG_ENCRYPTED) != 0 || src.size < 4) {
            super.sampleData(byteArrayReader(src), src.size, true)
            super.sampleMetadata(timeUs, flags, src.size, 0, cryptoData)
            return
        }

        var dynamicMeta: Hdr10PlusDynamicMetadata? = null
        var conflictingDynamic = false
        var hasSt2094Sei = false

        var pos = 0
        while (pos + 4 <= src.size) {
            val scLen = Hdr10PlusToDv81Conversion.startCodeLength(src, pos, src.size)
            if (scLen == 0) {
                pos++
                continue
            }
            val nalStart = pos + scLen
            if (nalStart >= src.size) break
            val nalEnd = Hdr10PlusToDv81Conversion.findNextStartCode(src, nalStart, src.size)
            val nalType = (src[nalStart].toInt() ushr 1) and 0x3F
            if (nalType <= 31) break

            if (nalType == Hdr10PlusSeiParser.NAL_TYPE_PREFIX_SEI || nalType == Hdr10PlusSeiParser.NAL_TYPE_SUFFIX_SEI) {
                val nalLen = nalEnd - nalStart
                if (nalLen <= rbspScratch.size) {
                    val rbspLen = Hdr10PlusSeiParser.unescapeNal(src, nalStart, nalLen, rbspScratch)
                    if (Hdr10PlusSeiParser.scanSeiRbsp(rbspScratch, rbspLen, scanOut)) {
                        if (scanOut.st2094MessageCount > 0) hasSt2094Sei = true
                        if (scanOut.conflictingDynamic) conflictingDynamic = true
                        scanOut.masteringDisplay?.let { mdcv ->
                            if (staticInput.seiMasteringDisplay == null) {
                                staticInput = staticInput.copy(seiMasteringDisplay = mdcv)
                                staticMetadata = null
                            }
                        }
                        scanOut.contentLightLevel?.let { cll ->
                            if (staticInput.seiContentLightLevel == null) {
                                staticInput = staticInput.copy(seiContentLightLevel = cll)
                                staticMetadata = null
                            }
                        }
                        val dyn = scanOut.dynamic
                        if (dyn != null && !conflictingDynamic) {
                            val prev = dynamicMeta
                            if (prev == null) dynamicMeta = dyn
                            else if (prev != dyn) {
                                conflictingDynamic = true
                                dynamicMeta = null
                            }
                        }
                    }
                }
            }
            pos = nalEnd
        }

        val resolvedStatic =
            staticMetadata ?: Hdr10PlusToDolbyVisionMapper.resolveStatic(staticInput).also { staticMetadata = it }
        val rpuNal = resolveRpuNal(resolvedStatic, if (conflictingDynamic) null else dynamicMeta)

        val maxOutSize = src.size + 4 + rpuNal.size
        if (outputScratch.size < maxOutSize) outputScratch = ByteArray(maxOf(maxOutSize, outputScratch.size * 2))
        var outPos = 0
        if (!hasSt2094Sei) {
            System.arraycopy(src, 0, outputScratch, 0, src.size)
            outPos = src.size
        } else {
            pos = 0
            while (pos < src.size) {
                val scLen = Hdr10PlusToDv81Conversion.startCodeLength(src, pos, src.size)
                if (scLen == 0) {
                    outputScratch[outPos++] = src[pos]
                    pos++
                    continue
                }
                val nalStart = pos + scLen
                if (nalStart >= src.size) {
                    System.arraycopy(src, pos, outputScratch, outPos, src.size - pos); outPos += src.size - pos
                    break
                }
                val nalEnd = Hdr10PlusToDv81Conversion.findNextStartCode(src, nalStart, src.size)
                val nalType = (src[nalStart].toInt() ushr 1) and 0x3F
                if (nalType == Hdr10PlusSeiParser.NAL_TYPE_PREFIX_SEI || nalType == Hdr10PlusSeiParser.NAL_TYPE_SUFFIX_SEI) {
                    val nalLen = nalEnd - nalStart
                    if (nalLen <= rbspScratch.size) {
                        val rbspLen = Hdr10PlusSeiParser.unescapeNal(src, nalStart, nalLen, rbspScratch)
                        val outCap = HevcHdr10PlusStripper.strictFilterOutputCapacity(rbspLen)
                        if (strippedScratch.size < outCap) strippedScratch = ByteArray(outCap)
                        val filteredLen = HevcHdr10PlusStripper.filterUnescapedSeiStrictInto(rbspScratch, rbspLen, strippedScratch)
                        if (filteredLen == HevcHdr10PlusStripper.STRICT_FILTER_KEEP) {
                            System.arraycopy(src, pos, outputScratch, outPos, nalEnd - pos); outPos += nalEnd - pos
                        } else if (filteredLen > 0) {
                            System.arraycopy(src, pos, outputScratch, outPos, scLen); outPos += scLen
                            System.arraycopy(strippedScratch, 0, outputScratch, outPos, filteredLen); outPos += filteredLen
                        }
                    } else {
                        System.arraycopy(src, pos, outputScratch, outPos, nalEnd - pos); outPos += nalEnd - pos
                    }
                } else {
                    System.arraycopy(src, pos, outputScratch, outPos, nalEnd - pos); outPos += nalEnd - pos
                }
                pos = nalEnd
            }
        }

        outputScratch[outPos++] = 0
        outputScratch[outPos++] = 0
        outputScratch[outPos++] = 0
        outputScratch[outPos++] = 1
        System.arraycopy(rpuNal, 0, outputScratch, outPos, rpuNal.size)
        outPos += rpuNal.size

        super.sampleData(ParsableByteArray(outputScratch, outPos), outPos, TrackOutput.SAMPLE_DATA_PART_MAIN)
        super.sampleMetadata(timeUs, flags, outPos, 0, cryptoData)
    }

    private fun resolveRpuNal(
        staticMeta: Dv81StaticMetadata,
        dynamicMeta: Hdr10PlusDynamicMetadata?,
    ): ByteArray {
        val candidates = listOfNotNull(
            dynamicMeta?.let {
                Hdr10PlusToDolbyVisionMapper.mapDynamic(it, staticMeta, (lastDynamicL1 ?: staticMeta.staticL1).maxPq)?.l1?.also { l1 ->
                    lastDynamicL1 = l1
                }
            },
            lastDynamicL1,
            staticMeta.staticL1,
        )
        val targetL1 = candidates.first()
        val cached = lastEncodedRpu
        if (cached != null && lastEncodedL1 == targetL1) return cached
        return encoder
            .encode(targetL1, staticMeta.l6, staticMeta.sourceMinPq, staticMeta.sourceMaxPq, sceneRefresh = true)
            .also {
                lastEncodedL1 = targetL1
                lastEncodedRpu = it
            }
    }

    private fun byteArrayReader(bytes: ByteArray, limit: Int = bytes.size): DataReader =
        object : DataReader {
            private var pos = 0
            override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                if (pos >= limit) return C.RESULT_END_OF_INPUT
                val count = minOf(length, limit - pos)
                System.arraycopy(bytes, pos, buffer, offset, count)
                pos += count
                return count
            }
        }

    private fun resetConversionState() {
        currentSampleStream.reset()
        probeQueue.clear()
        staticMetadata = null
        staticFallbackRpu = null
        lastDynamicL1 = null
        lastEncodedL1 = null
        lastEncodedRpu = null
    }
}
