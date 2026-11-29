package com.aevix.editor

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.security.MessageDigest
import kotlinx.serialization.json.Json

data class ProjectSummary(
    val id: String,
    val title: String,
    val modifiedAt: Long,
    val recovered: Boolean,
    val unreadable: Boolean = false,
    val type: SceneType = SceneType.PROJECT,
)

class ProjectStore(root: File) {
    private val home = root.absoluteFile
    private val active = File(home, "active")
    private val deleted = File(home, "trash")
    private val assets = File(home, "assets")
    private val staging = File(home, "staging")

    init {
        directory(home)
        for (folder in listOf(active, deleted, assets, staging)) directory(folder)
    }

    fun save(scene: Scene) = synchronized(lock) {
        val bytes = SceneJson.encode(scene)
        require(!Files.exists(project(deleted, scene.id).toPath(), NOFOLLOW_LINKS)) { "Restore this project before saving it" }
        val location = project(active, scene.id)
        directory(location)
        val current = File(location, CURRENT)
        val previous = File(location, PREVIOUS)
        readRevision(current, scene.id)?.let { good ->
            atomicWrite(previous) { it.write(SceneJson.encode(good)) }
        }
        atomicWrite(current) { it.write(bytes) }
    }

    fun load(id: String): Scene = synchronized(lock) {
        val location = project(active, id)
        require(Files.isDirectory(location.toPath(), NOFOLLOW_LINKS)) { "Project does not exist" }
        readRevision(File(location, CURRENT), id)
            ?: readRevision(File(location, PREVIOUS), id)
            ?: throw IllegalArgumentException("Both saved copies of this project are unreadable")
    }

    fun list(): List<ProjectSummary> = synchronized(lock) { summaries(active) }

    fun listTrash(): List<ProjectSummary> = synchronized(lock) { summaries(deleted) }

    fun trash(id: String) = synchronized(lock) { moveProject(active, deleted, id) }

    fun restore(id: String) = synchronized(lock) { moveProject(deleted, active, id) }

    fun assetFile(digest: String): File {
        require(isDigest(digest)) { "Invalid asset digest" }
        require(Files.isDirectory(assets.toPath(), NOFOLLOW_LINKS)) { "Invalid asset directory" }
        return File(assets, digest).also {
            require(!Files.isSymbolicLink(it.toPath())) { "Invalid asset file" }
        }
    }

    fun putAsset(input: InputStream): String {
        val temporary = temporaryFile()
        try {
            val hash = MessageDigest.getInstance("SHA-256")
            FileOutputStream(temporary).use { output ->
                input.copyBounded(MAX_ASSET_BYTES, output) { buffer, size -> hash.update(buffer, 0, size) }
                output.fd.sync()
            }
            return hash.digest().hex().also { publishAsset(temporary, it) }
        } finally {
            temporary.delete()
        }
    }

    internal fun temporaryFile(): File {
        require(Files.isDirectory(staging.toPath(), NOFOLLOW_LINKS)) { "Invalid staging directory" }
        return File.createTempFile("import-", ".tmp", staging)
    }

    internal fun publishAsset(verifiedFile: File, digest: String) = synchronized(lock) {
        val destination = assetFile(digest)
        if (Files.isRegularFile(destination.toPath(), NOFOLLOW_LINKS) &&
            destination.length() == verifiedFile.length() &&
            destination.inputStream().buffered().use { it.sha256() } == digest
        ) return@synchronized
        Files.move(verifiedFile.toPath(), destination.toPath(), ATOMIC_MOVE, REPLACE_EXISTING)
        Unit
    }

    private fun summaries(folder: File): List<ProjectSummary> =
        folder.listFiles().orEmpty().filter { isId(it.name) && Files.isDirectory(it.toPath(), NOFOLLOW_LINKS) }
            .mapNotNull { record ->
                val current = File(record, CURRENT)
                val previous = File(record, PREVIOUS)
                val latest = readRevision(current, record.name)
                val earlier = if (latest == null) readRevision(previous, record.name) else null
                when {
                    latest != null -> ProjectSummary(record.name, latest.title, current.lastModified(), false, type = latest.type)
                    earlier != null -> ProjectSummary(record.name, earlier.title, previous.lastModified(), true, type = earlier.type)
                    current.exists() || previous.exists() -> ProjectSummary(
                        record.name, "Unreadable project", record.lastModified(), false, unreadable = true,
                    )
                    else -> null
                }
            }.sortedWith(compareByDescending<ProjectSummary> { it.modifiedAt }.thenBy { it.id })

