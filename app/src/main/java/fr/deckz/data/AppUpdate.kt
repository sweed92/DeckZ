package fr.deckz.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit

/** Nouvelle version publiée sur GitHub (Releases), à proposer au lancement. */
object AppUpdate {
    const val DOWNLOAD_URL = "https://github.com/sweed92/DeckZ/releases/latest/download/DeckZ.apk"
    private const val LATEST_API = "https://api.github.com/repos/sweed92/DeckZ/releases/latest"
    private val client = OkHttpClient.Builder().callTimeout(15, TimeUnit.SECONDS).build()

    /** Numéro de la dernière version publiée (ex. « 1.0.60 »), ou null si inconnue / hors ligne. */
    suspend fun latest(): String? = withContext(Dispatchers.IO) {
        runCatching {
            val req = Request.Builder().url(LATEST_API)
                .header("Accept", "application/vnd.github+json").header("User-Agent", ScrapeConfig.USER_AGENT).build()
            client.newCall(req).execute().use { r ->
                if (!r.isSuccessful) return@use null
                Json.parseToJsonElement(r.body.string()).jsonObject["tag_name"]?.jsonPrimitive?.contentOrNull?.removePrefix("v")
            }
        }.getOrNull()
    }

    /** true si [latest] est plus récente que [current] (comparaison nombre par nombre : 1.0.60 > 1.0.53). */
    fun isNewer(latest: String, current: String): Boolean {
        val a = latest.split('.').map { it.toIntOrNull() ?: 0 }
        val b = current.split('.').map { it.toIntOrNull() ?: 0 }
        // Version sans numéro de build (« 1.0 ») : installée à la main, on ne propose rien.
        if (b.size < 3) return false
        for (i in 0 until maxOf(a.size, b.size)) {
            val x = a.getOrElse(i) { 0 }
            val y = b.getOrElse(i) { 0 }
            if (x != y) return x > y
        }
        return false
    }
}
