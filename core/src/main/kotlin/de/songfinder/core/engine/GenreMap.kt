package de.songfinder.core.engine

/** Hand-made musical neighbourhoods; made symmetric below. Only a prior for tags the listener has not judged yet. */
private const val NEIGHBOURS = """
pop: indie pop, synthpop, k-pop, r&b, singer-songwriter, hyperpop, latin
indie pop: indie rock, synthpop, shoegaze, singer-songwriter, lo-fi
synthpop: electronic, disco, hyperpop
hip hop: trap, deutschrap, lo-fi, r&b, trip hop, drill, funk
trap: drill, deutschrap, phonk, dubstep, reggaeton
deutschrap: drill
lo-fi: downtempo, trip hop, neo soul, jazz
r&b: soul, neo soul, afrobeats
soul: neo soul, funk, blues, jazz
neo soul: jazz
funk: disco, afrobeats
disco: house
house: deep house, techno, electronic, afrobeats
deep house: melodic techno, downtempo
techno: melodic techno, trance, electronic
melodic techno: trance, electronic, ambient
trance: electronic
drum and bass: dubstep, electronic, trance, phonk
dubstep: electronic
electronic: downtempo, ambient, hyperpop
ambient: downtempo, neoclassical, post-rock
downtempo: trip hop
trip hop: shoegaze
rock: alternative rock, indie rock, punk, metal, grunge, blues
alternative rock: indie rock, grunge, shoegaze, post-rock
indie rock: punk, shoegaze, folk
punk: metalcore, grunge
metal: metalcore, grunge
shoegaze: post-rock
post-rock: neoclassical
jazz: blues, classical
blues: country, folk
classical: neoclassical
folk: singer-songwriter, country
singer-songwriter: country
reggae: dancehall, afrobeats
dancehall: afrobeats, reggaeton
latin: reggaeton
k-pop: hyperpop
phonk: hyperpop
"""

internal val genreNeighbours: Map<String, Set<String>> = linkedMapOf<String, MutableSet<String>>().apply {
    NEIGHBOURS.trim().lines().forEach { line ->
        val (tag, rest) = line.split(": ")
        rest.split(", ").forEach { n ->
            getOrPut(tag) { linkedSetOf() } += n
            getOrPut(n) { linkedSetOf() } += tag
        }
    }
}

/** Umbrella tags that say little, even before the listener's own data shows it. */
internal val genericTags = setOf("pop", "rock", "electronic", "hip hop", "dance", "alternative", "indie", "rap", "music")
