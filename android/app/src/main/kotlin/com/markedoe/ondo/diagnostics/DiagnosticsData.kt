package com.markedoe.ondo.diagnostics

import com.markedoe.ondo.core.playback.ProblemReport
import com.markedoe.ondo.core.playback.Redaction
import java.security.MessageDigest
import java.util.Locale
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * Every kind of event Live diagnostics sends, and its name on the wire (docs/DIAGNOSTICS.md lists them). The only way
 * to make an event: a new kind is added here, so the privacy test sees it.
 */
enum class DiagEvent(val wire: String) {
    SESSION_START("session.start"),
    MEMORY("memory"),
    NETWORK_AVAILABLE("network.available"),
    NETWORK_LOST("network.lost"),
    NETWORK_CAPABILITIES("network.capabilities"),
    QUEUE_DROPPED("queue.dropped"),
    BATCH_REJECTED("batch.rejected"),
    PLAYER_CREATED("player.created"),
    STREAM_OPEN("stream.open"),
    PLAYER_STATE("player.state"),
    BUFFERING_START("buffering.start"),
    BUFFERING_END("buffering.end"),
    PLAY_WHEN_READY("player.playWhenReady"),
    IS_PLAYING("player.isPlaying"),
    SUPPRESSION("player.suppression"),
    DISCONTINUITY("player.discontinuity"),
    FIRST_FRAME("video.firstFrame"),
    VIDEO_SIZE("video.size"),
    DROPPED_FRAMES("video.droppedFrames"),
    AUDIO_UNDERRUN("audio.underrun"),
    AUDIO_GAP("audio.gap"),
    AUDIO_CLOCK("audio.clock"),
    AUDIO_STALE_COUNT("audio.staleCount"),
    FORMAT_VIDEO("format.video"),
    FORMAT_AUDIO("format.audio"),
    FORMAT_CHOSEN("format.chosen"),
    TRACKS("tracks"),
    DECODER_VIDEO("decoder.video"),
    DECODER_AUDIO("decoder.audio"),
    STATS("stats"),
    PLAYER_ERROR("player.error"),
    LOAD_ERROR("load.error"),
    POLICY_RETRY("policy.retry"),
    PLAYER_STUCK("player.stuck"),
    PLAYLIST_ASKED_AGAIN("playlist.askedAgain"),
    READ_AHEAD_CUT("readAhead.cut"),
    READ_AHEAD_LOW("readAhead.low"),
    RECOVERY_ERROR("recovery.error"),
    RECOVERY_DECISION("recovery.decision"),
    RECOVERY_RETRY("recovery.retry"),
    RECOVERY_STEP("recovery.step"),
    WATCHDOG("watchdog"),
    SOURCE_PROMPT("source.prompt"),
    SOURCE_ACCEPT("source.accept"),
    SOURCE_KEEP_TRYING("source.keepTrying"),
    SOURCE_SWITCH("source.switch"),
    LIVE_DECISION("live.decision"),
    SEEK("player.seek"),
    SUBTITLE_SYNC("subtitle.sync"),
    STARTUP("startup"),
    REFRESH_START("refresh.start"),
    REFRESH_END("refresh.end"),
    ROWS_BUILT("rows.built"),
    METADATA("metadata"),
    SYNC("sync"),
    DB_SLOW("db.slow"),
    IMAGES("images"),
    FRAMES("frames"),
    KEYS("keys"),
    KEY_SLOW("key.slow"),
    MAIN_STALL("main.stall"),
    PAGE_OPEN("page.open"),
    PAGE_STATE("page.state"),
    PAGE_CLOSE("page.close"),
    PAGE_STUCK("page.stuck"),
    ROWS("rows"),
    FOCUS("focus"),
    SEARCH("search"),
    CONTENT_SUMMARY("content.summary"),
    CONTENT_LABELS("content.labels"),
    CONTENT_CATEGORIES("content.categories"),
    CONTENT_GROUPS("content.groups"),
    CONTENT_SUSPECTS("content.suspects"),
    CONTENT_APART("content.apart"),
    CONTENT_TITLES("content.titles"),
    PLAYBACK_MATCH("playback.match"),
    MEMORY_BLOCKED("memory.blocked"),
    SCREEN_MODE("screen.mode"),
    MEMORY_FULL("memory.full"),
    MEMORY_TRIM("memory.trim"),
    THERMAL("thermal"),
    VIEWER_REPORT("viewer.report"),
}

