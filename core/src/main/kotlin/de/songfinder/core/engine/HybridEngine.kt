package de.songfinder.core.engine

import de.songfinder.core.*
import java.time.Instant
import java.time.ZoneOffset
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.*
import kotlin.random.Random

/** Hybrid of content statistics, nearest neighbours, taste clusters and a small Bayesian ranker. No network, no AI. */
class HybridEngine : TasteEngine {
    /** Normalising names is the slowest part of a refit on a phone, and the history hardly changes between two of them. */
    private val keys = ConcurrentHashMap<Pair<String, String>, String>()

    override fun fit(feedback: List<Feedback>, seeds: SeedPreferences, nowMs: Long): TasteModel =
        HybridModel(feedback, seeds, nowMs) { t -> keys.getOrPut(t.artist to t.title) { t.key } }
}

private class ArtistTaste { var sum = 0.0; var mass = 0.0; var seen = 0; var likes = 0; var rejects = 0; var artist: Artist? = null; var tags = emptyMap<String, Double>() }

private class HybridModel(feedback: List<Feedback>, seeds: SeedPreferences, private val nowMs: Long, keyOf: (Track) -> String) : TasteModel {
    private val songs: List<Item> = mergeFeedback(feedback, keyOf, nowMs)
    private val rated = songs.mapTo(HashSet()) { it.key }
    private val ratedIsrc = songs.mapNotNullTo(HashSet()) { it.track!!.isrc.ifBlank { null } }
    private val items = songs + seeds.genres.map { it.lowercase().trim() }.distinct().map {
        // Chosen by hand but without a song behind it; loses influence as real reactions arrive.
        Item(null, "|", mapOf(it to 1.0), null, 0.8, 0.8, 0.0, null, nowMs, null, null)
    }
    private val vocabulary = Vocabulary(items.map { it.tags })
    /** Songs per tag, so that ranking only looks at songs that share one. */
    private val index: List<TagVector>
    private val bare: BooleanArray
    private val odds = Odds(items.sumOf { max(0.0, it.mass) }, items.sumOf { max(0.0, -it.mass) })
    private val audio = AudioTaste(items.map { it.audio }, DoubleArray(items.size) { items[it].mass }, odds)
    private val properties: Properties
    private val clusters: List<Cluster>
    private val kernel: KernelTaste
    private val artists = LinkedHashMap<String, ArtistTaste>()
    private val ranker: LogisticRanker
    private val judged: List<Feedback>
    private val strategies: Map<String, Double>
    /** 0..1, how much we know at all. */
    private val experience: Double

    init {
        for (i in items) { i.vector = vocabulary.vector(i.tags); i.sound = audio.prepare(i.audio) }
        val lists = List(vocabulary.size) { ArrayList<Pair<Int, Double>>() }
        items.forEachIndexed { n, i -> i.vector.run { for (t in ids.indices) lists[ids[t]] += n to w[t] } }
        index = lists.map { l -> TagVector(IntArray(l.size) { l[it].first }, DoubleArray(l.size) { l[it].second }, 1.0) }
        bare = BooleanArray(items.size) { items[it].vector.isEmpty }
        properties = Properties(items, vocabulary, odds)
        clusters = cluster(items.filter { it.mass > 0.02 }, vocabulary, audio)
        kernel = KernelTaste(items.filter { abs(it.mass) > 0.01 }, audio)
        for (i in songs) artists.getOrPut(i.artistKey) { ArtistTaste() }.apply {
            sum += i.mass; mass += abs(i.mass); seen++
            if (i.tags.isNotEmpty()) tags = i.tags
            if (i.liked) likes++ else if (i.rejected) rejects++
            if (artist?.id.isNullOrBlank()) artist = i.track!!.let { Artist(it.artistId, it.artist) }
        }
        for (a in seeds.artists) artists.getOrPut(artistKey(a.name)) { ArtistTaste() }.apply { sum += 1; mass += 1; seen++; artist = a }

        // One example per recommended song, the latest verdict wins over an earlier skip.
        judged = feedback.filter { it.inApp && (it.signals.isNotEmpty() || it.predicted != null || it.strategy.isNotBlank()) && it.reaction != Reaction.KNOWN }
            .sortedBy { it.atMs }.groupBy { keyOf(it.track) }.values.map { g -> g.lastOrNull { it.verdict } ?: g.last() }.sortedBy { it.atMs }
        ranker = LogisticRanker(judged.filter { it.signals.isNotEmpty() }.map {
            val weight = when (it.reaction) { Reaction.SKIP -> 0.25; Reaction.PLAY -> 0.2; Reaction.REPLAY -> 0.5; else -> 1.0 }
            Example(LogisticRanker.inputs(it.signals), if (it.good) 1.0 else 0.0, weight * longDecay(nowMs - it.atMs))
        })
        val overall = (judged.count { it.good } + 2.0) / (judged.size + 4)
        strategies = judged.groupBy { strategyKey(it.strategy) }.mapValues { (_, f) -> (f.count { it.good } + 8 * overall) / (f.size + 8) - overall }
        val evidence = items.sumOf { abs(it.mass) }
        experience = evidence / (evidence + 6)
    }

