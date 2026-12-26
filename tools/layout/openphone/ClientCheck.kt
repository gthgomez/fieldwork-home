package app.lawnchair.layout.core

import com.phoneuse.mcp.McpClient
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer

// Exercise the unmodified client classes with synthetic local input. No socket or reachable server.
fun main() = runBlocking {
    val key = "fixture.private/.Reader#0"
    val catalog = Catalog(listOf(Entry(key, "Sensitive label", listOf("Books And Reference"))))
    val snapshot = Snapshot(catalog, Drawer())
    val plan = Organizer.plan(snapshot, Draft(purposes = setOf("School", "Work")), 17L)
    check(plan.questions.keys == setOf(key))
    val ticket = Exchange.open(plan, setOf(key), 100L)
    val export = ticket.export()
    check("fixture.private" !in export && "Sensitive" !in export)
    val methods = mutableListOf<String>()
    val tool = "propose_drawer"
    val jsonType = "application/json".toMediaType()
    val transport = OkHttpClient.Builder().dns(object : okhttp3.Dns {
        override fun lookup(hostname: String): List<java.net.InetAddress> = error("Unexpected network resolution")
    }).addInterceptor { chain ->
        val request = chain.request()
        check(request.url.host == "offline.invalid" && request.header("Authorization") == null)
        val body = Buffer()
        checkNotNull(request.body).writeTo(body)
        val message = Json.parseToJsonElement(body.readUtf8()).jsonObject
        val method = message.getValue("method").jsonPrimitive.content
        methods.add(method)
        if (method != "initialize") {
            check(request.header("Mcp-Session-Id") == "fixture")
            check(request.header("Mcp-Protocol-Version") == "2025-06-18")
        }
        val result = when (method) {
            "initialize" -> Json.parseToJsonElement("""{"protocolVersion":"2025-06-18","capabilities":{"tools":{}},"serverInfo":{"name":"fixture","version":"1"}}""")
            "notifications/initialized" -> JsonNull
            "tools/list" -> Json.parseToJsonElement("""{"tools":[{"name":"propose_drawer","description":"Draft only","inputSchema":{"type":"object","properties":{"snapshot":{"type":"string"}},"required":["snapshot"],"additionalProperties":false},"annotations":{"readOnlyHint":true,"destructiveHint":false}}]}""")
            "tools/call" -> {
                val params = message.getValue("params").jsonObject
                check(params.getValue("name").jsonPrimitive.content == tool)
                val payload = params.getValue("arguments").jsonObject.getValue("snapshot").jsonPrimitive.content
                check(payload == export)
                val client = ProcessBuilder("python3", "tools/layout/planner.py").start()
                client.outputStream.bufferedWriter().use { it.write(payload) }
                val answer = client.inputStream.bufferedReader().readText().trim()
                check(client.waitFor() == 0)
                buildJsonObject {
                    put("isError", false)
                    putJsonArray("content") { addJsonObject { put("type", "text"); put("text", answer) } }
                }
            }
            else -> error("Unexpected request")
        }
        val response = buildJsonObject {
            put("jsonrpc", "2.0")
            put("id", message["id"] ?: JsonNull)
            put("result", result)
        }
        Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("fixture")
            .header("Content-Type", "application/json").header("Mcp-Session-Id", "fixture")
            .body(response.toString().toResponseBody(jsonType)).build()
    }.build()
    val client = McpClient(transport, "https://offline.invalid/mcp")
    val offered = client.listTools().single()
    check(offered.name == tool && offered.readOnly == true && offered.destructive == false)
    val reply = client.callTool(tool, buildJsonObject { put("snapshot", export) })
    check(!reply.isError && methods == listOf("initialize", "notifications/initialized", "tools/list", "tools/call"))
    val revised = ticket.accept(reply.text, true, plan, 200, "MCP fixture")
    val candidate = Organizer.plan(snapshot, revised, 18)
    check(candidate.ready && candidate.after.names(key) == listOf("School"))
    check(snapshot.drawer == Drawer() && plan.after == Drawer())
    check(runCatching { ticket.accept(reply.text, true, plan, 201, "replay") }.isFailure)
    println("PASS OpenPhoneUse client ${methods.joinToString()} and Python proposal, private label and key omitted")
    println("PASS School diff accepted for local review only. Source unchanged and replay refused. In-memory transport only.")
}
