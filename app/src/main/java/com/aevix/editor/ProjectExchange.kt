package com.aevix.editor

import java.io.File
import java.io.FileOutputStream
import java.io.FilterOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.io.RandomAccessFile
import java.io.StringReader
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.security.MessageDigest
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream
import javax.xml.parsers.SAXParserFactory
import kotlinx.serialization.Serializable
import org.xml.sax.Attributes
import org.xml.sax.InputSource
import org.xml.sax.SAXException
import org.xml.sax.SAXParseException
import org.xml.sax.helpers.DefaultHandler

data class ImportReport(
    val scene: Scene?,
    val supported: Int,
    val unsupported: Int,
    val diagnostics: List<String>,
    val originalXml: String? = null,
) {
    val requiresConfirmation: Boolean get() = scene != null && unsupported > 0
}

class ProjectExchange(private val store: ProjectStore) {
    fun readJson(input: InputStream): Scene = SceneJson.read(input)

    fun writeJson(scene: Scene, output: OutputStream) {
        output.write(SceneJson.encode(scene))
    }

    fun writePackage(
        scene: Scene,
        output: OutputStream,
        includeMedia: Boolean = true,
        previewPng: ByteArray? = null,
        cancel: () -> Unit = {},
    ) {
        cancel()
        val project = SceneJson.encode(scene)
        val referenced = scene.assetDigests()
        require(referenced.size <= 128) { "Project references too many media files" }
        previewPng?.let(::validatePreview)
        val assets = if (includeMedia) referenced.map { digest ->
            cancel()
            val file = store.assetFile(digest)
            require(Files.isRegularFile(file.toPath(), NOFOLLOW_LINKS)) {
                "Missing media $digest. Relink it or export without media."
            }
            val size = file.length()
            require(size <= MAX_ASSET_BYTES && file.inputStream().buffered().use { it.sha256(cancel) } == digest) {
                "Media $digest does not match its saved content hash"
            }
            BundleAsset(digest, size)
        } else emptyList()
        val manifest = BundleManifest(
            schema = 1,
            projectId = scene.id,
            projectSha256 = project.inputStream().sha256(),
            assets = assets,
            omittedAssets = if (includeMedia) emptyList() else referenced,
            previewSha256 = previewPng?.inputStream()?.sha256(),
        )
        val manifestBytes = SceneJson.codec.encodeToString(manifest).toByteArray(Charsets.UTF_8)
        require(manifestBytes.size + project.size + (previewPng?.size ?: 0) + assets.sumOf { it.bytes } <= MAX_BUNDLE_CONTENT) {
            "Project and media exceed the package size limit"
        }
        val wrapper = object : FilterOutputStream(output) {
            override fun write(bytes: ByteArray, offset: Int, length: Int) = out.write(bytes, offset, length)
            override fun close() = flush()
        }
        ZipOutputStream(wrapper).use { zip ->
            zip.add(MANIFEST) { zip.write(manifestBytes) }
            zip.add(PROJECT) { zip.write(project) }
            previewPng?.let { zip.add(PREVIEW) { zip.write(it) } }
            for (asset in assets) {
                cancel()
                zip.add("assets/${asset.digest}") {
                    val copied = store.assetFile(asset.digest).inputStream().buffered().use { input ->
                        input.copyBounded(asset.bytes, zip) { _, _ -> cancel() }
                    }
                    require(copied == asset.bytes) { "Media changed during package export" }
                }
            }
        }
    }

