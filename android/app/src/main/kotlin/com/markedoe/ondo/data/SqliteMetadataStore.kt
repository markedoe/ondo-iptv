package com.markedoe.ondo.data

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import com.markedoe.ondo.core.TextNormalizer
import com.markedoe.ondo.core.library.CreditRecord
import com.markedoe.ondo.core.library.EpisodeText
import com.markedoe.ondo.core.library.GenreText
import com.markedoe.ondo.core.library.IndexedPerson
import com.markedoe.ondo.core.library.KeptOverview
import com.markedoe.ondo.core.library.MetadataFreshness
import com.markedoe.ondo.core.library.MetadataKey
import com.markedoe.ondo.core.library.MetadataStore
import com.markedoe.ondo.core.library.RelatedTitle
import com.markedoe.ondo.core.library.TitleMetadata
import com.markedoe.ondo.core.library.TitleOverview
import com.markedoe.ondo.core.library.TmdbEpisode
import com.markedoe.ondo.diagnostics.Diag

/**
 * The [MetadataStore] of the app: a SQLite file (`metadata.sqlite`, as on Apple devices). It is a
 * cache: a file that cannot be read is started again. [name] null keeps it in memory (tests).
 */
class SqliteMetadataStore(context: Context, name: String? = FILE_NAME) : MetadataStore {
    private val helper = object : SQLiteOpenHelper(context, name, null, VERSION) {
        override fun onCreate(db: SQLiteDatabase) {
            db.execSQL(
                "CREATE TABLE title (key TEXT PRIMARY KEY, kind TEXT NOT NULL, tmdb_id INTEGER, backdrop TEXT, trailer TEXT, " +
                    "vote_average REAL, vote_count INTEGER, fetched_at INTEGER NOT NULL, found INTEGER NOT NULL, genres TEXT, related TEXT, logo TEXT, release_date TEXT)",
            )
            db.execSQL(
                "CREATE TABLE credit (title_key TEXT NOT NULL, person_key TEXT NOT NULL, name TEXT NOT NULL, role TEXT NOT NULL, " +
                    "position INTEGER NOT NULL, photo TEXT, PRIMARY KEY (title_key, role, person_key))",
            )
            db.execSQL("CREATE INDEX credit_person ON credit (person_key)")
            db.execSQL("CREATE TABLE dead_image (url TEXT PRIMARY KEY, at INTEGER NOT NULL)")
            createPersonWorks(db)
            createSeasons(db)
            createOverviews(db)
        }

        /** A person's movies and series on TMDb, one line per title ([RelatedTitle.encode]). */
        private fun createPersonWorks(db: SQLiteDatabase) =
            db.execSQL("CREATE TABLE IF NOT EXISTS person_works (person_key TEXT PRIMARY KEY, fetched_at INTEGER NOT NULL, titles TEXT NOT NULL)")

        /** TMDb's episodes of a season, one line per episode ([EpisodeText.encode]). */
        private fun createSeasons(db: SQLiteDatabase) =
            db.execSQL("CREATE TABLE IF NOT EXISTS season (key TEXT PRIMARY KEY, fetched_at INTEGER NOT NULL, episodes TEXT NOT NULL)")

        /**
         * The titles' overviews ([TitleOverview]), once per TMDb title, in a table of their own: long texts in the titles'
         * would make every read that goes through them longer (at launch, [namedTitles]).
         */
        private fun createOverviews(db: SQLiteDatabase) {
            db.execSQL(
                "CREATE TABLE IF NOT EXISTS overview (key TEXT PRIMARY KEY, language TEXT NOT NULL, text TEXT NOT NULL, " +
                    "english INTEGER NOT NULL, fetched_at INTEGER NOT NULL)",
            )
            // The old ones leave at each start ([onOpen]): found without reading the texts.
            db.execSQL("CREATE INDEX IF NOT EXISTS overview_age ON overview (fetched_at)")
        }

        /** Entries older than [KEPT_FOR_MS] leave the file: a title nobody opens for months is not kept for ever. */
        override fun onOpen(db: SQLiteDatabase) {
            if (db.isReadOnly) return
            val before = (System.currentTimeMillis() - KEPT_FOR_MS).toString()
            runCatching {
                db.delete("credit", "title_key IN (SELECT key FROM title WHERE fetched_at < ?)", arrayOf(before))
                db.delete("title", "fetched_at < ?", arrayOf(before))
                db.delete("dead_image", "at < ?", arrayOf(before))
                db.delete("person_works", "fetched_at < ?", arrayOf(before))
                db.delete("season", "fetched_at < ?", arrayOf(before))
                db.delete("overview", "fetched_at < ?", arrayOf(before))
            }
        }

        /**
         * Version 2 keeps genres and recommendations (added to the titles kept, asked again as they show); version 3,
         * the people's movies and series; version 4, the titles' logos (a title kept before has none until it is asked
         * again); version 5, the seasons' episodes, and a series' cast of every season (its kept credits, its latest
         * season's only, are asked again as it shows); version 6, the titles' release dates (a title kept before has
         * none: asked again as it shows, or as the carousel needs it); version 7, their overviews.
         */
        override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
            if (oldVersion !in 1..6) return restart(db)
            try {
                if (oldVersion < 2) {
                    db.execSQL("ALTER TABLE title ADD COLUMN genres TEXT")
                    db.execSQL("ALTER TABLE title ADD COLUMN related TEXT")
                }
                if (oldVersion < 4) db.execSQL("ALTER TABLE title ADD COLUMN logo TEXT")
                if (oldVersion < 6 && !hasColumn(db, "title", "release_date")) db.execSQL("ALTER TABLE title ADD COLUMN release_date TEXT")
                createPersonWorks(db)
                createSeasons(db)
                createOverviews(db)
                if (oldVersion < 5) {
                    // Kept (the page shows them at once) but old: asked again as they show.
                    val stale = System.currentTimeMillis() - MetadataFreshness.FOUND_MS - 1
                    db.execSQL("UPDATE title SET fetched_at = ? WHERE kind = 'series' AND found = 1 AND fetched_at > ?", arrayOf<Any>(stale, stale))
                }
            } catch (_: android.database.SQLException) {
                restart(db)
            }
        }

