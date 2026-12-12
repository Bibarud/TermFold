package com.termfold.app.acp

import android.content.Context
import android.util.Log
import com.termfold.app.shell.ProotCommand
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

/**
 * A string field that may be missing or JSON `null`. `optString` turns `null` into the text
 * "null", which then shows up in the UI as if it were a real name or description.
 */
internal fun JSONObject.text(key: String): String =
    if (isNull(key)) "" else optString(key)

/** One content block inside a prompt or an agent update. */
sealed interface AcpBlock {
    data class Text(val text: String) : AcpBlock
    data class Image(val base64: String, val mimeType: String) : AcpBlock

    /**
     * A long paste sent as a file rather than inline prose. [name] is what the chip and the
     * agent see (`pasted-1.txt`).
     */
    data class TextFile(val name: String, val text: String) : AcpBlock
}

/** The visible timeline of an agent session. */
sealed interface AcpItem {
    abstract val id: Long

    data class UserMessage(
        override val id: Long,
        val text: String,
        val images: List<AcpBlock.Image>,
        val files: List<AcpBlock.TextFile> = emptyList(),
    ) : AcpItem

    /** Something that went wrong with a turn, shown inline where it happened. */
    data class Notice(override val id: Long, val text: String) : AcpItem

    /** Accumulated agent output; grows one chunk at a time. */
    data class AgentText(override val id: Long, val text: String) : AcpItem

    /**
     * The agent's thinking. Rendered collapsed — the newest line as a ticker — and expanded on
     * tap. Consecutive thought chunks merge into one block until a different kind of update
     * arrives, so one reasoning phase reads as one card.
     */
    data class Thought(override val id: Long, val text: String) : AcpItem

    data class ToolCall(
        override val id: Long,
        val toolCallId: String,
        val title: String,
        val kind: String,
        val status: String,
        val detail: String,
        /**
         * The files the tool touches, as the agent reports them: its `locations`, or failing that
         * the path-like fields of its `rawInput`. Titles alone are often just "Read" or "Write".
         */
        val paths: List<String> = emptyList(),
    ) : AcpItem

    /** The agent's plan (todo list), replaced wholesale on every update. */
    data class Plan(
        override val id: Long,
        val entries: List<PlanEntry>,
    ) : AcpItem

    data class PlanEntry(val text: String, val status: String)
}

data class AcpPermissionOption(val id: String, val name: String, val kind: String)

/**
 * A slash command the agent offers (its skills, /init, /review, ...). Sent back as ordinary
 * prompt text starting with "/name"; [hint] describes the argument, when it takes one.
 */
data class AcpCommand(val name: String, val description: String, val hint: String)

/**
 * A session setting the agent lets the user change: its model, reasoning level ("thought_level"),
 * mode, or anything else it publishes. Agents describe these either as `configOptions` (the
 * current protocol) or through the older `models` / `modes` lists; [source] records which, since
 * each is changed with its own method.
 */
data class AcpSetting(
    val id: String,
    val name: String,
    /** "model", "thought_level", "mode", "model_config", or an agent-specific "_..." category. */
    val category: String,
    /** A boolean option has no [choices]; its value is "true" or "false". */
    val isToggle: Boolean,
    val current: String,
    val choices: List<AcpChoice>,
    val source: Source,
) {
    enum class Source { CONFIG_OPTION, MODEL, MODE }

    val currentLabel: String get() = choices.firstOrNull { it.value == current }?.name ?: current
}

data class AcpChoice(val value: String, val name: String, val description: String = "")

/** An earlier conversation the agent can reopen (from `session/list`). */
data class AcpPastSession(
    val sessionId: String,
    val title: String,
    /** ISO-8601 as the agent reported it, or empty. */
    val updatedAt: String,
)

data class AcpPendingPermission(
    /** The agent's JSON-RPC id, echoed back verbatim: a number or a string. */
    val requestId: Any,
    val toolCallId: String?,
    val options: List<AcpPermissionOption>,
    val title: String = "",
    val detail: String = "",
)

enum class AcpPhase { CONNECTING, INSTALLING, READY, AUTH_REQUIRED, ERROR, CLOSED }

data class AcpUiState(
    val phase: AcpPhase = AcpPhase.CONNECTING,
    val statusText: String = "",
    val items: List<AcpItem> = emptyList(),
    /** True while a prompt is being worked on — drives the thinking indicators. */
    val agentBusy: Boolean = false,
    val permissions: List<AcpPendingPermission> = emptyList(),
    val authMethods: List<String> = emptyList(),
    val errorDetail: String = "",
    /** What the agent said it accepts in prompts; unsupported content is sent as file links. */
    val acceptsImages: Boolean = false,
    val acceptsEmbeddedContext: Boolean = false,
    /** The agent's slash commands, from its latest available_commands_update. */
    val commands: List<AcpCommand> = emptyList(),
    /** Model, reasoning level, mode and other options the agent offers for this session. */
    val settings: List<AcpSetting> = emptyList(),
    /** The agent can list its earlier sessions and reopen one (`session/list` + load/resume). */
    val canResumeSessions: Boolean = false,
    /** True while an earlier session is being reopened and its history replayed. */
    val restoring: Boolean = false,
    /** Messages written while the agent was working, sent in order as each turn ends. */
    val queued: List<AcpQueuedPrompt> = emptyList(),
) {
    val pendingPermission get() = permissions.firstOrNull()
    val canSwitch get() = phase == AcpPhase.READY && !agentBusy && !restoring &&
        permissions.isEmpty() && queued.isEmpty()
}

/** A message waiting for the current turn to end (or to be sent now, stopping it). */
data class AcpQueuedPrompt(
    val id: Long,
    val text: String,
    val images: List<AcpBlock.Image>,
    val files: List<AcpBlock.TextFile>,
)

/**
 * Drives one ACP agent over the Agent Client Protocol: spawns the agent inside the bundled
 * Debian environment, speaks JSON-RPC over its stdio, and exposes the resulting timeline as
 * [state] for a Compose surface.
 *
 * The client is deliberately small — initialize, session/new, session/prompt, session/cancel,
 * authenticate, plus the session/update stream and request_permission — which is the whole
 * surface a GUI needs to render an agent natively.
 */
