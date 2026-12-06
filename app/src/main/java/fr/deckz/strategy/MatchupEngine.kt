package fr.deckz.strategy

import fr.deckz.data.db.Card
import fr.deckz.data.db.Guide
import fr.deckz.data.db.LeaderStats
import kotlin.math.roundToInt

/** Un camp du matchup : leader, profil rédigé (s'il existe), stats méta et cartes jouées (pondérées). */
data class Side(
    val leader: Card,
    val profile: LeaderProfile?,
    val stats: LeaderStats?,
    val cards: List<WeightedCard>,
    val variantName: String? = null,
)

enum class Verdict(val label: String) { FAVORABLE("Favorable"), EQUILIBRE("Équilibré"), DIFFICILE("Difficile") }

data class WatchCard(val card: Card, val reason: String)
data class CommunityNote(val title: String, val url: String, val text: String, val stance: String?)

data class MatchupPlan(
    val verdict: Verdict,
    val sourced: Boolean,
    val reasons: List<String>,
    val role: String,
    val express: List<String>,
    val early: List<String>,
    val mid: List<String>,
    val end: List<String>,
    val pitfalls: List<String>,
    val watch: List<WatchCard>,
    val mulligan: List<String>,
    val myArch: Archetype,
    val oppArch: Archetype,
    val mySpike: Int,
    val oppSpike: Int,
    val lifeMargin: Int,
    val curatedNote: String?,
    val community: List<CommunityNote>,
    val mirror: Boolean,
)

/** Analyse d'un deck à partir des textes de ses cartes clés. */
class DeckAnalysis(val side: Side) {
    val traits: Map<Card, Set<Trait>> = side.cards.filter { it.weight >= 0.5 }.associate { it.card to CardTraits.of(it.card) }
    private val weightByUid = side.cards.associate { it.card.uid to it.weight }

    fun weight(t: Trait) = traits.filterValues { t in it }.keys.sumOf { weightByUid[it.uid] ?: 0.0 }
    fun cardsWith(vararg t: Trait) = traits.filterValues { s -> t.any { it in s } }.keys
        .sortedByDescending { weightByUid[it.uid] ?: 0.0 }

    val avgCost: Double = side.cards.filter { !it.card.isLeader }.let { cs ->
        val w = cs.sumOf { it.weight }
        if (w == 0.0) 3.0 else cs.sumOf { (it.card.cost ?: 0) * it.weight } / w
    }
    val finishers = cardsWith(Trait.DOUBLE_STRIKE, Trait.TRIPLE_STRIKE, Trait.CRITICAL)
    val removal = cardsWith(Trait.REMOVAL, Trait.BOUNCE)
    val defenses = cardsWith(Trait.DEFENSE)
    val blockers = cardsWith(Trait.BLOCKER)
    val protectors = cardsWith(Trait.PROTECTION, Trait.BARRIER)
    val lockers = cardsWith(Trait.FREEZE, Trait.ATTACK_LOCK)
    val resters = cardsWith(Trait.REST)
    val awakenLife = CardTraits.awakenLife(side.leader)
    val awakenKi = CardTraits.awakenKi(side.leader)

    val archetype: Archetype = side.profile?.let { Archetype.of(it.archetype) } ?: when {
        weight(Trait.REMOVAL) + weight(Trait.BOUNCE) >= 8 && avgCost >= 2.8 -> Archetype.CONTROL
        weight(Trait.KI) >= 10 && finishers.isNotEmpty() -> Archetype.COMBO
        avgCost < 2.4 -> Archetype.AGGRO
        weight(Trait.REST) + weight(Trait.BOUNCE) >= 8 -> Archetype.TEMPO
        else -> Archetype.MIDRANGE
    }
    val speed: Int = side.profile?.vitesse ?: when (archetype) {
        Archetype.AGGRO -> 4; Archetype.CONTROL -> 2; else -> 3
    }
    val spike: Int = side.profile?.pic ?: when (archetype) {
        Archetype.AGGRO, Archetype.TEMPO -> 4; else -> 5
    }
}

