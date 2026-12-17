package com.mushussubabylon.gitdropuploader

import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.security.DigestOutputStream
import java.security.MessageDigest
import java.util.zip.Deflater
import java.util.zip.DeflaterOutputStream

// ---------------------------------------------------------------------------
// The pieces of a Git push (what GitHub Desktop and `git push` do), written without any Android
// classes so they can be unit tested on a normal JVM and checked against the real `git` binary:
//
//   * object ids and the binary formats of trees and commits
//   * the pack format: ONE compressed stream that carries every new file, tree and commit
//   * pkt-line framing and the two answers of the smart-HTTP protocol (ref list, push report)
//
// Compared with the REST API this removes the Base64 overhead (+33%), compresses text, and needs a
// single request for thousands of files instead of one request per 100 files.
// ---------------------------------------------------------------------------

object GitHex {
    const val ZERO_ID = "0000000000000000000000000000000000000000"
    private const val DIGITS = "0123456789abcdef"

    fun encode(bytes: ByteArray): String {
        val sb = StringBuilder(bytes.size * 2)
        for (b in bytes) {
            val v = b.toInt() and 0xFF
            sb.append(DIGITS[v ushr 4]).append(DIGITS[v and 15])
        }
        return sb.toString()
    }

    fun isId(s: String): Boolean = s.length == 40 && s.all { it in '0'..'9' || it in 'a'..'f' }

    /** 40 hex digits -> 20 raw bytes. */
    fun decode(id: String): ByteArray {
        require(isId(id)) { "not an object id: $id" }
        val out = ByteArray(20)
        for (i in 0 until 20) {
            out[i] = ((DIGITS.indexOf(id[i * 2]) shl 4) or DIGITS.indexOf(id[i * 2 + 1])).toByte()
        }
        return out
    }
}

/** An entry of a tree. [mode] is Git's octal text without leading zeros ("100644", "100755", "40000" ...). */
class GitTreeEntry(val name: String, val mode: String, val sha: String, val size: Long = -1L) {
    val isTree: Boolean get() = mode == GitObjects.MODE_TREE
    val isRegularFile: Boolean get() = mode == GitObjects.MODE_FILE || mode == GitObjects.MODE_EXEC
}

object GitObjects {
    const val MODE_TREE = "40000"
    const val MODE_FILE = "100644"
    const val MODE_EXEC = "100755"

    const val TYPE_COMMIT = 1
    const val TYPE_TREE = 2
    const val TYPE_BLOB = 3

    /** Id of an object: SHA-1("<type> <size>\0" + content). */
    fun id(type: String, content: ByteArray): String {
        val md = MessageDigest.getInstance("SHA-1")
        md.update("$type ${content.size}\u0000".toByteArray(Charsets.US_ASCII))
        md.update(content)
        return GitHex.encode(md.digest())
    }

    /**
     * The binary form of a tree. Git sorts entries by name as raw bytes, and sorts a folder as if its
     * name ended with "/" (so "a.b" comes before the folder "a"). Getting this wrong makes the server
     * reject the push, so it is covered by a test against real git.
     */
    fun serializeTree(entries: Collection<GitTreeEntry>): ByteArray {
        class Keyed(val entry: GitTreeEntry, val name: ByteArray, val key: ByteArray)

        val keyed = entries.map {
            val nb = it.name.toByteArray(Charsets.UTF_8)
            Keyed(it, nb, if (it.isTree) nb + '/'.code.toByte() else nb)
        }
        val sorted = keyed.sortedWith { a, b -> compareUnsigned(a.key, b.key) }
        val out = ByteArrayOutputStream()
        for (k in sorted) {
            out.write(k.entry.mode.toByteArray(Charsets.US_ASCII))
            out.write(' '.code)
            out.write(k.name)
            out.write(0)
            out.write(GitHex.decode(k.entry.sha))
        }
        return out.toByteArray()
    }

    private fun compareUnsigned(a: ByteArray, b: ByteArray): Int {
        val n = minOf(a.size, b.size)
        for (i in 0 until n) {
            val d = (a[i].toInt() and 0xFF) - (b[i].toInt() and 0xFF)
            if (d != 0) return d
        }
        return a.size - b.size
    }

