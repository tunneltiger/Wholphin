@file:OptIn(markerClass = [UnstableApi::class])

package com.github.damontecres.wholphin.util.hdr10plus

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.ColorInfo
import androidx.media3.common.DataReader
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.ExtractorsFactory
import androidx.media3.extractor.TrackOutput
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import io.mockk.verify
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import timber.log.Timber


@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class Hdr10PlusToDv81ExtractorsFactoryTest {
    @Before
    fun plantTimber() {
        Timber.uprootAll()
        Timber.plant(
            object : Timber.Tree() {
                override fun log(
                    priority: Int,
                    tag: String?,
                    message: String,
                    t: Throwable?,
                ) = Unit
            },
        )
    }

    private fun hdr10Format(): Format =
        Format
            .Builder()
            .setSampleMimeType(MimeTypes.VIDEO_H265)
            .setCodecs("hev1.2.4.L153.B0")
            .setWidth(3840)
            .setHeight(2160)
            .setFrameRate(23.976f)
            .setColorInfo(
                ColorInfo
                    .Builder()
                    .setColorSpace(C.COLOR_SPACE_BT2020)
                    .setColorRange(C.COLOR_RANGE_LIMITED)
                    .setColorTransfer(C.COLOR_TRANSFER_ST2084)
                    .setLumaBitdepth(10)
                    .setChromaBitdepth(10)
                    .build(),
            ).build()

    private fun readerFor(bytes: ByteArray): DataReader =
        object : DataReader {
            private var pos = 0

            override fun read(
                buffer: ByteArray,
                offset: Int,
                length: Int,
            ): Int {
                if (pos >= bytes.size) return C.RESULT_END_OF_INPUT
                val count = minOf(length, bytes.size - pos)
                System.arraycopy(bytes, pos, buffer, offset, count)
                pos += count
                return count
            }
        }

    private fun runSingleSample(sample: ByteArray): Pair<Format?, ByteArray> {
        var publishedFormat: Format? = null
        var emittedBytes = ByteArray(0)
        val sink =
            object : TrackOutput {
                override fun format(format: Format) {
                    publishedFormat = format
                }

                override fun sampleData(
                    input: DataReader,
                    length: Int,
                    allowEndOfInput: Boolean,
                    sampleDataPart: Int,
                ): Int {
                    val buf = ByteArray(length)
                    val read = input.read(buf, 0, length)
                    if (read > 0) emittedBytes += buf.copyOf(read)
                    return read
                }

                override fun sampleData(
                    data: androidx.media3.common.util.ParsableByteArray,
                    length: Int,
                    sampleDataPart: Int,
                ) {
                    val copy = ByteArray(length)
                    data.readBytes(copy, 0, length)
                    emittedBytes += copy
                }

                override fun sampleMetadata(
                    timeUs: Long,
                    flags: Int,
                    size: Int,
                    offset: Int,
                    cryptoData: TrackOutput.CryptoData?,
                ) = Unit
            }
        val output =
            mockk<ExtractorOutput>(relaxed = true) {
                every { track(1, C.TRACK_TYPE_VIDEO) } returns sink
            }
        val extractor = mockk<Extractor>(relaxed = true)
        val delegate =
            mockk<ExtractorsFactory> {
                every { createExtractors() } returns arrayOf(extractor)
            }

        val wrappedExtractor = Hdr10PlusToDv81ExtractorsFactory(delegate).createExtractors().single()
        wrappedExtractor.init(output)
        val wrappedOutput = slot<ExtractorOutput>()
        verify { extractor.init(capture(wrappedOutput)) }

        val video = wrappedOutput.captured.track(1, C.TRACK_TYPE_VIDEO)
        video.format(hdr10Format())
        video.sampleData(readerFor(sample), sample.size, true)
        video.sampleMetadata(0L, C.BUFFER_FLAG_KEY_FRAME, sample.size, 0, null)
        video.sampleData(readerFor(sample), sample.size, true)
        video.sampleMetadata(41_708L, 0, sample.size, 0, null)
        return publishedFormat to emittedBytes
    }

    private fun buildValidSt2094SeiNal(): ByteArray {
        val w = RpuBitWriter(64)
        // ITU-T T.35 Samsung ST 2094-40 signature
        for (b in Hdr10PlusSeiParser.ST2094_40_SIGNATURE) w.writeBits(b.toInt() and 0xFF, 8) // application_identifier = 4
        w.writeBits(1, 8) // application_version = 1
        w.writeBits(1, 2) // num_windows = 1
        w.writeBits(1000, 27) // targeted_system_display_maximum_luminance
        w.writeFlag(false) // targeted_system_display_actual_peak_luminance_flag
        // Window 0
        w.writeBits(8000, 17) // maxscl[0]
        w.writeBits(8000, 17) // maxscl[1]
        w.writeBits(8000, 17) // maxscl[2]
        w.writeBits(1200, 17) // average_maxrgb
        w.writeBits(9, 4) // num_distribution_maxrgb_percentiles = 9
        val pcts = intArrayOf(1, 5, 10, 25, 50, 75, 90, 95, 99)
        val vals = intArrayOf(50, 100, 200, 500, 1200, 2500, 4500, 6500, 8000)
        for (i in 0 until 9) {
            w.writeBits(pcts[i], 7)
            w.writeBits(vals[i], 17)
        }
        w.writeBits(10, 10) // fraction_bright_pixels
        w.writeFlag(false) // mastering_display_actual_peak_luminance_flag
        w.writeFlag(false) // tone_mapping_flag
        w.writeFlag(false) // color_saturation_mapping_flag
        w.byteAlign()
        val payload = w.data().copyOf(w.byteLength())

        val rbsp = ByteArray(2 + 2 + payload.size + 1)
        rbsp[0] = 0x4E
        rbsp[1] = 0x01
        rbsp[2] = 0x04 // payloadType = 4
        rbsp[3] = payload.size.toByte()
        System.arraycopy(payload, 0, rbsp, 4, payload.size)
        rbsp[rbsp.size - 1] = 0x80.toByte()

        // Escape 00 00 00/01/02/03 -> 00 00 03 xx
        val out = java.io.ByteArrayOutputStream()
        out.write(byteArrayOf(0, 0, 0, 1))
        var zeros = 0
        for (b in rbsp) {
            val v = b.toInt() and 0xFF
            if (zeros == 2 && v <= 3) {
                out.write(3)
                zeros = 0
            }
            out.write(v)
            zeros = if (v == 0) zeros + 1 else 0
        }
        return out.toByteArray()
    }

    @Test
    fun promotesHdr10PlusStreamAndAppendsDv81Rpu() {
        val seiNal = buildValidSt2094SeiNal()
        val sample = seiNal + byteArrayOf(0x00, 0x00, 0x00, 0x01, 0x26, 0x01, 0xAA.toByte())

        val (format, out) = runSingleSample(sample)
        assertEquals("cand=${Hdr10PlusToDv81Conversion.isHdr10Candidate(hdr10Format())} lvl=${Hdr10PlusToDv81Conversion.resolveLevel(hdr10Format())}", MimeTypes.VIDEO_DOLBY_VISION, format?.sampleMimeType)
        assertTrue(format?.codecs?.startsWith("dvhe.08.") == true)

        var foundRpu = false
        for (i in 0..out.size - 5) {
            if (out[i] == 0.toByte() && out[i + 1] == 0.toByte() && out[i + 2] == 0.toByte() && out[i + 3] == 1.toByte()) {
                val nalType = (out[i + 4].toInt() ushr 1) and 0x3F
                if (nalType == 62) foundRpu = true
            }
        }
        assertTrue("Expected appended Dolby Vision RPU NAL unit (type 62)", foundRpu)
    }

    @Test
    fun leavesPlainHdr10StreamUntouched() {
        val plainHdr10Sample = byteArrayOf(0x00, 0x00, 0x00, 0x01, 0x26, 0x01, 0xAA.toByte(), 0xBB.toByte())
        val (format, out) = runSingleSample(plainHdr10Sample)
        assertEquals(MimeTypes.VIDEO_H265, format?.sampleMimeType)
        assertEquals("hev1.2.4.L153.B0", format?.codecs)
        assertEquals(plainHdr10Sample.size * 2, out.size)
    }
}
