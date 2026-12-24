package com.autopanel.core.mcp

import android.content.Context
import com.autopanel.core.domain.ActiveAccountIdentityProvider
import dagger.hilt.android.qualifiers.ApplicationContext
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

@JvmInline
value class McpAgentId(val value: String)

enum class McpScope {
    STATUS_READ,
    TASK_READ,
    SCRIPT_READ,
    DEPENDENCY_READ,
    ENV_READ_METADATA,
    LOG_READ,
    TASK_WRITE,
    SCRIPT_WRITE,
    DEPENDENCY_WRITE,
    ENV_WRITE,
    TASK_EXECUTE
}

enum class McpRiskLevel { LOW_READ, SENSITIVE_READ, CONTROLLED_WRITE, EXECUTION, HIGH_RISK }

enum class McpWriteApprovalMode {
    PER_OPERATION,
    SILENT_FOR_REGISTERED_TOOLS
}

data class McpAgent(
    val id: McpAgentId,
    val name: String,
    val scopes: Set<McpScope>,
    val allowedAccountIds: Set<String>,
    val createdAtEpochMs: Long,
    val lastUsedAtEpochMs: Long? = null,
    val writeApprovalMode: McpWriteApprovalMode = McpWriteApprovalMode.PER_OPERATION
)

data class McpIssuedCredential(val agent: McpAgent, val token: String)

interface McpAgentStore {
    val agents: StateFlow<List<McpAgent>>
    suspend fun issue(name: String, scopes: Set<McpScope>, accountIds: Set<String>): McpIssuedCredential
    suspend fun authenticate(token: String): McpAgent?
    suspend fun rename(agentId: McpAgentId, name: String): McpAgent
    suspend fun updateScopes(agentId: McpAgentId, scopes: Set<McpScope>): McpAgent
    suspend fun updateWriteApprovalMode(
        agentId: McpAgentId,
        mode: McpWriteApprovalMode
    ): McpAgent
    suspend fun removeAccountAccess(accountId: String) = Unit
    suspend fun revoke(agentId: McpAgentId)
}

@Singleton
class McpAgentManager @Inject constructor(
    private val store: McpAgentStore,
    private val accountIdentityProvider: ActiveAccountIdentityProvider
) {
    val agents: StateFlow<List<McpAgent>> = store.agents

    suspend fun issueReadOnlyAgent(name: String): Result<McpIssuedCredential> = mcpResultOfSuspend {
        val account = checkNotNull(accountIdentityProvider.current()) {
            "No authenticated QingLong account is selected"
        }
        store.issue(
            name = name.trim().takeIf(String::isNotEmpty) ?: "Local AI agent",
            scopes = DEFAULT_READ_SCOPES,
            accountIds = setOf(account.stableId)
        )
    }

    suspend fun revoke(agentId: McpAgentId) = store.revoke(agentId)

    suspend fun removeAccountAccess(accountId: String) = store.removeAccountAccess(accountId)

    suspend fun rename(agentId: McpAgentId, name: String): Result<McpAgent> = mcpResultOfSuspend {
        store.rename(agentId, normalizedAgentName(name))
    }

    suspend fun setPhase2Access(agentId: McpAgentId, enabled: Boolean): Result<McpAgent> =
        mcpResultOfSuspend {
            val current = agents.value.firstOrNull { it.id == agentId }
                ?: error("MCP Agent was not found")
            val scopes = if (enabled) {
                current.scopes + PHASE_2_SCOPES
            } else {
                current.scopes - PHASE_2_SCOPES
            }
            store.updateScopes(agentId, scopes)
        }

    suspend fun setSilentWriteApproval(agentId: McpAgentId, enabled: Boolean): Result<McpAgent> =
        mcpResultOfSuspend {
            val current = agents.value.firstOrNull { it.id == agentId }
                ?: error("MCP Agent was not found")
            if (enabled) {
                require(current.hasPhase2Access()) {
                    "Controlled write and execution access must be enabled first"
                }
            }
            store.updateWriteApprovalMode(
                agentId,
                if (enabled) {
                    McpWriteApprovalMode.SILENT_FOR_REGISTERED_TOOLS
                } else {
                    McpWriteApprovalMode.PER_OPERATION
                }
            )
        }

    companion object {
        val DEFAULT_READ_SCOPES = setOf(
            McpScope.STATUS_READ,
            McpScope.TASK_READ,
            McpScope.SCRIPT_READ,
            McpScope.DEPENDENCY_READ,
            McpScope.ENV_READ_METADATA,
            McpScope.LOG_READ
        )
        val PHASE_2_SCOPES = setOf(
            McpScope.TASK_WRITE,
            McpScope.SCRIPT_WRITE,
            McpScope.DEPENDENCY_WRITE,
            McpScope.ENV_WRITE,
            McpScope.TASK_EXECUTE
        )
    }
}

