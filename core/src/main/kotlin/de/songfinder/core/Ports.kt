package de.songfinder.core

/** Source-independent music catalogue. Implementations throw [CatalogException] on failure. */
interface Catalog {
    suspend fun searchTracks(query: String, limit: Int = 25): List<Track>
    suspend fun searchArtists(query: String, limit: Int = 15): List<Artist>
    /** Ordered, best first. Derived by the source from what its listeners share. */
    suspend fun relatedArtists(artist: Artist, limit: Int = 20): List<Artist>
    suspend fun topTracks(artist: Artist, limit: Int = 10): List<Track>
    /** Songs of this and similar artists. */
    suspend fun artistRadio(artist: Artist, limit: Int = 25): List<Track>
    /** Songs for a genre or mood tag such as "trip hop". */
    suspend fun tracksForTag(tag: String, limit: Int = 25): List<Track>
    /** Fresh details (preview URLs expire). */
    suspend fun refresh(track: Track): Track
    suspend fun features(track: Track): TrackFeatures
}

class CatalogException(message: String, cause: Throwable? = null) : Exception(message, cause)

/** Persistent storage. Android implements it with SQLite, tests with [MemoryStore]. */
interface Store {
    fun addFeedback(f: Feedback)
    fun addFeedback(all: List<Feedback>) { all.forEach(::addFeedback) }
    /** Oldest first. */
    fun allFeedback(): List<Feedback>
    fun removeFeedback(origins: Set<Origin>)
    /** Removes every reaction to this song made in the app; used by undo and by changing a rating. */
    fun removeAppFeedback(trackKey: String)
    /** Songs already shown, by [Track.key], with time. */
    fun markShown(trackKey: String, atMs: Long)
    fun shown(): Map<String, Long>
    fun clearShown()
    /** Small string cache/settings; [maxAgeMs] null = never expires. */
    fun put(key: String, value: String, atMs: Long)
    fun get(key: String, maxAgeMs: Long? = null, nowMs: Long = System.currentTimeMillis()): String?
    fun remove(keyPrefix: String)
    fun clearAll()
}

class MemoryStore : Store {
    private val feedback = mutableListOf<Feedback>()
    private val shown = linkedMapOf<String, Long>()
    private val kv = linkedMapOf<String, Pair<String, Long>>()
    @Synchronized override fun addFeedback(f: Feedback) { feedback += f }
    @Synchronized override fun allFeedback() = feedback.sortedBy { it.atMs }
    @Synchronized override fun removeFeedback(origins: Set<Origin>) { feedback.removeAll { it.origin in origins } }
    @Synchronized override fun removeAppFeedback(trackKey: String) {
        feedback.removeAll { it.track.key == trackKey && it.origin in setOf(Origin.APP, Origin.MANUAL) }
    }
    @Synchronized override fun markShown(trackKey: String, atMs: Long) { shown[trackKey] = atMs }
    @Synchronized override fun shown() = shown.toMap()
    @Synchronized override fun clearShown() = shown.clear()
    @Synchronized override fun put(key: String, value: String, atMs: Long) { kv[key] = value to atMs }
    @Synchronized override fun get(key: String, maxAgeMs: Long?, nowMs: Long) =
        kv[key]?.takeIf { maxAgeMs == null || nowMs - it.second <= maxAgeMs }?.first
    @Synchronized override fun remove(keyPrefix: String) { kv.keys.removeAll { it.startsWith(keyPrefix) } }
    @Synchronized override fun clearAll() { feedback.clear(); shown.clear(); kv.clear() }
}

/** Decodes and measures a preview clip. Null when the clip can't be read. */
interface AudioAnalyzer { suspend fun analyze(previewUrl: String): AudioFeatures? }