    private val Feedback.good get() = reaction != Reaction.DISLIKE && reaction != Reaction.SKIP
    private fun strategyKey(s: String) = s.lowercase(Locale.ROOT).filter { it.isLetter() }
    private fun artistKey(name: String) = songKey(name, "").substringBefore('|')
    private fun affinity(key: String) = artists[key]?.let { it.sum / (it.mass + 1.0) } ?: 0.0

    // ---- ranking ----

    private inner class Scored(val c: Candidate, val key: String, val tags: Map<String, Double>, val vector: TagVector, hour: Int) {
        val artistKey = key.substringBefore('|')
        val newArtist = artistKey !in artists
        val mainTag = vector.main
        var cluster = -1
        /** Songs that resemble it and were liked, best first. */
        var nearest = emptyList<Item>()
        /** 1 = nothing similar was ever judged. */
        var uncertainty = 1.0
        val signals = score(hour)
        val x = LogisticRanker.inputs(signals)
        val probability = ranker.probability(x)
        var utility = 0.0

        private fun score(hour: Int): Map<String, Double> {
            val raw = audioVector(c.features.audio); val sound = audio.prepare(raw)
            val tagSims = DoubleArray(items.size)
            for (t in vector.ids.indices) index.getOrNull(vector.ids[t])?.let { for (p in it.ids.indices) tagSims[it.ids[p]] += vector.w[t] * it.w[p] }
            // Top neighbours by similarity, kept sorted in small arrays because this runs for every song of the history.
            val topK = DoubleArray(NEIGHBOURS); val topI = IntArray(NEIGHBOURS) { -1 }
            var nowSum = 0.0; var nowMass = 0.0; var ownSum = 0.0; var ownMass = 0.0
            for (n in items.indices) {
                val tagSim = tagSims[n]
                if (tagSim < 0.15 && !vector.isEmpty && !bare[n]) continue
                val i = items[n]; val s = i.sound
                val soundSim = if (sound != null && s != null) audio.similarity(sound, s) else -1.0
                val sim = when {
                    vector.isEmpty || i.vector.isEmpty -> if (soundSim >= 0) 0.5 * soundSim else if (artistKey == i.artistKey) 0.6 else 0.0
                    soundSim >= 0 -> tagSim * (0.3 + 0.7 * soundSim)
                    else -> 0.65 * tagSim
                }
                if (sim < 0.05) continue
                val k = sim * sim
                nowSum += k * i.fresh; nowMass += k * abs(i.fresh)
                if (i.strategy != null) { ownSum += k * i.mass; ownMass += k * abs(i.mass) }
                if (k > topK[NEIGHBOURS - 1]) {
                    var p = NEIGHBOURS - 1
                    while (p > 0 && topK[p - 1] < k) { topK[p] = topK[p - 1]; topI[p] = topI[p - 1]; p-- }
                    topK[p] = k; topI[p] = n
                }
            }
            var sum = 0.0; var mass = 0.0
            for (p in 0 until NEIGHBOURS) if (topI[p] >= 0) { val m = items[topI[p]].mass; sum += topK[p] * m; mass += topK[p] * abs(m) }
            nearest = topI.filter { it >= 0 && items[it].liked }.map { items[it] }
            val learned = kernel.predict(vector, artistKey, raw)
            uncertainty = learned.uncertainty
            fun rate(s: Double, m: Double, prior: Double) = 0.5 + 0.5 * (s / (m + prior)).coerceIn(-1.0, 1.0)

            var fit = 0.0
            clusters.forEachIndexed { n, it -> val f = it.fit(vector, sound, audio); if (f > fit) { fit = f; cluster = n } }
            val seedTaste = affinity(artistKey(c.seed))
            val artist = affinity(artistKey)
            val popularity = c.track.popularity ?: 0.5
            return linkedMapOf(
                SignalNames.PROFILE to if (vector.isEmpty || clusters.isEmpty()) 0.5 else 0.5 + experience * (0.8 * fit - 0.3),
                SignalNames.FAVORITES to 0.2 * rate(sum, mass, 1.0) + 0.8 * sigmoid(6 * learned.style),
                SignalNames.ARTIST to 0.5 + 0.5 * artist,
                SignalNames.GENRE to sigmoid(0.9 * (properties.logOdds(tags, vector, raw) ?: 0.0)),
                SignalNames.AUDIO to if (raw == null) 0.5 else sigmoid(7 * learned.sound),
                SignalNames.CURRENT to rate(nowSum, nowMass, 1.5),
                SignalNames.COLLABORATIVE to 0.5 + 0.5 * c.collaborative.coerceIn(0.0, 1.0) * if (seedTaste < 0) seedTaste else 0.6 + 0.4 * seedTaste,
                SignalNames.NOVELTY to 0.6 / (1 + (artists[artistKey]?.seen ?: 0)) + 0.4 * (1 - popularity.coerceIn(0.0, 1.0)),
                SignalNames.REACTIONS to (rate(ownSum, ownMass, 1.0) + 0.7 * (strategies[strategyKey(c.strategy.name)] ?: 0.0)).coerceIn(0.0, 1.0),
                SignalNames.CONTEXT to if (cluster < 0 || fit < 0.3) 0.5 else sigmoid(1.5 * clusters[cluster].hourLift(hour, clusters)),
            )
        }
    }