class AcpClient(
    private val context: Context,
    private val sessionKey: String,
    private val agent: AcpAgent,
    private val workspaceGuestDir: String,
) {

    private val _state = MutableStateFlow(AcpUiState())
    val state: StateFlow<AcpUiState> = _state.asStateFlow()

    /** For notifications: who is talking, and in which folder. */
    val agentName: String get() = agent.name
    val folderLabel: String get() = workspaceGuestDir.trim('/').ifBlank { workspaceGuestDir }

    private val nextId = AtomicLong(1)
    private val pending = ConcurrentHashMap<Long, CompletableDeferred<JSONObject>>()
    private val writeLock = Any()

    @Volatile
    private var process: Process? = null

    @Volatile
    private var writer: java.io.BufferedWriter? = null

    @Volatile
    private var agentSessionId: String? = null

    /** The agent session this chat is in, once one is open. */
    val currentSessionId: String? get() = agentSessionId

    @Volatile
    private var closedByUser = false

    /** True from [start] until the attempt ends in an error, so re-entering the screen is a no-op. */
    private val running = java.util.concurrent.atomic.AtomicBoolean(false)

    private val scope = kotlinx.coroutines.CoroutineScope(Dispatchers.IO + kotlinx.coroutines.SupervisorJob())

    /**
     * Starts installation (if needed) and the agent process.
     *
     * The screen calls this every time it is entered. While an attempt is in flight or the
     * session is live it does nothing, so returning to a session keeps the same agent and
     * conversation. After an error or a refused sign-in it starts a fresh attempt, which is how
     * "log in from a Shell, then reopen this session" works.
     */
    private val generation = AtomicLong()
    private var commandApproval: CommandApproval? = null

    private fun closeApproval() {
        commandApproval?.close()
        commandApproval = null
    }

    @Synchronized
    fun start() {
        val retryable = _state.value.phase in setOf(AcpPhase.ERROR, AcpPhase.AUTH_REQUIRED, AcpPhase.CLOSED)
        if (running.get() && !retryable) return
        val attempt = generation.incrementAndGet()
        closeApproval()
        running.set(true)
        writer = null
        stoppedByUser = false
        steerId = null
        currentTurn = null
        turnInFlight = false
        synchronized(stderrTail) { stderrTail.clear() }
        closedByUser = false
        runCatching { process?.destroy() }
        process = null
        agentSessionId = null
        failPending("Agent restarted")
        _state.update { it.copy(phase = AcpPhase.CONNECTING, errorDetail = "", permissions = emptyList(), agentBusy = false, restoring = false, commands = emptyList(), settings = emptyList()) }
        scope.launch {
            try {
                begin(attempt)
            } catch (failure: Throwable) {
                if (attempt != generation.get()) return@launch
                Log.e(TAG, "ACP startup failed", failure)
                _state.update {
                    it.copy(
                        phase = AcpPhase.ERROR,
                        errorDetail = withAgentOutput(failure.message ?: failure.javaClass.simpleName),
                    )
                }
            }
        }
    }

    /** Kills the agent and starts it again, keeping the visible conversation. */
    @Synchronized
    fun restart() {
        _state.update { it.copy(phase = AcpPhase.CLOSED, agentBusy = false, queued = emptyList()) }
        start()
    }

    /** The agent's latest stderr lines, for error reports. */
    private val stderrTail = ArrayDeque<String>()

    private fun withAgentOutput(message: String): String {
        val said = recentStderr()
        return if (said.isBlank() || message.contains(said)) message else "$message\n\n$said"
    }

    private fun recentStderr(): String = synchronized(stderrTail) { stderrTail.joinToString("\n") }.trim()

    private fun failPending(reason: String) {
        pending.keys.toList().forEach { id ->
            pending.remove(id)?.completeExceptionally(IllegalStateException(reason))
        }
    }

    private suspend fun begin(attempt: Long) {
        _state.update { it.copy(phase = AcpPhase.INSTALLING, statusText = "Preparing ${agent.name}") }
        // The installer decides how to launch: a native binary, Node's npx, or Bun's runner for
        // npx packages — whichever survives this particular guest.
        val launch = withContext(Dispatchers.IO) {
            AcpInstaller.ensureInstalled(context, agent) { step ->
                if (attempt == generation.get()) _state.update { it.copy(statusText = step) }
            }
        }

        if (attempt != generation.get()) return
        _state.update { it.copy(statusText = "Starting ${agent.name}") }
        val guestArgv = listOf(launch.command) + launch.args
        val command = ProotCommand.build(
            context = context,
            argv = guestArgv,
            guestCwd = workspaceGuestDir,
            pathPrefix = AcpInstaller.pathPrefix(context, agent),
            extraEnv = launch.env,
        )

        val process = ProcessBuilder(command).apply {
            environment().clear()
            environment().putAll(ProotCommand.hostEnvironment(context))
            redirectErrorStream(false)
        }.start()
        synchronized(this) {
            if (attempt != generation.get()) {
                process.destroy()
                return
            }
            this.process = process
            writer = process.outputStream.bufferedWriter()
        }

        // stderr carries agent diagnostics; stdout must stay pure JSON-RPC.
        // Both readers swallow IOExceptions: when the process exits Android closes its pipes
        // under a blocked read (InterruptedIOException), and an uncaught exception on these
        // threads would take the whole app down. Either way the stream has simply ended.
        Thread {
            runCatching {
                process.errorStream.bufferedReader().use { reader ->
                    while (true) {
                        val line = reader.readLine() ?: break
                        if (this.process !== process) break
                        synchronized(stderrTail) {
                            stderrTail.addLast(line.take(400))
                            while (stderrTail.size > 40) stderrTail.removeFirst()
                        }
                    }
                }
            }
        }.start()

        val reader = BufferedReader(InputStreamReader(process.inputStream))
        Thread {
            runCatching {
                reader.forEachLine { line ->
                    if (this.process !== process) return@forEachLine
                    runCatching { handleLine(line) }
                        .onFailure { Log.w(TAG, "Bad message", it) }
                }
            }
            // A retry replaced this process; its end says nothing about the current attempt.
            if (this.process !== process) return@Thread
            // The stream ending means the agent process is gone, and nothing will answer the
            // requests still waiting.
            synchronized(this@AcpClient) {
                if (this.process !== process) return@Thread
                writer = null
                closeApproval()
                _state.update { it.copy(permissions = emptyList(), agentBusy = false) }
            }
            failPending("Agent process exited")
            // What the agent said on its way out is usually the actual reason.
            val said = recentStderr()
            val code = runCatching { process.exitValue() }.getOrNull()
            if (this.process !== process) return@Thread
            _state.update {
                if (!closedByUser && it.phase != AcpPhase.ERROR && it.phase != AcpPhase.AUTH_REQUIRED) {
                    it.copy(
                        phase = AcpPhase.ERROR,
                        errorDetail = "Agent process exited" + (code?.let { c -> " (code $c)" } ?: "") +
                            if (said.isNotBlank()) ".\n\n$said" else "",
                    )
                } else {
                    it
                }
            }
        }.start()

        // Handshake. The generous timeout absorbs a first spawn that is still finishing
        // package-environment setup inside the guest (uvx resolving an interpreter, bun x
        // finishing an install the installer's prewarm could not complete in time).
        val initResponse = request(
            "initialize",
            JSONObject()
                .put("protocolVersion", 1)
                .put(
                    "clientCapabilities",
                    JSONObject()
                        .put("fs", JSONObject().put("readTextFile", false).put("writeTextFile", false))
                        .put("terminal", false),
                ),
            timeoutMs = 300_000,
        )
        if (attempt != generation.get()) return
        initResponse.optJSONObject("error")?.let { error ->
            reportSessionFailure(error.text("message").ifBlank { "Initialization failed" }, true)
            return
        }
        val result = initResponse.optJSONObject("result") ?: error("Invalid initialize response")
        check(result.optInt("protocolVersion", 1) == 1) { "Unsupported ACP version" }
        val authMethods = result
            ?.optJSONArray("authMethods")
            ?.let { methods -> List(methods.length()) { methods.getJSONObject(it).optString("name") } }
            ?: emptyList()
        val capabilities = result?.optJSONObject("agentCapabilities")
        val prompt = capabilities?.optJSONObject("promptCapabilities")
        val sessionCaps = capabilities?.optJSONObject("sessionCapabilities")
        canLoad = capabilities?.optBoolean("loadSession") == true
        canResume = sessionCaps?.optJSONObject("resume") != null
        canList = sessionCaps?.optJSONObject("list") != null
        _state.update {
            it.copy(
                authMethods = authMethods,
                acceptsImages = prompt?.optBoolean("image") == true,
                acceptsEmbeddedContext = prompt?.optBoolean("embeddedContext") == true,
                canResumeSessions = canList && (canLoad || canResume),
            )
        }

        // Pick up where the user left off: reopening this chat, even after the app restarted,
        // continues the same agent session rather than starting an empty one.
        val remembered = rememberedSessionId()
        if (remembered != null && (canLoad || canResume) && reopen(remembered, replay = true)) return
        if (attempt == generation.get()) openSession()
    }

    @Volatile private var canLoad = false
    @Volatile private var canResume = false
    @Volatile private var canList = false

    private val prefs get() = context.getSharedPreferences("acp_sessions", Context.MODE_PRIVATE)

    /** Where the agents keep their conversations, under the guest home. */
    private val sessionStores = listOf(
        ".claude/projects", ".codex/sessions", ".codex/archived_sessions", ".pi/agent/sessions",
        ".gemini/tmp", ".local/share/opencode/storage", ".qwen/tmp",
    )

    /** The agent session this chat last used, so it can be reopened next time. */
    private fun rememberedSessionId(): String? = prefs.getString(sessionKey, null)

    private fun rememberSession(id: String) {
        prefs.edit().putString(sessionKey, id).apply()
    }

    /**
     * The agent's earlier sessions for this folder, newest first as the agent orders them.
     * Pages through `session/list` up to a sane cap.
     */
    suspend fun listPastSessions(): List<AcpPastSession> = withContext(Dispatchers.IO) {
        if (!canList) return@withContext emptyList()
        val found = mutableListOf<AcpPastSession>()
        var cursor: String? = null
        for (page in 0 until 4) {
            val params = JSONObject().put("cwd", workspaceGuestDir)
            cursor?.let { params.put("cursor", it) }
            val result = runCatching { request("session/list", params) }.getOrNull()?.optJSONObject("result") ?: break
            val list = result.optJSONArray("sessions") ?: JSONArray()
            for (i in 0 until list.length()) {
                val entry = list.optJSONObject(i) ?: continue
                val id = entry.text("sessionId")
                if (entry.text("cwd").ifBlank { workspaceGuestDir }.trimEnd('/') != workspaceGuestDir.trimEnd('/')) continue
                if (id.isNotBlank()) found += AcpPastSession(id, entry.text("title"), entry.text("updatedAt"))
            }
            cursor = result.text("nextCursor").ifBlank { null } ?: break
        }
        val deleted = deletedIds()
        found.distinctBy { it.sessionId }.filter { it.sessionId !in deleted }
    }

    // ---- Deleting earlier sessions ----------------------------------------------------------

    private val deletedPrefs get() = context.getSharedPreferences("acp_deleted_sessions", Context.MODE_PRIVATE)

    private fun deletedKey() = agent.id + "|" + workspaceGuestDir

    private fun deletedIds(): Set<String> = deletedPrefs.getStringSet(deletedKey(), emptySet()).orEmpty()

    // Agent identifiers are opaque. Never infer transcript files from their names.
    suspend fun hidePastSession(sessionId: String) = withContext(Dispatchers.IO) {
        if (sessionId.isNotBlank() && sessionId != agentSessionId) {
            deletedPrefs.edit().putStringSet(deletedKey(), deletedIds() + sessionId).apply()
        }
    }

    /** Reopens an earlier session chosen by the user, replacing the current conversation. */
    fun openPastSession(sessionId: String) {
        if (sessionId == agentSessionId || !claimSwitch()) return
        scope.launch {
            if (!reopen(sessionId, replay = true)) {
                appendSystemError("That session could not be reopened.")
            }
        }
    }

    /** Leaves the current conversation and starts an empty one with the same agent. */
    @Synchronized
    private fun claimSwitch(): Boolean {
        if (turnInFlight || !_state.value.canSwitch) return false
        _state.update { it.copy(restoring = true) }
        return true
    }

    fun startNewSession() {
        if (!claimSwitch()) return
        scope.launch {
            val previous = _state.value
            val previousId = agentSessionId
            agentSessionId = null
            _state.update { it.copy(items = emptyList(), commands = emptyList(), settings = emptyList()) }
            openSession()
            if (agentSessionId == null && !closedByUser) {
                val message = _state.value.errorDetail
                agentSessionId = previousId
                _state.value = previous.copy(restoring = false)
                appendSystemError(message.ifBlank { "Could not start a new session." })
            }
        }
    }

    /**
     * Opens [sessionId] with `session/load` (the agent replays the conversation, which renders
     * as it arrives) or, when the agent can only resume, `session/resume` (no history). Returns
     * false if the agent refused, leaving the current state as it was.
     */
    private fun reopen(sessionId: String, replay: Boolean): Boolean {
        val method = if (canLoad) "session/load" else if (canResume) "session/resume" else return false
        val previousState = _state.value
        val previousId = agentSessionId
        // Replayed updates are addressed to this session; accept them from the start.
        agentSessionId = sessionId
        _state.update { it.copy(items = if (replay) emptyList() else it.items, restoring = true, commands = emptyList(), settings = emptyList()) }
        val response = runCatching {
            request(
                method,
                JSONObject()
                    .put("sessionId", sessionId)
                    .put("cwd", workspaceGuestDir)
                    .put("mcpServers", mcpServers()),
                timeoutMs = 120_000,
            )
        }.getOrNull()
        if (response == null || response.has("error")) {
            agentSessionId = previousId
            _state.update { it.copy(items = previousState.items, settings = previousState.settings, commands = previousState.commands, restoring = false) }
            Log.w(TAG, "$method failed: ${response?.optJSONObject("error")}")
            return false
        }
        val result = response.optJSONObject("result")
        val settings = parseSettings(result)
        rememberSession(sessionId)
        _state.update { state ->
            state.copy(
                phase = AcpPhase.READY,
                statusText = "",
                restoring = false,
                agentBusy = false,
                // load/resume may not repeat the options; keep what we had rather than blanking.
                settings = settings.ifEmpty { state.settings },
                items = if (method == "session/resume" && state.items.isEmpty()) {
                    listOf(AcpItem.Notice(nextItemId(), "Resumed an earlier session. This agent does not send its history, but it remembers the conversation."))
                } else {
                    state.items
                },
            )
        }
        return true
    }

    /**
     * Tools TermFold gives every agent: its browser (open, read, click, type, screenshot...), as
     * an MCP server the agent starts inside the guest. Only offered once Node is installed.
     */
    @Synchronized
    private fun mcpServers(): JSONArray {
        val rootfs = com.termfold.app.shell.ShellPaths.rootfsDir(context)
        val servers = JSONArray()
        if (agent.id == "codex-acp" && writer != null &&
            File(rootfs, "usr/bin/python3").exists() && File(rootfs, "opt/termfold/approved-shell.py").isFile) {
            val attempt = generation.get()
            val approval = commandApproval ?: runCatching {
                CommandApproval(workspaceGuestDir, show = { permission ->
                    synchronized(this@AcpClient) {
                        if (generation.get() != attempt || writer == null || stoppedByUser ||
                            currentTurn == null || currentTurn === cancelledTurn) false
                        else {
                            _state.update { it.copy(permissions = it.permissions + permission) }
                            true
                        }
                    }
                }, dismiss = { decision ->
                    _state.update { state ->
                        state.copy(permissions = state.permissions.filterNot { it.requestId === decision })
                    }
                }).also { broker ->
                    commandApproval = broker
                    scope.launch { broker.serve() }
                }
            }.getOrNull()
            if (approval != null) servers.put(approval.descriptor())
        }
        val node = "/opt/node/bin/node"
        val tool = com.termfold.app.shell.ShellSetup.BROWSER_TOOL
        if (!java.io.File(rootfs, node.trimStart('/')).exists() || !java.io.File(rootfs, tool.trimStart('/')).isFile) return servers
        com.termfold.app.preview.BrowserBridge.start(context)
        return servers.put(
            JSONObject()
                .put("name", "termfold-browser")
                .put("command", node)
                .put("args", JSONArray().put(tool).put("mcp"))
                .put("env", JSONArray()),
        )
    }

    private suspend fun openSession() {
        val cwd = workspaceGuestDir
        val response = try {
            request(
                "session/new",
                JSONObject().put("cwd", cwd).put("mcpServers", mcpServers()),
            )
        } catch (failure: Throwable) {
            // The stream is gone or the agent stopped answering — a transport failure, not a
            // sign-in problem, unless the process is still alive and says so.
            reportSessionFailure(
                failure.message ?: "session/new failed",
                agentSpeaking = process?.isAlive == true,
            )
            return
        }
        val error = response.optJSONObject("error")
        if (error != null) {
            // Agents refuse session/new when they need login credentials; that is the one
            // failure the user can act on, so it gets the auth screen rather than an error card.
            reportSessionFailure(
                error.optString("message").ifBlank { "session/new was refused" },
                agentSpeaking = true,
            )
            return
        }
        val sessionId = response.optJSONObject("result")?.text("sessionId")
        if (sessionId.isNullOrBlank()) {
            _state.update { it.copy(phase = AcpPhase.ERROR, errorDetail = "No session id returned") }
            return
        }
        agentSessionId = sessionId
        rememberSession(sessionId)
        val settings = parseSettings(response.optJSONObject("result"))
        _state.update { it.copy(phase = AcpPhase.READY, statusText = "", restoring = false, settings = settings.ifEmpty { it.settings }) }
    }

    /** Routes a session/new failure to either the sign-in screen or the error card. */
    private fun reportSessionFailure(message: String, agentSpeaking: Boolean) {
        val looksAuthRelated = AUTH_HINTS.any { message.contains(it, ignoreCase = true) }
        val phase = if (agentSpeaking && looksAuthRelated) AcpPhase.AUTH_REQUIRED else AcpPhase.ERROR
        Log.w(TAG, "session/new failed ($phase): $message")
        _state.update { it.copy(phase = phase, errorDetail = if (phase == AcpPhase.ERROR) withAgentOutput(message) else message) }
    }

    /**
     * Sends a user prompt: plain text plus optional images. Returns immediately; the reply
     * arrives as timeline updates.
     */
    @Synchronized
    fun send(
        text: String,
        images: List<AcpBlock.Image>,
        files: List<AcpBlock.TextFile> = emptyList(),
    ) {
        // A turn still ending (just stopped, say) must answer before the next prompt goes.
        if (turnInFlight) enqueue(text, images, files) else sendNow(text, images, files)
    }

    private fun sendNow(
        text: String,
        images: List<AcpBlock.Image>,
        files: List<AcpBlock.TextFile>,
    ) {
        val sessionId = agentSessionId ?: return
        if (_state.value.phase != AcpPhase.READY || _state.value.restoring) return
        if (text.isBlank() && files.isEmpty() && images.isEmpty()) return
        val attempt = generation.get()
        val turn = Any()
        currentTurn = turn
        turnInFlight = true
        stoppedByUser = false
        _state.update {
            it.copy(
                agentBusy = true,
                items = it.items + AcpItem.UserMessage(nextItemId(), text, images, files),
            )
        }
        scope.launch {
            try {
                val content = preparePrompt(text, images, files)
                if (generation.get() != attempt || stoppedByUser || steerId != null) return@launch
                // A coding turn routinely runs for many minutes; the reply to session/prompt
                // arrives only when the whole turn ends, so it must not be on a short timeout.
                val response = request(
                    "session/prompt",
                    JSONObject().put("sessionId", sessionId).put("prompt", content),
                    timeoutMs = PROMPT_TIMEOUT_MS, turn = turn,
                )
                if (generation.get() != attempt) return@launch
                response.optJSONObject("error")?.let { error ->
                    appendSystemError(
                        error.optJSONObject("data")?.optString("message")?.ifBlank { null }
                            ?: error.optString("message").ifBlank { "The agent could not answer." },
                    )
                }
                when (response.optJSONObject("result")?.optString("stopReason")) {
                    "max_tokens" -> appendSystemError("The reply was cut off at the model's length limit.")
                    "max_turn_requests" -> appendSystemError("The agent stopped after too many steps.")
                    "refusal" -> appendSystemError("The agent declined to continue.")
                }
            } catch (failure: Throwable) {
                if (generation.get() != attempt) return@launch
                stoppedByUser = true
                Log.w(TAG, "prompt failed", failure)
                appendSystemError(failure.message ?: "prompt failed")
            } finally {
                synchronized(this@AcpClient) {
                    if (attempt == generation.get()) {
                        currentTurn = null
                        commandApproval?.cancel()
                        turnInFlight = false
                        _state.update { it.copy(agentBusy = false) }
                        if (writer != null) sendNextQueued()
                    }
                }
            }
        }
    }

    private fun preparePrompt(text: String, images: List<AcpBlock.Image>, files: List<AcpBlock.TextFile>): JSONArray {
        val caps = _state.value
        val content = JSONArray()
        if (text.isNotBlank()) content.put(JSONObject().put("type", "text").put("text", text))

        // Pasted text goes as a file. Every paste is also written into the guest, so an agent
        // that only gets a link (no embeddedContext) can read it with its own tools, and one that
        // gets it embedded can still refer back to the file.
        files.forEach { file ->
            val bytes = file.text.toByteArray()
            val guestPath = saveToGuest(file.name, bytes)
            if (caps.acceptsEmbeddedContext) {
                content.put(
                    JSONObject().put("type", "resource").put(
                        "resource",
                        JSONObject()
                            .put("uri", "file://$guestPath")
                            .put("mimeType", "text/plain")
                            .put("text", file.text),
                    ),
                )
            } else {
                content.put(resourceLink(file.name, guestPath, "text/plain", bytes.size.toLong()))
            }
        }

        images.forEachIndexed { index, image ->
            if (caps.acceptsImages) {
                content.put(
                    JSONObject()
                        .put("type", "image")
                        .put("data", image.base64)
                        .put("mimeType", image.mimeType),
                )
            } else {
                // Agents without image input still get the picture as a file they can open.
                val bytes = android.util.Base64.decode(image.base64, android.util.Base64.DEFAULT)
                val name = "image-${System.currentTimeMillis()}-${index + 1}.${extensionFor(image.mimeType)}"
                content.put(resourceLink(name, saveToGuest(name, bytes), image.mimeType, bytes.size.toLong()))
            }
        }
        return content
    }

    /** A prompt from session/prompt is still waiting for its answer (the turn has not ended). */
    @Volatile private var currentTurn: Any? = null
    @Volatile private var cancelledTurn: Any? = null
    @Volatile private var turnInFlight = false

    /** The user pressed Stop: what is queued waits instead of going out on its own. */
    @Volatile private var stoppedByUser = false

    /** A queued message the user chose to send now; it goes as soon as the stopped turn ends. */
    @Volatile private var steerId: Long? = null

    private var queueCounter = 0L

    /** Keeps a message for when the current turn ends. */
    @Synchronized
    fun enqueue(text: String, images: List<AcpBlock.Image>, files: List<AcpBlock.TextFile>) {
        if (_state.value.phase != AcpPhase.READY || _state.value.restoring) return
        val item = AcpQueuedPrompt(++queueCounter, text, images, files)
        _state.update { it.copy(queued = it.queued + item) }
        // Writing a new message after Stop means carrying on: the queue runs again.
        stoppedByUser = false
        // The turn may have ended between the tap and now.
        if (!turnInFlight) sendNextQueued()
    }

    @Synchronized
    fun removeQueued(id: Long) {
        if (steerId == id) steerId = null
        _state.update { state -> state.copy(queued = state.queued.filterNot { it.id == id }) }
    }

    /**
     * Sends a queued message now: the agent's current turn is stopped and this message goes
     * out as soon as the agent confirms, ahead of anything else in the queue.
     */
    @Synchronized
    fun steer(id: Long) {
        if (_state.value.queued.none { it.id == id }) return
        if (!turnInFlight) {
            sendQueued(id)
            return
        }
        steerId = id
        val sessionId = agentSessionId ?: return
        cancelTurn(sessionId)
    }

    private fun sendNextQueued() {
        val steer = steerId
        steerId = null
        when {
            steer != null -> sendQueued(steer)
            stoppedByUser -> Unit
            else -> _state.value.queued.firstOrNull()?.let { sendQueued(it.id) }
        }
    }

    private fun sendQueued(id: Long) {
        if (_state.value.phase != AcpPhase.READY || writer == null) return
        val item = _state.value.queued.firstOrNull { it.id == id } ?: return
        _state.update { state -> state.copy(queued = state.queued.filterNot { it.id == id }) }
        sendNow(item.text, item.images, item.files)
    }

    private fun resourceLink(name: String, guestPath: String, mime: String, size: Long): JSONObject =
        JSONObject()
            .put("type", "resource_link")
            .put("uri", "file://$guestPath")
            .put("name", name)
            .put("mimeType", mime)
            .put("size", size)

    /** Writes an attachment into the guest's /tmp and returns its guest path. */
    private fun saveToGuest(name: String, bytes: ByteArray): String {
        val dir = java.io.File(com.termfold.app.shell.ShellPaths.rootfsDir(context), "tmp/termfold")
        dir.mkdirs()
        val safe = name.substringAfterLast('/').replace(Regex("[^a-zA-Z0-9_.-]"), "_").takeLast(100)
        val file = File.createTempFile("acp-", "-$safe", dir)
        file.writeBytes(bytes)
        return "/tmp/termfold/${file.name}"
    }

    private fun extensionFor(mime: String): String = when (mime.lowercase()) {
        "image/jpeg", "image/jpg" -> "jpg"
        "image/webp" -> "webp"
        "image/gif" -> "gif"
        else -> "png"
    }

    /**
     * Changes a session setting. The new value shows immediately; if the agent refuses, the old
     * one is put back and the reason is shown in the conversation.
     */
    fun changeSetting(setting: AcpSetting, value: String) {
        val sessionId = agentSessionId ?: return
        if (value == setting.current) return
        val previous = setting.current
        replaceSetting(setting.copy(current = value))
        scope.launch {
            val (method, params) = when (setting.source) {
                AcpSetting.Source.CONFIG_OPTION -> "session/set_config_option" to JSONObject()
                    .put("sessionId", sessionId)
                    .put("configId", setting.id)
                    .put("value", if (setting.isToggle) value.toBoolean() else value)
                AcpSetting.Source.MODEL -> "session/set_model" to JSONObject()
                    .put("sessionId", sessionId)
                    .put("modelId", value)
                AcpSetting.Source.MODE -> "session/set_mode" to JSONObject()
                    .put("sessionId", sessionId)
                    .put("modeId", value)
            }
            val response = runCatching { request(method, params) }.getOrElse { failure ->
                JSONObject().put("error", JSONObject().put("message", failure.message ?: "failed"))
            }
            val error = response.optJSONObject("error")
            if (error != null) {
                replaceSetting(setting.copy(current = previous))
                appendSystemError("Could not change ${setting.name}: ${error.optString("message")}")
                return@launch
            }
            // set_config_option answers with the complete, possibly re-shaped option set (a new
            // model can bring different reasoning levels), which replaces ours.
            response.optJSONObject("result")?.optJSONArray("configOptions")?.let { array ->
                val options = parseConfigOptions(array)
                _state.update { state ->
                    state.copy(settings = options + state.settings.filter { it.source != AcpSetting.Source.CONFIG_OPTION })
                }
            }
        }
    }

    private fun replaceSetting(updated: AcpSetting) {
        _state.update { state ->
            state.copy(
                settings = state.settings.map {
                    if (it.id == updated.id && it.source == updated.source) updated else it
                },
            )
        }
    }

    /**
     * The settings published in a session/new result. `configOptions` wins where present; the
     * older `models` / `modes` lists are used only for what it does not already cover.
     */
    private fun parseSettings(result: JSONObject?): List<AcpSetting> {
        result ?: return emptyList()
        val config = parseConfigOptions(result.optJSONArray("configOptions"))
        // An agent that publishes configOptions describes everything there; per the protocol its
        // `models` / `modes` are then only a fallback for older clients. Pi, for one, repeats its
        // thinking levels as "modes", which would otherwise show up twice.
        if (config.isNotEmpty()) return config
        val legacy = buildList {
            result.optJSONObject("models")?.let { models ->
                val list = models.optJSONArray("availableModels") ?: JSONArray()
                val choices = List(list.length()) { list.optJSONObject(it) }.filterNotNull().map {
                    AcpChoice(it.text("modelId"), it.text("name").ifBlank { it.text("modelId") }, it.text("description"))
                }
                if (choices.isNotEmpty()) {
                    add(AcpSetting("model", "Model", "model", false, models.text("currentModelId"), choices, AcpSetting.Source.MODEL))
                }
            }
            result.optJSONObject("modes")?.let { modes ->
                val list = modes.optJSONArray("availableModes") ?: JSONArray()
                val choices = List(list.length()) { list.optJSONObject(it) }.filterNotNull().map {
                    AcpChoice(it.text("id"), it.text("name").ifBlank { it.text("id") }, it.text("description"))
                }
                if (choices.isNotEmpty()) {
                    add(AcpSetting("mode", "Mode", "mode", false, modes.text("currentModeId"), choices, AcpSetting.Source.MODE))
                }
            }
        }
        return legacy.map { it.copy(choices = withoutSharedPrefix(it.choices)) }
    }

    /**
     * Drops a "Label: " prefix every choice shares ("Thinking: off", "Thinking: low", ...): the
     * setting's own name already says it, and in a row of chips it is just noise.
     */
    private fun withoutSharedPrefix(choices: List<AcpChoice>): List<AcpChoice> {
        if (choices.size < 2) return choices
        val prefix = Regex("""^([^:]{1,24}):\s+""").find(choices.first().name)?.value ?: return choices
        if (!choices.all { it.name.startsWith(prefix) && it.name.length > prefix.length }) return choices
        return choices.map { it.copy(name = it.name.removePrefix(prefix)) }
    }

    private fun parseConfigOptions(array: JSONArray?): List<AcpSetting> {
        array ?: return emptyList()
        return List(array.length()) { array.optJSONObject(it) }.filterNotNull().mapNotNull { option ->
            val id = option.text("id").ifBlank { return@mapNotNull null }
            val toggle = option.optString("type") == "boolean"
            // Select values may be flat or grouped ({group, name, options:[...]}); groups are
            // flattened, which is all a phone-sized picker needs.
            val choices = mutableListOf<AcpChoice>()
            fun collect(values: JSONArray?) {
                values ?: return
                for (i in 0 until values.length()) {
                    val entry = values.optJSONObject(i) ?: continue
                    if (entry.has("options")) {
                        collect(entry.optJSONArray("options"))
                    } else {
                        val value = entry.text("value").ifBlank { entry.text("id") }
                        if (value.isNotBlank()) {
                            choices += AcpChoice(value, entry.text("name").ifBlank { value }, entry.text("description"))
                        }
                    }
                }
            }
            collect(option.optJSONArray("options"))
            val cleaned = withoutSharedPrefix(choices)
            AcpSetting(
                id = id,
                name = option.text("name").ifBlank { id },
                category = option.optString("category"),
                isToggle = toggle,
                current = option.text("currentValue"),
                choices = cleaned,
                source = AcpSetting.Source.CONFIG_OPTION,
            )
        }
    }

    @Synchronized
    fun cancel() {
        val sessionId = agentSessionId ?: return
        stoppedByUser = true
        steerId = null
        cancelTurn(sessionId)
        _state.update { it.copy(agentBusy = false) }
    }

    /**
     * Answers the agent's `session/request_permission`. That is a request *from* the agent, so
     * the answer is a JSON-RPC response carrying the agent's own id; it has nothing to do with
     * [pending], which holds this client's outgoing requests.
     */
    @Synchronized
    fun respondPermission(requestId: Any, optionId: String?) {
        val first = _state.value.pendingPermission ?: return
        if (first.requestId != requestId || (optionId != null && first.options.none { it.id == optionId })) return
        _state.update { it.copy(permissions = it.permissions.filterNot { p -> p.requestId == requestId }) }
        if (requestId is CommandApproval.Decision) {
            requestId.result.complete(optionId == "once" && currentTurn != null &&
                currentTurn !== cancelledTurn && !stoppedByUser && writer != null)
            return
        }
        val owner = process
        scope.launch {
            if (owner !== process) return@launch
            runCatching { writePermission(requestId, optionId) }
                .onFailure { if (owner === process) appendSystemError("Could not send the permission response.") }
        }
    }

    private fun writePermission(requestId: Any, optionId: String?) {
        val outcome = if (optionId == null) {
            JSONObject().put("outcome", JSONObject().put("outcome", "cancelled"))
        } else {
            JSONObject().put("outcome", JSONObject().put("outcome", "selected").put("optionId", optionId))
        }
        writeLine(
            JSONObject()
                .put("jsonrpc", "2.0")
                .put("id", requestId)
                .put("result", outcome)
                .toString(),
        )
    }

    /** Ends the agent process. The stored agent install survives; only the process tree dies. */
    @Synchronized
    fun close() {
        generation.incrementAndGet()
        closeApproval()
        writer = null
        closedByUser = true
        running.set(false)
        failPending("Session closed")
        runCatching { process?.destroy() }
        process = null
        _state.update { it.copy(phase = AcpPhase.CLOSED, agentBusy = false, permissions = emptyList()) }
    }

    // --- Wire protocol --------------------------------------------------------------------------

    private fun request(method: String, params: JSONObject, timeoutMs: Long = 120_000, turn: Any? = null): JSONObject {
        val id = nextId.getAndIncrement()
        val deferred = CompletableDeferred<JSONObject>()
        pending[id] = deferred
        try {
            synchronized(writeLock) {
                if (turn != null && (currentTurn !== turn || cancelledTurn === turn)) return JSONObject()
                writeLine(
                    JSONObject().put("jsonrpc", "2.0").put("id", id)
                        .put("method", method).put("params", params).toString(),
                )
            }
            return kotlinx.coroutines.runBlocking { withTimeout(timeoutMs) { deferred.await() } }
        } finally {
            pending.remove(id)
        }
    }

    private fun cancelTurn(sessionId: String) {
        val owner = process
        val turn = currentTurn ?: return
        if (turn === cancelledTurn) return
        cancelledTurn = turn
        commandApproval?.cancel()
        val approvals = _state.value.permissions.filterNot { it.requestId is CommandApproval.Decision }
        _state.update { it.copy(permissions = emptyList()) }
        scope.launch {
            if (owner !== process) return@launch
            runCatching {
                approvals.forEach { writePermission(it.requestId, null) }
                synchronized(writeLock) {
                    if (turn === currentTurn && owner === process) {
                        notify("session/cancel", JSONObject().put("sessionId", sessionId))
                    }
                }
            }.onFailure { if (owner === process) appendSystemError("Could not cancel the turn.") }
        }
    }

    private fun notify(method: String, params: JSONObject) {
        writeLine(
            JSONObject()
                .put("jsonrpc", "2.0")
                .put("method", method)
                .put("params", params)
                .toString(),
        )
    }

    private fun writeLine(line: String) {
        synchronized(writeLock) {
            checkNotNull(writer) { "Agent disconnected" }.let { writer ->
                writer.write(line)
                writer.write("\n")
                writer.flush()
            }
        }
    }

    private fun handleLine(line: String) {
        if (line.isBlank()) return
        val message = JSONObject(line)
        val method = message.optString("method").ifBlank { null }

        when {
            // A request from the agent: it expects a response.
            method != null && message.has("id") -> {
                // JSON-RPC ids may be numbers or strings; either is echoed back unchanged.
                val id = message.get("id")
                when (method) {
                    "session/request_permission" -> handlePermissionRequest(id, message.optJSONObject("params"))
                    "fs/read_text_file", "fs/write_text_file" -> respondError(
                        id,
                        "TermFold does not expose the host filesystem",
                    )

                    else -> respondError(id, "Unknown method")
                }
            }

            method != null -> when (method) {
                "session/update" -> handleUpdate(message.optJSONObject("params"))
                else -> Log.d(TAG, "Ignored notification: $method")
            }

            // A response to one of our requests.
            message.has("id") -> {
                val id = message.optLong("id", -1)
                pending.remove(id)?.complete(message)
            }
        }
    }

    private fun respondError(id: Any, message: String) {
        writeLine(
            JSONObject()
                .put("jsonrpc", "2.0")
                .put("id", id)
                .put("error", JSONObject().put("code", -32_000).put("message", message))
                .toString(),
        )
    }

    private fun handlePermissionRequest(id: Any, params: JSONObject?) {
        val request = params?.let { parsePermission(id, it) }
        if (request == null || currentTurn == null || currentTurn === cancelledTurn || !acceptsSession(agentSessionId, params.text("sessionId")) || stoppedByUser) {
            writePermission(id, null)
            return
        }
        _state.update { state ->
            if (state.permissions.any { it.requestId == id }) state
            else state.copy(permissions = state.permissions + request)
        }
    }

    private fun handleUpdate(params: JSONObject?) {
        val update = params?.optJSONObject("update") ?: return
        if (!acceptsSession(agentSessionId, params.text("sessionId"))) return
        when (update.optString("sessionUpdate")) {
            "agent_message_chunk" -> blocks(update.opt("content")).forEach { block ->
                when (block) {
                    is AcpBlock.Text -> appendText(block.text, asThought = false)
                    is AcpBlock.Image -> appendImageRow(block)
                    is AcpBlock.TextFile -> Unit // only ever produced by the user's composer
                }
            }

            "user_message_chunk" -> blocks(update.opt("content")).forEach { block ->
                when (block) {
                    is AcpBlock.Text -> appendUserText(block.text)
                    is AcpBlock.Image -> _state.update { state ->
                        state.copy(items = state.items + AcpItem.UserMessage(nextItemId(), "", listOf(block)))
                    }
                    is AcpBlock.TextFile -> Unit
                }
            }

            "agent_thought_chunk" -> blocks(update.opt("content")).forEach { block ->
                if (block is AcpBlock.Text) appendText(block.text, asThought = true)
            }

            "tool_call", "tool_call_update" -> {
                val id = update.text("toolCallId").ifBlank { return }
                val detail = toolContentText(update.optJSONArray("content"))
                    .ifBlank { rawOutputText(update.opt("rawOutput")) }.take(32_000)
                val paths = toolPaths(update)
                _state.update { state ->
                    val index = state.items.indexOfLast { it is AcpItem.ToolCall && it.toolCallId == id }
                    val old = state.items.getOrNull(index) as? AcpItem.ToolCall
                    val call = AcpItem.ToolCall(
                        id = old?.id ?: nextItemId(),
                        toolCallId = id,
                        title = update.text("title").ifBlank { old?.title ?: "Tool call" },
                        kind = update.text("kind").ifBlank { old?.kind ?: "other" },
                        status = update.text("status").ifBlank { old?.status ?: "in_progress" },
                        detail = explainSandboxError(agent.id, detail).ifBlank { old?.detail.orEmpty() },
                        paths = paths.ifEmpty { old?.paths.orEmpty() },
                    )
                    state.copy(items = if (index < 0) state.items + call
                        else state.items.toMutableList().apply { set(index, call) })
                }
            }

            "config_option_update" -> {
                val options = parseConfigOptions(update.optJSONArray("configOptions"))
                _state.update { state ->
                    state.copy(settings = options + state.settings.filter { it.source != AcpSetting.Source.CONFIG_OPTION })
                }
            }

            "current_mode_update" -> {
                val modeId = update.text("currentModeId")
                if (modeId.isNotBlank()) {
                    _state.update { state ->
                        state.copy(
                            settings = state.settings.map {
                                if (it.source == AcpSetting.Source.MODE) it.copy(current = modeId) else it
                            },
                        )
                    }
                }
            }

            "available_commands_update" -> {
                val list = update.optJSONArray("availableCommands") ?: JSONArray()
                val commands = List(list.length()) { list.optJSONObject(it) }.filterNotNull().mapNotNull { cmd ->
                    val name = cmd.text("name").trim().removePrefix("/")
                    if (name.isBlank()) return@mapNotNull null
                    AcpCommand(
                        name = name,
                        description = cmd.text("description"),
                        hint = cmd.optJSONObject("input")?.optString("hint").orEmpty(),
                    )
                }
                _state.update { it.copy(commands = commands) }
            }

            "plan" -> {
                val entries = update.optJSONArray("entries") ?: JSONArray()
                val item = AcpItem.Plan(
                    id = nextItemId(),
                    entries = List(entries.length()) { index ->
                        val entry = entries.getJSONObject(index)
                        AcpItem.PlanEntry(
                            text = entry.optString("content"),
                            status = entry.optString("status"),
                        )
                    },
                )
                _state.update { state ->
                    val withoutOld = state.items.filterNot { it is AcpItem.Plan }
                    state.copy(items = withoutOld + item)
                }
            }
        }
    }

    /**
     * Merges a text chunk into the timeline. Consecutive chunks of the same kind — message into
     * message, thought into thought — append to the trailing item, and a chunk of a different
     * kind starts a new one, which is what keeps one reasoning phase one card.
     */
    private fun appendText(text: String, asThought: Boolean) {
        if (text.isEmpty()) return
        _state.update { state ->
            val items = state.items.toMutableList()
            val last = items.lastOrNull()
            val continues = last is AcpItem.Thought && asThought ||
                last is AcpItem.AgentText && !asThought
            if (continues) {
                items[items.size - 1] = if (last is AcpItem.Thought) {
                    last.copy(text = last.text + text)
                } else {
                    (last as AcpItem.AgentText).copy(text = last.text + text)
                }
            } else if (asThought) {
                items.add(AcpItem.Thought(nextItemId(), text))
            } else {
                items.add(AcpItem.AgentText(nextItemId(), text))
            }
            state.copy(items = items)
        }
    }

    /**
     * A user message chunk. These arrive when an earlier session is replayed; consecutive
     * chunks join one bubble. A live echo of the prompt just sent is skipped, since the
     * composer already added it.
     */
    private fun appendUserText(text: String) {
        if (text.isEmpty()) return
        _state.update { state ->
            val items = state.items.toMutableList()
            val last = items.lastOrNull()
            if (!state.restoring && last is AcpItem.UserMessage && last.text.trim() == text.trim()) return@update state
            if (last is AcpItem.UserMessage && state.restoring && last.images.isEmpty() && last.files.isEmpty()) {
                items[items.lastIndex] = last.copy(text = last.text + text)
            } else {
                items += AcpItem.UserMessage(nextItemId(), text, emptyList())
            }
            state.copy(items = items)
        }
    }

    private fun appendImageRow(block: AcpBlock.Image) {
        _state.update { state ->
            state.copy(items = state.items + AcpItem.UserMessage(nextItemId(), "", listOf(block)))
        }
    }

    /**
     * Content blocks from an update. ACP sends a single block for message and thought chunks;
     * an array is accepted too, since some agents batch them.
     */
    private fun blocks(content: Any?): List<AcpBlock> {
        val list = when (content) {
            is JSONObject -> listOf(content)
            is JSONArray -> List(content.length()) { content.optJSONObject(it) }.filterNotNull()
            else -> return emptyList()
        }
        return list.map { block ->
            when (block.optString("type")) {
                "image" -> AcpBlock.Image(
                    base64 = block.optString("data"),
                    mimeType = block.optString("mimeType", "image/png"),
                )

                "resource" -> AcpBlock.Text(block.optJSONObject("resource")?.text("text").orEmpty())
                "resource_link" -> AcpBlock.Text(block.text("uri"))
                else -> AcpBlock.Text(block.text("text"))
            }
        }.filterNot { it is AcpBlock.Text && it.text.isEmpty() }
    }

    /**
     * The files a tool call touches. `locations` is the protocol's field for it; agents that
     * leave it out usually still name the file in `rawInput`, under one of a few common keys.
     * Diff content also names its file.
     */
    private fun toolPaths(update: JSONObject): List<String> {
        val paths = linkedSetOf<String>()
        update.optJSONArray("locations")?.let { locations ->
            for (i in 0 until locations.length()) {
                locations.optJSONObject(i)?.optString("path")?.takeIf { it.isNotBlank() }?.let(paths::add)
            }
        }
        update.optJSONObject("rawInput")?.let { input ->
            PATH_KEYS
                .mapNotNull { key -> input.optString(key).takeIf { it.isNotBlank() } }
                .forEach(paths::add)
            input.optJSONArray("paths")?.let { list ->
                for (i in 0 until list.length()) list.optString(i).takeIf { it.isNotBlank() }?.let(paths::add)
            }
        }
        update.optJSONArray("content")?.let { content ->
            for (i in 0 until content.length()) {
                val entry = content.optJSONObject(i) ?: continue
                if (entry.optString("type") == "diff") entry.optString("path").takeIf { it.isNotBlank() }?.let(paths::add)
            }
        }
        // A replayed session (session/load) often has no input at all: agents such as pi-acp
        // replay only the tool's result. The path can still be recovered from that result,
        // either as a field of the raw output or from its message ("Successfully wrote 120
        // bytes to snake.html").
        if (paths.isEmpty()) {
            update.opt("rawOutput")?.let { collectPathFields(it, paths, depth = 0) }
        }
        if (paths.isEmpty()) {
            val text = toolContentText(update.optJSONArray("content")) + "\n" + rawOutputText(update.opt("rawOutput"))
            RESULT_PATH.find(text)?.groupValues?.get(1)?.trimEnd('.', ',', ':', ')', '\'', '"')
                ?.takeIf { it.isNotBlank() && it.length < 300 }
                ?.let(paths::add)
        }
        return paths.toList()
    }

    private fun collectPathFields(value: Any?, out: MutableSet<String>, depth: Int) {
        if (depth > 3 || out.size >= 4) return
        when (value) {
            is JSONObject -> {
                PATH_KEYS.forEach { key -> value.optString(key).takeIf { it.isNotBlank() && '\n' !in it }?.let(out::add) }
                value.keys().forEach { key -> collectPathFields(value.opt(key), out, depth + 1) }
            }
            is JSONArray -> for (i in 0 until minOf(value.length(), 8)) collectPathFields(value.opt(i), out, depth + 1)
        }
    }

    /** The text parts of a raw tool result (pi-style `{content:[{type:"text",text}]}`). */
    private fun rawOutputText(value: Any?): String = when (value) {
        is JSONObject -> value.optJSONArray("content")?.let { arr ->
            List(arr.length()) { arr.optJSONObject(it)?.optString("text").orEmpty() }.joinToString("\n")
        }.orEmpty()
        is String -> value
        else -> ""
    }

    /**
     * Readable text of a tool call's content. Each entry is wrapped: `{type:"content",
     * content:{...}}` for ordinary output, `{type:"diff", path, ...}` for edits, and
     * `{type:"terminal"}` for terminals this client does not host.
     */
    private fun toolContentText(array: JSONArray?): String {
        array ?: return ""
        return List(array.length()) { array.optJSONObject(it) }.filterNotNull().mapNotNull { entry ->
            when (entry.optString("type")) {
                "content" -> blocks(entry.opt("content"))
                    .filterIsInstance<AcpBlock.Text>().joinToString("\n") { it.text }
                "diff" -> diffPreview(entry)
                "terminal" -> "Terminal " + entry.text("terminalId")
                "text" -> entry.optString("text")
                else -> null
            }
        }.filter { it.isNotBlank() }.joinToString("\n").trim()
    }

    private fun appendSystemError(message: String) {
        _state.update { state ->
            state.copy(
                items = state.items + AcpItem.Notice(nextItemId(), message.take(500)),
            )
        }
    }

    private fun nextItemId(): Long = nextId.getAndIncrement() + 1_000_000

    private companion object {
        const val TAG = "AcpClient"

        /** session/prompt answers only when the turn ends, which can take a long while. */
        const val PROMPT_TIMEOUT_MS = 6L * 60 * 60 * 1000

        /** Message fragments that mean "credentials missing", the one error the auth screen fits. */
        val AUTH_HINTS = listOf(
            "auth", "login", "log in", "log-in", "sign in", "sign-in", "credential",
            "api key", "apikey", "api-key", "token", "unauthorised", "unauthorized",
        )
    }
}

/** Field names agents use for the file a tool works on. */
private val PATH_KEYS = listOf("path", "file_path", "filePath", "file", "filename", "target_file", "notebook_path")

/**
 * A file named in a tool's result message: "Successfully wrote 120 bytes to snake.html",
 * "Successfully replaced text in src/app.ts", "Created docs/notes.md", "Updated file: a.py".
 */
internal val RESULT_PATH = Regex(
    """(?:wrote(?:\s+\d+\s+\w+)?\s+to|replaced\s+\S+(?:\s+\S+)?\s+in|(?:created|updated|edited|modified|deleted|wrote)(?:\s+file)?:?)\s+[`'"]?([^\s`'"]+\.[A-Za-z0-9]{1,8}|/[^\s`'"]+)""",
    RegexOption.IGNORE_CASE,
)