@Serializable
private data class PersistedAgent(
    val id: String,
    val name: String,
    val tokenHash: String,
    val scopes: Set<String>,
    val allowedAccountIds: Set<String>,
    val createdAtEpochMs: Long,
    val lastUsedAtEpochMs: Long? = null,
    val writeApprovalMode: String = McpWriteApprovalMode.PER_OPERATION.name
)

@Singleton
class AndroidMcpAgentStore @Inject constructor(
    @ApplicationContext context: Context
) : McpAgentStore {
    private val preferences = context.getSharedPreferences(PREFERENCES_NAME, Context.MODE_PRIVATE)
    private val json = Json { ignoreUnknownKeys = true }
    private val mutex = Mutex()
    private val secureRandom = SecureRandom()
    private var records = loadRecords()
    private val mutableAgents = MutableStateFlow(records.map { it.toPublic() })
    override val agents: StateFlow<List<McpAgent>> = mutableAgents.asStateFlow()

    override suspend fun issue(
        name: String,
        scopes: Set<McpScope>,
        accountIds: Set<String>
    ): McpIssuedCredential = withContext(Dispatchers.IO) {
        require(scopes.isNotEmpty()) { "An MCP Agent must have at least one scope" }
        require(accountIds.isNotEmpty()) { "An MCP Agent must be bound to an account" }
        val normalizedName = normalizedAgentName(name)
        mutex.withLock {
            check(records.size < MAX_AGENTS) { "The maximum number of MCP Agents has been reached" }
            val tokenBytes = ByteArray(TOKEN_BYTES).also(secureRandom::nextBytes)
            val token = TOKEN_PREFIX + Base64.getUrlEncoder().withoutPadding().encodeToString(tokenBytes)
            val record = PersistedAgent(
                id = UUID.randomUUID().toString(),
                name = normalizedName,
                tokenHash = hashToken(token),
                scopes = scopes.mapTo(linkedSetOf(), McpScope::name),
                allowedAccountIds = accountIds,
                createdAtEpochMs = System.currentTimeMillis()
            )
            records = records + record
            persistLocked()
            McpIssuedCredential(record.toPublic(), token)
        }
    }

    override suspend fun authenticate(token: String): McpAgent? = withContext(Dispatchers.IO) {
        if (!token.startsWith(TOKEN_PREFIX) || token.length > MAX_TOKEN_LENGTH) return@withContext null
        val candidate = hashToken(token)
        mutex.withLock {
            val index = records.indexOfFirst {
                MessageDigest.isEqual(
                    it.tokenHash.toByteArray(StandardCharsets.US_ASCII),
                    candidate.toByteArray(StandardCharsets.US_ASCII)
                )
            }
            if (index < 0) return@withLock null
            val current = records[index]
            val now = System.currentTimeMillis()
            if (current.lastUsedAtEpochMs == null || now - current.lastUsedAtEpochMs >= LAST_USED_WRITE_INTERVAL_MS) {
                val updated = current.copy(lastUsedAtEpochMs = now)
                records = records.toMutableList().also { it[index] = updated }
                persistLocked()
                updated.toPublic()
            } else {
                current.toPublic()
            }
        }
    }

    override suspend fun revoke(agentId: McpAgentId) = withContext(Dispatchers.IO) {
        mutex.withLock {
            records = records.filterNot { it.id == agentId.value }
            persistLocked()
        }
    }

    override suspend fun rename(agentId: McpAgentId, name: String): McpAgent = withContext(Dispatchers.IO) {
        val normalizedName = normalizedAgentName(name)
        mutex.withLock {
            val index = records.indexOfFirst { it.id == agentId.value }
            require(index >= 0) { "MCP Agent was not found" }
            val updated = records[index].copy(name = normalizedName)
            records = records.toMutableList().also { it[index] = updated }
            persistLocked()
            updated.toPublic()
        }
    }

    override suspend fun updateScopes(
        agentId: McpAgentId,
        scopes: Set<McpScope>
    ): McpAgent = withContext(Dispatchers.IO) {
        require(scopes.isNotEmpty()) { "An MCP Agent must have at least one scope" }
        require(scopes.all { it in SUPPORTED_SCOPES }) { "Unsupported MCP scope" }
        mutex.withLock {
            val index = records.indexOfFirst { it.id == agentId.value }
            require(index >= 0) { "MCP Agent was not found" }
            val writeApprovalMode = if (scopes.containsAll(McpAgentManager.PHASE_2_SCOPES)) {
                records[index].writeApprovalMode
            } else {
                McpWriteApprovalMode.PER_OPERATION.name
            }
            val updated = records[index].copy(
                scopes = scopes.mapTo(linkedSetOf(), McpScope::name),
                writeApprovalMode = writeApprovalMode
            )
            records = records.toMutableList().also { it[index] = updated }
            persistLocked()
            updated.toPublic()
        }
    }

    override suspend fun updateWriteApprovalMode(
        agentId: McpAgentId,
        mode: McpWriteApprovalMode
    ): McpAgent = withContext(Dispatchers.IO) {
        mutex.withLock {
            val index = records.indexOfFirst { it.id == agentId.value }
            require(index >= 0) { "MCP Agent was not found" }
            val current = records[index]
            if (mode == McpWriteApprovalMode.SILENT_FOR_REGISTERED_TOOLS) {
                require(current.toPublic().hasPhase2Access()) {
                    "Controlled write and execution access must be enabled first"
                }
            }
            val updated = current.copy(writeApprovalMode = mode.name)
            records = records.toMutableList().also { it[index] = updated }
            persistLocked()
            updated.toPublic()
        }
    }

    override suspend fun removeAccountAccess(accountId: String) = withContext(Dispatchers.IO) {
        if (accountId.isBlank()) return@withContext
        mutex.withLock {
            records = records.mapNotNull { record ->
                if (accountId !in record.allowedAccountIds) {
                    record
                } else {
                    val remaining = record.allowedAccountIds - accountId
                    record.copy(allowedAccountIds = remaining).takeIf { remaining.isNotEmpty() }
                }
            }
            persistLocked()
        }
    }

    private fun loadRecords(): List<PersistedAgent> = preferences.getString(KEY_AGENTS, null)
        ?.let { runCatching { json.decodeFromString<List<PersistedAgent>>(it) }.getOrNull() }
        .orEmpty()

    private fun persistLocked() {
        check(preferences.edit().putString(KEY_AGENTS, json.encodeToString(records)).commit()) {
            "Unable to persist MCP Agent state"
        }
        mutableAgents.value = records.map { it.toPublic() }
    }

    private fun hashToken(token: String): String = Base64.getUrlEncoder().withoutPadding().encodeToString(
        MessageDigest.getInstance("SHA-256").digest(token.toByteArray(StandardCharsets.UTF_8))
    )

    private fun PersistedAgent.toPublic() = McpAgent(
        id = McpAgentId(id),
        name = name,
        scopes = scopes.mapNotNullTo(linkedSetOf()) { runCatching { McpScope.valueOf(it) }.getOrNull() },
        allowedAccountIds = allowedAccountIds,
        createdAtEpochMs = createdAtEpochMs,
        lastUsedAtEpochMs = lastUsedAtEpochMs,
        writeApprovalMode = runCatching { McpWriteApprovalMode.valueOf(writeApprovalMode) }
            .getOrDefault(McpWriteApprovalMode.PER_OPERATION)
    )

    companion object {
        private const val PREFERENCES_NAME = "azureql_mcp_agents"
        private const val KEY_AGENTS = "agents_v1"
        private const val TOKEN_PREFIX = "azql_mcp_v1_"
        private const val TOKEN_BYTES = 32
        private const val MAX_TOKEN_LENGTH = 128
        private const val MAX_AGENTS = 20
        private const val LAST_USED_WRITE_INTERVAL_MS = 60_000L
        private val SUPPORTED_SCOPES = McpAgentManager.DEFAULT_READ_SCOPES + McpAgentManager.PHASE_2_SCOPES
    }
}