    /** The bytes of a commit object. [parent] is null for the first commit of a repository. */
    fun commit(
        tree: String,
        parent: String?,
        name: String,
        email: String,
        whenSec: Long,
        tzOffsetMinutes: Int,
        message: String
    ): ByteArray {
        val abs = Math.abs(tzOffsetMinutes)
        val tz = (if (tzOffsetMinutes < 0) "-" else "+") + (abs / 60).toString().padStart(2, '0') +
            (abs % 60).toString().padStart(2, '0')
        val who = "${cleanIdent(name).ifEmpty { "GitDrop" }} <${cleanIdent(email)}> $whenSec $tz"
        val sb = StringBuilder()
        sb.append("tree ").append(tree).append('\n')
        if (parent != null) sb.append("parent ").append(parent).append('\n')
        sb.append("author ").append(who).append('\n')
        sb.append("committer ").append(who).append("\n\n")
        val msg = message.replace("\u0000", "")
        sb.append(msg)
        if (!msg.endsWith("\n")) sb.append('\n')
        return sb.toString().toByteArray(Charsets.UTF_8)
    }

    private fun cleanIdent(s: String): String =
        s.filter { it != '<' && it != '>' && it != '\n' && it != '\r' && it != '\u0000' }.trim()
}

// ----- the folders of a branch, and what a new commit changes in them ------------------------

/** A file that is added to, or replaced in, the branch. */
class TreeChange(val path: String, val mode: String, val sha: String, val size: Long)

class NewTree(val sha: String, val content: ByteArray)

/** The trees a commit needs, deepest folder first and the root folder last. */
class TreeUpdate internal constructor(
    val trees: List<NewTree>,
    val rootSha: String,
    internal val changedFolders: Map<String, HashMap<String, GitTreeEntry>>
)

/**
 * What is in the folders of the branch that an upload touches (folder path -> entries; "" is the root).
 * Folders that are not in the map do not exist yet. Folders that the upload does not touch are never
 * loaded: their trees are referenced by id and stay exactly as they are.
 */
class TreeModel(private val folders: MutableMap<String, HashMap<String, GitTreeEntry>>) {

    fun entry(path: String): GitTreeEntry? = folders[dirOf(path)]?.get(nameOf(path))

    /** Works out the new trees for [changes] without modifying the model; call [accept] once the push worked. */
    fun plan(changes: List<TreeChange>): TreeUpdate {
        val work = HashMap<String, HashMap<String, GitTreeEntry>>()
        fun folder(path: String) = work.getOrPut(path) { HashMap(folders[path] ?: emptyMap<String, GitTreeEntry>()) }

        val touched = HashSet<String>()
        for (c in changes) {
            val parent = dirOf(c.path)
            val name = nameOf(c.path)
            folder(parent)[name] = GitTreeEntry(name, c.mode, c.sha, c.size)
            var d = parent
            while (true) {
                touched.add(d)
                if (d.isEmpty()) break
                d = dirOf(d)
            }
        }
        val order = touched.sortedWith(compareByDescending<String> { depth(it) }.thenBy { it })
        val trees = ArrayList<NewTree>(order.size)
        var rootSha = ""
        for (d in order) {
            val content = GitObjects.serializeTree(folder(d).values)
            val sha = GitObjects.id("tree", content)
            trees.add(NewTree(sha, content))
            if (d.isEmpty()) rootSha = sha
            else {
                val name = nameOf(d)
                folder(dirOf(d))[name] = GitTreeEntry(name, GitObjects.MODE_TREE, sha)
            }
        }
        return TreeUpdate(trees, rootSha, work)
    }

    fun accept(update: TreeUpdate) {
        folders.putAll(update.changedFolders)
    }

    companion object {
        fun dirOf(path: String): String {
            val i = path.lastIndexOf('/')
            return if (i < 0) "" else path.substring(0, i)
        }

        fun nameOf(path: String): String = path.substring(path.lastIndexOf('/') + 1)

        private fun depth(dir: String): Int = if (dir.isEmpty()) 0 else dir.count { it == '/' } + 1
    }
}

// ----- pack file -----------------------------------------------------------------------------

object PackFormat {
    private val INCOMPRESSIBLE = setOf(
        "jpg", "jpeg", "png", "gif", "webp", "heic", "heif", "avif", "mp4", "m4v", "mov", "mkv", "webm", "avi",
        "mp3", "aac", "m4a", "ogg", "opus", "flac", "zip", "gz", "tgz", "bz2", "xz", "zst", "7z", "rar",
        "apk", "aab", "jar", "aar", "pdf", "woff", "woff2", "docx", "xlsx", "pptx", "odt", "epub"
    )

    /**
     * Compression level for one file. Photos, video, archives and the like are already compressed, so
     * trying again only burns battery; big files use the fastest level so the phone's CPU never becomes
     * the bottleneck; everything else gets zlib's default.
     */
    fun levelFor(path: String, size: Long): Int {
        val dot = path.lastIndexOf('.')
        if (dot >= 0 && path.substring(dot + 1).lowercase() in INCOMPRESSIBLE) return Deflater.NO_COMPRESSION
        return if (size > (8L shl 20)) Deflater.BEST_SPEED else Deflater.DEFAULT_COMPRESSION
    }
}

