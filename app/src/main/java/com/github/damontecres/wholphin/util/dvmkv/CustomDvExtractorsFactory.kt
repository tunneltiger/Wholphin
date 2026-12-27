package com.github.damontecres.wholphin.util.dvmkv

import android.net.Uri
import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.DefaultExtractorsFactory
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorsFactory
import androidx.media3.extractor.text.DefaultSubtitleParserFactory

@UnstableApi
class CustomDvExtractorsFactory(
    private val hdr10PlusToDv81Config: Hdr10PlusToDv81Config? = null,
) : ExtractorsFactory {
    private val subtitleParserFactory = DefaultSubtitleParserFactory()

    private val sampleTransformer: MatroskaExtractor.DolbyVisionSampleTransformer? =
        hdr10PlusToDv81Config?.let { config ->
            object : MatroskaExtractor.DolbyVisionSampleTransformer {
                override fun getHdr10PlusToDv81Config(): Hdr10PlusToDv81Config = config
            }
        }

    private val delegate =
        DefaultExtractorsFactory()
            .setConstantBitrateSeekingEnabled(true)
            .setConstantBitrateSeekingAlwaysEnabled(true)
            .setSubtitleParserFactory(subtitleParserFactory)

    private fun wrap(extractors: Array<Extractor>): Array<Extractor> =
        extractors
            .map { extractor ->
                if (extractor is androidx.media3.extractor.mkv.MatroskaExtractor) {
                    MatroskaExtractor(subtitleParserFactory, 0, sampleTransformer)
                } else {
                    extractor
                }
            }.toTypedArray()

    override fun createExtractors(): Array<Extractor> = wrap(delegate.createExtractors())

    override fun createExtractors(
        uri: Uri,
        responseHeaders: Map<String, List<String>>,
    ): Array<Extractor> = wrap(delegate.createExtractors(uri, responseHeaders))
}
