package dev.rnett.sources.mcp

import dev.rnett.sources.mcp.normalization.EcosystemDetectionStep
import dev.rnett.sources.mcp.normalization.ExtractionFlatteningStep
import dev.rnett.sources.mcp.normalization.GlobalPruningStep
import dev.rnett.sources.mcp.normalization.MonorepoIsolationStep
import dev.rnett.sources.mcp.normalization.PipelineNormalizationService
import dev.rnett.sources.mcp.normalization.StructuralReorganizationStep
import dev.rnett.sources.mcp.normalization.TargetedPruningStep
import dev.rnett.sources.mcp.normalization.VcsBlacklistStep
import io.modelcontextprotocol.kotlin.sdk.server.Server
import io.modelcontextprotocol.kotlin.sdk.server.ServerOptions
import io.modelcontextprotocol.kotlin.sdk.server.ServerSession
import io.modelcontextprotocol.kotlin.sdk.server.StdioServerTransport
import io.modelcontextprotocol.kotlin.sdk.shared.Transport
import io.modelcontextprotocol.kotlin.sdk.types.Implementation
import io.modelcontextprotocol.kotlin.sdk.types.ServerCapabilities
import io.modelcontextprotocol.kotlin.sdk.types.Tool
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.io.asSink
import kotlinx.io.asSource
import kotlinx.io.buffered
import org.slf4j.LoggerFactory
import kotlin.system.exitProcess

open class SourcesMcpServer(
    private val env: SourcesMcpEnvironment = SourcesMcpEnvironment.fromEnv(),
    private val cleanupService: ViewCleanupService = ViewCleanupService(env, casGc = CasGarbageCollector(env)),
) {
    private val logger = LoggerFactory.getLogger(SourcesMcpServer::class.java)
    private val cacheService = DependencyCacheService(env)
    private val analyzer = DependencyAnalyzer(cacheService)
    private val normalizationPipeline = PipelineNormalizationService(
        ExtractionFlatteningStep(),
        MonorepoIsolationStep(),
        GlobalPruningStep(),
        EcosystemDetectionStep(),
        VcsBlacklistStep(),
        TargetedPruningStep(),
        StructuralReorganizationStep(),
    )
    private val downloader = DependencySourcesDownloader(env, normalizationPipeline)
    private val viewService = SourcesViewService(analyzer, downloader, env)
    private val syncCheckTools = SyncCheckTools(viewService)
    private val readSourcesTools = ReadSourcesTools(viewService)
    private val showActiveConfigTool = ShowActiveConfigTool()
    private val initMutex = Mutex()

    @Volatile
    private var server: Server? = null

    @Volatile
    private var stopped = false

    protected open suspend fun buildServer(): Server = Server(
        serverInfo = Implementation(
            name = "sources-mcp",
            version = BuildConfig.APP_VERSION,
        ),
        options = ServerOptions(
            capabilities = ServerCapabilities(
                tools = ServerCapabilities.Tools(listChanged = false),
            ),
        ),
    )

    suspend fun connect(transport: Transport): ServerSession = initMutex.withLock {
        check(!stopped) { "Server has been stopped" }

        val currentServer = server ?: buildServer().also { newServer ->
            registerTools(newServer)
            cleanupService.start()
            server = newServer
        }

        currentServer.createSession(transport)
    }

    private fun registerTools(server: Server) {
        syncCheckTools.registerAll(server)
        readSourcesTools.registerAll(server)
        showActiveConfigTool.registerAll(server)
    }

    /**
     * The tools this server serves, as clients list them, from a fresh unconnected server.
     * Starts nothing and needs no network; `UpdateTools` renders the per-tool docs from it.
     */
    internal suspend fun servedTools(): List<Tool> =
        buildServer().also { registerTools(it) }.tools.values.map { it.tool }

    fun start() {
        try {
            logger.info("Sources MCP server starting on stdio transport")
            val transport = StdioServerTransport(
                inputStream = System.`in`.asSource().buffered(),
                outputStream = System.out.asSink().buffered(),
            )

            runBlocking {
                val session = connect(transport)
                val done = Job()
                session.onClose { done.complete() }
                done.join()
            }
        } catch (e: Exception) {
            handleStartupFailure(e)
        }
    }

    protected open fun handleStartupFailure(cause: Throwable) {
        logger.error("Failed to start Sources MCP server", cause)
        exitProcess(1)
    }

    suspend fun stop() {
        stopped = true
        initMutex.withLock {
            server?.let { currentServer ->
                try {
                    currentServer.close()
                } catch (e: Exception) {
                    if (e is CancellationException) throw e
                    logger.warn("Error closing server", e)
                }
            }
        }
        cleanupService.stop()
    }
}

internal fun SourcesMcpServer.registerShutdownHook(): Thread {
    val hook = Thread({ runBlocking { stop() } }, "sources-mcp-shutdown-hook")
    Runtime.getRuntime().addShutdownHook(hook)
    return hook
}

fun main() {
    // kotlin-logging (used by dependencies) prints a startup line to stdout, which is the MCP stdio channel.
    System.setProperty("kotlin-logging.logStartupMessage", "false")
    val app = SourcesMcpServer()
    app.registerShutdownHook()
    app.start()
}
