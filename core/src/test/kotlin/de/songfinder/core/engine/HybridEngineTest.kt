package de.songfinder.core.engine

import de.songfinder.core.*
import kotlin.math.ln
import kotlin.random.Random
import kotlin.system.measureNanoTime
import kotlin.test.*

class HybridEngineTest {
    private val engine = HybridEngine()
    private var n = 0

    private fun song(vararg tags: String, artist: String = "Band ${n + 1}", bpm: Double? = null, energy: Double? = null, popularity: Double = 0.5) =
        Track("t:${++n}", "Titel $n", artist, "a$artist", popularity = popularity) to TrackFeatures(tags.associateWith { 1.0 }, AudioFeatures(bpm = bpm, energy = energy))
    private fun Pair<Track, TrackFeatures>.gets(r: Reaction, daysAgo: Int = 5, origin: Origin = Origin.APP, hour: Int? = null) =
        Feedback(first, second, r, origin, NOW - daysAgo * DAY_MS, hour = hour)
    private fun Pair<Track, TrackFeatures>.offer(s: Strategy = Strategy.GENRE) = Candidate(first, second, s)
    private fun List<Feedback>.model(seeds: SeedPreferences = SeedPreferences()) = engine.fit(this, seeds, NOW)
    private fun TasteModel.top(c: List<Candidate>, limit: Int = 20, e: Double = 0.0, hour: Int = 12) = rank(RankRequest(c, limit, e, NOW, hour, seed = 7))
    private fun TasteModel.one(c: Pair<Track, TrackFeatures>, hour: Int = 12) = top(listOf(c.offer()), hour = hour).single()

    @Test fun `finds what rejected songs share and does not blame the rest`() {
        val log = (1..5).map { song("hip hop", "trap", bpm = 150.0 + it, energy = 0.5).gets(Reaction.DISLIKE) } +
            (1..6).map { song("hip hop", "lo-fi", bpm = 84.0 + it, energy = 0.5).gets(Reaction.LIKE) }
        val m = log.model()
        val bad = m.profile().patterns.filter { !it.positive }.map { it.text }
        assertTrue(bad.any { "trap" in it }, "$bad"); assertTrue(bad.any { "hohem Tempo" in it }, "$bad")
        assertTrue(bad.none { "„hip hop“" in it && "trap" !in it && "Tempo" !in it }, "$bad")
        val trap = m.one(song("hip hop", "trap", bpm = 152.0)).score; val calm = m.one(song("hip hop", "lo-fi", bpm = 86.0)).score
        assertTrue(trap < 0.3 && calm > 0.5, "$trap $calm")
        assertTrue(m.one(song("hip hop")).signals.getValue(SignalNames.GENRE) > 0.45)
    }

    @Test fun `rejecting counts as much as liking, skipping far less`() {
        val base = (1..4).flatMap { listOf(song("jazz").gets(Reaction.LIKE), song("metal").gets(Reaction.DISLIKE)) }
        fun techno(vararg r: Reaction) = (base + r.map { song("techno").gets(it) }).model().one(song("techno")).score.let { ln(it / (1 - it)) }
        val none = techno(); val yes = techno(Reaction.LIKE) - none; val no = none - techno(Reaction.DISLIKE)
        val skip = none - techno(Reaction.SKIP); val skips = none - techno(Reaction.SKIP, Reaction.SKIP)
        println("log-odds moved by: like +%.2f, dislike -%.2f, skip -%.2f, two skips -%.2f".format(yes, no, skip, skips))
        assertTrue(skip > 0 && no > 2.5 * skip && no > skips, "$no $skip $skips"); assertTrue(no in 0.67 * yes..1.5 * yes, "$yes $no")
    }

    @Test fun `latest verdict wins and imports weigh less`() {
        val s = song("techno")
        assertEquals(0, listOf(s.gets(Reaction.LIKE, 5), s.gets(Reaction.DISLIKE, 1), s.gets(Reaction.LIKE, 9, Origin.SPOTIFY_LIKED)).model().profile().likes)
        fun score(o: Origin) = (1..3).map { song("techno").gets(Reaction.LIKE, origin = o) }.model().one(song("techno")).score
        assertTrue(score(Origin.APP) > score(Origin.SPOTIFY_LIKED) && score(Origin.SPOTIFY_LIKED) > score(Origin.SPOTIFY_RECENT))
    }

