package com.morivia.tv.data

import com.dokar.quickjs.QuickJs
import com.dokar.quickjs.binding.AsyncFunctionBinding
import com.dokar.quickjs.binding.FunctionBinding
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Dns
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import org.jsoup.Jsoup
import java.io.IOException
import java.net.InetAddress
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit

/**
 * Runs one provider script in its own QuickJS engine. The script can only fetch web addresses,
 * read HTML and write to nowhere: no files, no app data, and no devices on the home network
 * (except the machine its repository comes from).
 */
internal object PluginRunner {
    private const val MEMORY = 64L * 1024 * 1024
    private const val STACK = 512L * 1024
    private const val TIME_MS = 20_000L
    private const val MAX_BODY = 4L * 1024 * 1024

    private val PRELUDE = """
        var module = { exports: {} }; var exports = module.exports;
        var console = { log: function () {}, warn: function () {}, error: function () {}, info: function () {} };
        async function fetch(url, options) {
          var r = JSON.parse(await __fetch(String(url), JSON.stringify(options || {})));
          if (r.error) throw new Error(r.error);
          return {
            ok: r.status >= 200 && r.status < 300, status: r.status, url: r.url, headers: r.headers,
            text: async function () { return r.body; }, json: async function () { return JSON.parse(r.body); }
          };
        }
        var html = { select: function (source, selector) { return JSON.parse(__select(String(source), String(selector))); } };
        function btoa(text) { return __encode(String(text)); }
        function atob(text) { return __decode(String(text)); }
    """.trimIndent()

    private val RUN = """
        async function __run(request) {
          var provider = module.exports;
          if (typeof provider.streams !== 'function' && typeof streams === 'function') {
            provider = { streams: streams, search: typeof search === 'function' ? search : null };
          }
          if (typeof provider.streams !== 'function') throw new Error('The script has no streams function');
          if (typeof provider.search === 'function') {
            var item = await provider.search(request);
            if (item === null) return [];
            request.item = item;
          }
          return (await provider.streams(request)) || [];
        }
    """.trimIndent()

    /** The script's streams for [request], as the JSON array it returned. */
    suspend fun streams(script: String, request: JSONObject, repositoryHost: String): JSONArray = withContext(Dispatchers.IO) {
        withTimeout(TIME_MS + 5_000) {
            val js = QuickJs.create(Dispatchers.IO)
            try {
                js.memoryLimit = MEMORY
                js.maxStackSize = STACK
                js.evaluationTimeoutMillis = TIME_MS
                js.defineBinding(
                    "__fetch",
                    AsyncFunctionBinding<String> { args -> fetch(args[0] as String, args[1] as String, repositoryHost) },
                )
                js.defineBinding("__select", FunctionBinding<String> { args -> select(args[0] as String, args[1] as String) })
                js.defineBinding(
                    "__encode",
                    FunctionBinding<String> { args -> android.util.Base64.encodeToString((args[0] as String).toByteArray(Charsets.ISO_8859_1), android.util.Base64.NO_WRAP) },
                )
                js.defineBinding("__decode", FunctionBinding<String> { args -> String(android.util.Base64.decode(args[0] as String, android.util.Base64.DEFAULT), Charsets.ISO_8859_1) })
                js.evaluate<Any?>(PRELUDE, "morivia.js", false)
                js.evaluate<Any?>(script, "provider.js", false)
                js.evaluate<Any?>(RUN, "run.js", false)
                val text = js.evaluate<String>("await __run($request).then(function (r) { return JSON.stringify(r); })", "call.js", false)
                JSONArray(text)
            } finally {
                js.close()
            }
        }
    }

    private fun homeNetwork(a: InetAddress): Boolean =
        a.isLoopbackAddress || a.isSiteLocalAddress || a.isLinkLocalAddress || a.isAnyLocalAddress || a.isMulticastAddress ||
            (a.address.size == 16 && (a.address[0].toInt() and 0xfe) == 0xfc)

    private fun allowed(host: String, repositoryHost: String): Boolean {
        if (host.equals(repositoryHost, ignoreCase = true)) return true
        return InetAddress.getAllByName(host).none(::homeNetwork)
    }

    /**
     * Name lookups that never hand over a home-network address, so the address connected to is the one
     * checked (a name cannot answer differently between the check and the connection).
     */
    private fun guardedDns(repositoryHost: String) = object : Dns {
        override fun lookup(hostname: String): List<InetAddress> {
            val addresses = Dns.SYSTEM.lookup(hostname)
            if (!hostname.equals(repositoryHost, ignoreCase = true) && addresses.any(::homeNetwork)) {
                throw UnknownHostException("Addresses on the home network cannot be fetched")
            }
            return addresses
        }
    }

    private fun fetch(url: String, optionsText: String, repositoryHost: String): String = try {
        val address = url.toHttpUrlOrNull() ?: throw IOException("Only http and https addresses can be fetched")
        val options = JSONObject(optionsText)
        val method = options.optString("method", "GET").uppercase()
        val headers = options.optJSONObject("headers")
        val body = options.opt("body")?.takeIf { it != JSONObject.NULL }?.toString()
        val request = Request.Builder().url(address)
        headers?.keys()?.forEach { request.header(it, headers.optString(it)) }
        val type = headers?.optString("Content-Type")?.ifBlank { null } ?: "application/x-www-form-urlencoded"
        request.method(method, if (method == "GET" || method == "HEAD") null else (body ?: "").toRequestBody(type.toMediaTypeOrNull()))
        // Checked on every hop, so a redirect cannot reach into the home network: names when they are
        // looked up, written-out addresses (which skip the lookup) before the request goes out.
        val client = MoriviaHttp.client.newBuilder()
            .callTimeout(15, TimeUnit.SECONDS)
            .dns(guardedDns(repositoryHost))
            .addNetworkInterceptor(
                Interceptor { chain ->
                    val host = chain.request().url.host
                    if (!allowed(host, repositoryHost)) throw IOException("Addresses on the home network cannot be fetched")
                    chain.proceed(chain.request())
                },
            )
            .build()
        client.newCall(request.build()).execute().use { response ->
            val source = response.body?.source()
            source?.request(MAX_BODY + 1)
            if ((source?.buffer?.size ?: 0) > MAX_BODY) throw IOException("The answer is too large")
            val out = JSONObject()
            out.put("status", response.code)
            out.put("url", response.request.url.toString())
            val received = JSONObject()
            response.headers.names().forEach { received.put(it.lowercase(), response.header(it)) }
            out.put("headers", received)
            out.put("body", response.body?.string().orEmpty())
            out.toString()
        }
    } catch (e: Exception) {
        JSONObject().put("error", e.message ?: "Fetch failed").toString()
    }

    private fun select(source: String, selector: String): String {
        val found = JSONArray()
        runCatching {
            Jsoup.parse(source).select(selector).take(500).forEach { element ->
                val attributes = JSONObject()
                element.attributes().forEach { attributes.put(it.key, it.value) }
                found.put(JSONObject().put("text", element.text()).put("html", element.html()).put("attr", attributes))
            }
        }
        return found.toString()
    }
}
