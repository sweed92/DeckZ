package fr.deckz.data

import android.content.Context
import fr.deckz.data.db.Card
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit

/** Une version d'une carte Fusion World sur Cardmarket, avec sa cote (en euros). */
@Serializable
data class CmPrice(
    val id: Int,
    /** Numéro officiel, ex. FB09-001 (sans suffixe de version). */
    val number: String,
    val trend: Double? = null,
    val avg30: Double? = null,
    val avg7: Double? = null,
    val low: Double? = null,
    /** Cote ([value]) lors de la mise à jour précédente (autre jour), pour voir si elle monte ou baisse. */
    val prev: Double? = null,
) {
    /** Variation en % depuis la mise à jour précédente (null si inconnue). */
    val change: Double? get() = value?.let { v -> prev?.takeIf { it > 0 }?.let { (v - it) / it * 100 } }
    /** Cote affichée : moyenne des ventes sur 30 jours (stable), sinon 7 jours, sinon tendance. */
    val value: Double? get() = avg30 ?: avg7 ?: trend
}

@Serializable
data class CmData(val fetchedAt: Long, val priceDate: String, val prices: List<CmPrice>)

/**
 * Cotes Cardmarket : fichiers publics officiels (catalogue des produits + guide des prix quotidien)
 * du jeu « Dragon Ball Super » (id 13), où les cartes Fusion World portent « [Fusion World] » et leur numéro.
 * Gardé dans un fichier à part : ce n'est pas une donnée perso, on peut le retélécharger à tout moment.
 */
class CardMarket(context: Context) {
    private val file = File(context.filesDir, "cardmarket.json")
    private val json = Json { ignoreUnknownKeys = true }
    private val client = OkHttpClient.Builder().callTimeout(120, TimeUnit.SECONDS).build()

    private val _data = MutableStateFlow(load())
    val data: StateFlow<CmData?> = _data.asStateFlow()
    private val _loading = MutableStateFlow(false)
    val loading: StateFlow<Boolean> = _loading.asStateFlow()
    private val _error = MutableStateFlow<String?>(null)
    val error: StateFlow<String?> = _error.asStateFlow()

    /** Cotes absentes ou vieilles de plus de 20 h (Cardmarket publie le guide une fois par jour). */
    val isStale: Boolean get() = _data.value?.let { System.currentTimeMillis() - it.fetchedAt > 20 * 3600_000L } ?: true

    suspend fun refresh() {
        if (_loading.value) return
        _loading.value = true
        _error.value = null
        try {
            val d = withContext(Dispatchers.IO) { fetch() }
            withContext(Dispatchers.IO) { file.writeText(json.encodeToString(CmData.serializer(), d)) }
            _data.value = d
        } catch (e: Exception) {
            _error.value = "Impossible de récupérer les cotes Cardmarket (${e.message ?: e.javaClass.simpleName})."
        } finally {
            _loading.value = false
        }
    }

    private fun fetch(): CmData {
        // 1. Catalogue : idProduct -> numéro, pour les seules cartes Fusion World.
        val numbers = HashMap<Int, String>()
        json.parseToJsonElement(get(PRODUCTS_URL)).jsonObject["products"]!!.jsonArray.forEach { e ->
            val o = e.jsonObject
            val name = o["name"]?.jsonPrimitive?.contentOrNull ?: return@forEach
            if (!name.contains(FUSION_WORLD)) return@forEach
            val n = NUMBER.find(name)?.groupValues?.get(1) ?: return@forEach
            o["idProduct"]?.jsonPrimitive?.intOrNull?.let { numbers[it] = n }
        }
        check(numbers.isNotEmpty()) { "aucune carte Fusion World dans le catalogue" }
        // 2. Guide des prix du jour.
        val guide = json.parseToJsonElement(get(PRICES_URL)).jsonObject
        val byId = HashMap<Int, JsonObject>()
        guide["priceGuides"]!!.jsonArray.forEach { e ->
            val o = e.jsonObject
            val id = o["idProduct"]?.jsonPrimitive?.intOrNull ?: return@forEach
            if (id in numbers) byId[id] = o
        }
        // Cotes précédentes : celles du fichier d'un autre jour (sinon on garde la comparaison déjà faite).
        val old = _data.value
        val date = guide["createdAt"]?.jsonPrimitive?.contentOrNull.orEmpty()
        val oldById = old?.prices?.associateBy { it.id }.orEmpty()
        val sameDay = old != null && old.priceDate.take(10) == date.take(10)
        val prices = numbers.map { (id, n) ->
            val p = byId[id]
            val before = oldById[id]
            // Les versions alternatives (cartes brillantes) sont vendues en « foil » sur Cardmarket :
            // leur prix est dans les champs *-foil, ceux de la version non-foil restent vides ou à 0.
            CmPrice(
                id, n,
                p.d("trend") ?: p.d("trend-foil"),
                p.d("avg30") ?: p.d("avg30-foil"),
                p.d("avg7") ?: p.d("avg7-foil"),
                p.d("low") ?: p.d("low-foil"),
                prev = if (sameDay) before?.prev else before?.value,
            )
        }.sortedWith(compareBy({ it.number }, { it.id }))
        return CmData(System.currentTimeMillis(), date, prices)
    }

