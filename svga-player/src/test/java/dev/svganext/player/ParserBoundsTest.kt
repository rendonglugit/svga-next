// SPDX-License-Identifier: Apache-2.0
package dev.svganext.player

import java.io.ByteArrayInputStream
import java.io.IOException
import java.util.concurrent.CancellationException
import org.junit.Assert.*
import org.junit.Test

class ParserBoundsTest {
    @Test fun rejectsLimitPlusOneButAllowsExactLimit() {
        assertArrayEquals(ByteArray(4), readBounded(ByteArrayInputStream(ByteArray(4)), 4))
        assertThrows(IOException::class.java) {
            readBounded(ByteArrayInputStream(ByteArray(5)), 4)
        }
    }

    @Test fun cancelledReadDoesNotConsumeInput() {
        val input = ByteArrayInputStream(ByteArray(8))
        assertThrows(CancellationException::class.java) { readBounded(input, 8) { true } }
        assertEquals(8, input.available())
    }

    @Test fun limitsRejectNonPositiveValues() {
        assertThrows(IllegalArgumentException::class.java) { SvgaDecodeLimits(maxInputBytes = 0) }
    }
}