    override fun rank(request: RankRequest): List<Recommendation> {
        val explore = request.exploration.coerceIn(0.0, 1.0)
        val random = Random(request.seed)
        val overlay = HashMap<String, Int>()
        val seen = HashSet<String>()
        val pool = request.candidates.mapNotNull { c ->
            val key = c.track.key
            val isrc = c.track.isrc
            val artist = artists[key.substringBefore('|')]
            when {
                key in rated || key in request.exclude || isrc.isNotBlank() && isrc in ratedIsrc -> null
                // Two rejections without enough likes in return: this artist is out, not just rated down.
                artist != null && artist.rejects >= 2 && artist.rejects >= 2 * artist.likes -> null
                !seen.add(key) || isrc.isNotBlank() && !seen.add("isrc:$isrc") -> null
                else -> cleanTags(c.features).ifEmpty { artist?.tags.orEmpty() }.let { Scored(c, key, it, vocabulary.vector(it, overlay), request.hour.mod(24)) }
            }
        }
        if (pool.isEmpty()) return emptyList()

        val weights = ranker.sample(random, 0.5 * explore)
        // Thompson sampling per genre: a barely tried one now and then gets the benefit of the doubt, as a whole.
        val hunch = HashMap<Int, Double>()
        for (s in pool) s.utility = LogisticRanker.dot(weights, s.x) +
            explore * (0.5 * hunch.getOrPut(s.vector.main) { gauss(random) * properties.doubt(s.vector.main) } + 0.3 * s.uncertainty + 1.2 * (s.signals.getValue(SignalNames.NOVELTY) - 0.5))
        return diversify(pool, request.limit, explore).map { Recommendation(it.c.track, it.c.features, it.probability, it.signals, it.c.strategy, reason(it)) }
    }

