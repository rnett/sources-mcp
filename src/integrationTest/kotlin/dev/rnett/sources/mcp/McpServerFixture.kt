package dev.rnett.sources.mcp

import io.modelcontextprotocol.kotlin.sdk.ExperimentalMcpApi
import io.modelcontextprotocol.kotlin.sdk.client.Client
import io.modelcontextprotocol.kotlin.sdk.client.ClientOptions
import io.modelcontextprotocol.kotlin.sdk.server.ServerSession
import io.modelcontextprotocol.kotlin.sdk.testing.ChannelTransport
import io.modelcontextprotocol.kotlin.sdk.types.Implementation

@OptIn(ExperimentalMcpApi::class)
internal class McpServerFixture(
    val sourcesMcpServer: SourcesMcpServer,
) {
    private val transports = ChannelTransport.createLinkedPair()

    val client = Client(
        clientInfo = Implementation(name = "sources-mcp-integration-test", version = "1.0.0"),
        options = ClientOptions(),
    )

    suspend fun connect(): ServerSession {
        val session = sourcesMcpServer.connect(transports.serverTransport)
        client.connect(transports.clientTransport)
        return session
    }

    suspend fun close() {
        try {
            client.close()
        } finally {
            sourcesMcpServer.stop()
        }
    }
}