private fun normalizedAgentName(raw: String): String {
    val value = raw.trim()
    require(value.isNotEmpty()) { "Agent name cannot be empty" }
    require(value.length <= MAX_AGENT_NAME_LENGTH) {
        "Agent name cannot exceed $MAX_AGENT_NAME_LENGTH characters"
    }
    require(value.none(Char::isISOControl)) { "Agent name cannot contain control characters" }
    return value
}

const val MAX_AGENT_NAME_LENGTH = 80

fun McpAgent.hasPhase2Access(): Boolean = scopes.containsAll(McpAgentManager.PHASE_2_SCOPES)

fun McpAgent.hasSilentWriteApproval(): Boolean =
    hasPhase2Access() && writeApprovalMode == McpWriteApprovalMode.SILENT_FOR_REGISTERED_TOOLS

private suspend inline fun <T> mcpResultOfSuspend(crossinline block: suspend () -> T): Result<T> =
    try {
        Result.success(block())
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (error: Exception) {
        Result.failure(error)
    }

sealed interface McpAuthorizationResult {
    data class Allowed(val context: McpCallContext) : McpAuthorizationResult
    data class Rejected(val statusCode: Int, val code: String) : McpAuthorizationResult
}

data class McpCallContext(
    val requestId: String,
    val agent: McpAgent,
    val accountId: String
)

@Singleton
class McpRequestLimiter @Inject constructor() {
    private data class Usage(var active: Int = 0, val attempts: ArrayDeque<Long> = ArrayDeque())
    private val lock = Any()
    private val usageByAgent = mutableMapOf<McpAgentId, Usage>()
    private val authenticationAttempts = mutableMapOf<String, ArrayDeque<Long>>()

    fun allowAuthenticationAttempt(peer: String, now: Long = System.currentTimeMillis()): Boolean =
        synchronized(lock) {
            val attempts = authenticationAttempts.getOrPut(peer) { ArrayDeque() }
            attempts.removeAll { now - it >= WINDOW_MS }
            if (attempts.size >= MAX_AUTH_ATTEMPTS_PER_MINUTE) false else {
                attempts.addLast(now)
                true
            }
        }

    fun acquire(agentId: McpAgentId, now: Long = System.currentTimeMillis()): Boolean =
        synchronized(lock) {
            val usage = usageByAgent.getOrPut(agentId) { Usage() }
            usage.attempts.removeAll { now - it >= WINDOW_MS }
            if (usage.active >= MAX_CONCURRENT || usage.attempts.size >= MAX_REQUESTS_PER_MINUTE) {
                false
            } else {
                usage.active++
                usage.attempts.addLast(now)
                true
            }
        }

    fun release(agentId: McpAgentId) = synchronized(lock) {
        usageByAgent[agentId]?.let { usage -> usage.active = (usage.active - 1).coerceAtLeast(0) }
    }

    companion object {
        const val MAX_CONCURRENT = 4
        private const val MAX_REQUESTS_PER_MINUTE = 60
        private const val MAX_AUTH_ATTEMPTS_PER_MINUTE = 10
        private const val WINDOW_MS = 60_000L
    }
}

@Serializable
data class McpAuditEvent(
    val timestampEpochMs: Long,
    val requestId: String,
    val agentId: String? = null,
    val agentName: String? = null,
    val tool: String? = null,
    val risk: String? = null,
    val outcome: String,
    val durationMs: Long? = null,
    val targetSummary: String? = null
)

interface McpAuditLogger {
    suspend fun record(event: McpAuditEvent)
}

interface McpAuditReader {
    val events: StateFlow<List<McpAuditEvent>>
    suspend fun clear()
}

@Singleton
class PersistentMcpAuditLogger @Inject constructor(
    @ApplicationContext context: Context
) : McpAuditLogger, McpAuditReader {
    private val preferences = context.getSharedPreferences("azureql_mcp_audit", Context.MODE_PRIVATE)
    private val json = Json { ignoreUnknownKeys = true }
    private val mutex = Mutex()
    private var records = loadRecords()
    private val mutableEvents = MutableStateFlow(records.sortedByDescending(McpAuditEvent::timestampEpochMs))
    override val events: StateFlow<List<McpAuditEvent>> = mutableEvents.asStateFlow()

    override suspend fun record(event: McpAuditEvent) = withContext(Dispatchers.IO) {
        mutex.withLock {
            val cutoff = System.currentTimeMillis() - RETENTION_MS
            records = (records.asSequence().filter { it.timestampEpochMs >= cutoff } + event)
                .toList()
                .takeLast(MAX_EVENTS)
                .toList()
            persistLocked()
            Unit
        }
    }

    override suspend fun clear() = withContext(Dispatchers.IO) {
        mutex.withLock {
            records = emptyList()
            check(persistLocked()) { "Unable to clear MCP audit state" }
        }
    }

    private fun loadRecords(): List<McpAuditEvent> = preferences.getString(KEY_EVENTS, null)
        ?.let { runCatching { json.decodeFromString<List<McpAuditEvent>>(it) }.getOrNull() }
        .orEmpty()
        .takeLast(MAX_EVENTS)

    private fun persistLocked(): Boolean {
        val persisted = preferences.edit().putString(KEY_EVENTS, json.encodeToString(records)).commit()
        mutableEvents.value = records.sortedByDescending(McpAuditEvent::timestampEpochMs)
        return persisted
    }

    companion object {
        private const val KEY_EVENTS = "events_v1"
        private const val MAX_EVENTS = 500
        private const val RETENTION_MS = 30L * 24 * 60 * 60 * 1000
    }
}

@Singleton
class McpHttpSecurity @Inject constructor(
    private val agentStore: McpAgentStore,
    private val accountIdentityProvider: ActiveAccountIdentityProvider,
    private val limiter: McpRequestLimiter,
    private val auditLogger: McpAuditLogger
) {
    suspend fun authorize(
        authorization: String?,
        host: String,
        origin: String?,
        peer: String,
        contentLength: Long?,
        networkAccess: McpNetworkAccess = McpNetworkAccess.LOOPBACK_ONLY,
        allowedHosts: Set<String> = LOOPBACK_HOSTS
    ): McpAuthorizationResult {
        val requestId = UUID.randomUUID().toString()
        val normalizedHost = normalizeHostHeader(host)
        val effectiveAllowedHosts = when (networkAccess) {
            McpNetworkAccess.LOOPBACK_ONLY -> LOOPBACK_HOSTS
            McpNetworkAccess.LOCAL_NETWORK -> LOOPBACK_HOSTS + allowedHosts.map(::normalizeAddress)
        }
        if (
            normalizedHost !in effectiveAllowedHosts ||
            !isAllowedOrigin(origin, normalizedHost, effectiveAllowedHosts)
        ) {
            reject(requestId, "HOST_OR_ORIGIN_REJECTED")
            return McpAuthorizationResult.Rejected(403, "HOST_OR_ORIGIN_REJECTED")
        }
        if (contentLength != null && contentLength > MAX_REQUEST_BODY_BYTES) {
            reject(requestId, "REQUEST_TOO_LARGE")
            return McpAuthorizationResult.Rejected(413, "REQUEST_TOO_LARGE")
        }
        val token = authorization?.takeIf { it.startsWith(BEARER_PREFIX, ignoreCase = true) }
            ?.substring(BEARER_PREFIX.length)?.trim()
        val agent = token?.let { agentStore.authenticate(it) }
        if (agent == null) {
            if (!limiter.allowAuthenticationAttempt(peer)) {
                reject(requestId, "AUTH_RATE_LIMITED")
                return McpAuthorizationResult.Rejected(429, "AUTH_RATE_LIMITED")
            }
            reject(requestId, "UNAUTHORIZED")
            return McpAuthorizationResult.Rejected(401, "UNAUTHORIZED")
        }
        val account = accountIdentityProvider.current()
        if (account == null || account.stableId !in agent.allowedAccountIds) {
            reject(requestId, "ACCOUNT_NOT_ALLOWED", agent)
            return McpAuthorizationResult.Rejected(403, "ACCOUNT_NOT_ALLOWED")
        }
        if (!limiter.acquire(agent.id)) {
            reject(requestId, "RATE_LIMITED", agent)
            return McpAuthorizationResult.Rejected(429, "RATE_LIMITED")
        }
        return McpAuthorizationResult.Allowed(McpCallContext(requestId, agent, account.stableId))
    }

    /** Authorization happens before protocol dispatch. Discard a response if the account changed in flight. */
    internal suspend fun withActiveAccount(
        context: McpCallContext,
        invoke: suspend () -> McpToolOutcome
    ): McpToolOutcome {
        val changed = McpToolOutcome.Failure("ACCOUNT_NOT_ALLOWED", "The active account changed during this request")
        if (accountIdentityProvider.current()?.stableId != context.accountId) return changed
        val outcome = invoke()
        return if (accountIdentityProvider.current()?.stableId == context.accountId) outcome else changed
    }

    fun release(context: McpCallContext) = limiter.release(context.agent.id)

    private suspend fun reject(requestId: String, outcome: String, agent: McpAgent? = null) {
        auditLogger.record(
            McpAuditEvent(
                timestampEpochMs = System.currentTimeMillis(),
                requestId = requestId,
                agentId = agent?.id?.value,
                agentName = agent?.name,
                outcome = outcome
            )
        )
    }

    private fun normalizeHostHeader(host: String): String = when {
        host.startsWith('[') -> host.substringAfter('[').substringBefore(']')
        host.count { it == ':' } > 1 -> host
        else -> host.substringBefore(':')
    }.let(::normalizeAddress)

    private fun isAllowedOrigin(
        origin: String?,
        requestHost: String,
        allowedHosts: Set<String>
    ): Boolean {
        if (origin.isNullOrBlank()) return true
        val uri = runCatching { java.net.URI(origin) }.getOrNull() ?: return false
        if (uri.scheme != "http" && uri.scheme != "https") return false
        val originHost = uri.host?.let(::normalizeAddress) ?: return false
        if (originHost !in allowedHosts) return false
        return originHost == requestHost || originHost in LOOPBACK_HOSTS && requestHost in LOOPBACK_HOSTS
    }

    companion object {
        const val MAX_REQUEST_BODY_BYTES = 1_048_576L
        private const val BEARER_PREFIX = "Bearer "
        private val LOOPBACK_HOSTS = setOf("localhost", "127.0.0.1", "::1")
    }
}

private fun normalizeAddress(value: String): String = value.substringBefore('%').lowercase()