    private fun JsonObject?.d(key: String): Double? = this?.get(key)?.jsonPrimitive?.doubleOrNull?.takeIf { it > 0 }

    private fun get(url: String): String {
        val req = Request.Builder().url(url).header("User-Agent", ScrapeConfig.USER_AGENT).build()
        return client.newCall(req).execute().use { r ->
            if (!r.isSuccessful) throw IOException("HTTP ${r.code}")
            r.body.string()
        }
    }

    private fun load(): CmData? = runCatching { json.decodeFromString(CmData.serializer(), file.readText()) }.getOrNull()

    companion object {
        private const val PRODUCTS_URL = "https://downloads.s3.cardmarket.com/productCatalog/productList/products_singles_13.json"
        private const val PRICES_URL = "https://downloads.s3.cardmarket.com/productCatalog/priceGuide/price_guide_13.json"
        private const val FUSION_WORLD = "[Fusion World]"
        /** Numéro entre parenthèses dans le nom : (FB09-001), (FS01-05), (ST01-028), (SB01-029), (FP-095). */
        private val NUMBER = Regex("""\(([A-Z]{1,3}\d{0,2}-\d{2,3})\)""")

        /** Numéro sans suffixe de version : FB09-001_PR -> FB09-001. */
        fun baseNumber(c: Card) = c.number.substringBefore('_')

        /** Prix le plus bas parmi les versions Cardmarket d'une carte (ce qu'il faut payer pour la jouer). */
        fun cheapest(prices: List<CmPrice>, base: String): Double? =
            prices.filter { it.number == base }.mapNotNull { it.value }.minOrNull()

        /** Vraie version alternative (illustration différente) : rareté marquée ★ (L★, SR★, SPR, SCR★…). */
        fun isAlternate(c: Card, marked: Set<String> = emptySet()) =
            c.variantOf != null && (c.rarity?.contains('★') == true || c.number in ALT_EXTRA || c.number in marked)

        /** Vraies alternatives sans ★ chez DeckPlanet (promos à illustration différente), repérées à la main. */
        val ALT_EXTRA = setOf<String>()

        /** Page de recherche Cardmarket qui liste toutes les versions de la carte. */
        fun searchUrl(base: String) = "https://www.cardmarket.com/fr/DragonBallSuper/Products/Search?searchString=$base"

        /**
         * Associe chaque version de l'appli à une version Cardmarket : sur Cardmarket les versions d'une même carte
         * n'ont pas d'étiquette, elles sont dans l'ordre de sortie (normale d'abord). On range les versions de
         * l'appli de la même façon (normale, puis alternatives par ordre d'ajout).
         */
        fun match(cards: List<Card>, prices: List<CmPrice>, marked: Set<String> = emptySet()): Map<Int, CmPrice> {
            val cm = prices.groupBy { it.number }.mapValues { (_, v) -> v.sortedBy { it.id } }
            val out = HashMap<Int, CmPrice>()
            cards.groupBy { baseNumber(it) }.forEach { (base, versions) ->
                val list = cm[base] ?: return@forEach
                // Ordre Cardmarket : version normale, puis alternatives (★, vendues en foil), puis rééditions.
                versions.sortedWith(compareBy({ it.variantOf != null }, { !isAlternate(it, marked) }, { it.uid }))
                    .forEachIndexed { i, c -> list.getOrNull(i)?.let { out[c.uid] = it } }
            }
            return out
        }
    }
}
