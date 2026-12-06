package fr.deckz.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import fr.deckz.AppContainer
import fr.deckz.data.CardMarket
import fr.deckz.data.CmPrice
import fr.deckz.data.db.Card
import fr.deckz.ui.theme.GameColors
import fr.deckz.ui.theme.Gold
import fr.deckz.ui.theme.Muted
import fr.deckz.ui.theme.Night
import fr.deckz.ui.theme.Orange
import fr.deckz.ui.theme.Panel
import kotlinx.coroutines.launch
import java.util.Locale

/** Grand bouton jaune de l'accueil, même style que « Plans de bataille ». */
@Composable
fun CardMarketButton(onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp)
            .shadow(10.dp, RoundedCornerShape(16.dp), ambientColor = Orange, spotColor = Orange)
            .clip(RoundedCornerShape(16.dp))
            .background(Brush.horizontalGradient(listOf(Orange, Gold)))
            .clickable(onClick = onClick).padding(horizontal = 18.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text("€", fontSize = 28.sp, color = Night, fontWeight = FontWeight.Bold)
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text("CARD MARKET", style = MaterialTheme.typography.titleLarge.copy(fontSize = 22.sp), color = Night)
            Text("Cotes du marché et ma collection", color = Night.copy(alpha = 0.8f), style = MaterialTheme.typography.labelMedium)
        }
        Text("›", fontSize = 34.sp, color = Night)
    }
}

private enum class Show(val label: String) { ALL("Toutes"), MINE("Ma collection"), MISSING("Manquantes"), WISH("Souhaits ♥") }
private enum class Sort(val label: String) { NUMBER("Numéro"), PRICE("Prix ↓") }

/** Extension d'une carte : FB09, FS01, ST01, SB01, FP… */
private fun cardSet(c: Card) = c.number.substringBefore('-')

/** Ordre des extensions : boosters FB, puis starters FS / ST, boosters spéciaux SB, promos FP. */
private fun setRank(s: String) = when {
    s.startsWith("FB") -> 0
    s.startsWith("FS") -> 1
    s.startsWith("ST") -> 2
    s.startsWith("SB") -> 3
    s.startsWith("FP") -> 4
    else -> 5 // marqueurs d'énergie et autres
}