/**
 * One of the app's own words (a state, a track type, a kind of content, a class name): sent as it is, never masked as
 * a title would be, still checked for what could be an address ([DiagnosticsJson.clean]).
 */
@JvmInline
value class Word(val text: String)

/**
 * A name of the provider's or the viewer's (a title, a category, a playlist, a search): sent, but for what could be a
 * login or an address in it ([DiagnosticsJson.title]). At most [max] characters of it, cut once masked: a login is never
 * cut in two and missed.
 */
data class Title(val text: String, val max: Int = 160)

/** One thing that happened, [t] milliseconds after the session started. */
class DiagnosticsEvent(val t: Long, val type: DiagEvent, val fields: Array<out Pair<String, Any?>>)

/** What the stream's own strings may be, when they are sent at all: anything else is left out. */
object StreamWords {
    private val LANGUAGE = Regex("""[A-Za-z]{2,3}(?:-[A-Za-z0-9]{1,8}){0,3}""")
    private val CODECS = Regex("""[A-Za-z0-9][A-Za-z0-9.+\-]{0,40}(?:, ?[A-Za-z0-9][A-Za-z0-9.+\-]{0,40}){0,3}""")
    private val MIME = Regex("""(?:video|audio|application|text|image)/[A-Za-z0-9.+\-]{1,40}""")
    private val DECODER = Regex("""[A-Za-z0-9][A-Za-z0-9._\-]{0,80}""")

    /** A BCP-47 language tag ("fr", "pt-BR", "zh-Hans-CN"). */
    fun language(text: String?): String? = text?.takeIf(LANGUAGE::matches)

    /** An RFC 6381 codecs string ("avc1.64001F", "mp4a.40.2, avc1.4d401f"). */
    fun codecs(text: String?): String? = text?.takeIf(CODECS::matches)

    fun mime(text: String?): String? = text?.takeIf(MIME::matches)

    /** A decoder's name ("c2.android.avc.decoder", "OMX.amlogic.avc.decoder.awesome"). */
    fun decoder(text: String?): String? = text?.takeIf(DECODER::matches)
}

/**
 * How Live diagnostics names a stream and a title without saying them: a hash of the address salted with this
 * installation's own random salt (the same stream keeps its name for the session, and no one without the salt can
 * test an address against it), its scheme, and its extension when it is a known one. Never its host, path, query or
 * login.
 */
class Anonymizer(private val salt: String) {
    /** A stream: `{"id": "3f9a…", "scheme": "http", "ext": "ts"}`. */
    fun stream(url: String?): Map<String, Any?>? {
        if (url.isNullOrBlank()) return null
        val scheme = url.substringBefore("://", "").lowercase(Locale.ROOT).takeIf { it in SCHEMES }
        val extension = ProblemReport.container(url)?.takeIf { it in EXTENSIONS }
        return mapOf("id" to Word(hash(url)), "scheme" to scheme?.let { Word(it) }, "ext" to extension?.let { Word(it) })
    }

    /** A title or a channel: its internal key, hashed. */
    fun item(key: String?): Word? = key?.takeIf { it.isNotBlank() }?.let { Word(hash(it)) }

    private fun hash(value: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest((salt + "\u0000" + value).toByteArray(Charsets.UTF_8))
        return digest.take(6).joinToString("") { "%02x".format(it) }
    }

