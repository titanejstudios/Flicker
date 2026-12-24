package com.titanejstudios.tuner.integrations

import coil.intercept.Interceptor
import coil.request.CachePolicy
import coil.request.ErrorResult
import coil.request.ImageResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap

/**
 * Silo's poster links run out after a while, so titles kept in a list have a name for their poster
 * instead ("silo-poster:server|title"). The picture is kept under that name; its link is only asked
 * for when the picture isn't here yet.
 */
object SiloPosters {
    private const val PREFIX = "silo-poster:"
    private val links = ConcurrentHashMap<String, String>()
    private val few = Semaphore(4)

    /** Asks (server, title) for a fresh link; set by the media servers' feature. */
    @Volatile var ask: ((String, String) -> String?)? = null

    fun link(serverId: String, id: String): String = "$PREFIX$serverId|$id"

    fun isLink(data: Any?): Boolean = data is String && data.startsWith(PREFIX)

    fun split(link: String): Pair<String, String> = link.removePrefix(PREFIX).let { it.substringBefore('|') to it.substringAfter('|') }

    /** [item] with its poster by name, remembering the link it came with. */
    fun named(item: MediaServer.Item): MediaServer.Item {
        val url = item.image ?: return item
        val name = link(item.serverId, item.id)
        links[name] = url
        return item.copy(image = name)
    }

    fun forget() = links.clear()

    object Loader : Interceptor {
        override suspend fun intercept(chain: Interceptor.Chain): ImageResult {
            val name = chain.request.data as? String
            if (name == null || !isLink(name)) return chain.proceed(chain.request)
            fun request(url: String, online: Boolean) = chain.request.newBuilder().data(url).memoryCacheKey(name).diskCacheKey(name)
                .apply { if (!online) networkCachePolicy(CachePolicy.DISABLED) }.build()
            // Kept from before, or with the link it came with.
            val known = links[name]
            val r = chain.proceed(request(known ?: "https://poster.invalid/", online = known != null))
            if (r !is ErrorResult) return r
            // That link's run out (or there wasn't one): a fresh one.
            val fresh = few.withPermit {
                links[name]?.takeIf { it != known } ?: withContext(Dispatchers.IO) {
                    val (server, id) = split(name)
                    runCatching { ask?.invoke(server, id) }.getOrNull()
                }?.also { links[name] = it }
            } ?: return r
            return chain.proceed(request(fresh, online = true))
        }
    }
}
