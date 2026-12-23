package com.morivia.tv.data

import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.Inet4Address
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder
import java.security.SecureRandom
import kotlin.concurrent.thread

/** What the phone asks for: add-on addresses, plugin repositories and collection ids to keep, in order, and JSON to import. */
data class PhoneChange(val addons: List<String>, val plugins: List<String>, val collections: List<String>, val imported: String)

/** One line on the phone's page. [key] comes back with the change. */
data class PhoneEntry(val key: String, val name: String)

/** What the TV made of a key from the phone; [message] is shown on the phone. */
data class KeyAnswer(val accepted: Boolean, val message: String)

data class PhonePageTexts(
    val title: String,
    val addons: String,
    val address: String,
    val add: String,
    val collections: String,
    val import: String,
    val send: String,
    val sent: String,
    /** Said instead of [sent] when the page was made for lists that have changed since (388). */
    val stale: String = "",
    val plugins: String,
    val font: String = "",
    val fontBad: String = "",
    val key: String = "",
    val keyWhere: String = "",
)

/**
 * A small web page on the TV for the phone. It only runs while its dialog is open, its address holds a
 * random part, and nothing changes until the change is confirmed on the TV.
 */
class PhoneServer(
    private val texts: PhonePageTexts,
    private val addons: List<PhoneEntry>,
    private val collections: List<PhoneEntry>,
    private val plugins: List<PhoneEntry>,
    /** Set when the page is for sending a font instead; true when the TV could use it. */
    private val onFont: ((ByteArray) -> Boolean)? = null,
    /** Set when the page is for sending an API key instead. */
    private val onKey: ((String) -> KeyAnswer)? = null,
    /** Where the service shows the key, without "https://". */
    private val keyAddress: String = "",
    /** False when a sent change is not for this page's lists: then nothing happens and the phone is told so (388). */
    private val accepts: (PhoneChange) -> Boolean = { true },
    private val onChange: (PhoneChange) -> Unit,
) {
    private val token = SecureRandom().let { random -> (1..10).joinToString("") { ALPHABET[random.nextInt(ALPHABET.length)].toString() } }
    private val server = ServerSocket(0)

    @Volatile
    private var closed = false

    /** The address to open, or null when the TV is on no local network. */
    val url: String? = localAddress()?.let { "http://$it:${server.localPort}/$token" }

    init {
        thread(name = "phone-server", isDaemon = true) {
            while (!closed) {
                val socket = runCatching { server.accept() }.getOrNull() ?: break
                thread(name = "phone-client", isDaemon = true) {
                    runCatching { serve(socket) }
                    runCatching { socket.close() }
                }
            }
        }
    }

    fun close() {
        closed = true
        runCatching { server.close() }
    }

    private fun serve(socket: Socket) {
        socket.soTimeout = 15_000
        val input = socket.getInputStream().buffered()
        val request = readLine(input) ?: return
        var length = 0
        while (true) {
            val line = readLine(input) ?: return
            if (line.isEmpty()) break
            if (line.startsWith("Content-Length:", ignoreCase = true)) length = line.substringAfter(':').trim().toIntOrNull() ?: 0
        }
        val parts = request.split(' ')
        val method = parts.getOrNull(0)
        val path = parts.getOrNull(1)?.substringBefore('?')?.trimEnd('/')
        val (status, body) = when {
            onFont != null && path == "/$token/font" && method == "POST" && length in 1..SubtitleFont.MAX_BYTES -> {
                val bytes = body(input, length) ?: return
                "200 OK" to if (onFont.invoke(bytes)) escape(texts.sent) else escape(texts.fontBad)
            }
            path != "/$token" -> "404 Not Found" to ""
            method == "GET" -> "200 OK" to when {
                onKey != null -> keyPage()
                onFont != null -> fontPage()
                else -> page()
            }
            onKey != null && method == "POST" && length in 1..MAX_KEY_BODY -> {
                val bytes = body(input, length) ?: return
                val entered = field(String(bytes, Charsets.UTF_8), "key")
                val answer = if (entered.isEmpty()) null else onKey.invoke(entered)
                "200 OK" to when {
                    answer == null -> keyPage()
                    answer.accepted -> shell("<p>${escape(answer.message)}</p>")
                    else -> keyPage(answer.message)
                }
            }
            onKey == null && onFont == null && method == "POST" && length in 1..MAX_BODY -> {
                val bytes = body(input, length) ?: return
                val change = parse(String(bytes, Charsets.UTF_8))
                if (accepts(change)) {
                    onChange(change)
                    "200 OK" to shell("<p>${escape(texts.sent)}</p>")
                } else {
                    "200 OK" to shell("<p>${escape(texts.stale)}</p>")
                }
            }
            else -> "400 Bad Request" to ""
        }
        val data = body.toByteArray()
        val out = socket.getOutputStream()
        out.write("HTTP/1.1 $status\r\nContent-Type: text/html; charset=utf-8\r\nContent-Length: ${data.size}\r\nCache-Control: no-store\r\nConnection: close\r\n\r\n".toByteArray())
        out.write(data)
        out.flush()
    }

    private fun body(input: InputStream, length: Int): ByteArray? {
        val bytes = ByteArray(length)
        var read = 0
        while (read < length) {
            val n = input.read(bytes, read, length - read)
            if (n < 0) return null
            read += n
        }
        return bytes
    }

    private fun fontPage() = shell(
        """
        <label>${escape(texts.font)}<input id="file" type="file" accept=".ttf,.otf"></label>
        <button class="send" id="send">${escape(texts.send)}</button>
        <p id="answer"></p>
        <script>
        document.getElementById('send').onclick = function () {
          var file = document.getElementById('file').files[0], answer = document.getElementById('answer');
          if (!file) return;
          answer.textContent = '\u2026';
          fetch('/$token/font', { method: 'POST', body: file })
            .then(function (r) { if (!r.ok) throw 0; return r.text(); })
            .then(function (t) { answer.innerHTML = t; })
            .catch(function () { answer.innerHTML = '${escape(texts.fontBad).replace("'", "&#39;")}'; });
        };
        </script>
        """.trimIndent(),
    )

    private fun keyPage(problem: String = ""): String {
        val link = """<a href="https://${escape(keyAddress)}" target="_blank" rel="noreferrer">${escape(keyAddress)}</a>"""
        // A plain text field (typed on the phone for the TV) has no service to point to.
        val where = if (keyAddress.isBlank()) "" else escape(texts.keyWhere).replace(escape(keyAddress), link)
        return shell(
            """
            <p>$where</p>
            <form method="post" action="/$token">
            <label>${escape(texts.key)}<input type="text" name="key" autocomplete="off" autocapitalize="off" autocorrect="off" spellcheck="false" required></label>
            <button class="send">${escape(texts.send)}</button>
            </form>
            <p>${escape(problem)}</p>
            """.trimIndent(),
        )
    }

    private fun field(body: String, name: String): String = body.split('&')
        .firstOrNull { it.substringBefore('=') == name }
        ?.let { runCatching { URLDecoder.decode(it.substringAfter('=', ""), "UTF-8").trim() }.getOrNull() }
        .orEmpty()

    private fun readLine(input: InputStream): String? {
        val line = ByteArrayOutputStream()
        while (true) {
            val b = input.read()
            if (b < 0) return null
            if (b == '\n'.code) return line.toString("ISO-8859-1").trimEnd('\r')
            if (line.size() > 8_192) return null
            line.write(b)
        }
    }

    private fun parse(body: String): PhoneChange {
        val fields = body.split('&').map { pair ->
            URLDecoder.decode(pair.substringBefore('='), "UTF-8") to URLDecoder.decode(pair.substringAfter('=', ""), "UTF-8")
        }
        fun values(name: String) = fields.filter { it.first == name }.map { it.second.trim() }.filter { it.isNotEmpty() }
        return PhoneChange(values("addon"), values("plugin"), values("collection"), values("import").firstOrNull().orEmpty())
    }

    private fun page(): String {
        fun rows(name: String, entries: List<PhoneEntry>) = entries.joinToString("") {
            """<li><input type="hidden" name="$name" value="${escape(it.key)}"><span>${escape(it.name)}</span>""" +
                """<button type="button" data-do="up">▲</button><button type="button" data-do="down">▼</button><button type="button" data-do="remove">✕</button></li>"""
        }
        return shell(
            """
            <form method="post" action="/$token">
            <h2>${escape(texts.addons)}</h2><ul id="addons">${rows("addon", addons)}</ul>
            <div class="new"><input data-list="addons" data-name="addon" type="url" placeholder="${escape(texts.address)}"><button type="button" class="add">${escape(texts.add)}</button></div>
            <h2>${escape(texts.plugins)}</h2><ul id="plugins">${rows("plugin", plugins)}</ul>
            <div class="new"><input data-list="plugins" data-name="plugin" type="text" placeholder="${escape(texts.address)}"><button type="button" class="add">${escape(texts.add)}</button></div>
            <h2>${escape(texts.collections)}</h2><ul>${rows("collection", collections)}</ul>
            <label>${escape(texts.import)}<textarea name="import" rows="5"></textarea></label>
            <button class="send">${escape(texts.send)}</button>
            </form>
            <script>
            document.addEventListener('click', function (e) {
              var what = e.target.dataset.do, li = e.target.closest('li');
              if (!what) return;
              if (what === 'remove') li.remove();
              if (what === 'up' && li.previousElementSibling) li.parentNode.insertBefore(li, li.previousElementSibling);
              if (what === 'down' && li.nextElementSibling) li.parentNode.insertBefore(li.nextElementSibling, li);
            });
            function addFrom(field) {
              var value = field.value.trim();
              if (!value) return;
              var li = document.createElement('li');
              li.innerHTML = '<input type="hidden"><span></span><button type="button" data-do="up">▲</button><button type="button" data-do="down">▼</button><button type="button" data-do="remove">✕</button>';
              li.querySelector('input').name = field.dataset.name;
              li.querySelector('input').value = value;
              li.querySelector('span').textContent = value;
              document.getElementById(field.dataset.list).appendChild(li);
              field.value = '';
            }
            document.querySelectorAll('.add').forEach(function (b) { b.onclick = function () { addFrom(b.previousElementSibling); }; });
            document.querySelector('form').onsubmit = function () { document.querySelectorAll('.new input').forEach(addFrom); };
            </script>
            """.trimIndent(),
        )
    }

    private fun shell(content: String) = """
        <!DOCTYPE html><html><head><meta charset="utf-8"><meta name="viewport" content="width=device-width, initial-scale=1">
        <title>${escape(texts.title)}</title><style>
        body{background:#0f0f11;color:#fff;font:16px system-ui,sans-serif;margin:0 auto;padding:20px;max-width:560px}
        ul{list-style:none;padding:0}li{display:flex;gap:8px;align-items:center;background:#1c1c1f;border-radius:14px;padding:10px 12px;margin:8px 0}
        li span{flex:1;overflow-wrap:anywhere}button{background:#2c2c30;color:#fff;border:0;border-radius:10px;padding:9px 13px;font:inherit}
        input[type=url],input[type=text],textarea{box-sizing:border-box;background:#1c1c1f;color:#fff;border:1px solid #333;border-radius:12px;padding:11px;font:inherit;width:100%}
        .new{display:flex;gap:8px}.new input{flex:1;min-width:0}label{display:block;margin-top:18px}a{color:#5fd4c4}.send{display:block;width:100%;margin-top:20px;background:#12a594;padding:14px;font-weight:600}
        </style></head><body><h1>${escape(texts.title)}</h1>$content</body></html>
    """.trimIndent()

    private fun escape(text: String) = text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")

    private companion object {
        const val ALPHABET = "abcdefghijkmnpqrstuvwxyz23456789"
        const val MAX_BODY = 1_000_000
        // Room for 2,000 characters of any script once the phone has encoded them for the form.
        const val MAX_KEY_BODY = 32_768

        /** The TV's IPv4 address on the home network. */
        fun localAddress(): String? = runCatching {
            NetworkInterface.getNetworkInterfaces().asSequence()
                .filter { it.isUp && !it.isLoopback }
                .sortedBy { if (it.name.startsWith("wlan") || it.name.startsWith("eth")) 0 else 1 }
                .flatMap { it.inetAddresses.asSequence() }
                .filterIsInstance<Inet4Address>()
                .firstOrNull { it.isSiteLocalAddress }
                ?.hostAddress
        }.getOrNull()
    }
}