    companion object {
        val SCHEMES = setOf("http", "https", "rtmp", "rtsp", "udp", "rtp", "file", "content")
        val EXTENSIONS = setOf("m3u8", "m3u", "ts", "mp4", "m4v", "mkv", "avi", "mov", "webm", "mpd", "flv", "mpg", "mpeg", "aac", "mp3", "srt", "vtt", "m4s")
    }
}

/**
 * A batch as the relay takes it: `{"v": 1, "events": [{"t": …, "type": …, …}]}`. Each string is checked here, last,
 * whatever part of the app sent it: the [secrets] of what plays (its hosts, logins, path parts) are masked, and a string
 * that could still hold an address, a query or a login ([clean]) is replaced.
 */
object DiagnosticsJson {
    const val VERSION = 1

    /** What replaces a string that looked like more than the app's own words. */
    const val REMOVED = "[removed]"

    private const val MAX_STRING = 160

    /** The relay takes 4 KiB an event. */
    private const val MAX_EVENT = 4_000

    /** [hosts]: the catalogue's domains ([DiagnosticsSecrets.domains]), of which there can be thousands: looked up, not searched for. */
    fun batch(events: List<DiagnosticsEvent>, secrets: Collection<String> = emptyList(), hosts: Set<String> = emptySet()): String {
        val masked = secrets.filter { it.length >= 3 }.distinct().sortedByDescending { it.length }
        return events.joinToString(",", "{\"v\":$VERSION,\"events\":[", "]}") { event ->
            // The relay refuses a whole batch for one event past its limit: such an event only says that it was.
            event(event, masked, hosts).toString().takeIf { it.length <= MAX_EVENT }
                ?: event(DiagnosticsEvent(event.t, event.type, arrayOf("tooLong" to true))).toString()
        }
    }

    fun event(event: DiagnosticsEvent, secrets: List<String> = emptyList(), hosts: Set<String> = emptySet()): JsonObject {
        val fields = LinkedHashMap<String, JsonElement>()
        fields["t"] = JsonPrimitive(event.t)
        fields["type"] = JsonPrimitive(event.type.wire)
        for ((name, value) in event.fields) {
            if (name == "t" || name == "type") continue
            // A field's name is the app's own: checked, never masked.
            encode(value, secrets, hosts)?.let { fields[clean(name)] = it }
        }
        return JsonObject(fields)
    }

    private fun encode(value: Any?, secrets: List<String>, hosts: Set<String>, depth: Int = 0): JsonElement? = when {
        value == null -> null
        depth > 3 -> JsonNull
        value is Boolean -> JsonPrimitive(value)
        value is Int || value is Long || value is Short || value is Byte -> JsonPrimitive(value as Number)
        value is Double -> if (value.isFinite()) JsonPrimitive(value) else null
        value is Float -> if (value.isFinite()) JsonPrimitive(value) else null
        // The app's own words: never masked (a title "Ready" leaves READY as it is).
        value is Enum<*> -> JsonPrimitive(clean(value.name))
        value is Word -> JsonPrimitive(clean(value.text))
        value is Title -> JsonPrimitive(title(value.text, secrets, value.max, hosts))
        value is Map<*, *> -> JsonObject(
            value.entries.mapNotNull { (k, v) -> encode(v, secrets, hosts, depth + 1)?.let { clean(k.toString(), secrets, hosts) to it } }.toMap(),
        )
        value is Iterable<*> -> JsonArray(value.mapNotNull { encode(it, secrets, hosts, depth + 1) })
        else -> JsonPrimitive(clean(value.toString(), secrets, hosts))
    }

    /**
     * [text] with [secrets] masked, when what is left is plain words, a number, a code, a MIME type or a class name;
     * [REMOVED] when it could be an address, a path, a query or a login (`/`, `\`, `@`, `?`, `=`, `&`, `%`, `#`, a
     * colon in "host:8080" or "user:pass", "www.").
     */
    fun clean(text: String, secrets: List<String> = emptyList(), hosts: Set<String> = emptySet()): String {
        if (text.isEmpty()) return text
        var result = text
        for (secret in secrets) {
            if (result.contains(secret, ignoreCase = true)) result = result.replace(secret, MASK, ignoreCase = true)
        }
        result = withoutHosts(result, hosts)
        if (!MIME.matches(result) && UNSAFE.containsMatchIn(result)) return REMOVED
        return if (result.length > MAX_STRING) result.take(MAX_STRING) + "…" else result
    }