object MatchupEngine {

    fun verdictOnly(me: Side, opp: Side, book: ProfileBook, guides: List<Guide>): Verdict =
        score(DeckAnalysis(me), DeckAnalysis(opp), book, guides).first

    fun build(me: Side, opp: Side, book: ProfileBook, guides: List<Guide>): MatchupPlan {
        val a = DeckAnalysis(me)
        val b = DeckAnalysis(opp)
        val mirror = me.leader.number == opp.leader.number
        val (verdict, sourced, reasons) = score(a, b, book, guides)
        val margin = when {
            b.cardsWith(Trait.TRIPLE_STRIKE).isNotEmpty() -> 3
            b.finishers.isNotEmpty() -> 2
            else -> 1
        }
        val role = role(a, b, mirror)
        val script = book.script(me.leader.number, opp.leader.number)
        val curated = book.curated(me.leader.number, opp.leader.number)?.note?.ifBlank { null }
            ?: book.curatedReverse(me.leader.number, opp.leader.number)?.note?.ifBlank { null }?.let { "(Point de vue adverse) $it" }

        return MatchupPlan(
            verdict = verdict,
            sourced = sourced,
            reasons = reasons,
            role = role,
            express = express(a, b, role, margin, script),
            early = early(a, b, script),
            mid = mid(a, b, script),
            end = end(a, b, margin, script),
            pitfalls = pitfalls(a, b),
            watch = watch(b),
            mulligan = mulligan(a, b, script),
            myArch = a.archetype,
            oppArch = b.archetype,
            mySpike = a.spike,
            oppSpike = b.spike,
            lifeMargin = margin,
            curatedNote = curated,
            community = community(me.leader.number, opp.leader, guides),
            mirror = mirror,
        )
    }

    // ---------- verdict ----------

    private fun score(a: DeckAnalysis, b: DeckAnalysis, book: ProfileBook, guides: List<Guide>): Triple<Verdict, Boolean, List<String>> {
        val me = a.side.leader.number
        val opp = b.side.leader.number
        val reasons = mutableListOf<String>()
        var s = 0.0
        var sourced = false

        book.curated(me, opp)?.avantage?.let { s += it * 1.5; sourced = true; reasons += "Verdict tiré de l'analyse DeckZ de cet affrontement (méta ${book.meta})." }
            ?: book.curatedReverse(me, opp)?.avantage?.let { s -= it * 1.5; sourced = true; reasons += "Verdict tiré de l'analyse DeckZ écrite du point de vue de ton adversaire." }

        // Une analyse DeckZ écrite pour cet affrontement fait foi : les avis communautaires
        // restent affichés mais ne changent plus le verdict.
        val written = sourced
        for (g in guides) {
            val good = g.good.split(',').filter { it.isNotBlank() }
            val bad = g.bad.split(',').filter { it.isNotBlank() }
            if (g.leaderNumber == me && opp in good) { if (!written) s += 1; sourced = true; reasons += "La communauté le classe en bon matchup pour toi." }
            if (g.leaderNumber == me && opp in bad) { if (!written) s -= 1; sourced = true; reasons += "La communauté le classe en mauvais matchup pour toi." }
            if (g.leaderNumber == opp && me in good && me != opp) { if (!written) s -= 1; sourced = true; reasons += "Les joueurs de ce leader te considèrent comme une cible facile." }
            if (g.leaderNumber == opp && me in bad && me != opp) { if (!written) s += 1; sourced = true; reasons += "Les joueurs de ce leader te considèrent comme un matchup difficile pour eux." }
        }

        // Petites tendances déduites des cartes (poids faible, pour départager).
        if (a.removal.size >= 3 && b.weight(Trait.EVOLVE) >= 6) { s += 0.4; reasons += "Tu as du retrait contre un deck qui mise sur ses cartes Evolve." }
        if (b.removal.size >= 3 && a.weight(Trait.EVOLVE) >= 6) { s -= 0.4; reasons += "Il a beaucoup de retrait contre tes cartes Evolve." }
        if (a.speed - b.speed >= 2 && b.archetype in setOf(Archetype.COMBO, Archetype.CONTROL)) { s += 0.4; reasons += "Tu es bien plus rapide qu'un deck qui a besoin de temps." }
        if (b.speed - a.speed >= 2 && a.archetype in setOf(Archetype.COMBO, Archetype.CONTROL)) { s -= 0.4; reasons += "Il est bien plus rapide alors que tu as besoin de temps." }
        if (b.finishers.isNotEmpty() && a.removal.isEmpty()) { s -= 0.3; reasons += "Tu as peu de moyens de retirer ses finishers." }
        val ta = tierValue(a.side.stats?.tier)
        val tb = tierValue(b.side.stats?.tier)
        if (ta - tb >= 2) { s += 0.4; reasons += "Ton deck est nettement mieux classé dans la méta." }
        if (tb - ta >= 2) { s -= 0.4; reasons += "Son deck est nettement mieux classé dans la méta." }

        if (a.side.leader.number == b.side.leader.number) {
            s = 0.0
            reasons.clear()
            reasons += "Miroir : même deck des deux côtés, le premier joueur et la gestion des ressources font la différence."
        }
        val verdict = when {
            s >= 0.9 -> Verdict.FAVORABLE
            s <= -0.9 -> Verdict.DIFFICILE
            else -> Verdict.EQUILIBRE
        }
        if (reasons.isEmpty()) reasons +=
            if (book.script(me, opp) != null) "Verdict estimé à partir des cartes jouées. Le plan ci-dessous, lui, est écrit pour cet affrontement."
            else "Pas de données directes sur ce matchup : estimation à partir des cartes jouées."
        return Triple(verdict, sourced, reasons.distinct())
    }