    /** Greedy selection: best remaining song minus similarity to those chosen, within hard limits per artist and genre. */
    private fun diversify(pool: List<Scored>, limit: Int, explore: Double): List<Scored> {
        val left = pool.toMutableList()
        val chosen = ArrayList<Scored>()
        val closest = HashMap<Scored, Double>()
        val perArtist = HashMap<String, Int>(); val perTag = HashMap<Int, Int>(); val perCluster = IntArray(clusters.size)
        val tasteMass = clusters.sumOf { it.mass }
        val tagMass = items.filter { it.mass > 0 && !it.vector.isEmpty }.groupBy { it.vector.main }.mapValues { (_, l) -> l.sumOf { it.mass } }
        val spread = 0.2 + if (tasteMass == 0.0) 1.5 else 0.3 * (1 - experience)
        // "Plausible" is relative to the best offer, so the quotas never force in songs that will clearly be rejected.
        val floor = (0.5 - 0.2 * explore) * pool.maxOf { it.probability }

        while (chosen.size < limit) {
            val pos = chosen.size
            val byArtist = left.filter { (perArtist[it.artistKey] ?: 0) < 1 + pos / 10 }
            if (byArtist.isEmpty()) break
            var options = byArtist.filter { s ->
                val share = (tagMass[s.mainTag] ?: 0.0) / max(tasteMass, 1.0)
                s.mainTag < 0 || (perTag[s.mainTag] ?: 0) < max(2.0, ceil(share.coerceIn(0.35, 0.6) * (pos + 1)))
            }.ifEmpty { byArtist }
            fun quota(share: Double, test: (Scored) -> Boolean) {
                if (chosen.count(test) < floor(share * (pos + 1)))
                    options = options.filter { test(it) && it.probability >= floor }.ifEmpty { options }
            }
            quota(0.15 + 0.6 * explore) { it.newArtist }
            quota(0.05 + 0.45 * explore) { it.c.strategy == Strategy.EXPLORE || it.c.strategy == Strategy.BRIDGE }
            val next = options.maxByOrNull { s ->
                // Serve every taste roughly by its size, even when one of them scores higher throughout.
                val excess = if (s.cluster < 0 || pos < 2) 0.0 else perCluster[s.cluster].toDouble() / pos - clusters[s.cluster].mass / tasteMass - 0.1
                s.utility - spread * (closest[s] ?: 0.0) - max(0.0, excess)
            }!!
            left -= next; chosen += next
            perArtist.merge(next.artistKey, 1, Int::plus); perTag.merge(next.mainTag, 1, Int::plus)
            if (next.cluster >= 0) perCluster[next.cluster]++
            for (s in left) closest[s] = max(closest[s] ?: 0.0, s.vector.dot(next.vector))
        }
        return chosen
    }

