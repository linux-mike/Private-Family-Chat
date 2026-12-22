package app.familychat.core.net

import java.net.InetAddress
import app.familychat.core.text.pageInfo
import app.familychat.protocol.LinkPreview
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Dns
import okhttp3.OkHttpClient
import okhttp3.Request
import java.net.UnknownHostException
import java.nio.charset.Charset
import java.util.concurrent.TimeUnit

/** What came back for one address. */
sealed interface Fetched {
    /** [bytes] may be the beginning only (a page's head is enough); [type] is the Content-Type as sent. */
    class Body(val type: String, val bytes: ByteArray) : Fetched
    /** "Not here, look there": [to] may be given relative to the address that was asked. */
    class Moved(val to: String) : Fetched
}

/**
 * Whether a preview may be fetched from [url]: only the open web. Not this phone, not the home network (a router or
 * printer must never be called because someone pasted an address), no address with a password in it.
 */
fun mayFetch(url: String): Boolean {
    val u = url.trim().toHttpUrlOrNull() ?: return false                       // http and https only; names in other letters become plain ones
    if (u.username.isNotEmpty() || u.password.isNotEmpty()) return false
    val host = u.host.lowercase().trimEnd('.')
    if (':' in host) return false                                              // an IPv6 number: not worth telling the kinds apart
    if ('.' !in host || host == "localhost" || INSIDE_NAMES.any { host.endsWith(it) }) return false
    val labels = host.split('.')
    if (labels.last().all { it.isDigit() } || labels.last().startsWith("0x")) {
        // A number, not a name. Only the plain way of writing one is read here: four parts, no leading zeros, no
        // hex — the other spellings mean something else to the system (0177.0.0.1 is this phone itself).
        val n = labels.map { l -> l.takeIf { it.length in 1..3 && it.all(Char::isDigit) && (it.length == 1 || it[0] != '0') }?.toInt() }
        if (n.size != 4 || n.any { it == null || it > 255 }) return false
        if (insideV4(n[0]!!, n[1]!!)) return false
    }
    return true
}

/** An IPv4 number that is not on the open web: this phone, a home or company network, a provider's inner network. */
private fun insideV4(a: Int, b: Int): Boolean =
    a == 0 || a == 10 || a == 127 || a >= 224 || (a == 169 && b == 254) || (a == 172 && b in 16..31) || (a == 192 && b == 168) || (a == 100 && b in 64..127)

/**
 * Whether the address a name was looked up to is not on the open web. This is the check that counts: a name can
 * be made to lead anywhere, whatever it looks like.
 */
fun isInside(address: InetAddress): Boolean {
    val b = address.address
    fun u(i: Int) = b[i].toInt() and 0xff
    if (b.size == 4) return insideV4(u(0), u(1))
    if (address.isLoopbackAddress || address.isAnyLocalAddress || address.isLinkLocalAddress || address.isSiteLocalAddress || address.isMulticastAddress) return true
    if (u(0) and 0xfe == 0xfc) return true                                          // fc00::/7, what home routers hand out
    val mapped = (0..9).all { u(it) == 0 } && u(10) == 0xff && u(11) == 0xff        // ::ffff:a.b.c.d
    val nat64 = u(0) == 0 && u(1) == 0x64 && u(2) == 0xff && u(3) == 0x9b && (4..11).all { u(it) == 0 }   // 64:ff9b::a.b.c.d
    return (mapped || nat64) && insideV4(u(12), u(13))
}
private val INSIDE_NAMES = listOf(".local", ".localhost", ".lan", ".internal", ".home", ".intranet", ".home.arpa")

/**
 * Makes the small preview for a web address in a message that is being written — on the writer's phone, nowhere
 * else. [get] fetches one address (at most so many bytes of it) and follows nothing by itself; [thumbnail] turns a
 * picture file into the small picture that travels with the message (null: not a picture it can read).
 */