    private fun tierValue(t: String?) = when (t) { "S" -> 4; "A" -> 3; "B" -> 2; "C" -> 1; else -> 0 }

    // ---------- textes ----------

    private fun Card.short() = "$name ($number)"
    private fun List<Card>.names(n: Int = 2) = take(n).joinToString(", ") { it.short() }

    private fun role(a: DeckAnalysis, b: DeckAnalysis, mirror: Boolean): String = when {
        mirror -> "Miroir : celui qui joue en premier part avec l'avantage. Si tu joues en second, défends tôt et vise un tour fort plus tardif."
        a.speed > b.speed || a.spike < b.spike ->
            "Tu es l'agresseur : ton deck (${a.archetype.label}) est plus rapide que le sien (${b.archetype.label}). Mets la pression avant son tour fort (tour ${b.spike})."
        a.speed < b.speed || a.spike > b.spike ->
            "Tu es le défenseur : son deck (${b.archetype.label}) va plus vite que le tien (${a.archetype.label}). Survis jusqu'à ton tour fort (tour ${a.spike}) en gardant tes vies et tes combos."
        else -> "Rythmes similaires (${a.archetype.label} contre ${b.archetype.label}) : celui qui gère le mieux ses ressources (cartes en main, vies) gagne. Le premier joueur a l'initiative."
    }

    /**
     * Mise en forme des blocs : « § » = sous-titre, « ↳ » = sous-point, sinon une puce normale.
     * Chaque phase sépare ce que fait l'adversaire de ce que tu dois faire.
     */
    private fun phase(opp: List<String>, mine: List<String>): List<String> = buildList {
        if (opp.isNotEmpty()) { add("§ Ce que fait l'adversaire"); addAll(opp) }
        if (mine.isNotEmpty()) { add("§ Ce que tu fais"); addAll(mine) }
    }