    private fun reason(s: Scored): String {
        if (experience == 0.0) return "Ein erster Vorschlag, um deinen Geschmack kennenzulernen"
        val liked = s.nearest.map { it.track!!.artist }.distinct().filter { artistKey(it) != s.artistKey }.take(2)
        val goodTags = s.tags.keys.filter { properties.oddsOf(it) > 0.15 }.sortedByDescending { properties.oddsOf(it) }.take(2)
        val texts = mapOf(
            SignalNames.ARTIST to "Von ${s.c.track.artist} magst du schon etwas",
            SignalNames.FAVORITES to if (liked.isEmpty()) null else "Passt zu ${liked.joinToString(", ")}",
            SignalNames.REACTIONS to if (liked.isEmpty()) null else "Ähnliche Vorschläge wie ${liked[0]} kamen gut bei dir an",
            SignalNames.PROFILE to if (s.cluster < 0) null else "Trifft deinen Geschmack für ${labels[s.cluster]}",
            SignalNames.GENRE to if (goodTags.isEmpty()) null else "Du magst ${goodTags.joinToString(" und ") { display(it) }}",
            SignalNames.AUDIO to "Klingt nach Songs, die du magst",
            SignalNames.CURRENT to "Passt zu dem, was dir zuletzt gefallen hat",
            SignalNames.COLLABORATIVE to if (s.c.seed.isBlank()) null else "Wer ${s.c.seed} hört, mag oft auch das",
            SignalNames.CONTEXT to "Passt zu dieser Tageszeit",
        )
        if (s.c.strategy == Strategy.EXPLORE && s.uncertainty > 0.4) return "Zum Entdecken: noch Neuland für dich"
        val best = SignalNames.ALL.indices.filter { texts[SignalNames.ALL[it]] != null && s.x[it + 1] > 0.1 }
            .maxByOrNull { ranker.mean[it + 1] * s.x[it + 1] }
        return best?.let { texts[SignalNames.ALL[it]] } ?: "Etwas Abwechslung, um dich besser kennenzulernen"
    }

    // ---- profile ----

    private fun display(tag: String) = if ('&' in tag) tag.uppercase(Locale.ROOT) else buildString {
        tag.forEachIndexed { i, ch -> append(if (i == 0 || tag[i - 1] in " -") ch.uppercase(Locale.ROOT) else ch.toString()) }
    }

    private val labels: List<String> by lazy {
        val used = HashSet<String>()
        clusters.map { c ->
            val top = c.topTags(vocabulary)
            val strong = top.filter { c.centroid[vocabulary.id(it)!!] >= 0.35 * c.centroid[vocabulary.id(top[0])!!] }
            strong.filter { it !in used }.ifEmpty { top }.take(2).onEach { used += it }.joinToString(" & ", transform = ::display)
        }
    }

    private fun shares(list: List<Item>): Map<String, Double> {
        val sum = LinkedHashMap<String, Double>()
        for (i in list) { val total = i.tags.values.sum(); for ((t, w) in i.tags) sum.merge(t, i.value * w / total, Double::plus) }
        val all = sum.values.sum()
        return sum.mapValues { it.value / all }.entries.sortedByDescending { it.value }.associate { it.toPair() }
    }

    override fun profile(): ProfileSnapshot {
        val liked = songs.filter { it.liked }
        val rejects = songs.count { it.rejected }
        val total = clusters.sumOf { it.mass }
        val patterned = properties.patterns(liked.size, rejects)
        return ProfileSnapshot(
            likes = liked.count { it.reaction == Reaction.LIKE || it.reaction == Reaction.SAVE },
            dislikes = rejects,
            genres = shares(items.filter { it.liked || it.track == null }).entries.take(12).map { it.toPair() },
            artists = artists.entries.filter { it.value.sum > 0 }.sortedByDescending { it.value.sum }.take(12)
                .map { it.value.artist!!.name to affinity(it.key).coerceIn(0.0, 1.0) },
            audio = AUDIO_NAMES.indices.mapNotNull { d ->
                val v = liked.mapNotNull { i -> i.audio?.get(d)?.takeIf { !it.isNaN() }?.let { it to i.mass } }
                if (v.size < 5) return@mapNotNull null
                val mean = v.sumOf { it.first * it.second } / v.sumOf { it.second }
                AUDIO_NAMES[d] to (if (d == BPM) (mean - 60) / 120 else mean).coerceIn(0.0, 1.0)
            },
            clusters = clusters.mapIndexed { n, c ->
                TasteCluster(
                    labels[n], c.mass / total, c.topTags(vocabulary).take(5),
                    c.items.filter { it.track != null }.groupBy { it.artistKey }.values.sortedByDescending { l -> l.sumOf { it.mass } }.take(4).map { it[0].track!!.artist },
                    c.whenLabel(),
                )
            },
            patterns = patterned,
            evolution = liked.filter { it.tags.isNotEmpty() }.groupBy { Instant.ofEpochMilli(it.atMs).atOffset(ZoneOffset.UTC).let { d -> "%04d-%02d".format(Locale.ROOT, d.year, d.monthValue) } }
                .toSortedMap().map { (month, l) -> month to shares(l).entries.take(6).associate { it.toPair() } },
            weights = SignalNames.ALL.mapIndexed { i, n -> n to ranker.mean[i + 1] }.sortedByDescending { it.second },
            hitRate = judged.filter { it.predicted != null }.chunked(20).filter { it.size == 20 }.map { b -> b.count { it.good } / 20.0 },
        )
    }

