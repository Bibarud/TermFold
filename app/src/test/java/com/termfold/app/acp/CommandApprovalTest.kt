package com.termfold.app.acp

import java.io.File
import kotlin.concurrent.thread
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test

class CommandApprovalTest {
    @Test(timeout = 20000)
    fun actualMcpHelperRequiresFreshApprovalForEveryCommand() {
        val windows = File.separatorChar == '\\'
        val pwd = if (windows) File("C:/Program Files/Git/usr/bin/pwd.exe") else File("/bin/pwd")
        assumeTrue(pwd.isFile)
        val cwd = File(".").canonicalPath
        val prompts = mutableListOf<AcpPendingPermission>()
        CommandApproval(cwd, { prompt ->
            prompts.add(prompt)
            (prompt.requestId as CommandApproval.Decision).result.complete(prompts.size == 2)
            true
        }, {}).use { approval ->
            thread(isDaemon = true) { approval.serve() }
            val endpoint = approval.descriptor().getJSONArray("env").getJSONObject(0).getString("value")
            val builder = ProcessBuilder(if (windows) "python" else "python3", "-I",
                "src/main/assets/approved-shell.py", cwd).redirectError(ProcessBuilder.Redirect.INHERIT)
            builder.environment()["TERMFOLD_APPROVAL"] = endpoint
            val process = builder.start()
            try {
                val input = process.inputStream.bufferedReader()
                val output = process.outputStream.bufferedWriter()
                fun request(id: Int): JSONObject {
                    val params = JSONObject().put("name", "run_approved")
                        .put("arguments", JSONObject().put("argv", JSONArray().put(pwd.path)))
                    val call = JSONObject().put("jsonrpc", "2.0").put("id", id)
                        .put("method", "tools/call").put("params", params)
                    output.write("$call\n")
                    output.flush()
                    return JSONObject(input.readLine()).getJSONObject("result")
                }
                assertTrue(request(1).getBoolean("isError"))
                val allowed = request(2)
                assertFalse(allowed.toString(), allowed.getBoolean("isError"))
                assertTrue(allowed.getJSONArray("content").getJSONObject(0).getString("text").contains("/app"))
                assertTrue(request(3).getBoolean("isError"))
                assertEquals(3, prompts.size)
                assertTrue(prompts.all { it.detail.contains(cwd) && it.detail.contains(pwd.path) })
                assertNotSame(prompts[1].requestId, prompts[2].requestId)
            } finally {
                process.destroyForcibly()
            }
        }
    }
}