    private fun express(a: DeckAnalysis, b: DeckAnalysis, role: String, margin: Int, script: MatchupScript?): List<String> {
        val mine = mutableListOf<String>()
        val opp = mutableListOf<String>()
        b.side.profile?.resume?.let { opp += it }
        if (script != null && script.express.isNotEmpty()) {
            // Plan rédigé : il décrit déjà l'affrontement, pas de phrase automatique qui pourrait le contredire.
            mine += script.express
        } else {
            mine += role.substringBefore(". ").trimEnd('.') + "."
            val myWin = a.side.profile?.plan?.end?.firstOrNull() ?: a.finishers.firstOrNull()?.let { "Gagne avec ${it.short()}." }
            myWin?.let { mine += "Pour gagner : $it" }
            mine += if (margin > 1) "Garde au moins $margin vies de marge à partir du tour ${b.spike} : il peut en retirer plusieurs d'un coup."
            else "Garde de l'énergie et des combos pour son tour fort (tour ${b.spike})."
            val danger = b.side.profile?.menaces?.firstOrNull()?.let { t -> "${cardLabel(b, t.carte)} : ${t.pourquoi}" }
                ?: b.finishers.firstOrNull()?.let { "${it.short()} (${finisherWord(b, it)})" }
                ?: b.removal.firstOrNull()?.let { "${it.short()} (retire tes cartes)" }
            danger?.let { opp += "Sa carte la plus dangereuse : $it" }
        }
        return buildList {
            add("§ Ton plan"); addAll(mine)
            if (opp.isNotEmpty()) { add("§ Son deck"); addAll(opp) }
        }
    }

    private fun early(a: DeckAnalysis, b: DeckAnalysis, script: MatchupScript?): List<String> {
        val opp = mutableListOf<String>()
        val mine = mutableListOf<String>()
        opp += oppPhase(b, 0..2)
        b.side.profile?.eveil?.let { opp += "Son éveil : $it" } ?: b.awakenLife?.let { l ->
            opp += if (l >= 5) "Il s'éveille dès $l vies : chaque dégât que tu lui infliges tôt le rapproche de sa face éveillée."
            else if (l <= 3) "Il ne s'éveille qu'à $l vies : tu peux frapper son leader librement au début."
            else "Il s'éveille à $l vies : le faire descendre de 8 à 5 est sans risque, réfléchis avant de passer à $l."
        }
        if (b.side.profile?.eveil == null) b.awakenKi?.let { k ->
            val kiCards = b.cardsWith(Trait.KI).filter { !it.isLeader }
            opp += "Son éveil demande $k Ki : ses cartes qui portent du Ki sont prioritaires" + (if (kiCards.isNotEmpty()) " (${kiCards.names()})." else ".")
        }
        if (script != null && script.early.isNotEmpty()) return phase(opp, script.early)
        mine += a.side.profile?.plan?.early?.take(2) ?: genericEarly(a)
        when {
            b.speed - a.speed >= 1 -> mine += "Il est plus rapide que toi : ne prends pas de dégâts inutiles et garde des cartes à 10000 de combo pour défendre."
            a.speed - b.speed >= 1 -> mine += "Tu es plus rapide : attaque dès le tour 2 pour qu'il défende avec sa main au lieu de préparer son jeu."
        }
        a.awakenLife?.let { l ->
            if (a.awakenKi == null) mine += "Tu t'éveilles à $l vies : laisse passer quelques petites attaques pour y arriver, mais garde assez de vies pour son tour ${b.spike}."
        }
        return phase(opp, mine)
    }

    private fun mid(a: DeckAnalysis, b: DeckAnalysis, script: MatchupScript?): List<String> {
        val opp = mutableListOf<String>()
        opp += oppPhase(b, 3..4)
        if (script != null && script.mid.isNotEmpty()) return phase(opp, script.mid)
        opp += "Son tour fort est le tour ${b.spike}."
        if (b.protectors.isNotEmpty())
            opp += "${b.protectors.names()} ne peu${if (b.protectors.size > 1) "vent" else "t"} pas être KO ou ciblé${if (b.protectors.size > 1) "s" else ""} par tes effets."
        val mine = mutableListOf<String>()
        mine += a.side.profile?.plan?.mid?.take(2) ?: genericMid(a)
        mine += "Le tour avant son tour fort, garde de l'énergie et des combos pour défendre."
        val threats = threatCards(b).take(2)
        if (threats.isNotEmpty()) {
            mine += if (a.removal.isNotEmpty())
                "Garde tes réponses (${a.removal.names()}) pour ${threats.joinToString(" et ") { it.card.short() }}."
            else
                "Tu as peu de retrait : contre ${threats.first().card.short()}, attaque-le, mets-le en repos ou défends avec tes combos."
        }
        if (b.protectors.isNotEmpty()) mine += "Ses cartes protégées se battent en combat, ou s'ignorent."
        if (a.resters.isNotEmpty() && b.weight(Trait.EVOLVE) >= 4)
            mine += "Mets ses cartes en repos avec ${a.resters.names(1)} : ses Evolve et fusions demandent souvent des cartes en mode actif."
        return phase(opp, mine)
    }