        private fun hasColumn(db: SQLiteDatabase, table: String, column: String): Boolean =
            db.rawQuery("PRAGMA table_info($table)", null).use { c ->
                val name = c.getColumnIndex("name")
                generateSequence { if (c.moveToNext()) c.getString(name) else null }.any { it == column }
            }

        override fun onDowngrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = restart(db)

        /** A cache: another layout starts empty. */
        private fun restart(db: SQLiteDatabase) {
            for (table in listOf("title", "credit", "dead_image", "person_works", "season", "overview")) db.execSQL("DROP TABLE IF EXISTS $table")
            onCreate(db)
        }
    }

    private val db: SQLiteDatabase? by lazy { runCatching { helper.writableDatabase }.getOrNull() }

    /** [query]: the function's name, for Live diagnostics' slow requests ([Diag.stored]). */
    private inline fun <T> read(query: String, empty: T, block: (SQLiteDatabase) -> T): T {
        val db = db ?: return empty
        val started = System.nanoTime()
        return runCatching { block(db) }.getOrDefault(empty).also { Diag.stored(query, started, "read") }
    }

    private inline fun write(query: String, block: (SQLiteDatabase) -> Unit) {
        val db = db ?: return
        val started = System.nanoTime()
        runCatching {
            db.beginTransaction()
            try {
                block(db)
                db.setTransactionSuccessful()
            } finally {
                db.endTransaction()
            }
        }
        Diag.stored(query, started, "write")
    }

    override fun titles(keys: List<String>): Map<String, TitleMetadata> = read("titles", emptyMap()) { db ->
        val result = HashMap<String, TitleMetadata>()
        for (chunk in keys.distinct().chunked(MAX_ARGUMENTS)) {
            val marks = chunk.joinToString(",") { "?" }
            db.rawQuery(
                "SELECT $COLUMNS FROM title WHERE key IN ($marks)",
                chunk.toTypedArray(),
            ).use { c ->
                while (c.moveToNext()) {
                    val title = title(c)
                    result[title.key] = title
                }
            }
        }
        result
    }

    private fun title(c: android.database.Cursor) = TitleMetadata(
        key = c.getString(0),
        kind = c.getString(1),
        tmdbId = if (c.isNull(2)) null else c.getInt(2),
        backdropUrl = c.getString(3),
        trailerKey = c.getString(4),
        voteAverage = if (c.isNull(5)) null else c.getDouble(5),
        voteCount = if (c.isNull(6)) null else c.getInt(6),
        fetchedAt = c.getLong(7),
        found = c.getInt(8) != 0,
        genres = GenreText.decode(c.getString(9)),
        related = RelatedTitle.decode(c.getString(10)),
        logoUrl = c.getString(11),
        releaseDate = c.getString(12),
    )

    override fun titlesOfGenre(genre: String, series: Boolean): List<TitleMetadata> = read("titlesOfGenre", emptyList()) { db ->
        if (genre.isBlank()) return@read emptyList()
        // Checked here (names keep their accents and case in the file): a few thousand titles at most.
        db.rawQuery(
            "SELECT $COLUMNS FROM title WHERE kind = ? AND found = 1 AND genres IS NOT NULL AND genres != ''",
            arrayOf(MetadataKey.kind(series)),
        ).use { c ->
            buildList {
                while (c.moveToNext()) {
                    val title = title(c)
                    if (title.genres.orEmpty().any { TextNormalizer.normalize(it.name) == genre }) add(title)
                }
            }
        }
    }

    override fun namedTitles(): List<TitleMetadata> = read("namedTitles", emptyList()) { db ->
        // A name's key has three parts ("movie:quiet water:2021"); a TMDb id's two ("movie:603").
        db.rawQuery(
            "SELECT key, kind, vote_average, vote_count, fetched_at, genres, release_date, backdrop FROM title WHERE found = 1 AND key LIKE '%:%:%'",
            null,
        ).use { c ->
            buildList {
                while (c.moveToNext()) {
                    add(
                        TitleMetadata(
                            key = c.getString(0),
                            kind = c.getString(1),
                            voteAverage = if (c.isNull(2)) null else c.getDouble(2),
                            voteCount = if (c.isNull(3)) null else c.getInt(3),
                            fetchedAt = c.getLong(4),
                            genres = GenreText.decode(c.getString(5)),
                            releaseDate = c.getString(6),
                            backdropUrl = c.getString(7),
                        ),
                    )
                }
            }
        }
    }

    override fun personWorks(personKey: String): Pair<Long, List<RelatedTitle>>? = read("personWorks", null) { db ->
        db.rawQuery("SELECT fetched_at, titles FROM person_works WHERE person_key = ?", arrayOf(personKey)).use { c ->
            if (c.moveToFirst()) c.getLong(0) to RelatedTitle.decode(c.getString(1)).orEmpty() else null
        }
    }

    override fun savePersonWorks(personKey: String, fetchedAt: Long, works: List<RelatedTitle>) = write("savePersonWorks") { db ->
        db.insertWithOnConflict("person_works", null, ContentValues().apply {
            put("person_key", personKey)
            put("fetched_at", fetchedAt)
            put("titles", RelatedTitle.encode(works))
        }, SQLiteDatabase.CONFLICT_REPLACE)
    }

    override fun season(key: String): Pair<Long, List<TmdbEpisode>>? = read("season", null) { db ->
        db.rawQuery("SELECT fetched_at, episodes FROM season WHERE key = ?", arrayOf(key)).use { c ->
            if (c.moveToFirst()) c.getLong(0) to EpisodeText.decode(c.getString(1)) else null
        }
    }

    override fun saveSeason(key: String, fetchedAt: Long, episodes: List<TmdbEpisode>) = write("saveSeason") { db ->
        db.insertWithOnConflict("season", null, ContentValues().apply {
            put("key", key)
            put("fetched_at", fetchedAt)
            put("episodes", EpisodeText.encode(episodes))
        }, SQLiteDatabase.CONFLICT_REPLACE)
    }

    override fun save(titles: List<TitleMetadata>) = write("save") { db ->
        for (title in titles) {
            val values = ContentValues().apply {
                put("key", title.key)
                put("kind", title.kind)
                put("tmdb_id", title.tmdbId)
                put("backdrop", title.backdropUrl)
                put("trailer", title.trailerKey)
                put("vote_average", title.voteAverage)
                put("vote_count", title.voteCount)
                put("fetched_at", title.fetchedAt)
                put("found", if (title.found) 1 else 0)
                put("genres", title.genres?.let(GenreText::encode))
                put("related", title.related?.let(RelatedTitle::encode))
                put("logo", title.logoUrl)
                put("release_date", title.releaseDate)
            }
            db.insertWithOnConflict("title", null, values, SQLiteDatabase.CONFLICT_REPLACE)
        }
    }

    override fun overviews(keys: List<String>): Map<String, KeptOverview> = read("overviews", emptyMap()) { db ->
        val result = HashMap<String, KeptOverview>()
        for (chunk in keys.distinct().chunked(MAX_ARGUMENTS)) {
            db.rawQuery(
                "SELECT title.key, title.tmdb_id, overview.language, overview.text, overview.english FROM title " +
                    "LEFT JOIN overview ON overview.key = title.kind || ':' || title.tmdb_id WHERE title.key IN (${chunk.joinToString(",") { "?" }})",
                chunk.toTypedArray(),
            ).use { c ->
                while (c.moveToNext()) {
                    val overview = if (c.isNull(2)) null else TitleOverview(c.getString(2), c.getString(3), english = c.getInt(4) != 0)
                    result[c.getString(0)] = KeptOverview(if (c.isNull(1)) null else c.getInt(1), overview)
                }
            }
        }
        result
    }

    override fun saveOverview(series: Boolean, tmdbId: Int, overview: TitleOverview, fetchedAt: Long) = write("saveOverview") { db ->
        db.insertWithOnConflict("overview", null, ContentValues().apply {
            put("key", MetadataKey.tmdb(series, tmdbId))
            put("language", overview.language)
            put("text", overview.text)
            put("english", if (overview.english) 1 else 0)
            put("fetched_at", fetchedAt)
        }, SQLiteDatabase.CONFLICT_REPLACE)
    }

    override fun credits(titleKey: String): List<CreditRecord> = read("credits", emptyList()) { db ->
        db.rawQuery(
            "SELECT person_key, name, role, position, photo FROM credit WHERE title_key = ? ORDER BY role = 'cast', position",
            arrayOf(titleKey),
        ).use { c ->
            buildList {
                while (c.moveToNext()) {
                    val role = if (c.getString(2) == "director") CreditRecord.Role.DIRECTOR else CreditRecord.Role.CAST
                    add(CreditRecord(c.getString(0), c.getString(1), role, c.getInt(3), c.getString(4)))
                }
            }
        }
    }

    override fun saveCredits(credits: List<CreditRecord>, titleKeys: List<String>) = write("saveCredits") { db ->
        for (key in titleKeys.distinct()) {
            db.delete("credit", "title_key = ?", arrayOf(key))
            for (credit in credits) {
                val values = ContentValues().apply {
                    put("title_key", key)
                    put("person_key", credit.personKey)
                    put("name", credit.name)
                    put("role", if (credit.role == CreditRecord.Role.DIRECTOR) "director" else "cast")
                    put("position", credit.position)
                    put("photo", credit.photoUrl)
                }
                db.insertWithOnConflict("credit", null, values, SQLiteDatabase.CONFLICT_IGNORE)
            }
        }
    }

    override fun titleKeys(personKey: String): List<String> = read("titleKeys", emptyList()) { db ->
        db.rawQuery("SELECT DISTINCT title_key FROM credit WHERE person_key = ? ORDER BY title_key", arrayOf(personKey)).use { c ->
            buildList { while (c.moveToNext()) add(c.getString(0)) }
        }
    }

    override fun people(query: String, limit: Int): List<IndexedPerson> = read("people", emptyList()) { db ->
        val tokens = MetadataStore.tokens(query) ?: return@read emptyList()
        // The longest word narrows the search in SQLite; every word is then checked here.
        val longest = tokens.maxBy { it.length }.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_")
        db.rawQuery(
            "SELECT person_key, MIN(name), MAX(photo), COUNT(DISTINCT title_key) AS titles FROM credit " +
                "WHERE person_key LIKE ? ESCAPE '\\' GROUP BY person_key ORDER BY titles DESC, person_key LIMIT ?",
            arrayOf("%$longest%", (limit * 10).toString()),
        ).use { c ->
            buildList {
                while (c.moveToNext() && size < limit) {
                    if (MetadataStore.matches(c.getString(0), tokens)) add(IndexedPerson(c.getString(1), c.getString(2), c.getInt(3)))
                }
            }
        }
    }

    override fun deadImages(since: Long): Set<String> = read("deadImages", emptySet()) { db ->
        db.rawQuery("SELECT url FROM dead_image WHERE at >= ?", arrayOf(since.toString())).use { c ->
            buildSet { while (c.moveToNext()) add(c.getString(0)) }
        }
    }

    override fun markDeadImage(url: String, at: Long) = write("markDeadImage") { db ->
        db.insertWithOnConflict("dead_image", null, ContentValues().apply {
            put("url", url)
            put("at", at)
        }, SQLiteDatabase.CONFLICT_REPLACE)
    }

    override fun removeAll() = write("removeAll") { db ->
        for (table in listOf("title", "credit", "dead_image", "season", "overview")) db.delete(table, null, null)
    }

    fun close() = helper.close()

    companion object {
        const val FILE_NAME = "metadata.sqlite"
        private const val VERSION = 7
        private const val COLUMNS = "key, kind, tmdb_id, backdrop, trailer, vote_average, vote_count, fetched_at, found, genres, related, logo, release_date"
        private const val KEPT_FOR_MS = 180L * 24 * 60 * 60 * 1000

        /** SQLite's limit on the `?` of one statement is 999 on older Android versions. */
        private const val MAX_ARGUMENTS = 500
    }
}
