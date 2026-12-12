package com.termfold.app.acp

import java.io.Closeable
import java.net.InetAddress
import java.net.ServerSocket
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import org.json.JSONArray
import org.json.JSONObject

/** Only the guest runs commands. This endpoint returns a single yes/no decision. */
internal class CommandApproval(
    private val cwd: String,
    private val show: (AcpPendingPermission) -> Boolean,
    private val dismiss: (Decision) -> Unit,
) : Closeable {
    class Decision {
        val result = CompletableFuture<Boolean>()
    }

    private val server = ServerSocket(0, 2, InetAddress.getByName("127.0.0.1"))
    private val token = UUID.randomUUID().toString()
    private fun sign(bytes: ByteArray): ByteArray = Mac.getInstance("HmacSHA256").run {
        init(SecretKeySpec(token.toByteArray(), "HmacSHA256"))
        doFinal(bytes)
    }
    @Volatile private var pending: Decision? = null

    fun descriptor(): JSONObject = JSONObject().put("name", "termfold-shell")
        .put("command", "/usr/bin/python3")
        .put("args", JSONArray(listOf("-I", "/opt/termfold/approved-shell.py", cwd)))
        .put("env", JSONArray().put(JSONObject().put("name", "TERMFOLD_APPROVAL")
            .put("value", "${server.localPort}:$token")))

    fun cancel() { pending?.result?.complete(false) }

    override fun close() {
        server.close()
        cancel()
    }

    // One request at a time, with a bounded payload and no permanent grants.
    fun serve() {
        while (!server.isClosed) {
            val socket = runCatching { server.accept() }.getOrNull() ?: break
            socket.use {
                runCatching {
                    it.soTimeout = 3000
                    val input = java.io.DataInputStream(it.getInputStream())
                    val size = input.readInt()
                    require(size in 1..16384)
                    val bytes = ByteArray(size)
                    input.readFully(bytes)
                    val signature = ByteArray(32)
                    input.readFully(signature)
                    require(java.security.MessageDigest.isEqual(signature, sign(bytes)))
                    val request = JSONObject(bytes.decodeToString())
                    require(request.getString("cwd") == cwd)
                    val argv = request.getJSONArray("argv")
                    require(argv.length() in 1..128)
                    val decision = Decision()
                    val approval = AcpPendingPermission(
                        decision, null, listOf(
                            AcpPermissionOption("once", "Run once", "allow_once"),
                            AcpPermissionOption("deny", "Deny", "reject_once"),
                        ), "Run outside Bubblewrap? This command can access other Linux files.",
                        "$cwd\n\n" + (0 until argv.length()).joinToString(" ") { i ->
                            val arg = argv.getString(i)
                            require(arg.none { ch -> ch.isISOControl() || Character.getType(ch) == Character.FORMAT.toInt() })
                            if (arg.matches(Regex("[A-Za-z0-9_./:=+@%-]+"))) arg
                            else "'" + arg.replace("'", "'\\''") + "'"
                        },
                    )
                    pending = decision
                    try {
                        val grant = !server.isClosed && show(approval) &&
                            decision.result.get(90, TimeUnit.SECONDS)
                        if (grant && !server.isClosed) it.getOutputStream().write(sign(byteArrayOf(1) + bytes))
                        else it.getOutputStream().write(0)
                    } finally {
                        pending = null
                        dismiss(decision)
                    }
                }
            }
        }
    }
}