    fun readPackage(input: InputStream): Scene {
        val archive = store.temporaryFile()
        val staged = mutableMapOf<String, File>()
        try {
            archive.outputStream().buffered().use { input.copyBounded(MAX_BUNDLE_ARCHIVE, it) }
            val directory = readBundleDirectory(archive)
            ZipFile(archive).use { zip ->
                fun <T> readEntry(name: String, limit: Long, consume: (InputStream) -> T): T {
                    val indexed = requireNotNull(directory[name]) { "Missing package entry $name" }
                    require(indexed.inflated <= limit) { "Package entry $name exceeds its size limit" }
                    val entry = requireNotNull(zip.getEntry(name)) { "Invalid package entry $name" }
                    require(entry.size == indexed.inflated && entry.crc == indexed.crc) { "Invalid ZIP metadata for $name" }
                    return zip.getInputStream(entry).buffered().use(consume)
                }
                fun readBytes(name: String, limit: Long): ByteArray = readEntry(name, limit) { inputStream ->
                    inputStream.readBounded(directory.getValue(name).inflated).also { bytes ->
                        val expected = directory.getValue(name)
                        require(bytes.size.toLong() == expected.inflated && CRC32().apply { update(bytes) }.value == expected.crc) {
                            "Damaged ZIP entry $name"
                        }
                    }
                }
                val raw = readBytes(MANIFEST, MAX_MANIFEST_BYTES).strictUtf8()
                val manifest = SceneJson.codec.decodeFromString<BundleManifest>(raw)
                require(manifest.schema == 1 && isId(manifest.projectId) && isDigest(manifest.projectSha256)) {
                    "Unsupported or invalid package manifest"
                }
                val declared = manifest.assets.map { it.digest } + manifest.omittedAssets
                require(declared.size <= 128 && declared.distinct().size == declared.size && declared.all(::isDigest)) {
                    "Invalid or duplicate media hashes in the manifest"
                }
                val listed = buildSet {
                    addAll(manifest.assets.map { "assets/${it.digest}" })
                    add(MANIFEST)
                    add(PROJECT)
                    if (manifest.previewSha256 != null) add(PREVIEW)
                }
                require(directory.keys == listed) { "Package entries differ from the manifest" }
                val project = readBytes(PROJECT, MAX_PROJECT_BYTES)
                require(project.inputStream().sha256() == manifest.projectSha256) { "Project content hash mismatch" }
                val scene = SceneJson.decode(project)
                require(scene.id == manifest.projectId && scene.assetDigests().toSet() == declared.toSet()) {
                    "Package manifest does not match the project"
                }
                manifest.previewSha256?.let { digest ->
                    val preview = readBytes(PREVIEW, MAX_PREVIEW_BYTES)
                    require(preview.inputStream().sha256() == digest) { "Preview content hash mismatch" }
                    validatePreview(preview)
                }
                for (asset in manifest.assets) {
                    val name = "assets/${asset.digest}"
                    val expected = directory.getValue(name)
                    require(asset.bytes in 0..MAX_ASSET_BYTES && expected.inflated == asset.bytes) {
                        "Invalid size for media ${asset.digest}"
                    }
                    val temporary = store.temporaryFile().also { staged[asset.digest] = it }
                    val crc = CRC32()
                    val hash = MessageDigest.getInstance("SHA-256")
                    val written = FileOutputStream(temporary).use { file ->
                        readEntry(name, MAX_ASSET_BYTES) { stream ->
                            stream.copyBounded(asset.bytes, file) { buffer, size ->
                                crc.update(buffer, 0, size)
                                hash.update(buffer, 0, size)
                            }
                        }.also { file.fd.sync() }
                    }
                    require(written == asset.bytes && crc.value == expected.crc && hash.digest().hex() == asset.digest) {
                        "Media content hash mismatch for ${asset.digest}"
                    }
                }
                staged.forEach { (digest, file) -> store.publishAsset(file, digest) }
                return scene
            }
        } finally {
            staged.values.forEach { it.delete() }
            archive.delete()
        }
    }

    fun writeXml(scene: Scene, output: OutputStream) {
        val project = SceneJson.encode(scene).strictUtf8().replace("]]>", "]]]]><![CDATA[>")
        val envelope = """<?xml version="1.0" encoding="UTF-8"?>
            |<aevix-scene version="1">
            |  <project encoding="json"><![CDATA[$project]]></project>
            |</aevix-scene>
            |""".trimMargin()
        val bytes = envelope.toByteArray(Charsets.UTF_8)
        require(bytes.size.toLong() <= MAX_XML_BYTES) { "Project exceeds the XML size limit" }
        output.write(bytes)
    }

