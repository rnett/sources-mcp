package dev.rnett.sources.mcp

import io.modelcontextprotocol.kotlin.sdk.types.CallToolResult
import io.modelcontextprotocol.kotlin.sdk.types.TextContent

internal fun errorResult(message: String) = CallToolResult(
    content = listOf(TextContent(message)),
    isError = true,
)
