package com.markedoe.ondo.data

import com.markedoe.ondo.core.library.CarouselMemory
import com.markedoe.ondo.core.library.MeasuredSpecs
import com.markedoe.ondo.core.model.PlaylistContent
import com.markedoe.ondo.core.model.Profile
import com.markedoe.ondo.diagnostics.Diag
import java.io.File
import java.io.FileOutputStream
import java.io.FilterInputStream
import java.io.FilterOutputStream
import java.io.InputStream
import java.io.OutputStream
import kotlin.coroutines.cancellation.CancellationException
import java.net.URI
import kotlinx.serialization.KSerializer
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.decodeFromStream
import kotlinx.serialization.json.encodeToStream

/**
 * JSON documents in the app's private storage. A write goes to a temporary file, synced to disk, then
 * renamed over the document; the previous version of the user's documents (settings, playlists, library)
 * is kept as `.bak`. A document that cannot be read is moved aside, never treated as empty: the next save
 * would otherwise write over the user's favourites and playlists.
 */
@OptIn(ExperimentalSerializationApi::class)
class AppStore(
    private val directory: File,
    private val now: () -> Long = System::currentTimeMillis,
    /** How a document is opened for reading (tests make one too large for the memory left). */
    private val open: (File) -> InputStream = File::inputStream,
    /** What was read of a catalogue's titles, gone with a playlist's catalogue. */
    private val titles: TitleFiles = TitleFiles(directory),
) {
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        explicitNulls = false
    }

    init {
        directory.mkdirs()
    }

    fun loadSettings(): AppSettings = read("settings.json", AppSettings.serializer()) ?: AppSettings()
    fun saveSettings(settings: AppSettings) = write("settings.json", AppSettings.serializer(), settings, keepPrevious = true)

    fun loadPlaylists(): List<SavedPlaylist> = read("playlists.json", ListSerializer(SavedPlaylist.serializer())) ?: emptyList()
    fun savePlaylists(playlists: List<SavedPlaylist>) =
        write("playlists.json", ListSerializer(SavedPlaylist.serializer()), playlists, keepPrevious = true)

    /**
     * Saves [playlists] once [removed] was deleted, leaving nothing of it behind: no previous version or damaged copy
     * still holding its login, and not the copy of the file it was imported from.
     */
    fun savePlaylists(playlists: List<SavedPlaylist>, removed: SavedPlaylist) {
        write("playlists.json", ListSerializer(SavedPlaylist.serializer()), playlists, keepPrevious = false)
        File(directory, "playlists.json.bak").delete()
        directory.listFiles { file -> file.name.startsWith("playlists.json.corrupt-") || file.name.startsWith("playlists.json.too-large-") }
            ?.forEach(File::delete)
        importedFile(removed.url)?.delete()
    }

    /** Where playlist files chosen on the device are copied (`ui/PlaylistFilePicker.kt`), next to this folder. */
    val imports: File get() = File(directory.absoluteFile.parentFile, "imports")

    /**
     * Deletes the copies of chosen files that no playlist uses (a form closed without saving, a copy that failed), once a
     * day old: a form may still be open on a fresh one.
     */
    fun forgetUnusedImports(playlists: List<SavedPlaylist>) {
        val used = playlists.mapNotNull { importedFile(it.url)?.canonicalFile }.toSet()
        val time = now()
        imports.listFiles()?.filter { it.isFile && it.canonicalFile !in used && time - it.lastModified() > UNUSED_IMPORT_MS }?.forEach(File::delete)
    }

    private fun importedFile(url: String): File? =
        runCatching { File(URI(url)) }.getOrNull()?.takeIf { it.canonicalFile.parentFile == imports.canonicalFile }

    /** The viewer profiles (docs/PROFILES.md); empty before profiles existed (the main one is made then). */
    fun loadProfiles(): List<Profile> = read("profiles.json", ListSerializer(Profile.serializer())) ?: emptyList()
    fun saveProfiles(profiles: List<Profile>) = write("profiles.json", ListSerializer(Profile.serializer()), profiles, keepPrevious = true)

    /** A profile's library, by [Profile.libraryDocumentName]: `library` is the main profile's (the one before profiles). */
    fun loadLibrary(document: String = MAIN_LIBRARY): LibraryState = read("$document.json", LibraryState.serializer()) ?: LibraryState()
    fun saveLibrary(library: LibraryState, document: String = MAIN_LIBRARY) =
        write("$document.json", LibraryState.serializer(), library, keepPrevious = true)

    /** A deleted profile's library, with its previous version, any damaged copy and what it saw of the carousel. */
    fun deleteLibrary(document: String) {
        require(document != MAIN_LIBRARY) { "The main profile's library is never deleted" }
        File(directory, "$document.json").delete()
        File(directory, "$document.json.bak").delete()
        synchronized(snapshotLock) { File(directory, "carousel-$document.json").delete() }
        directory.listFiles { file -> file.name.startsWith("$document.json.corrupt-") || file.name.startsWith("$document.json.too-large-") }
            ?.forEach(File::delete)
    }

    /** Catalogues can be downloaded again: no previous version is kept, and one that cannot be read is deleted. */
    fun loadContent(playlistId: String): PlaylistContent? = read("content-$playlistId.json", PlaylistContent.serializer(), disposable = true)

    /** [checkActive] throws to stop the write part of the way (a film starts): the catalogue saved before stays whole. */
    fun saveContent(playlistId: String, content: PlaylistContent, checkActive: () -> Unit = {}) {
        write("content-$playlistId.json", PlaylistContent.serializer(), content, keepPrevious = false, checkActive)
        contentWrites.incrementAndGet()
    }
    fun deleteContent(playlistId: String) {
        File(directory, "content-$playlistId.json").delete()
        File(directory, "checked-$playlistId.json").delete()
        titles.delete()
    }

    /** How many catalogues were written whole (the tests: none for one downloaded again unchanged). */
    internal val contentWrites = java.util.concurrent.atomic.AtomicInteger()

    /** The last download that brought the saved catalogue again ([CheckedContent]): a few bytes, the catalogue is not written again. */
    fun loadChecked(playlistId: String): CheckedContent? = read("checked-$playlistId.json", CheckedContent.serializer(), disposable = true)
    fun saveChecked(playlistId: String, checked: CheckedContent) =
        write("checked-$playlistId.json", CheckedContent.serializer(), checked, keepPrevious = false)

    /** Since when a refresh put off by the player waits (epoch ms): kept between two starts. Null: nothing waits. */
    fun loadHeldSince(): Long? = read("held-since.json", Long.serializer(), disposable = true)
    fun saveHeldSince(since: Long?) {
        if (since == null) File(directory, "held-since.json").delete() else write("held-since.json", Long.serializer(), since, keepPrevious = false)
    }

    /** A playlist's guide as it was last downloaded ([StoredGuide]); it can be downloaded again: no previous version is kept. */
    fun loadGuide(playlistId: String, checkActive: () -> Unit = {}): StoredGuide? =
        read("guide-$playlistId.json", StoredGuide.serializer(), disposable = true, checkActive)
    fun saveGuide(playlistId: String, guide: StoredGuide, checkActive: () -> Unit = {}) =
        write("guide-$playlistId.json", StoredGuide.serializer(), guide, keepPrevious = false, checkActive)
    fun deleteGuide(playlistId: String) {
        File(directory, "guide-$playlistId.json").delete()
    }

    /**
     * The catalogue, guide and details kept for playlist [from], kept for [to] instead (the same account under another
     * ID): nothing is downloaded again. What [to] already has stays; [from]'s is then deleted.
     */
    fun movePlaylistData(from: String, to: String) {
        for (prefix in listOf("content", "checked", "guide", "details")) {
            val source = File(directory, "$prefix-$from.json")
            val target = File(directory, "$prefix-$to.json")
            if (!source.exists()) continue
            if (target.exists() || !source.renameTo(target)) source.delete()
        }
        // Home's snapshot names its playlist: [to]'s is made again from its catalogue.
        deleteHomeSnapshot(from)
    }

    /**
     * Home as last drawn for a playlist ([HomeSnapshot]), shown at the next start while its catalogue is read. Read and
     * written under a lock of its own, never behind the catalogue's long read; it can be made again: no previous version
     * is kept, and one that cannot be read is deleted.
     */
    fun loadHomeSnapshot(playlistId: String): HomeSnapshot? =
        synchronized(snapshotLock) { readFile("home-$playlistId.json", HomeSnapshot.serializer(), disposable = true) }
    fun saveHomeSnapshot(snapshot: HomeSnapshot) =
        synchronized(snapshotLock) { writeFile("home-${snapshot.playlistId}.json", HomeSnapshot.serializer(), snapshot, keepPrevious = false) }
    fun deleteHomeSnapshot(playlistId: String) {
        synchronized(snapshotLock) { File(directory, "home-$playlistId.json").delete() }
    }

    /** Every playlist's Home snapshot (a profile deleted: its lists must not show again at a start). */
    fun deleteHomeSnapshots() {
        synchronized(snapshotLock) {
            directory.listFiles { file -> file.name.startsWith("home-") && file.name.endsWith(".json") }?.forEach(File::delete)
        }
    }

    private val snapshotLock = Any()

    /**
     * What a profile saw of Home's carousel ([CarouselMemory]), by its library's document: on this device only, gone with
     * the profile ([deleteLibrary]). Read and written as Home's snapshot, never behind the catalogue's.
     */
    fun loadCarousel(document: String): CarouselMemory? =
        synchronized(snapshotLock) { readFile("carousel-$document.json", CarouselMemory.serializer(), disposable = true) }
    fun saveCarousel(document: String, memory: CarouselMemory) =
        synchronized(snapshotLock) { writeFile("carousel-$document.json", CarouselMemory.serializer(), memory, keepPrevious = false) }

    /** The movie and series details kept for a playlist; they can be fetched again: no previous version is kept. */
    fun loadDetails(playlistId: String): DetailsArchive? = read("details-$playlistId.json", DetailsArchive.serializer(), disposable = true)
    fun saveDetails(playlistId: String, archive: DetailsArchive) =
        write("details-$playlistId.json", DetailsArchive.serializer(), archive, keepPrevious = false)
    fun deleteDetails(playlistId: String) {
        File(directory, "details-$playlistId.json").delete()
    }

    /**
     * The sources of a playlist that failed lately and when (`SourceMemory`: half an hour's worth), on this device only:
     * never synced, and gone with the playlist.
     */
    fun loadFailingSources(playlistId: String): Map<String, Double>? =
        read("failing-sources-$playlistId.json", MapSerializer(String.serializer(), Double.serializer()), disposable = true)
    fun saveFailingSources(playlistId: String, failedAt: Map<String, Double>) =
        write("failing-sources-$playlistId.json", MapSerializer(String.serializer(), Double.serializer()), failedAt, keepPrevious = false)
    fun deleteFailingSources(playlistId: String) {
        File(directory, "failing-sources-$playlistId.json").delete()
    }

    /**
     * What the player measured of the films it played (`MeasuredSpecs`, a few thousand at most); measured again when they
     * play, so no previous version is kept.
     */
    fun loadMeasuredSpecs(): List<MeasuredSpecs.Entry>? =
        read(MEASURED_SPECS, ListSerializer(MeasuredSpecs.Entry.serializer()), disposable = true)
    fun saveMeasuredSpecs(entries: List<MeasuredSpecs.Entry>) =
        write(MEASURED_SPECS, ListSerializer(MeasuredSpecs.Entry.serializer()), entries, keepPrevious = false)

    /** The last error that stopped the app (see [CrashLog]), kept next to the documents. */
    val crashFile: File get() = File(directory, CrashLog.FILE_NAME)
    fun loadLastCrash(): LastCrash? = CrashLog.read(crashFile)

    /**
     * The document, else its previous version. One that cannot be read is renamed `name.corrupt-<time>`, or deleted
     * when [disposable] (it can be downloaded again). One too large for the memory left is not damaged: the previous
     * version is read instead, and the large one is then moved aside as `name.too-large-<time>`, so that the next save
     * keeps the version read as the previous one. With no other version to read, it stays where it is.
     */
    @Synchronized
    private fun <T> read(name: String, serializer: KSerializer<T>, disposable: Boolean = false, checkActive: () -> Unit = {}): T? =
        readFile(name, serializer, disposable, checkActive)

    private fun <T> readFile(name: String, serializer: KSerializer<T>, disposable: Boolean, checkActive: () -> Unit = {}): T? =
        timed(name, "readDocument") { readDocument(name, serializer, disposable, checkActive) }

    /** [block], said to Live diagnostics when it is slow: by the document's kind ("content", "library"), never its name. */
    private inline fun <T> timed(name: String, action: String, block: () -> T): T {
        val started = System.nanoTime()
        return block().also { if (Diag.keeps) Diag.stored(name.substringBefore('.').substringBefore('-'), started, action, File(directory, name).length()) }
    }

    private fun <T> readDocument(name: String, serializer: KSerializer<T>, disposable: Boolean, checkActive: () -> Unit): T? {
        val document = File(directory, name)
        var tooLarge = false
        for (file in listOf(document, File(directory, "$name.bak"))) {
            if (!file.exists()) continue
            val value = try {
                open(file).checked(checkActive).buffered().use { json.decodeFromStream(serializer, it) }
            } catch (stopped: CancellationException) {
                throw stopped // nothing is wrong with the document
            } catch (_: OutOfMemoryError) {
                if (file != document) return null
                tooLarge = true
                continue
            } catch (_: Exception) {
                null
            }
            if (value != null) {
                if (tooLarge) document.renameTo(File(directory, "$name.too-large-${now()}"))
                return value
            }
            if (disposable) file.delete() else file.renameTo(File(directory, "${file.name}.corrupt-${now()}"))
        }
        return null
    }

    @Synchronized
    private fun <T> write(name: String, serializer: KSerializer<T>, value: T, keepPrevious: Boolean, checkActive: () -> Unit = {}) =
        writeFile(name, serializer, value, keepPrevious, checkActive)

    private fun <T> writeFile(name: String, serializer: KSerializer<T>, value: T, keepPrevious: Boolean, checkActive: () -> Unit = {}) =
        timed(name, "writeDocument") { writeDocument(name, serializer, value, keepPrevious, checkActive) }

    private fun <T> writeDocument(name: String, serializer: KSerializer<T>, value: T, keepPrevious: Boolean, checkActive: () -> Unit) {
        directory.mkdirs() // the folder can be removed while the app runs (storage cleared)
        val target = File(directory, name)
        val temporary = File(directory, "$name.tmp")
        try {
            FileOutputStream(temporary).use { stream ->
                stream.checked(checkActive).buffered().let { buffered ->
                    json.encodeToStream(serializer, value, buffered)
                    buffered.flush()
                }
                checkActive()
                stream.fd.sync()
            }
        } catch (stopped: CancellationException) {
            // Stopped part of the way: the document stays as it was.
            temporary.delete()
            throw stopped
        }
        if (keepPrevious && target.exists()) {
            val previous = File(directory, "$name.bak")
            previous.delete()
            target.renameTo(previous) // a crash right after leaves the previous version, which read() takes
        }
        if (!temporary.renameTo(target)) {
            target.delete()
            temporary.renameTo(target)
        }
    }

    /** [checkActive] runs before each piece read, and throws to stop. */
    private fun InputStream.checked(checkActive: () -> Unit): InputStream = object : FilterInputStream(this) {
        override fun read(): Int {
            checkActive()
            return super.read()
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            checkActive()
            return super.read(b, off, len)
        }
    }

    private fun OutputStream.checked(checkActive: () -> Unit): OutputStream = object : FilterOutputStream(this) {
        override fun write(b: ByteArray, off: Int, len: Int) {
            checkActive()
            out.write(b, off, len)
        }
    }

    companion object {
        private const val UNUSED_IMPORT_MS = 24 * 3_600_000L

        /** The main profile's library document ([Profile.libraryDocumentName]). */
        const val MAIN_LIBRARY = "library"

        /** What the player measured of the films it played. */
        private const val MEASURED_SPECS = "measured-specs.json"

        /** The collections shared with every profile (docs/PROFILES.md, "Shared lists"), as a library document of their own. */
        const val HOUSEHOLD = "household"
    }
}
