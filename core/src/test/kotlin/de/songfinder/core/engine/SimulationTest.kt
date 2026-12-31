package de.songfinder.core.engine

import de.songfinder.core.*
import java.util.stream.Collectors
import kotlin.random.Random
import kotlin.test.*

/** Averages over many listeners. The constants of the engine were chosen on other seeds (201 to 248). */
class SimulationTest {
    private val seeds = (301..324).toList()
    private val worlds by lazy { seeds.associateWith { World(it) } }

    private fun <T> eachSeed(list: List<Int> = seeds, f: (Int, World) -> T): List<T> =
        list.parallelStream().map { f(it, worlds.getValue(it)) }.collect(Collectors.toList())

    private fun compare(picky: Double, print: Boolean = true): Map<String, List<Run>> {
        fun run(p: Policy) = eachSeed { s, w -> val l = Listener(w, s, picky = picky); simulate(w, { l }, p, s) }
        val all = linkedMapOf("random" to run(randomPolicy), "popularity" to run(popularPolicy),
            "genre+artist" to run(lookupPolicy(false)), "genre+artist net" to run(lookupPolicy(true)),
            "genre+artist varied" to run(varied(lookupPolicy(false))),
            "engine e=0.35" to run(enginePolicy()), "engine e=0" to run(enginePolicy(exploration = 0.0)))
        if (print) {
            println("sound matters: $picky      all    r1-4   r5-10  r11-20")
            for ((n, r) in all) println("%-22s %.3f  %.3f  %.3f  %.3f".format(n, r.map { it.total }.average(), r.map { it.part(0, 4) }.average(), r.map { it.part(4, 10) }.average(), r.map { it.part(10, 20) }.average()))
        }
        return all
    }
    private fun List<Run>.total() = map { it.total }.average()
    private fun List<Run>.late() = map { it.part(10, 20) }.average()

    @Test fun `beats every baseline and keeps improving`() {
        val r = compare(9.0)
        val engine = r.getValue("engine e=0.35")
        assertTrue(engine.total() > 2 * r.getValue("random").total())
        assertTrue(engine.total() > 2 * r.getValue("popularity").total())
        for (lookup in listOf("genre+artist", "genre+artist net", "genre+artist varied")) {
            assertTrue(engine.total() > 1.1 * r.getValue(lookup).total(), "overall vs $lookup")
            assertTrue(engine.late() > 1.1 * r.getValue(lookup).late(), "after learning vs $lookup")
        }
        assertTrue(engine.late() > 1.1 * engine.map { it.part(0, 4) }.average(), "improves")

        // Predicted chances must mean something: higher bins are liked more often, and they are not far off.
        val bins = engine.flatMap { it.calibration }.groupBy { (it.first * 4).toInt().coerceAtMost(3) }.toSortedMap().values.filter { it.size > 100 }
            .map { b -> b.map { it.first }.average() to b.count { it.second } / b.size.toDouble() }
        println("predicted/real: " + bins.joinToString { "%.2f/%.2f".format(it.first, it.second) })
        assertEquals(bins.sortedBy { it.second }, bins)
        bins.forEach { (p, real) -> assertEquals(real, p, 0.12) }
    }

    @Test fun `stays ahead when genre explains more of the taste`() {
        val r = compare(6.0)
        assertTrue(r.getValue("engine e=0.35").late() > r.getValue("genre+artist varied").late())
        assertTrue(r.getValue("engine e=0").total() > r.getValue("genre+artist varied").total())
    }

    @Test fun `follows a change of taste`() {
        val runs = eachSeed { s, w ->
            val before = Listener(w, s); val after = Listener(w, s + 5000)
            simulate(w, { if (it < 10) before else after }, enginePolicy(), s, 30)
        }
        val shock = runs.map { it.part(10, 13) }.average(); val end = runs.map { it.part(24, 30) }.average()
        println("drift: before %.3f, just after %.3f, 14 rounds later %.3f".format(runs.map { it.part(4, 10) }.average(), shock, end))
        assertTrue(end > 1.3 * shock)
    }

    @Test fun `an imported library alone is a head start`() {
        val hits = eachSeed { s, w ->
            val l = Listener(w, s); val r = Random(s)
            val library = w.songs.shuffled(r).filter { r.nextDouble() < l.likes(it) }.take(300)
                .map { Feedback(it.track, it.observed, Reaction.LIKE, Origin.SPOTIFY_LIKED, NOW - r.nextLong(1500) * DAY_MS) }
            simulate(w, { l }, enginePolicy(), s, 3, SeedPreferences(), library).total to simulate(w, { l }, randomPolicy, s, 3).total
        }
        println("first 3 rounds after import: %.3f, random %.3f".format(hits.map { it.first }.average(), hits.map { it.second }.average()))
        assertTrue(hits.map { it.first }.average() > 2 * hits.map { it.second }.average())
    }

    @Test fun `slider trades safety for new artists`() {
        fun at(e: Double) = eachSeed(seeds.take(12)) { s, w ->
            val l = Listener(w, s); val run = simulate(w, { l }, enginePolicy(), s, 12)
            val known = run.feedback.map { it.track.artist }.toSet(); val seen = run.feedback.map { it.track.id }.toSet()
            // Half of the pool comes from artists already met, as in the app.
            val fresh = w.songs.shuffled(Random(s)).filter { it.track.id !in seen }
            val pool = fresh.filter { it.track.artist in known }.take(150) + fresh.filter { it.track.artist !in known }.take(150)
            val liked = run.feedback.filter { it.reaction == Reaction.LIKE }.map { w.byId.getValue(it.track.id).genre }.toSet()
            val model = HybridEngine().fit(run.feedback, SeedPreferences(), NOW + 24 * DAY_MS)
            val recs = model.rank(RankRequest(pool.map { candidate(it, if (it.genre in liked) Strategy.GENRE else Strategy.EXPLORE) }, 20, e, NOW + 24 * DAY_MS, 20, seed = 1))
            doubleArrayOf(
                recs.count { it.track.artist !in known } / 20.0,
                recs.count { it.strategy == Strategy.EXPLORE } / 20.0,
                recs.map { l.likes(w.byId.getValue(it.track.id)) }.average(),
                pool.map { l.likes(it) }.average(),
                recs.map { it.track.popularity!! }.average(),
            )
        }.let { rows -> DoubleArray(5) { i -> rows.map { it[i] }.average() } }
        val safe = at(0.0); val mid = at(0.5); val bold = at(1.0)
        for ((n, x) in listOf("0.0" to safe, "0.5" to mid, "1.0" to bold)) println("slider $n: new artists %.2f, explore %.2f, like chance %.2f (pool %.2f), popularity %.2f".format(*x.toTypedArray()))
        assertTrue(safe[0] >= 0.14, "some new artists even when safe")
        assertTrue(safe[4] < 0.75, "not only hits")
        assertTrue(bold[0] >= 0.7 && bold[0] > mid[0] && mid[0] > safe[0])
        assertTrue(bold[1] > safe[1])
        assertTrue(bold[2] > 1.3 * bold[3], "still plausible")
        assertTrue(safe[2] > bold[2])
    }
}