    // ---- seeds for the search ----

    /** Takes turns between the tastes so that a small one still gets candidates. */
    private fun <T> takeTurns(groups: List<List<T>>, limit: Int): List<T> =
        (0 until (groups.maxOfOrNull { it.size } ?: 0)).flatMap { i -> groups.mapNotNull { it.getOrNull(i) } }.distinct().take(limit)

    override fun seedArtists(limit: Int): List<Pair<Artist, Double>> {
        val home = HashMap<String, Int>()
        for (c in clusters.indices.reversed()) for (i in clusters[c].items) home[i.artistKey] = c
        val good = artists.entries.filter { it.value.sum > 0.15 }.sortedByDescending { it.value.sum }
        return takeTurns(good.groupBy { home[it.key] ?: -1 }.toSortedMap().values.toList(), limit)
            .map { it.value.artist!! to affinity(it.key) }
    }

    override fun seedTags(limit: Int): List<Pair<String, Double>> = takeTurns(
        clusters.map { c -> c.topTags(vocabulary).take(8).filter { properties.oddsOf(it) > 0 || c.items.any { i -> i.track == null && it in i.tags } } }, limit,
    ).map { it to sigmoid(properties.oddsOf(it)) }

    override fun bridgeTags(limit: Int): List<Pair<String, String>> {
        val tops = clusters.map { c -> c.topTags(vocabulary).filter { properties.oddsOf(it) > -0.2 }.take(3) }
        return clusters.indices.flatMap { a -> (a + 1 until clusters.size).map { b -> a to b } }
            .let { pairs -> takeTurns(pairs.map { (a, b) -> tops[a].flatMap { x -> (tops[b] - tops[a].toSet()).map { y -> x to y } }.filter { (x, y) -> x !in tops[b] && x != y } }, limit) }
    }

    override fun frontierTags(limit: Int): List<String> {
        val score = LinkedHashMap<String, Double>()
        fun open(tag: String) = vocabulary.id(tag)?.let { properties.tag(it) }.let { it == null || it.p + it.n < 1.2 } && properties.oddsOf(tag) > -0.3
        for (id in 0 until vocabulary.size) {
            val pull = properties.oddsOf(id) * sqrt(properties.tag(id).p)
            if (pull > 0) for (n in genreNeighbours[vocabulary.names[id]].orEmpty()) if (open(n)) score.merge(n, pull, Double::plus)
        }
        for (i in songs) if (i.liked) for (t in i.tags.keys) if (open(t)) score.merge(t, 0.5 * i.mass, Double::plus)
        // Without a lead, jump through the genre list instead of starting with its first family.
        val rest = GENRES.withIndex().sortedBy { it.index * 17 % GENRES.size }.map { it.value }.filter(::open)
        return (score.entries.sortedByDescending { it.value }.map { it.key } + rest).distinct().take(limit)
    }

    private companion object { const val NEIGHBOURS = 15 }
}