/**
 * Writes a version-2 pack: "PACK", the object count, every object as a header plus a zlib stream, and a
 * SHA-1 of everything before it. All objects are stored whole (no deltas), which every server accepts.
 * The caller must write exactly [objectCount] objects, each id only once, then call [finish].
 */
class PackWriter(private val target: OutputStream, private val objectCount: Int) {
    private val md = MessageDigest.getInstance("SHA-1")
    private val out = DigestOutputStream(target, md)
    private val deflater = Deflater(Deflater.DEFAULT_COMPRESSION)
    private val head = ByteArray(16)
    private val buf = ByteArray(64 * 1024)
    private var written = 0

    init {
        out.write("PACK".toByteArray(Charsets.US_ASCII))
        writeInt(2)
        writeInt(objectCount)
    }

    private fun writeInt(v: Int) {
        out.write(byteArrayOf((v ushr 24).toByte(), (v ushr 16).toByte(), (v ushr 8).toByte(), v.toByte()))
    }

    /** Object header: type in bits 4-6 of the first byte, then the size as a little-endian base-128 number. */
    private fun writeHeader(type: Int, size: Long) {
        var first = (type shl 4) or (size and 0x0F).toInt()
        var rest = size ushr 4
        var n = 0
        while (rest != 0L) {
            head[n++] = (first or 0x80).toByte()
            first = (rest and 0x7F).toInt()
            rest = rest ushr 7
        }
        head[n++] = first.toByte()
        out.write(head, 0, n)
    }

    /** A small object that is already in memory (a tree or a commit). */
    fun writeObject(type: Int, content: ByteArray) {
        count()
        writeHeader(type, content.size.toLong())
        deflater.reset()
        deflater.setLevel(Deflater.DEFAULT_COMPRESSION)
        val z = DeflaterOutputStream(out, deflater, 32 * 1024)
        z.write(content)
        z.finish()
    }

    /**
     * A file, streamed from disk straight into the compressor. Its id is computed again on the way, and
     * if it no longer matches [expectedId] the file changed after it was checked: that is reported as a
     * [LocalIoException] (never retried) rather than sending a pack that the server would reject.
     */
    fun writeBlob(file: UploadFile, expectedId: String, progress: (Int) -> Unit) {
        count()
        writeHeader(GitObjects.TYPE_BLOB, file.size)
        deflater.reset()
        deflater.setLevel(PackFormat.levelFor(file.path, file.size))
        val z = DeflaterOutputStream(out, deflater, 32 * 1024)
        val check = MessageDigest.getInstance("SHA-1")
        check.update("blob ${file.size}\u0000".toByteArray(Charsets.US_ASCII))

        val input: InputStream = try {
            file.open()
        } catch (e: IOException) {
            throw LocalIoException(file.path, e)
        } catch (e: RuntimeException) {
            throw LocalIoException(file.path, e)
        }
        var total = 0L
        try {
            while (true) {
                val n = try {
                    input.read(buf)
                } catch (e: IOException) {
                    throw LocalIoException(file.path, e)
                }
                if (n < 0) break
                total += n
                if (total > file.size) throw LocalIoException(file.path, IOException("file grew while uploading"))
                check.update(buf, 0, n)
                z.write(buf, 0, n)
                progress(n)
            }
        } finally {
            try {
                input.close()
            } catch (_: Exception) {
            }
        }
        if (total != file.size) throw LocalIoException(file.path, IOException("file shrank while uploading"))
        if (GitHex.encode(check.digest()) != expectedId) {
            throw LocalIoException(file.path, IOException("file changed while uploading"))
        }
        z.finish()
    }

    /** Writes the trailing checksum. Does not close the stream. */
    fun finish() {
        check(written == objectCount) { "pack announced $objectCount objects but got $written" }
        out.flush()
        target.write(md.digest())
        deflater.end()
    }

    private fun count() {
        check(written < objectCount) { "more objects than announced ($objectCount)" }
        written++
    }
}

// ----- pkt-line framing and the smart-HTTP answers -------------------------------------------

object GitPkt {
    val FLUSH: ByteArray = "0000".toByteArray(Charsets.US_ASCII)