    @Test fun `serves contradictory tastes instead of their average`() {
        val log = (1..12).map { song("metal", energy = 0.9, bpm = 160.0).gets(Reaction.LIKE, it, hour = 9) } +
            (1..8).map { song("ambient", energy = 0.1, bpm = 70.0).gets(Reaction.LIKE, it, hour = 23) } + (1..6).map { song("pop", energy = 0.5, bpm = 115.0).gets(Reaction.DISLIKE, it) }
        val m = log.model(); val p = m.profile()
        assertEquals(setOf("Metal", "Ambient"), p.clusters.map { it.label }.toSet())
        assertEquals(mapOf("Metal" to "morgens", "Ambient" to "nachts"), p.clusters.associate { it.label to it.whenLabel })
        val pool = (1..30).flatMap { listOf(song("metal", energy = 0.9).offer(), song("ambient", energy = 0.1).offer(), song("pop", energy = 0.5).offer(), song("rock").offer()) }
        val tags = m.top(pool, 10).flatMap { it.features.tags.keys }
        assertTrue(tags.count { it == "metal" } >= 3 && tags.count { it == "ambient" } >= 3 && "pop" !in tags, "$tags")
        assertTrue(m.one(song("ambient"), 23).signals.getValue(SignalNames.CONTEXT) > 0.55)
        assertTrue(m.one(song("ambient"), 9).signals.getValue(SignalNames.CONTEXT) < 0.45)
        assertEquals(setOf("metal", "ambient"), m.bridgeTags(3).first().toList().toSet())
        assertEquals(setOf("metal", "ambient"), m.seedTags(2).map { it.first }.toSet())
        assertEquals(2, m.seedArtists(2).size)
        assertTrue(m.frontierTags(6).let { f -> f.any { it in genreNeighbours.getValue("metal") } && f.any { it in genreNeighbours.getValue("ambient") } && "pop" !in f })
    }

    @Test fun `half and double tempo sound alike`() {
        val log = (1..10).map { song("techno", bpm = 70.0 + it % 3).gets(Reaction.LIKE) } + (1..10).map { song("techno", bpm = 100.0 + it % 3).gets(Reaction.DISLIKE) }
        val m = log.model()
        assertTrue(m.one(song("techno", bpm = 142.0)).score > m.one(song("techno", bpm = 101.0)).score + 0.1)
    }

    @Test fun `list rules`() {
        val known = song("house"); val bad = (1..2).map { song("house", artist = "Nervig").gets(Reaction.DISLIKE) }
        val log = (1..8).map { song("house").gets(Reaction.LIKE) } + known.gets(Reaction.KNOWN) + bad
        val hidden = song("house")
        val pool = (1..60).map { song(if (it % 3 == 0) "folk" else "house", artist = "K${it % 14}") }
        val twin = pool[0].first.copy(id = "other:1", title = pool[0].first.title + " (Remastered 2011)")
        val all = pool + known + hidden + song("house", artist = "Nervig") + (twin to pool[0].second)
        val recs = log.model().rank(RankRequest(all.map { it.offer() }, 20, 0.3, NOW, 12, setOf(hidden.first.key), 3))
        assertEquals(20, recs.size)
        assertEquals(20, recs.map { it.track.key }.toSet().size)
        assertTrue(recs.none { it.track == known.first || it.track == hidden.first || it.track.artist == "Nervig" })
        assertEquals(10, recs.take(10).map { it.track.artist }.toSet().size)
        assertTrue(recs.groupBy { it.track.artist }.values.all { it.size <= 2 })
        assertTrue(recs.take(10).count { "house" in it.features.tags } <= 6)
    }

    @Test fun `score ignores the dice`() {
        val m = (1..8).flatMap { listOf(song("house").gets(Reaction.LIKE), song("folk").gets(Reaction.DISLIKE)) }.model()
        val pool = (1..45).map { song(GENRES[it - 1]).offer() }
        fun run(seed: Long) = m.rank(RankRequest(pool, 10, 1.0, NOW, 12, seed = seed))
        val a = run(1); val b = run(2)
        assertEquals(a, run(1)); assertNotEquals(a.map { it.track.id }, b.map { it.track.id })
        val scores = b.associate { it.track.id to it.score }
        a.forEach { if (it.track.id in scores) assertEquals(scores[it.track.id], it.score) }
        a.forEach { r -> assertEquals(SignalNames.ALL.toSet(), r.signals.keys); assertTrue(r.score in 0.0..1.0 && r.signals.values.all { it in 0.0..1.0 } && r.reason.isNotBlank()) }
    }