    private fun project(parent: File, id: String): File {
        require(isId(id)) { "Invalid project ID" }
        require(Files.isDirectory(parent.toPath(), NOFOLLOW_LINKS)) { "Invalid project directory" }
        return File(parent, id).also {
            require(!Files.isSymbolicLink(it.toPath())) { "Invalid project path" }
        }
    }

    private fun moveProject(from: File, to: File, id: String) {
        val source = project(from, id)
        val destination = project(to, id)
        require(Files.isDirectory(source.toPath(), NOFOLLOW_LINKS)) { "Project does not exist" }
        require(!Files.exists(destination.toPath(), NOFOLLOW_LINKS)) { "A project with this ID already exists" }
        Files.move(source.toPath(), destination.toPath(), ATOMIC_MOVE)
    }

    private fun readRevision(file: File, id: String): Scene? {
        if (!Files.isRegularFile(file.toPath(), NOFOLLOW_LINKS)) return null
        return runCatching { readRevisionOrThrow(file, id) }.getOrNull()
    }

    private fun readRevisionOrThrow(file: File, id: String): Scene =
        file.inputStream().buffered().use { SceneJson.read(it) }.also { require(it.id == id) }

    private fun directory(file: File) {
        Files.createDirectories(file.toPath())
        require(Files.isDirectory(file.toPath(), NOFOLLOW_LINKS)) { "Invalid storage directory" }
    }

    companion object {
        private const val CURRENT = "scene.json"
        private const val PREVIOUS = "previous.json"
        private val lock = Any()
    }
}

private fun atomicWrite(destination: File, contents: (FileOutputStream) -> Unit) {
    val temporary = File.createTempFile("save-", ".tmp", checkNotNull(destination.parentFile))
    try {
        FileOutputStream(temporary).use { output ->
            contents(output)
            output.fd.sync()
        }
        Files.move(temporary.toPath(), destination.toPath(), ATOMIC_MOVE, REPLACE_EXISTING)
    } finally {
        temporary.delete()
    }
}

internal const val MAX_ASSET_BYTES = 128L * 1024 * 1024
internal const val MAX_PROJECT_BYTES = 8L * 1024 * 1024

internal object SceneJson {
    val codec = Json { encodeDefaults = true }

    fun read(input: InputStream): Scene = decode(input.readBounded(MAX_PROJECT_BYTES))

    fun encode(scene: Scene): ByteArray =
        codec.encodeToString(scene.validated()).toByteArray(Charsets.UTF_8)
            .also { require(it.size.toLong() <= MAX_PROJECT_BYTES) { "Project exceeds the save size limit" } }

    fun decode(bytes: ByteArray): Scene {
        require(bytes.size.toLong() <= MAX_PROJECT_BYTES) { "Project exceeds the import size limit" }
        val contents = bytes.strictUtf8()
        checkJsonDepth(contents)
        return codec.decodeFromString<Scene>(contents).validated()
    }

    private fun checkJsonDepth(contents: String) {
        var depth = 0
        var quoted = false
        var escaped = false
        for (character in contents) {
            if (quoted) {
                when {
                    escaped -> escaped = false
                    character == '\\' -> escaped = true
                    character == '"' -> quoted = false
                }
            } else {
                when (character) {
                    '"' -> quoted = true
                    '[', '{' -> require(++depth <= 48) { "Project structure is too deep" }
                    ']', '}' -> require(--depth >= 0) { "Invalid project structure" }
                }
            }
        }
    }
}

internal fun ByteArray.strictUtf8(): String =
    Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
        .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(this)).toString()

internal fun InputStream.readBounded(limit: Long): ByteArray =
    ByteArrayOutputStream().also { copyBounded(limit, it) }.toByteArray()

internal fun InputStream.copyBounded(
    limit: Long,
    destination: OutputStream? = null,
    consume: ((ByteArray, Int) -> Unit)? = null,
): Long {
    val buffer = ByteArray(64 * 1024)
    var total = 0L
    while (true) {
        val count = read(buffer)
        if (count < 0) return total
        total += count
        require(total <= limit) { "Input exceeds the allowed size" }
        destination?.write(buffer, 0, count)
        consume?.invoke(buffer, count)
    }
}

internal fun InputStream.sha256(cancel: () -> Unit = {}): String {
    val hash = MessageDigest.getInstance("SHA-256")
    copyBounded(MAX_ASSET_BYTES) { bytes, size ->
        cancel()
        hash.update(bytes, 0, size)
    }
    return hash.digest().hex()
}

internal fun ByteArray.hex(): String = buildString(size * 2) {
    for (byte in this@hex) {
        val unsigned = byte.toInt() and 0xff
        append("0123456789abcdef"[unsigned shr 4])
        append("0123456789abcdef"[unsigned and 15])
    }
}