    /**
     * Counts one recognized editable project payload as supported and one occurrence of an
     * extension, extra attribute or foreign document as unsupported. Entire extension subtrees
     * are one occurrence because their original bytes are retained together.
     */
    fun readXml(input: InputStream): ImportReport {
        val original = input.readBounded(MAX_XML_BYTES).strictUtf8()
        val root = openXml(original)
        if (root.namespace.isNotEmpty() || root.name != "aevix-scene") {
            return unsupportedXml(original, "No authorized mapping for XML root <${root.name}>")
        }
        if (root.attrs["version"] != "1") {
            return unsupportedXml(original, "Unsupported Aevix XML version ${root.attrs["version"] ?: "(absent)"}")
        }
        val projects = root.children.filter { it.namespace.isEmpty() && it.name == "project" }
        val project = projects.singleOrNull()
            ?: return unsupportedXml(original, "Aevix XML needs exactly one <project> payload")
        if (project.attrs["encoding"] != "json") {
            return unsupportedXml(original, "Unsupported Aevix XML project encoding ${project.attrs["encoding"] ?: "(absent)"}")
        }

        val findings = buildList {
            root.attrs.keys.filterNot { it == "version" }.forEach { add("Unknown attribute @$it on <aevix-scene>") }
            root.children.filterNot { it === project }.forEach { add("Unknown element <${it.name}> inside <aevix-scene>") }
            if (root.text.isNotBlank()) add("Unexpected text inside <aevix-scene>")
            project.attrs.keys.filterNot { it == "encoding" }.forEach { add("Unknown attribute @$it on <project>") }
            project.children.forEach { add("Unknown element <${it.name}> inside <project>") }
        }
        val parsed = SceneJson.decode(project.text.toString().trim().toByteArray(Charsets.UTF_8))
        if (findings.isEmpty()) return ImportReport(parsed, 1, 0, emptyList())
        require(original.length <= MAX_RETAINED_XML) { "XML extensions exceed the original-content retention limit" }
        val report = findings.take(127).map { it.take(512) }.toMutableList()
        if (report.size < findings.size) report.add("${findings.size - report.size} additional unsupported occurrences are in the retained XML.")
        val scene = parsed.copy(
            sourceXml = original,
            diagnostics = (report + parsed.diagnostics).take(128),
        ).validated()
        return ImportReport(scene, 1, findings.size, report, original)
    }

    private fun unsupportedXml(original: String, reason: String): ImportReport {
        require(original.length <= MAX_RETAINED_XML) { "Unsupported XML exceeds the original-content retention limit" }
        return ImportReport(null, 0, 1, listOf(reason.take(512)), original)
    }
}

@Serializable
private data class BundleManifest(
    val schema: Int,
    val projectId: String,
    val projectSha256: String,
    val assets: List<BundleAsset>,
    val omittedAssets: List<String> = emptyList(),
    val previewSha256: String? = null,
)

@Serializable
private data class BundleAsset(
    val digest: String,
    val bytes: Long,
    val provenance: String = "user-provided",
    val license: String? = null,
)

private fun Scene.assetDigests() = buildSet {
    for (layer in layers) {
        layer.asset?.let(::add)
        if (layer.kind == Kind.TEXT && isDigest(layer.font)) add(layer.font)
    }
}.sorted()

private fun ZipOutputStream.add(name: String, write: () -> Unit) {
    putNextEntry(ZipEntry(name))
    write()
    closeEntry()
}

private const val PROJECT = "project.json"
private const val MANIFEST = "manifest.json"
private const val PREVIEW = "preview.png"
private const val MAX_MANIFEST_BYTES = 64L * 1024
private const val MAX_PREVIEW_BYTES = 2L * 1024 * 1024
private const val MAX_BUNDLE_CONTENT = 256L * 1024 * 1024
private const val MAX_BUNDLE_ARCHIVE = MAX_BUNDLE_CONTENT + 2L * 1024 * 1024
private const val MAX_XML_BYTES = MAX_PROJECT_BYTES + 256L * 1024
private const val MAX_RETAINED_XML = 1_000_000

private fun validatePreview(png: ByteArray) {
    require(png.size.toLong() in 33..MAX_PREVIEW_BYTES) { "Invalid package preview size" }
    val header = ByteBuffer.wrap(png, 8, 25)
    val signature = byteArrayOf(0x89.toByte(), 0x50, 0x4e, 0x47, 13, 10, 26, 10)
    require(png.copyOfRange(0, 8).contentEquals(signature) && header.int == 13 && header.int == 0x49484452 &&
        header.int in 1..512 && header.int in 1..512
    ) { "Expected a PNG preview with dimensions up to 512 × 512" }
    require(CRC32().apply { update(png, 12, 17) }.value == ByteBuffer.wrap(png).getInt(29).toLong() and 0xffffffffL) {
        "Damaged PNG preview header"
    }
}