    private fun end(a: DeckAnalysis, b: DeckAnalysis, margin: Int, script: MatchupScript?): List<String> {
        val opp = mutableListOf<String>()
        opp += oppPhase(b, 5..20)
        if (script != null && script.end.isNotEmpty()) return phase(opp, script.end)
        if (b.finishers.isNotEmpty())
            opp += "${b.finishers.names()} peu${if (b.finishers.size > 1) "vent" else "t"} retirer plusieurs vies d'un coup."
        val mine = mutableListOf<String>()
        mine += a.side.profile?.plan?.end?.take(2) ?: genericEnd(a)
        if (b.finishers.isNotEmpty()) mine += "Garde au moins $margin vies de marge."
        if (b.defenses.isNotEmpty()) {
            val boost = b.defenses.mapNotNull { CardTraits.powerBoost(it) }.maxOrNull()
            mine += "Avant ton attaque finale, compte ses défenses (${b.defenses.names()})" +
                (boost?.let { " : jusqu'à +$it en combat. Attaque d'abord avec une carte secondaire pour les faire sortir." } ?: ".")
        }
        if (a.finishers.isNotEmpty() && a.side.profile == null)
            mine += "Termine avec ${a.finishers.names()} quand il n'a plus beaucoup de cartes en main."
        return phase(opp, mine)
    }

    private fun pitfalls(a: DeckAnalysis, b: DeckAnalysis): List<String> {
        val out = mutableListOf<String>()
        b.side.profile?.conseilsContre?.let { out += it }
        b.lockers.firstOrNull()?.let { out += "${it.short()} peut geler tes cartes ou les empêcher d'attaquer : n'engage pas tout ton terrain sur un seul tour." }
        b.blockers.firstOrNull()?.let { out += "${it.short()} a Blocker : il peut détourner une attaque vers lui. Attaque-le d'abord ou prévois une attaque de plus." }
        if (b.weight(Trait.LIFE_TO_HAND) >= 6)
            out += "Il prend souvent ses propres vies en main : il paraît bas en vie, mais il a plus de cartes pour défendre."
        if (b.removal.size >= 3 && a.avgCost >= 3.2)
            out += "Il a beaucoup de retrait (${b.removal.names()}) : évite de tout miser sur une seule grosse carte."
        if (a.side.leader.number == b.side.leader.number)
            out += "En miroir, retiens quelles cartes clés l'adversaire a déjà jouées : vous avez les mêmes réponses."
        return out.distinct()
    }

    /**
     * Ce que l'adversaire pose à ce stade de la partie : ses cartes les plus jouées dont le coût correspond aux tours
     * (l'énergie disponible augmente d'environ 1 par tour), en priorité celles qui ont un rôle marquant.
     */
    private fun oppPhase(b: DeckAnalysis, costs: IntRange): List<String> {
        val picks = b.side.cards
            .filter { !it.card.isLeader && it.inclusion >= 0.5 && (it.card.cost ?: -1) in costs }
            .map { w -> w to (written(b, w.card) ?: roleOf(w.card) ?: w.card.power?.let { "carte à $it de puissance" }) }
            .sortedWith(compareByDescending<Pair<WeightedCard, String?>> { when { written(b, it.first.card) != null -> 2; roleOf(it.first.card) != null -> 1; else -> 0 } }.thenByDescending { it.first.weight })
            .take(3)
        if (picks.isEmpty()) return emptyList()
        return listOf("Ses cartes les plus jouées à ce moment-là :") + picks.map { (w, r) ->
            "↳ ${w.card.name} (${w.card.number}, coût ${w.card.cost})" + (r?.let { " : $it" } ?: "")
        }
    }

