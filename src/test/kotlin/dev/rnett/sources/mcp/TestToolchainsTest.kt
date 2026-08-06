package dev.rnett.sources.mcp

import org.junit.jupiter.api.Test
import kotlin.test.assertFalse

/**
 * Environment-independent coverage for the toolchain probe mechanism: a probe for a
 * guaranteed-absent binary MUST return `false` regardless of the environment (spec:
 * "External Toolchain Gating" — "Probe is environment-independent").
 */
class TestToolchainsTest {

    @Test
    fun testProbeReturnsFalseForGuaranteedAbsentBinary() {
        assertFalse(isToolAvailable("sources-mcp-definitely-absent-toolchain-9f2c1b"))
    }
}