private data class BundleEntry(
    val inflated: Long,
    val compressed: Long,
    val crc: Long,
    val offset: Long,
    val flags: Int,
    val method: Int,
)

// Only the native flat ZIP layout is accepted. Check both directory and local headers before
// opening entries so an alternate path, duplicate, symlink or overlapping record is rejected.
private fun readBundleDirectory(archive: File): Map<String, BundleEntry> = RandomAccessFile(archive, "r").use { file ->
    val endBytes = minOf(65_557L, file.length()).toInt()
    val tailOffset = file.length() - endBytes
    val tail = file.record(tailOffset, endBytes)
    val end = (endBytes - 22 downTo 0).firstOrNull {
        tail.getInt(it) == 0x06054b50 && it + 22 + tail.unsignedShort(it + 20) == endBytes
    } ?: throw IllegalArgumentException("Incomplete or invalid ZIP package")
    val count = tail.unsignedShort(end + 10)
    val directorySize = tail.unsignedInt(end + 12)
    val directoryStart = tail.unsignedInt(end + 16)
    require(tail.unsignedShort(end + 4) == 0 && tail.unsignedShort(end + 6) == 0 &&
        tail.unsignedShort(end + 8) == count && count in 2..131 &&
        directoryStart + directorySize == tailOffset + end
    ) { "Unsupported ZIP directory" }
    var pointer = directoryStart
    var total = 0L
    val entries = mutableMapOf<String, BundleEntry>()
    repeat(count) {
        val header = file.record(pointer, 46)
        require(header.getInt(0) == 0x02014b50 && header.unsignedShort(34) == 0) { "Invalid ZIP directory record" }
        val nameLength = header.unsignedShort(28)
        val flags = header.unsignedShort(8)
        val method = header.unsignedShort(10)
        val attributes = header.unsignedInt(38)
        val objectType = (attributes ushr 28).toInt()
        require(nameLength in 1..71 && flags and 0x080e == flags && method in setOf(0, 8) &&
            (objectType == 0 || objectType == 8) && attributes and 0x18 == 0L
        ) { "Unsupported ZIP entry type" }
        val name = file.record(pointer + 46, nameLength).array().strictUtf8()
        require(name in setOf(MANIFEST, PROJECT, PREVIEW) || name.startsWith("assets/") && isDigest(name.substring(7))) {
            "Unsafe or unsupported ZIP path: ${name.take(71)}"
        }
        val entry = BundleEntry(
            header.unsignedInt(24), header.unsignedInt(20), header.unsignedInt(16),
            header.unsignedInt(42), flags, method,
        )
        total += entry.inflated
        require(total <= MAX_BUNDLE_CONTENT && entry.inflated <= MAX_ASSET_BYTES && entry.compressed <= MAX_BUNDLE_ARCHIVE) {
            "ZIP package exceeds its unpacked size limit"
        }
        require(entries.put(name, entry) == null) { "Duplicate ZIP path $name" }
        pointer += 46L + nameLength + header.unsignedShort(30) + header.unsignedShort(32)
        require(pointer <= directoryStart + directorySize) { "Invalid ZIP directory lengths" }
    }
    require(pointer == directoryStart + directorySize) { "Invalid ZIP directory size" }
    pointer = 0L
    entries.entries.sortedBy { it.value.offset }.forEach { (name, entry) ->
        require(entry.offset == pointer) { "ZIP entries overlap or contain an unlisted record" }
        val header = file.record(pointer, 30)
        require(header.getInt(0) == 0x04034b50 && header.unsignedShort(6) == entry.flags &&
            header.unsignedShort(8) == entry.method && header.unsignedShort(26) == name.length &&
            file.record(pointer + 30, name.length).array().strictUtf8() == name
        ) { "Mismatched local ZIP header for $name" }
        pointer += 30L + name.length + header.unsignedShort(28) + entry.compressed
        require(pointer <= directoryStart) { "ZIP entry extends past its data area" }
        if (entry.flags and 8 != 0) {
            val first = file.record(pointer, 4).getInt(0)
            if (first == 0x08074b50) pointer += 4L
            val descriptor = file.record(pointer, 12)
            require(matches(descriptor, 0, entry)) { "Invalid ZIP data descriptor for $name" }
            pointer += 12
        } else {
            require(matches(header, 14, entry)) { "Invalid ZIP sizes for $name" }
        }
    }
    require(pointer == directoryStart) { "ZIP package contains unexpected bytes after entries" }
    entries
}