    /** Explication écrite à la main dans le profil adverse (menaces), plus précise que la détection automatique. */
    private fun written(b: DeckAnalysis, c: Card): String? =
        (b.side.profile?.menaces?.firstOrNull { it.carte == c.number }?.pourquoi ?: b.side.profile?.cartes?.get(c.number))
            ?.trimEnd('.')
            ?.let { t ->
                // Ne répète pas le nom : « Caulifla, Critical : … » -> « Critical : … »
                val base = c.name.substringBefore("(").substringBefore(":").trim()
                if (base.isNotEmpty() && t.startsWith(base, ignoreCase = true))
                    t.substring(base.length).trimStart(' ', ',', ':').ifBlank { t }
                else t
            }

    private fun roleOf(c: Card): String? {
        val t = CardTraits.of(c)
        return when {
            Trait.TRIPLE_STRIKE in t || Trait.DOUBLE_STRIKE in t || Trait.CRITICAL in t -> "Double Strike ou Critical : peut te retirer plusieurs vies d'un coup"
            Trait.REMOVAL in t -> "retire une de tes cartes du terrain"
            Trait.BOUNCE in t -> "renvoie une de tes cartes dans ta main"
            Trait.FREEZE in t || Trait.ATTACK_LOCK in t -> "empêche tes cartes d'attaquer"
            Trait.PROTECTION in t || Trait.BARRIER in t -> "se protège de tes effets : difficile à retirer"
            Trait.REST in t -> "met tes cartes en repos (elles ne peuvent plus attaquer ce tour)"
            Trait.POWER_DOWN in t -> "baisse la puissance de tes cartes"
            Trait.BLOCKER in t -> "peut bloquer tes attaques (Blocker)"
            Trait.BURN in t -> "t'inflige des dégâts sans attaquer"
            Trait.DEFENSE in t -> CardTraits.powerBoost(c)?.let { "le défend avec +$it de puissance" } ?: "carte de défense"
            Trait.EVOLVE in t -> "évolue sur une de ses cartes (Evolve)"
            Trait.LIFE_TO_HAND in t -> "prend une de ses vies en main"
            Trait.DRAW in t -> "lui fait piocher ou chercher une carte"
            else -> null
        }
    }

    private fun threatCards(b: DeckAnalysis): List<WatchCard> {
        val out = LinkedHashMap<Int, WatchCard>()
        b.side.profile?.menaces?.forEach { t ->
            b.side.cards.firstOrNull { it.card.number == t.carte }?.card?.let { out[it.uid] = WatchCard(it, t.pourquoi) }
        }
        for (c in b.finishers) if (out.size < 6) out.putIfAbsent(c.uid, WatchCard(c, "${finisherWord(b, c).replaceFirstChar { it.uppercase() }} : plusieurs vies d'un coup."))
        for (c in b.removal) if (out.size < 6) out.putIfAbsent(c.uid, WatchCard(c, "Retire une de tes cartes du terrain."))
        for (c in b.protectors) if (out.size < 6) out.putIfAbsent(c.uid, WatchCard(c, "Résiste à tes effets (impossible à KO ou à cibler)."))
        for (c in b.defenses) if (out.size < 6) out.putIfAbsent(c.uid, WatchCard(c, "Défense : " + (CardTraits.powerBoost(c)?.let { "+$it en combat." } ?: "bonus en combat.")))
        return out.values.toList()
    }

    private fun watch(b: DeckAnalysis) = threatCards(b)