    fun encode(data: ByteArray): ByteArray {
        val len = data.size + 4
        require(len <= 65520) { "packet too long" }
        // Locale.ROOT: the app runs in Arabic/Persian too, and the length field must always be plain ASCII hex.
        return String.format(java.util.Locale.ROOT, "%04x", len).toByteArray(Charsets.US_ASCII) + data
    }

    /** Splits a stream of packets into their payloads; a flush packet ("0000") comes out as null. */
    fun split(bytes: ByteArray): List<ByteArray?> {
        val out = ArrayList<ByteArray?>()
        var i = 0
        while (i < bytes.size) {
            if (i + 4 > bytes.size) throw IOException("truncated packet header")
            val len = try {
                String(bytes, i, 4, Charsets.US_ASCII).toInt(16)
            } catch (e: NumberFormatException) {
                throw IOException("bad packet header")
            }
            if (len == 0) {
                out.add(null)
                i += 4
                continue
            }
            if (len < 4 || i + len > bytes.size) throw IOException("bad packet length")
            out.add(bytes.copyOfRange(i + 4, i + len))
            i += len
        }
        return out
    }
}

/** The answer to `GET info/refs?service=git-receive-pack`: current refs and what the server can do. */
class RefAdvert(val refs: Map<String, String>, val capabilities: Set<String>) {
    /** True for a repository that has no ref at all. */
    val empty: Boolean get() = refs.isEmpty()

    companion object {
        fun parse(bytes: ByteArray): RefAdvert {
            val packets = GitPkt.split(bytes)
            var i = 0
            val first = packets.firstOrNull()
            if (first != null && String(first, Charsets.UTF_8).startsWith("# service=")) {
                i++
                if (i < packets.size && packets[i] == null) i++
            }
            val refs = LinkedHashMap<String, String>()
            val caps = HashSet<String>()
            while (i < packets.size) {
                val p = packets[i++] ?: break
                var line = String(p, Charsets.UTF_8).trimEnd('\n')
                if (line.startsWith("ERR ")) throw IOException(line)
                val nul = line.indexOf('\u0000')
                if (nul >= 0) {
                    caps.addAll(line.substring(nul + 1).split(' ').filter { it.isNotEmpty() })
                    line = line.substring(0, nul)
                }
                if (line.length < 42 || line[40] != ' ') throw IOException("bad ref line")
                val id = line.substring(0, 40)
                val name = line.substring(41)
                if (!GitHex.isId(id)) throw IOException("bad ref line")
                if (name == "capabilities^{}") continue // marks a repository without refs
                refs[name] = id
            }
            return RefAdvert(refs, caps)
        }
    }
}

/** The server's verdict on a push (the "report-status" capability). */
class PushReport(
    val unpackOk: Boolean,
    val unpackMessage: String,
    /** ref -> null when it was updated, otherwise the reason it was refused. */
    val refs: Map<String, String?>
) {
    fun accepted(ref: String): Boolean = unpackOk && refs.containsKey(ref) && refs[ref] == null

    companion object {
        fun parse(bytes: ByteArray): PushReport {
            var unpackOk = false
            var unpackMessage = ""
            var sawUnpack = false
            val refs = LinkedHashMap<String, String?>()
            for (p in GitPkt.split(bytes)) {
                if (p == null) break
                val line = String(p, Charsets.UTF_8).trimEnd('\n')
                when {
                    line.startsWith("unpack ") -> {
                        sawUnpack = true
                        unpackMessage = line.substring(7)
                        unpackOk = unpackMessage == "ok"
                    }
                    line.startsWith("ok ") -> refs[line.substring(3)] = null
                    line.startsWith("ng ") -> {
                        val rest = line.substring(3)
                        val sp = rest.indexOf(' ')
                        if (sp < 0) refs[rest] = "rejected" else refs[rest.substring(0, sp)] = rest.substring(sp + 1)
                    }
                    line.startsWith("ERR ") -> throw IOException(line)
                }
            }
            if (!sawUnpack) throw IOException("no push report in the answer")
            return PushReport(unpackOk, unpackMessage, refs)
        }
    }
}

/** The body of `POST git-receive-pack`: one command line, a flush packet, then the pack. Sent chunked. */
class GitPushBody(
    private val command: ByteArray,
    private val writePack: (OutputStream, (Int) -> Unit) -> Unit
) : RequestBody {
    override val length: Long get() = -1L
    override val contentType: String get() = "application/x-git-receive-pack-request"

    override fun writeTo(out: OutputStream, progress: (Int) -> Unit) {
        val buffered = BufferedOutputStream(out, 64 * 1024)
        buffered.write(command)
        buffered.write(GitPkt.FLUSH)
        writePack(buffered, progress)
        buffered.flush()
    }
}