private fun matches(buffer: ByteBuffer, offset: Int, entry: BundleEntry) =
    buffer.unsignedInt(offset) == entry.crc && buffer.unsignedInt(offset + 4) == entry.compressed &&
        buffer.unsignedInt(offset + 8) == entry.inflated

private fun RandomAccessFile.record(offset: Long, size: Int): ByteBuffer {
    require(offset in 0..length() && size.toLong() <= length() - offset) { "Truncated ZIP package" }
    val bytes = ByteArray(size)
    seek(offset)
    readFully(bytes)
    return ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
}

private fun ByteBuffer.unsignedShort(offset: Int) = getShort(offset).toInt() and 0xffff
private fun ByteBuffer.unsignedInt(offset: Int) = getInt(offset).toLong() and 0xffffffffL

internal class XmlNode(
    val namespace: String,
    val name: String,
    val attrs: Map<String, String>,
) {
    val children = mutableListOf<XmlNode>()
    val text = StringBuilder()
}

// The input is strictly UTF-8 and DTD/entity declarations are refused before the parser runs.
// Factory controls and the resolver are additional layers across JVM and Android SAX providers.
internal fun openXml(source: String): XmlNode {
    var position = 0
    while (true) {
        val markup = source.indexOf("<!", position)
        if (markup < 0) break
        val terminator = when {
            source.startsWith("<!--", markup) -> "-->"
            source.startsWith("<![CDATA[", markup) -> "]]>"
            else -> throw IllegalArgumentException("XML document types and declared entities are forbidden")
        }
        val end = source.indexOf(terminator, markup + 4)
        require(end >= 0) { "Incomplete XML comment or CDATA" }
        position = end + terminator.length
    }
    val factory = SAXParserFactory.newInstance().apply {
        isNamespaceAware = true
        isValidating = false
        runCatching { setFeature("http://apache.org/xml/features/disallow-doctype-decl", true) }
        runCatching { setFeature("http://xml.org/sax/features/external-general-entities", false) }
        runCatching { setFeature("http://xml.org/sax/features/external-parameter-entities", false) }
        runCatching { setFeature("http://apache.org/xml/features/nonvalidating/load-external-dtd", false) }
    }
    val nodes = ArrayDeque<XmlNode>()
    var root: XmlNode? = null
    var count = 0
    val handler = object : DefaultHandler() {
        override fun startElement(uri: String, localName: String, qName: String, attributes: Attributes) {
            require(nodes.size < 24 && ++count <= 2048 && attributes.length <= 64) { "XML structure exceeds import limits" }
            val node = XmlNode(uri, localName.ifEmpty { qName }, buildMap {
                for (i in 0..<attributes.length) put(
                    attributes.getQName(i).ifEmpty { attributes.getLocalName(i) }, attributes.getValue(i),
                )
            })
            val parent = nodes.lastOrNull()
            if (parent == null) root = node else parent.children += node
            nodes.addLast(node)
        }

        override fun characters(ch: CharArray, start: Int, length: Int) {
            nodes.lastOrNull()?.text?.append(ch, start, length)
        }

        override fun endElement(uri: String, localName: String, qName: String) {
            nodes.removeLast()
        }

        override fun error(e: SAXParseException) = throw e
        override fun fatalError(e: SAXParseException) = throw e
        override fun resolveEntity(publicId: String?, systemId: String?): InputSource =
            throw SAXException("External XML entities are forbidden")
    }
    try {
        factory.newSAXParser().parse(InputSource(StringReader(source.removePrefix("\uFEFF"))), handler)
    } catch (bad: SAXException) {
        throw IllegalArgumentException("Invalid XML: ${bad.message}", bad)
    }
    return requireNotNull(root) { "Empty XML document" }
}