class PreviewFetcher(
    private val get: suspend (url: String, maxBytes: Int) -> Fetched?,
    private val thumbnail: suspend (ByteArray) -> String?,
) {
    /** Null if there is nothing to show: no such page, not a page, no title, or an address that is not fetched. */
    suspend fun preview(url: String): LinkPreview? = withContext(Dispatchers.Default) { read(url) }   // never on the thread that draws the screen

    private suspend fun read(url: String): LinkPreview? {
        val (at, body) = follow(url, MAX_PAGE_BYTES) ?: return null
        if (!body.type.lowercase().let { it.startsWith("text/html") || it.startsWith("application/xhtml") }) return null
        val info = pageInfo(String(body.bytes, charsetOf(body.type)), at) ?: return null
        val picture = info.imageUrl?.let { follow(it, MAX_PICTURE_BYTES) }?.second
            ?.takeIf { it.type.lowercase().startsWith("image/") && it.bytes.size < MAX_PICTURE_BYTES }
            // whatever goes wrong with a picture from somewhere (also running out of memory over it) costs the picture only
            ?.let { try { thumbnail(it.bytes) } catch (e: CancellationException) { throw e } catch (e: Throwable) { null } }
        return LinkPreview(url, info.title, info.description, info.siteName, picture).sanitized()
    }

    /** Fetches [url], going where it is sent a few times; each step must be allowed. The address it ended at, and what was there. */
    private suspend fun follow(url: String, maxBytes: Int): Pair<String, Fetched.Body>? {
        var at = url.trim().toHttpUrlOrNull() ?: return null
        repeat(MAX_STEPS) {
            if (!mayFetch(at.toString())) return null
            when (val r = try { get(at.toString(), maxBytes) } catch (e: CancellationException) { throw e } catch (e: Exception) { null }) {
                null -> return null
                is Fetched.Body -> return at.toString() to r
                is Fetched.Moved -> at = at.resolve(r.to.trim()) ?: return null
            }
        }
        return null
    }

    private fun charsetOf(type: String): Charset =
        CHARSET.find(type)?.groupValues?.get(1)?.let { name -> try { Charset.forName(name) } catch (e: Exception) { null } } ?: Charsets.UTF_8

    companion object {
        const val MAX_PAGE_BYTES = 512 * 1024
        const val MAX_PICTURE_BYTES = 3 * 1024 * 1024
        private const val MAX_STEPS = 5
        private val CHARSET = Regex("""charset\s*=\s*"?([A-Za-z0-9._:-]{1,40})""", RegexOption.IGNORE_CASE)

        /**
         * [get] over the network: a client of its own that knows nothing of the chat server (no login, no cookies),
         * follows nothing by itself and gives up after a few seconds.
         */
        fun overHttp(language: String = "en"): suspend (String, Int) -> Fetched? {
            // A name that leads into the home network is refused as well, at the moment of connecting.
            val outsideOnly = Dns { name ->
                Dns.SYSTEM.lookup(name).also { found -> if (found.any(::isInside)) throw UnknownHostException(name) }
            }
            val client = OkHttpClient.Builder().dns(outsideOnly).followRedirects(false).followSslRedirects(false)
                .connectTimeout(5, TimeUnit.SECONDS).readTimeout(5, TimeUnit.SECONDS).callTimeout(8, TimeUnit.SECONDS).build()
            return { url, maxBytes ->
                withContext(Dispatchers.IO) {
                    val request = Request.Builder().url(url).header("User-Agent", "Mozilla/5.0 (compatible; link preview)")
                        .header("Accept", "text/html,application/xhtml+xml,image/*;q=0.9").header("Accept-Language", language).build()
                    client.newCall(request).execute().use { r ->
                        when {
                            r.isRedirect -> r.header("Location")?.let { Fetched.Moved(it) }
                            !r.isSuccessful -> null
                            else -> Fetched.Body(r.header("Content-Type").orEmpty(), r.body.source().let { src -> src.request(maxBytes.toLong()); src.buffer.readByteArray(minOf(src.buffer.size, maxBytes.toLong())) })
                        }
                    }
                }
            }
        }
    }
}