fun euros(v: Double?): String = v?.let { String.format(Locale.FRANCE, "%.2f €", it) } ?: "—"

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CardMarketScreen(c: AppContainer, onBack: () -> Unit, onCard: (Int) -> Unit) {
    val cm = c.cardmarket
    val data by cm.data.collectAsStateWithLifecycle()
    val loading by cm.loading.collectAsStateWithLifecycle()
    val error by cm.error.collectAsStateWithLifecycle()
    val owned by c.user.collection.collectAsStateWithLifecycle()
    val marked by c.user.altCards.collectAsStateWithLifecycle()
    val sameArt by c.artCheck.same.collectAsStateWithLifecycle()
    val wish by c.user.wish.collectAsStateWithLifecycle()
    val history by c.user.valueHistory.collectAsStateWithLifecycle()
    var quick by rememberSaveable { mutableStateOf("") }
    var quickMsg by remember { mutableStateOf<String?>(null) }
    val cards by produceState<List<Card>?>(null) { value = c.db.dao().allCardsNow() }
    LaunchedEffect(Unit) { if (cm.isStale) cm.refresh() }

    var query by rememberSaveable { mutableStateOf("") }
    var set by rememberSaveable { mutableStateOf<String?>(null) }
    var show by rememberSaveable { mutableStateOf(Show.ALL) }
    var sort by rememberSaveable { mutableStateOf(Sort.NUMBER) }
    var allVersions by rememberSaveable { mutableStateOf(false) }

    val priceOf: Map<Int, CmPrice> = remember(cards, data, marked) { if (cards == null || data == null) emptyMap() else CardMarket.match(cards!!, data!!.prices, marked) }
    // Alternatives promo sans ★ (fond blanc, tampon…) : leur cote est bien plus haute que la version normale
    // (au moins 1 € et 5 fois la normale). Les vraies rééditions ont la même cote, ou pas de cote du tout.
    val autoAlt: Set<String> = remember(cards, priceOf) {
        val normal = cards.orEmpty().filter { it.variantOf == null }.associate { CardMarket.baseNumber(it) to priceOf[it.uid]?.value }
        cards.orEmpty().filter { k ->
            k.variantOf != null && k.rarity?.contains('★') != true &&
                (priceOf[k.uid]?.value ?: 0.0).let { v -> v >= 1.0 && v >= 5 * (normal[CardMarket.baseNumber(k)] ?: 0.0) }
        }.map { it.number }.toSet()
    }
    val alts = marked + autoAlt
    // Version normale de chaque carte (pour y déplacer des exemplaires notés sur une version qui n'existe pas).
    val normalOf: Map<String, String> = remember(cards) {
        cards.orEmpty().filter { it.variantOf == null }.associate { CardMarket.baseNumber(it) to it.number }
    }
    /** Version absente de Cardmarket : fiche en trop chez DeckPlanet, on la cache. */
    fun ghost(k: Card) = k.variantOf != null && priceOf.isNotEmpty() && priceOf[k.uid] == null
    /**
     * Vraie alternative ? Ce que j'ai marqué moi-même d'abord, puis la comparaison d'images faite par l'appli
     * (même dessin que la normale = réédition), et en attendant la rareté ★ / la cote.
     */
    fun isAlt(k: Card): Boolean = k.variantOf != null && !ghost(k) && when {
        k.number in marked -> true
        sameArt[k.number] == true -> false
        sameArt[k.number] == false -> true
        else -> CardMarket.isAlternate(k, alts)
    }
    // Comparaison des images en arrière-plan : l'extension choisie, sinon les versions affichées comme alternatives.
    val normalCards = remember(cards) { cards.orEmpty().filter { it.variantOf == null }.associateBy { CardMarket.baseNumber(it) } }
    LaunchedEffect(cards, set, priceOf) {
        val all = cards ?: return@LaunchedEffect
        val todo = all.filter { k -> k.variantOf != null && (if (set != null) cardSet(k) == set else CardMarket.isAlternate(k, alts)) }
        c.artCheck.check(todo.sortedWith(compareBy({ setRank(cardSet(it)) }, { it.number })), normalCards)
    }
    val sets = remember(cards) { cards.orEmpty().map(::cardSet).distinct().sortedWith(compareBy({ setRank(it) }, { it })) }
    val shown = remember(cards, priceOf, owned, alts, sameArt, wish, query, set, show, sort, allVersions) {
        cards.orEmpty().filter { k ->
            // Rééditions au même dessin (promo, autre set) : en double avec la carte normale, on les cache,
            // sauf si j'en ai déjà noté dans ma collection.
            (allVersions || k.variantOf == null || isAlt(k) || (owned[k.number] ?: 0) > 0 || k.number in wish) &&
            (set == null || cardSet(k) == set) &&
                (query.isBlank() || k.name.contains(query, true) || k.number.contains(query, true)) &&
                when (show) {
                    Show.ALL -> true
                    Show.MINE -> (owned[k.number] ?: 0) > 0
                    Show.MISSING -> (owned[k.number] ?: 0) == 0
                    Show.WISH -> k.number in wish
                }
        }.let { l ->
            if (sort == Sort.PRICE) l.sortedByDescending { priceOf[it.uid]?.value ?: -1.0 }
            else l.sortedWith(compareBy({ setRank(cardSet(it)) }, { it.number }, { it.variantOf != null }, { it.uid }))
        }
    }
    // Valeur de la collection : cote (moyenne 30 jours) x exemplaires.
    val byNumber = remember(cards) { cards.orEmpty().associateBy { it.number } }
    val total = owned.values.sum()
    val value = owned.entries.sumOf { (n, q) -> (byNumber[n]?.let { priceOf[it.uid]?.value } ?: 0.0) * q }
    val wishTotal = wish.sumOf { n -> byNumber[n]?.let { priceOf[it.uid]?.value } ?: 0.0 }
    // Valeur de la collection notée une fois par jour de cotes (pour la courbe).
    LaunchedEffect(value, data?.priceDate) {
        val day = data?.priceDate?.take(10)?.takeIf { it.length == 10 } ?: return@LaunchedEffect
        if (owned.isNotEmpty() && priceOf.isNotEmpty()) c.user.recordValue(day, value)
    }
    // Alertes : souhaits qui baissent d'au moins 10 %, cartes de ma collection qui montent d'au moins 20 %.
    val alerts = remember(priceOf, owned, wish, byNumber) {
        val out = mutableListOf<Pair<Card, Double>>()
        wish.forEach { n -> byNumber[n]?.let { k -> priceOf[k.uid]?.change?.takeIf { it <= -10 }?.let { out += k to it } } }
        owned.keys.forEach { n -> byNumber[n]?.let { k -> priceOf[k.uid]?.change?.takeIf { it >= 20 }?.let { out += k to it } } }
        out.distinctBy { it.first.uid }.sortedByDescending { kotlin.math.abs(it.second) }.take(6)
    }

    Scaffold(
        containerColor = Night,
        topBar = {
            TopAppBar(
                title = { Text("Card Market") },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Retour") } },
                actions = {
                    if (loading) CircularProgressIndicator(Modifier.size(22.dp).padding(2.dp), color = Gold, strokeWidth = 2.dp)
                    else IconButton(onClick = { c.scope.launch { cm.refresh() } }) { Icon(Icons.Default.Refresh, "Mettre à jour les cotes") }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = Night),
            )
        },
    ) { pad ->
        Column(Modifier.padding(pad).fillMaxSize()) {
            // Résumé : ma collection et date des cotes.
            Column(
                Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp).clip(RoundedCornerShape(14.dp))
                    .background(Panel).padding(12.dp),
            ) {
                Text("Ma collection : $total carte${if (total > 1) "s" else ""} (${owned.size} différente${if (owned.size > 1) "s" else ""})",
                    fontWeight = FontWeight.SemiBold)
                Text("Valeur estimée : ${euros(value)}", color = Gold, fontWeight = FontWeight.SemiBold)
                if (history.size >= 2) ValueChart(history)
                if (wish.isNotEmpty()) Text("Souhaits : ${wish.size} carte(s) · ${euros(wishTotal)}", style = MaterialTheme.typography.bodySmall)
                Text(
                    when {
                        data != null -> "Cotes Cardmarket (moyenne des ventes sur 30 jours) du ${fmtIsoDate(data!!.priceDate)}"
                        loading -> "Récupération des cotes Cardmarket…"
                        else -> "Cotes Cardmarket pas encore récupérées"
                    },
                    color = Muted, style = MaterialTheme.typography.labelSmall,
                )
                error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.labelSmall) }
            }
            if (alerts.isNotEmpty()) Column(
                Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp).clip(RoundedCornerShape(14.dp))
                    .background(Panel).padding(12.dp),
            ) {
                Text("🔔 Alertes de prix (depuis la dernière mise à jour)", color = Orange, style = MaterialTheme.typography.labelLarge)
                alerts.forEach { (k, ch) ->
                    Text(
                        (if (ch < 0) "▼ " else "▲ ") + "${k.name} (${CardMarket.baseNumber(k)})" +
                            (if (k.number in wish) " · souhait" else " · ma collection") +
                            " : ${String.format(Locale.FRANCE, "%+.0f", ch)} % → ${euros(priceOf[k.uid]?.value)}",
                        color = if (ch < 0) WinGreen else Gold, style = MaterialTheme.typography.bodySmall,
                    )
                }
            }
            // Ajout rapide par numéro : +1 sur la version normale.
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(
                    value = quick, onValueChange = { quick = it.uppercase(); quickMsg = null }, singleLine = true,
                    placeholder = { Text("Ajouter par numéro (ex. FB09-001)") }, modifier = Modifier.weight(1f),
                    shape = RoundedCornerShape(16.dp),
                    colors = OutlinedTextFieldDefaults.colors(focusedBorderColor = Orange, unfocusedContainerColor = Panel, focusedContainerColor = Panel),
                )
                Spacer(Modifier.width(8.dp))
                androidx.compose.material3.Button(onClick = {
                    val n = quick.trim()
                    val k = byNumber[n] ?: cards.orEmpty().firstOrNull { it.variantOf == null && CardMarket.baseNumber(it) == n }
                    quickMsg = if (k == null) "Numéro inconnu : $n" else {
                        c.user.setOwned(k.number, (owned[k.number] ?: 0) + 1)
                        "+1 ${k.name} (${k.number}) → ${(owned[k.number] ?: 0) + 1}"
                    }
                }, enabled = quick.isNotBlank()) { Text("+1") }
            }
            quickMsg?.let { Text(it, color = Gold, style = MaterialTheme.typography.labelSmall, modifier = Modifier.padding(horizontal = 20.dp)) }
            OutlinedTextField(
                value = query, onValueChange = { query = it }, singleLine = true,
                placeholder = { Text("Rechercher une carte (nom ou numéro)") },
                leadingIcon = { Icon(Icons.Default.Search, null) },
                trailingIcon = { if (query.isNotEmpty()) IconButton(onClick = { query = "" }) { Icon(Icons.Default.Clear, "Effacer") } },
                shape = RoundedCornerShape(16.dp),
                colors = OutlinedTextFieldDefaults.colors(focusedBorderColor = Orange, unfocusedContainerColor = Panel, focusedContainerColor = Panel),
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
            )
            Row(
                Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp, vertical = 2.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Show.entries.forEach { s -> Chip(s.label, show == s) { show = s } }
                Sort.entries.forEach { s -> Chip(s.label, sort == s) { sort = s } }
                Chip("Toutes les versions", allVersions) { allVersions = !allVersions }
            }
            Row(
                Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp, vertical = 2.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Chip("Toutes les extensions", set == null) { set = null }
                sets.forEach { s -> Chip(s, set == s) { set = if (set == s) null else s } }
            }
            when {
                cards == null -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator(color = Orange) }
                shown.isEmpty() -> Empty("Aucune carte ne correspond")
                else -> {
                    val uri = LocalUriHandler.current
                    LazyColumn(contentPadding = PaddingValues(12.dp, 6.dp, 12.dp, 32.dp)) {
                        items(shown, key = { it.uid }) { k ->
                            CardRow(
                                k, priceOf[k.uid], owned[k.number] ?: 0, isAlt(k), k.number in marked, ghost(k),
                                wished = k.number in wish, onWish = { c.user.toggleWish(k.number) },
                                onMove = normalOf[CardMarket.baseNumber(k)]?.takeIf { it != k.number }?.let { n ->
                                    { c.user.setOwned(n, (owned[n] ?: 0) + (owned[k.number] ?: 0)); c.user.setOwned(k.number, 0) }
                                },
                                onMark = { c.user.setAlternate(k.number, it) },
                                onOpen = { onCard(k.uid) },
                                onMarket = { uri.openUri(CardMarket.searchUrl(CardMarket.baseNumber(k))) },
                                onQty = { c.user.setOwned(k.number, it) },
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun Chip(label: String, selected: Boolean, onClick: () -> Unit) {
    FilterChip(
        selected = selected, onClick = onClick, label = { Text(label) },
        colors = FilterChipDefaults.filterChipColors(selectedContainerColor = Orange, selectedLabelColor = Night),
    )
}

@Composable
private fun CardRow(
    k: Card, price: CmPrice?, qty: Int, alt: Boolean, markedByMe: Boolean, ghost: Boolean,
    wished: Boolean, onWish: () -> Unit, onMove: (() -> Unit)?,
    onMark: (Boolean) -> Unit,
    onOpen: () -> Unit, onMarket: () -> Unit, onQty: (Int) -> Unit,
) {
    val col = GameColors.of(k.color)
    Row(
        Modifier.fillMaxWidth().padding(vertical = 4.dp).clip(RoundedCornerShape(14.dp)).background(Panel)
            .border(1.dp, if (qty > 0) Gold.copy(alpha = 0.7f) else col.copy(alpha = 0.3f), RoundedCornerShape(14.dp))
            .clickable(onClick = onOpen).padding(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // Leaders : face éveillée (Awaken), comme partout dans l'appli.
        CardImage(if (k.isLeader) k.backImageUrl ?: k.imageUrl else k.imageUrl,
            Modifier.width(52.dp).height(72.dp), corner = 6.dp, contentDescription = k.name)
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Text(k.name, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
                CardMarket.baseNumber(k) + (k.rarity?.let { " · $it" } ?: "") + when {
                    ghost -> " · introuvable sur Cardmarket"
                    alt -> " · version alternative"
                    k.variantOf != null -> " · réédition (même dessin)"
                    else -> ""
                },
                color = Muted, style = MaterialTheme.typography.labelSmall, maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(euros(price?.value), color = Gold, fontWeight = FontWeight.Bold)
                price?.trend?.let { Text("  tendance : ${euros(it)}", color = Muted, style = MaterialTheme.typography.labelSmall) }
                price?.change?.takeIf { kotlin.math.abs(it) >= 1 }?.let { ch ->
                    Text("  " + (if (ch > 0) "▲" else "▼") + String.format(Locale.FRANCE, "%.0f", kotlin.math.abs(ch)) + " %",
                        color = if (ch > 0) WinGreen else LossRed, style = MaterialTheme.typography.labelSmall)
                }
            }
            Text(
                "Voir sur Cardmarket ›", color = Orange, style = MaterialTheme.typography.labelMedium,
                modifier = Modifier.clickable(onClick = onMarket).padding(vertical = 2.dp),
            )
            if (ghost && qty > 0 && onMove != null) {
                Text(
                    "Cette version n'existe pas : déplacer mes $qty vers la version normale ›",
                    color = Orange, style = MaterialTheme.typography.labelSmall,
                    modifier = Modifier.clickable(onClick = onMove).padding(vertical = 2.dp),
                )
            }
            // Version sans ★ : je peux dire moi-même si c'est une vraie alternative (autre dessin).
            if (!ghost && k.variantOf != null && (!alt || markedByMe)) {
                Text(
                    if (markedByMe) "✓ Marquée alternative (annuler)" else "C'est une alternative ? Marquer",
                    color = if (markedByMe) Gold else Muted, style = MaterialTheme.typography.labelSmall,
                    modifier = Modifier.clickable { onMark(!markedByMe) }.padding(vertical = 2.dp),
                )
            }
        }
        // Exemplaires possédés.
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            WishButton(wished, onWish)
            Spacer(Modifier.height(4.dp))
            Text(if (qty > 0) "J'en ai" else "Je ne l'ai pas", color = if (qty > 0) Gold else Muted, style = MaterialTheme.typography.labelSmall)
            Row(verticalAlignment = Alignment.CenterVertically) {
                QtyButton("−", enabled = qty > 0) { onQty(qty - 1) }
                Text("$qty", Modifier.width(28.dp), fontWeight = FontWeight.Bold, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
                QtyButton("+", enabled = true) { onQty(qty + 1) }
            }
        }
    }
}

/** Gros bouton « souhait » : contour rouge vide, ou rempli en rouge quand la carte est dans mes souhaits. */
@Composable
private fun WishButton(wished: Boolean, onClick: () -> Unit) {
    Row(
        Modifier.clip(RoundedCornerShape(50)).background(if (wished) LossRed else LossRed.copy(alpha = 0.12f))
            .border(1.5.dp, LossRed, RoundedCornerShape(50))
            .clickable(onClick = onClick).padding(horizontal = 12.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(if (wished) "♥" else "♡", color = if (wished) Night else LossRed, fontSize = 20.sp, fontWeight = FontWeight.Bold)
        Spacer(Modifier.width(6.dp))
        Text(if (wished) "Souhaitée" else "Souhait", color = if (wished) Night else LossRed,
            style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold)
    }
}

@Composable
private fun QtyButton(text: String, enabled: Boolean, onClick: () -> Unit) {
    Box(
        Modifier.size(32.dp).clip(CircleShape).background(if (enabled) Orange.copy(alpha = 0.2f) else Night)
            .clickable(enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) { Text(text, color = if (enabled) Orange else Muted, fontSize = 18.sp, fontWeight = FontWeight.Bold) }
}

/** Petite courbe de la valeur de ma collection jour après jour. */
@Composable
private fun ValueChart(history: Map<String, Double>) {
    val points = history.toSortedMap().entries.toList().takeLast(60)
    val min = points.minOf { it.value }
    val max = points.maxOf { it.value }
    Column(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
        androidx.compose.foundation.Canvas(Modifier.fillMaxWidth().height(48.dp)) {
            val span = (max - min).takeIf { it > 0 } ?: 1.0
            val step = size.width / (points.size - 1).coerceAtLeast(1)
            val path = androidx.compose.ui.graphics.Path()
            points.forEachIndexed { i, e ->
                val x = i * step
                val y = size.height - ((e.value - min) / span * size.height).toFloat()
                if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
            }
            drawPath(path, Gold, style = androidx.compose.ui.graphics.drawscope.Stroke(width = 3f))
        }
        Text(
            "Évolution : ${fmtIsoDate(points.first().key)} ${euros(points.first().value)} → ${fmtIsoDate(points.last().key)} ${euros(points.last().value)}",
            color = Muted, style = MaterialTheme.typography.labelSmall,
        )
    }
}