    private fun mulligan(a: DeckAnalysis, b: DeckAnalysis, script: MatchupScript?): List<String> {
        val out = mutableListOf<String>()
        script?.mulligan?.let { return listOf(it) }
        out += a.side.profile?.mulligan ?: "Garde au moins une carte de recherche ou de pioche coût 1 et une carte à jouer au tour 2. Tu n'as droit qu'à un seul mulligan."
        when {
            b.speed - a.speed >= 1 -> out += "Contre ce deck rapide, garde aussi des cartes à 10000 de combo pour tes premières défenses."
            a.speed - b.speed >= 1 -> out += "Contre ce deck plus lent, privilégie tes cartes de pression des tours 2-3."
        }
        return out
    }

    private fun community(me: String, opp: Card, guides: List<Guide>): List<CommunityNote> =
        guides.filter { it.leaderNumber == me || it.leaderNumber == opp.number }.map { g ->
            val stance = when {
                g.leaderNumber == me && opp.number in g.good.split(',') -> "good"
                g.leaderNumber == me && opp.number in g.bad.split(',') -> "bad"
                g.leaderNumber == opp.number && me in g.good.split(',') -> "bad"
                g.leaderNumber == opp.number && me in g.bad.split(',') -> "good"
                else -> null
            }
            val text = relevantLines(g.matchups, opp.name).ifBlank { g.matchups.take(600) }
            CommunityNote(g.title.ifBlank { "Deck profile" }, g.url, text, stance)
        }.filter { it.text.isNotBlank() || it.stance != null }

    /** Lignes du texte de matchups qui parlent de l'adversaire (et les puces qui suivent). */
    private fun relevantLines(text: String, oppName: String): String {
        val key = oppName.substringBefore(':').substringBefore('/').trim().lowercase()
        if (key.length < 3) return ""
        val lines = text.lines()
        val out = mutableListOf<String>()
        var take = false
        for (l in lines) {
            val isHeader = !l.startsWith("•")
            if (isHeader) take = key in l.lowercase()
            if (take || key in l.lowercase()) out += l
        }
        return out.joinToString("\n").take(900)
    }

    private fun finisherWord(b: DeckAnalysis, c: Card): String {
        val t = b.traits[c].orEmpty()
        return when {
            Trait.TRIPLE_STRIKE in t -> "Triple Strike"
            Trait.DOUBLE_STRIKE in t -> "Double Strike"
            Trait.CRITICAL in t -> "Critical"
            else -> "finisher"
        }
    }

    private fun cardLabel(b: DeckAnalysis, number: String) =
        b.side.cards.firstOrNull { it.card.number == number }?.card?.short() ?: number

    private fun genericEarly(a: DeckAnalysis): List<String> {
        val searchers = a.side.cards.filter { (it.card.cost ?: 9) <= 1 && Trait.DRAW in CardTraits.of(it.card) }.map { it.card }
        return listOfNotNull(
            searchers.takeIf { it.isNotEmpty() }?.let { "Tours 1-2 : joue tes cartes de pioche/recherche (${it.names()}) pour construire ta main." }
                ?: "Tours 1-2 : joue tes cartes coût 1-2 les plus jouées pour développer ton terrain.",
            "Garde tes cartes à 10000 de combo pour défendre : elles valent plus en défense qu'en jeu au début.",
        )
    }

    private fun genericMid(a: DeckAnalysis): List<String> {
        val core = a.side.cards.filter { (it.card.cost ?: 0) in 3..5 && !it.card.isLeader && it.card.type != "EXTRA" }
            .sortedByDescending { it.weight }.map { it.card }
        return listOfNotNull(
            core.takeIf { it.isNotEmpty() }?.let { "Tours 3-4 : pose tes cartes clés (${it.names()})." },
            a.removal.takeIf { it.isNotEmpty() }?.let { "Utilise ${it.names()} pour retirer ses cartes les plus menaçantes." },
        )
    }

    private fun genericEnd(a: DeckAnalysis): List<String> = listOf(
        a.finishers.takeIf { it.isNotEmpty() }?.let { "Fin de partie : ${it.names()} pour retirer plusieurs vies d'un coup." }
            ?: "Fin de partie : attaque avec tes plus grosses cartes et force-le à vider sa main.",
    )

    /** Pourcentage arrondi pour l'affichage. */
    fun pct(x: Double) = (x * 100).roundToInt()
}