    @Test fun `cold start`() {
        val pool = GENRES.flatMap { g -> (1..5).map { song(g).offer() } }
        val seeded = emptyList<Feedback>().model(SeedPreferences(listOf(Artist("7", "Bonobo")), listOf("techno", "Jazz")))
        assertEquals("Bonobo", seeded.seedArtists(5).single().first.name)
        assertEquals(setOf("techno", "jazz"), seeded.seedTags(5).map { it.first }.toSet())
        val tags = seeded.top(pool, 10).flatMap { it.features.tags.keys }
        assertTrue("techno" in tags && "jazz" in tags && tags.count { it == "techno" || it == "jazz" } >= 5, "$tags")
        assertTrue(seeded.one(song("melodic techno")).score > seeded.one(song("country")).score)

        val blank = emptyList<Feedback>().model()
        assertTrue(blank.top(pool, 10, 0.35).flatMap { it.features.tags.keys }.toSet().size >= 9)
        assertTrue(blank.top(emptyList()).isEmpty())
        assertEquals(10, blank.frontierTags(10).size)
        assertTrue(blank.seedArtists(5).isEmpty() && blank.seedTags(5).isEmpty() && blank.bridgeTags(5).isEmpty())
        blank.profile().run { assertTrue(genres.isEmpty() && clusters.isEmpty() && patterns.isEmpty() && hitRate.isEmpty()) }
        // Songs without any tags or measurements stay neutral instead of being punished.
        val bare = listOf(song().gets(Reaction.LIKE), song().gets(Reaction.DISLIKE)).model().one(song())
        listOf(SignalNames.PROFILE, SignalNames.GENRE, SignalNames.AUDIO).forEach { assertEquals(0.5, bare.signals.getValue(it)) }
    }

    @Test fun `ranker shifts weight to the signal that was right`() {
        val r = Random(5)
        val log = (1..200).map {
            val good = r.nextDouble(); val other = r.nextDouble()
            song("x").gets(if (r.nextDouble() < good) Reaction.LIKE else Reaction.DISLIKE).copy(signals = mapOf(SignalNames.COLLABORATIVE to good, SignalNames.FAVORITES to other), predicted = 0.5, strategy = "GENRE")
        }
        val before = emptyList<Feedback>().model().profile().weights.toMap(); val after = log.model().profile()
        assertTrue(after.weights.toMap().getValue(SignalNames.COLLABORATIVE) > before.getValue(SignalNames.COLLABORATIVE) + 0.5)
        assertTrue(after.weights.toMap().getValue(SignalNames.FAVORITES) < before.getValue(SignalNames.FAVORITES) - 0.5)
        assertEquals(10, after.hitRate.size)
        assertEquals(log.count { it.reaction == Reaction.LIKE } / 200.0, after.hitRate.average(), 1e-9)
    }

    @Test fun `profile tells months and sound`() {
        val p = ((1..6).map { song("techno", energy = 0.8, bpm = 120.0).gets(Reaction.LIKE, 1) } + (1..6).map { song("folk", energy = 0.8, bpm = 120.0).gets(Reaction.SAVE, 70) }).model().profile()
        assertEquals(12, p.likes); assertEquals(2, p.evolution.size)
        assertEquals(listOf(setOf("folk"), setOf("techno")), p.evolution.map { it.second.keys })
        assertEquals(0.8, p.audio.toMap().getValue("Energie"), 1e-9); assertEquals(0.5, p.audio.toMap().getValue("Tempo"), 1e-9)
        assertEquals(1.0, p.genres.sumOf { it.second }, 1e-9)
    }

    @Test fun `neighbourhood map covers all genres`() = GENRES.forEach { assertTrue(genreNeighbours[it].orEmpty().isNotEmpty(), it) }

    @Test fun `fast enough for a phone`() {
        val w = World(1); val r = Random(1); val l = Listener(w, 1)
        val songs = w.songs.shuffled(r)
        val log = songs.take(5000).mapIndexed { i, s -> Feedback(s.track, s.observed, l.react(s, r), if (i % 2 == 0) Origin.APP else Origin.SPOTIFY_LIKED, NOW - i * 3_600_000L, hour = i % 24, signals = SignalNames.ALL.associateWith { r.nextDouble() }, predicted = 0.5, strategy = "GENRE") }
        val pool = songs.drop(5000).take(300).map { candidate(it) }
        lateinit var m: TasteModel
        val fits = (1..8).map { measureNanoTime { m = HybridEngine().fit(log, SeedPreferences(), NOW) } / 1e6 }
        val ranks = (1..8).map { measureNanoTime { m.rank(RankRequest(pool, 20, 0.35, NOW, 12)) } / 1e6 }
        val profile = measureNanoTime { m.profile() } / 1e6
        println("fit ms ${fits.map { it.toInt() }}, rank ms ${ranks.map { it.toInt() }}, profile ms ${profile.toInt()}")
        assertTrue(fits.min() < 300, "$fits"); assertTrue(ranks.min() < 100, "$ranks")
    }
}
