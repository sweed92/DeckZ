package fr.deckz.data

import android.content.Context
import android.graphics.Bitmap
import coil3.SingletonImageLoader
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import coil3.request.allowHardware
import coil3.toBitmap
import fr.deckz.data.db.Card
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import java.io.File

/**
 * Compare l'illustration d'une version à celle de la carte normale (empreinte d'image « dHash »).
 * DeckPlanet range comme variantes des rééditions au même dessin et ne marque pas toutes les vraies
 * alternatives : seule l'image fait foi. Résultat gardé dans un fichier (numéro de version -> même dessin ?).
 */
class ArtCheck(private val context: Context) {
    private val file = File(context.filesDir, "artcheck.json")
    private val json = Json { ignoreUnknownKeys = true }
    private val ser = MapSerializer(String.serializer(), Boolean.serializer())
    private val _same = MutableStateFlow(load())
    /** Numéro de version -> true si même dessin que la normale (réédition), false si autre dessin (alternative). */
    val same: StateFlow<Map<String, Boolean>> = _same.asStateFlow()
    private val gate = Semaphore(3)
    private val hashes = HashMap<String, Long>()

    /** Vérifie les versions données (en ignorant celles déjà vérifiées). [normalOf] : numéro de base -> carte normale. */
    suspend fun check(variants: List<Card>, normalOf: Map<String, Card>) {
        for (v in variants) {
            if (v.number in _same.value) continue
            val n = normalOf[v.number.substringBefore('_')] ?: continue
            val res = gate.withPermit {
                val a = hash(n.imageUrl) ?: return@withPermit null
                val b = hash(v.imageUrl) ?: return@withPermit null
                java.lang.Long.bitCount(a xor b) <= SAME_MAX_DISTANCE
            } ?: continue
            _same.value = _same.value + (v.number to res)
        }
        withContext(Dispatchers.IO) { runCatching { file.writeText(json.encodeToString(ser, _same.value)) } }
    }

    /** Empreinte 64 bits : image réduite à 9x8 en niveaux de gris, chaque pixel comparé à son voisin de droite. */
    private suspend fun hash(url: String): Long? {
        synchronized(hashes) { hashes[url] }?.let { return it }
        val req = ImageRequest.Builder(context).data(url).size(72, 64).allowHardware(false).build()
        val res = SingletonImageLoader.get(context).execute(req) as? SuccessResult ?: return null
        val h = withContext(Dispatchers.Default) {
            val small = Bitmap.createScaledBitmap(res.image.toBitmap(), 9, 8, true)
            var bits = 0L
            var i = 0
            for (y in 0 until 8) for (x in 0 until 8) {
                if (lum(small.getPixel(x, y)) > lum(small.getPixel(x + 1, y))) bits = bits or (1L shl i)
                i++
            }
            bits
        }
        synchronized(hashes) { hashes[url] = h }
        return h
    }

    private fun lum(p: Int) = ((p shr 16) and 0xFF) * 299 + ((p shr 8) and 0xFF) * 587 + (p and 0xFF) * 114

    private fun load(): Map<String, Boolean> = runCatching { json.decodeFromString(ser, file.readText()) }.getOrDefault(emptyMap())

    companion object {
        /** Au plus 10 bits différents sur 64 : même illustration (tampon promo, foil… ne changent presque rien). */
        private const val SAME_MAX_DISTANCE = 10
    }
}
