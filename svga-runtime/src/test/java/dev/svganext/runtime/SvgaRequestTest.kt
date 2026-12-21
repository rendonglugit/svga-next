// SPDX-License-Identifier: Apache-2.0
package dev.svganext.runtime

import org.junit.Assert.*
import org.junit.Test
import java.io.File

class SvgaRequestTest {
    @Test fun sourceIdentityDefinesCacheKey() {
        val assetA = SvgaRequest(SvgaSource.Asset("demo.svga"))
        val assetACopy = SvgaRequest(SvgaSource.Asset("demo.svga"))
        val assetB = SvgaRequest(SvgaSource.Asset("other.svga"))
        assertEquals(assetA.cacheKey, assetACopy.cacheKey)
        assertNotEquals(assetA.cacheKey, assetB.cacheKey)
    }

    @Test fun samplingTierKeepsOriginalKeyAndSeparatesOnlyFixedPresets() {
        val source = SvgaSource.Asset("demo.svga")
        val original = SvgaRequest(source)
        val small = SvgaRequest(source, SvgaDecodeTier.SMALL)
        val medium = SvgaRequest(source, SvgaDecodeTier.MEDIUM)
        assertEquals("asset:demo.svga", original.cacheKey)
        assertEquals("tier:SMALL:asset:demo.svga", small.cacheKey)
        assertNotEquals(small.cacheKey, medium.cacheKey)
        assertEquals(small.cacheKey, small.copy().cacheKey)
    }

    @Test fun relativePathsAndNetworkProtocolsAreValidated() {
        assertThrows(IllegalArgumentException::class.java) { SvgaSource.Asset("../demo.svga") }
        assertThrows(IllegalArgumentException::class.java) { SvgaSource.Asset("/demo.svga") }
        assertThrows(IllegalArgumentException::class.java) { SvgaSource.Url("file:///demo.svga") }
        assertEquals(0L, SvgaConfig(0).memoryCacheBytes)
        assertThrows(IllegalArgumentException::class.java) { SvgaConfig(-1) }
    }

    @Test fun changedLocalFileDoesNotReuseAnOldResourceKey() {
        val file = File.createTempFile("svga-runtime", ".svga")
        try {
            val request = SvgaRequest(SvgaSource.File(file))
            file.writeBytes(byteArrayOf(1))
            val oldKey = request.cacheKey
            file.writeBytes(byteArrayOf(1, 2))
            assertNotEquals(oldKey, request.cacheKey)
        } finally {
            file.delete()
        }
    }
}
