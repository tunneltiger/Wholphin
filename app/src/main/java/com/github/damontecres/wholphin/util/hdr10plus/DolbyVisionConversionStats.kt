package com.github.damontecres.wholphin.util.hdr10plus

import timber.log.Timber

object DolbyVisionConversionStats {
    @JvmStatic
    fun recordHdr10PlusToDv81Rejected(vararg args: Any?) {
        Timber.d("HDR10+ -> DV8.1 rejected: %s", args.joinToString())
    }

    @JvmStatic
    fun recordHdr10PlusToDv81Promoted(vararg args: Any?) {
        Timber.i("HDR10+ -> DV8.1 promoted: %s", args.joinToString())
    }

    @JvmStatic
    fun recordHdr10PlusL1Method(vararg args: Any?) {
        Timber.d("HDR10+ -> DV8.1 L1 method: %s", args.joinToString())
    }

    @JvmStatic
    fun recordHdr10PlusV0Repairs(vararg args: Any?) {
        Timber.d("HDR10+ -> DV8.1 v0 repairs: %s", args.joinToString())
    }

    @JvmStatic
    fun recordHdr10PlusToDv81RpuEmitted(vararg args: Any?) {
        // Pro Frame: bewusst ohne Log-Spam
    }
}