    /**
     * A title with its own signs ("Copper Valley: Night / Day?"), the [secrets] and whatever could be an address, a login
     * or an e-mail in it masked.
     */
    fun title(text: String, secrets: List<String> = emptyList(), max: Int = MAX_STRING, hosts: Set<String> = emptySet()): String {
        var result = withoutHosts(Redaction.clean(text, secrets), hosts)
        for (pattern in PRIVATE) result = pattern.replace(result, MASK)
        return if (result.length > max) result.take(max) + "…" else result
    }

    /** [text] with each name in dots that is, or holds, one of [hosts] masked. */
    private fun withoutHosts(text: String, hosts: Set<String>): String {
        if (hosts.isEmpty() || '.' !in text) return text
        return DOTTED.replace(text) { name ->
            val labels = name.value.lowercase(Locale.ROOT).split('.')
            val known = labels.indices.any { from -> (from + 2..labels.size).any { to -> labels.subList(from, to).joinToString(".") in hosts } }
            if (known) MASK else name.value
        }
    }

    private val DOTTED = Regex("""[\p{L}\p{N}_\-]+(?:\.[\p{L}\p{N}_\-]+)+""")

    /** What a masked secret becomes. */
    const val MASK = "•••"

    private val MIME = Regex("""(?:video|audio|application|text|image)/[A-Za-z0-9.+\-]{1,40}""")

    private const val LOGIN_WORDS = "user(?:name)?|login|identifiant|usuario|usuário"
    private const val PASSWORD_WORDS = "pass(?:word)?|pwd|mdp|mot\\s+de\\s+passe|contraseña|senha"

    /** An e-mail address; a site's name with "www." or a path; a login or a key given by name. */
    private val PRIVATE = listOf(
        Regex("""[^\s@]+@[^\s@]+\.[^\s@]+"""),
        Regex("""www\.\S+""", RegexOption.IGNORE_CASE),
        Regex("""[A-Za-z0-9\-]+(?:\.[A-Za-z0-9\-]+)*\.[A-Za-z]{2,}/\S*"""),
        Regex("""\b(?:$LOGIN_WORDS)\s*[:=：]?\s+\S+\s+(?:\S\s+)?(?:$PASSWORD_WORDS)\s*[:=：]?\s+\S+""", RegexOption.IGNORE_CASE),
        Regex("""\b(?:$LOGIN_WORDS|$PASSWORD_WORDS|token|code|api[ _]?key)\s*[:=：]\s*\S+""", RegexOption.IGNORE_CASE),
    )
    private val UNSAFE = Regex("""[/\\@?=&%#]|:[^\s]|www\.""", RegexOption.IGNORE_CASE)
}

/**
 * What the addresses playing are made of, to mask wherever it shows: what [Redaction.secretsOf] finds (hosts, user
 * parts, query values), and the parts of each path but the app's own words and plain numbers (an Xtream address carries
 * its username and password there: `/live/<username>/<password>/<id>.ts`), and the domains each host belongs to.
 */
object DiagnosticsSecrets {
    private val WORDS = setOf("live", "movie", "movies", "series", "timeshift", "hls", "play", "stream", "streams", "video", "index", "playlist", "get.php", "player_api.php", "xmltv.php")

