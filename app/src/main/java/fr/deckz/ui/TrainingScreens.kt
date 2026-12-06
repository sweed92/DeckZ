package fr.deckz.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import fr.deckz.AppContainer
import fr.deckz.data.db.Card
import fr.deckz.strategy.MatchupPlan
import fr.deckz.strategy.MyMeta
import fr.deckz.strategy.OpponentRow
import fr.deckz.ui.theme.Gold
import fr.deckz.ui.theme.Muted
import fr.deckz.ui.theme.Night
import fr.deckz.ui.theme.Orange
import fr.deckz.ui.theme.Panel

/** Une question du quiz : une carte adverse dangereuse et ce qu'elle fait. */
private data class QuizItem(val opp: Card, val card: Card?, val number: String, val answer: String)

/** Quiz des menaces : l'appli montre une carte adverse, je dis ce qu'elle fait, puis je vois la réponse. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun QuizScreen(c: AppContainer, meUid: Int, onBack: () -> Unit) {
    var deck by remember { mutableStateOf<List<QuizItem>?>(null) }
    var round by remember { mutableIntStateOf(0) }
    var index by remember { mutableIntStateOf(0) }
    var shown by remember { mutableStateOf(false) }
    var known by remember { mutableIntStateOf(0) }
    var review by remember { mutableStateOf<List<QuizItem>>(emptyList()) }

    LaunchedEffect(meUid, round) {
        if (round > 0) return@LaunchedEffect
        val opps = c.strategy.opponents(meUid, false).filter { !it.mirror }
            .sortedBy { MyMeta.rank(it.leader.number) }
        val items = opps.flatMap { o ->
            c.strategy.book.profile(o.leader.number)?.menaces.orEmpty().map { t -> Triple(o.leader, t.carte, t.pourquoi) }
        }
        val cards = c.strategy.cardsByNumbers(items.map { it.second }.distinct())
        val all = items.map { (opp, n, why) -> QuizItem(opp, cards[n], n, cleanAnswer(why, cards[n]?.name)) }
        // Les cartes des leaders méta d'abord (mélangées), puis celles des autres leaders.
        val (meta, rest) = all.partition { it.opp.number in MyMeta.ORDER }
        deck = meta.shuffled() + rest.shuffled()
    }

    Scaffold(
        containerColor = Night,
        topBar = {
            TopAppBar(
                title = { Text("Quiz des menaces") },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Retour") } },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = Night),
            )
        },
    ) { pad ->
        val d = deck
        Column(
            Modifier.padding(pad).fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            when {
                d == null -> CircularProgressIndicator(color = Orange)
                d.isEmpty() -> Text("Pas encore de menaces enregistrées pour tes adversaires.", color = Muted)
                index >= d.size -> {
                    Text("Terminé !", style = MaterialTheme.typography.headlineSmall, color = Gold)
                    Text("$known / ${d.size} cartes connues", style = MaterialTheme.typography.titleMedium)
                    Spacer(Modifier.height(16.dp))
                    if (review.isNotEmpty()) Button(
                        onClick = { deck = review.shuffled(); review = emptyList(); index = 0; known = 0; shown = false; round++ },
                        colors = ButtonDefaults.buttonColors(containerColor = Orange),
                    ) { Text("Revoir les ${review.size} carte(s) ratée(s)") }
                    OutlinedButton(onClick = { deck = d.shuffled(); review = emptyList(); index = 0; known = 0; shown = false; round++ }) {
                        Text("Tout recommencer")
                    }
                }
                else -> {
                    val q = d[index]
                    Text("Carte ${index + 1} / ${d.size} · connues : $known", color = Muted, style = MaterialTheme.typography.labelMedium)
                    Text("Contre ${q.opp.name} (${q.opp.number})", color = Orange, fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.padding(top = 6.dp))
                    Spacer(Modifier.height(8.dp))
                    CardImage(q.card?.imageUrl, Modifier.width(220.dp).aspectRatio(63f / 88f), corner = 12.dp, contentDescription = q.card?.name)
                    Text("${q.card?.name ?: q.number} (${q.number})", style = MaterialTheme.typography.titleMedium,
                        modifier = Modifier.padding(top = 8.dp))
                    Spacer(Modifier.height(12.dp))
                    if (!shown) {
                        Text("Que fait cette carte, et comment y répondre ?", color = Muted, textAlign = TextAlign.Center)
                        Spacer(Modifier.height(10.dp))
                        Button(onClick = { shown = true }, colors = ButtonDefaults.buttonColors(containerColor = Orange)) {
                            Text("Voir la réponse")
                        }
                    } else {
                        Text(
                            q.answer, Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(Panel).padding(14.dp),
                            style = MaterialTheme.typography.bodyMedium,
                        )
                        Spacer(Modifier.height(12.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            Button(onClick = { known++; index++; shown = false }, colors = ButtonDefaults.buttonColors(containerColor = WinGreen)) {
                                Text("Je savais ✓", color = Night)
                            }
                            Button(onClick = { review = review + q; index++; shown = false }, colors = ButtonDefaults.buttonColors(containerColor = LossRed)) {
                                Text("À revoir ✗", color = Night)
                            }
                        }
                    }
                }
            }
        }
    }
}

/** Checklist avant tournoi : je coche les adversaires probables, l'appli rassemble leurs plans express et mulligans. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ChecklistScreen(c: AppContainer, meUid: Int, onBack: () -> Unit) {
    var rows by remember { mutableStateOf<List<OpponentRow>?>(null) }
    var picked by remember { mutableStateOf<Set<Int>>(emptySet()) }
    var plans by remember { mutableStateOf<List<Pair<OpponentRow, MatchupPlan>>?>(null) }
    var building by remember { mutableStateOf(false) }

    LaunchedEffect(meUid) {
        val r = c.strategy.opponents(meUid, false)
        rows = r
        picked = r.filter { it.leader.number in MyMeta.ORDER && !it.mirror }.map { it.leader.uid }.toSet()
    }
    LaunchedEffect(building) {
        if (!building) return@LaunchedEffect
        val me = c.strategy.side(meUid) ?: return@LaunchedEffect
        plans = rows.orEmpty().filter { it.leader.uid in picked }.mapNotNull { r ->
            c.strategy.side(r.leader.uid)?.let { r to c.strategy.plan(me, it) }
        }
        building = false
    }

    Scaffold(
        containerColor = Night,
        topBar = {
            TopAppBar(
                title = { Text(if (plans == null) "Checklist tournoi" else "Ma checklist") },
                navigationIcon = {
                    IconButton(onClick = { if (plans != null) plans = null else onBack() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Retour") }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = Night),
            )
        },
    ) { pad ->
        val r = rows
        val p = plans
        when {
            r == null || building -> Box(Modifier.padding(pad).fillMaxSize(), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(color = Orange)
            }
            p == null -> LazyColumn(Modifier.padding(pad).fillMaxSize(), contentPadding = PaddingValues(16.dp, 4.dp, 16.dp, 32.dp)) {
                item {
                    Text("Coche les leaders que tu risques de croiser :", color = Muted)
                    Button(
                        onClick = { building = true }, enabled = picked.isNotEmpty(),
                        colors = ButtonDefaults.buttonColors(containerColor = Orange),
                        modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
                    ) { Text("Voir ma checklist (${picked.size})", color = Night) }
                }
                items(r, key = { it.leader.uid }) { o ->
                    Row(
                        Modifier.fillMaxWidth().clickable {
                            picked = if (o.leader.uid in picked) picked - o.leader.uid else picked + o.leader.uid
                        }.padding(vertical = 2.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Checkbox(
                            checked = o.leader.uid in picked, onCheckedChange = null,
                            colors = CheckboxDefaults.colors(checkedColor = Orange),
                        )
                        Text("${o.leader.name} (${o.leader.number})", Modifier.weight(1f))
                        VerdictPill(o.verdict, mirror = o.mirror)
                    }
                }
            }
            else -> LazyColumn(Modifier.padding(pad).fillMaxSize(), contentPadding = PaddingValues(16.dp, 4.dp, 16.dp, 32.dp)) {
                items(p, key = { it.first.leader.uid }) { (o, plan) ->
                    Column(
                        Modifier.fillMaxWidth().padding(vertical = 6.dp).clip(RoundedCornerShape(14.dp)).background(Panel)
                            .border(1.dp, verdictColor(plan.verdict).copy(alpha = 0.5f), RoundedCornerShape(14.dp)).padding(12.dp),
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text("${o.leader.name} (${o.leader.number})", Modifier.weight(1f), fontWeight = FontWeight.Bold)
                            VerdictPill(plan.verdict, mirror = plan.mirror)
                        }
                        Lines(plan.express)
                        if (plan.mulligan.isNotEmpty()) {
                            Text("Mulligan", color = Gold, style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(top = 6.dp))
                            Lines(plan.mulligan)
                        }
                    }
                }
            }
        }
    }
}

/** Lignes d'un plan : « § » = sous-titre, « ↳ » = sous-point, sinon une puce. */
@Composable
private fun Lines(lines: List<String>) {
    lines.forEach { l ->
        when {
            l.startsWith("§ ") -> Text(l.removePrefix("§ "), color = Orange, style = MaterialTheme.typography.labelLarge,
                modifier = Modifier.padding(top = 6.dp))
            l.startsWith("↳ ") -> Text("   – " + l.removePrefix("↳ "), style = MaterialTheme.typography.bodySmall)
            else -> Text("• $l", style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 2.dp))
        }
    }
}

/** Retire le nom de la carte répété en début de réponse (« Cell's Kamehameha : retire… » -> « Retire… »). */
private fun cleanAnswer(text: String, name: String?): String {
    var t = text.trim()
    val names = listOfNotNull(name, name?.substringBefore(':')?.trim()).filter { it.isNotBlank() }
    for (n in names) if (t.startsWith(n, ignoreCase = true)) {
        val rest = t.substring(n.length).trimStart()
        if (rest.startsWith(":")) { t = rest.removePrefix(":").trim(); break }
    }
    return t.replaceFirstChar { it.uppercase() }
}
