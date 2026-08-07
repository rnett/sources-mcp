package dev.rnett.sources.mcp

import org.junit.jupiter.api.Test
import kotlin.test.assertEquals

class SourcesViewServiceParallelismConfigTest {

    @Test
    fun `valid environment value overrides processor count`() {
        assertEquals(3, resolveParallelism(mapOf("SOURCES_VIEW_PARALLELISM" to "3")))
    }

    @Test
    fun `missing environment value uses processor count`() {
        assertEquals(Runtime.getRuntime().availableProcessors().coerceAtLeast(1), resolveParallelism(emptyMap()))
    }

    @Test
    fun `non-integer environment value uses processor count`() {
        assertEquals(
            Runtime.getRuntime().availableProcessors().coerceAtLeast(1),
            resolveParallelism(mapOf("SOURCES_VIEW_PARALLELISM" to "not-an-int")),
        )
    }

    @Test
    fun `zero environment value is coerced to one`() {
        assertEquals(1, resolveParallelism(mapOf("SOURCES_VIEW_PARALLELISM" to "0")))
    }

    @Test
    fun `negative environment value is coerced to one`() {
        assertEquals(1, resolveParallelism(mapOf("SOURCES_VIEW_PARALLELISM" to "-5")))
    }

    @Test
    fun `large environment value is retained`() {
        assertEquals(
            Int.MAX_VALUE,
            resolveParallelism(mapOf("SOURCES_VIEW_PARALLELISM" to Int.MAX_VALUE.toString())),
        )
    }
}