    /** Words of a path that name what a list holds, no login: masked, they would only spoil the titles. */
    private val ORDINARY = setOf(
        "film", "films", "vod", "tv", "iptv", "sport", "sports", "kids", "news", "music", "radio", "list", "lists", "liste", "channel", "channels", "guide", "epg", "xmltv",
        "all", "full", "main", "country", "countries", "language", "languages", "category", "categories", "france", "french", "belgium", "belgique", "switzerland", "suisse",
        "canada", "quebec", "spain", "espana", "mexico", "portugal", "brazil", "brasil", "italy", "italia", "germany", "deutschland", "english", "arabic", "india", "china",
    )

    private fun isOrdinary(name: String): Boolean = name.lowercase(Locale.ROOT).split('-', '_', '.', ' ').all { it in ORDINARY || it in WORDS }

    /** The second-level names under which a country registers domains: "co.uk" is no one's. */
    private val SHARED = setOf("co", "com", "org", "net", "gov", "edu", "ac", "ne", "or", "gob", "gouv", "gen", "web", "info")

    /** The host of [url], lowercase; null when it is an IP address or a bare name. */
    private fun host(url: String): String? {
        val host = url.trim().substringAfter("://").takeWhile { it != '/' && it != '?' && it != '#' && it != '|' }
            .substringAfterLast('@').substringBefore(':').trim('.').lowercase(Locale.ROOT)
        return host.takeIf { '.' in it && !it.all { letter -> letter.isDigit() || letter == '.' } }
    }

    /** The hosts of [urls] and the domains above each ("line.panel.example.com": and "panel.example.com", "example.com"). */
    fun domains(urls: Sequence<String>): Set<String> {
        val result = HashSet<String>()
        for (host in urls.mapNotNullTo(HashSet(), ::host)) {
            result += host
            val labels = host.split('.')
            for (from in 1..labels.size - 2) {
                val left = labels.size - from
                if (left == 2 && labels.last().length == 2 && labels[from] in SHARED) continue
                result += labels.subList(from, labels.size).joinToString(".")
            }
        }
        return result
    }

    fun of(urls: Collection<String>): List<String> {
        val result = ArrayList(Redaction.secretsOf(urls))
        for (url in urls) {
            val path = url.substringAfter("://", url).substringAfter('/', "").substringBefore('?').substringBefore('#')
            for (part in path.split('/')) {
                val name = part.substringBeforeLast('.')
                if (name.length >= 3 && name.lowercase(Locale.ROOT) !in WORDS && part.lowercase(Locale.ROOT) !in WORDS && !isOrdinary(name) && !name.all(Char::isDigit)) result += name
            }
        }
        result += domains(urls.asSequence())
        return result.filter { it.length >= 3 }.distinct()
    }
}

/**
 * The events waiting to be sent: at most [capacity]; past it the oldest go (counted in [dropped]). Any thread.
 */
class DiagnosticsQueue(private val capacity: Int = CAPACITY) {
    private val events = ArrayDeque<DiagnosticsEvent>()

    @Volatile
    var dropped: Long = 0
        private set

    val size: Int @Synchronized get() = events.size

    @Synchronized
    fun offer(event: DiagnosticsEvent) {
        if (events.size >= capacity) {
            events.removeFirst()
            dropped++
        }
        events.addLast(event)
    }

    /** The oldest [max] events, taken out. */
    @Synchronized
    fun drain(max: Int): List<DiagnosticsEvent> {
        val taken = ArrayList<DiagnosticsEvent>(minOf(max, events.size))
        while (taken.size < max && events.isNotEmpty()) taken += events.removeFirst()
        return taken
    }

    /** A batch that could not be sent goes back in front, as far as there is room behind the newer events. */
    @Synchronized
    fun putBack(batch: List<DiagnosticsEvent>) {
        val room = capacity - events.size
        val kept = if (batch.size > room) batch.takeLast(maxOf(room, 0)) else batch
        dropped += batch.size - kept.size
        for (event in kept.asReversed()) events.addFirst(event)
    }

    @Synchronized
    fun clear() = events.clear()

    companion object {
        /** About 10 minutes of a playing TV's events. */
        const val CAPACITY = 5_000
    }
}
