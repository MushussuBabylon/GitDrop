package com.mushussubabylon.gitdropuploader

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.security.MessageDigest
import java.util.zip.Inflater

class GitPushTest {

    private fun entry(name: String, mode: String = "100644", sha: String = "ce013625030ba8dba906f756967f9e9ca394464a") =
        GitTreeEntry(name, mode, sha)

    /** Names in the order they appear in a serialized tree. */
    private fun namesIn(tree: ByteArray): List<String> {
        val names = ArrayList<String>()
        var i = 0
        while (i < tree.size) {
            val sp = tree.indexOf(' '.code.toByte(), i)
            val nul = tree.indexOf(0.toByte(), sp)
            names.add(String(tree, sp + 1, nul - sp - 1, Charsets.UTF_8))
            i = nul + 1 + 20
        }
        return names
    }

    private fun ByteArray.indexOf(b: Byte, from: Int): Int {
        for (i in from until size) if (this[i] == b) return i
        return -1
    }

    @Test
    fun objectIdsMatchGit() {
        // `echo hello | git hash-object --stdin` and the well-known empty tree
        assertEquals("ce013625030ba8dba906f756967f9e9ca394464a", GitObjects.id("blob", "hello\n".toByteArray()))
        assertEquals("e69de29bb2d1d6434b8b29ae775ad8c2e48c5391", GitObjects.id("blob", ByteArray(0)))
        assertEquals("4b825dc642cb6eb9a060e54bf8d69288fbee4904", GitObjects.id("tree", GitObjects.serializeTree(emptyList())))
    }

    @Test
    fun treesAreSortedTheWayGitSortsThem() {
        // A folder sorts as if its name ended in "/": "a-b" < "a.b" < folder "a" < "a0"
        val tree = GitObjects.serializeTree(
            listOf(entry("a0"), entry("a", GitObjects.MODE_TREE), entry("a.b"), entry("a-b"), entry("B"))
        )
        assertEquals(listOf("B", "a-b", "a.b", "a", "a0"), namesIn(tree))
    }

    @Test
    fun folderModeIsWrittenWithoutLeadingZero() {
        val tree = GitObjects.serializeTree(listOf(entry("d", GitObjects.MODE_TREE)))
        assertTrue(String(tree, 0, 8, Charsets.US_ASCII).startsWith("40000 d"))
    }

    @Test
    fun commitHasGitsLayout() {
        val c = String(
            GitObjects.commit(
                "4b825dc642cb6eb9a060e54bf8d69288fbee4904", "ce013625030ba8dba906f756967f9e9ca394464a",
                "A <B>", "1+me@users.noreply.github.com", 1700000000L, -150, "hello"
            ),
            Charsets.UTF_8
        )
        assertEquals(
            "tree 4b825dc642cb6eb9a060e54bf8d69288fbee4904\n" +
                "parent ce013625030ba8dba906f756967f9e9ca394464a\n" +
                "author A B <1+me@users.noreply.github.com> 1700000000 -0230\n" +
                "committer A B <1+me@users.noreply.github.com> 1700000000 -0230\n\nhello\n",
            c
        )
        // first commit of a repository: no parent line
        assertFalse(
            String(GitObjects.commit("4b825dc642cb6eb9a060e54bf8d69288fbee4904", null, "n", "e@x", 1L, 0, "m"), Charsets.UTF_8)
                .contains("parent")
        )
    }

    @Test
    fun planKeepsUntouchedFoldersAndRebuildsTheWayUp() {
        val untouched = "1111111111111111111111111111111111111111"
        val model = TreeModel(
            hashMapOf(
                "" to hashMapOf(
                    "keep" to GitTreeEntry("keep", GitObjects.MODE_TREE, untouched),
                    "src" to GitTreeEntry("src", GitObjects.MODE_TREE, "2222222222222222222222222222222222222222")
                ),
                "src" to hashMapOf("old.txt" to entry("old.txt"))
            )
        )
        val blob = "3333333333333333333333333333333333333333"
        val update = model.plan(listOf(TreeChange("src/deep/new.txt", GitObjects.MODE_FILE, blob, 3)))
        // new trees: src/deep, src, root (deepest first); "keep" is only referenced, never rewritten
        assertEquals(3, update.trees.size)
        assertEquals(update.rootSha, update.trees.last().sha)
        val root = namesIn(update.trees.last().content)
        assertEquals(listOf("keep", "src"), root)
        assertTrue(GitHex.encode(update.trees.last().content).contains(untouched))
        // planning does not change the model until it is accepted
        assertEquals(null, model.entry("src/deep/new.txt"))
        model.accept(update)
        assertEquals(blob, model.entry("src/deep/new.txt")?.sha)
        assertEquals("old.txt", model.entry("src/old.txt")?.name)
    }

    @Test
    fun pktLinesRoundTrip() {
        assertEquals("000ahello\n", String(GitPkt.encode("hello\n".toByteArray())))
        val parts = GitPkt.split("000ahello\n0000000bworld!\n".toByteArray())
        assertEquals(3, parts.size)
        assertEquals("hello\n", String(parts[0]!!))
        assertEquals(null, parts[1])
        assertEquals("world!\n", String(parts[2]!!))
    }

    @Test(expected = IOException::class)
    fun truncatedPacketsAreRejected() {
        GitPkt.split("00ffshort".toByteArray())
    }

    @Test
    fun readsTheRefAdvertisement() {
        val id1 = "a".repeat(40)
        val id2 = "b".repeat(40)
        val body = GitPkt.encode("# service=git-receive-pack\n".toByteArray()) + GitPkt.FLUSH +
            GitPkt.encode("$id1 refs/heads/main\u0000report-status delete-refs agent=git/2.4\n".toByteArray()) +
            GitPkt.encode("$id2 refs/heads/dev\n".toByteArray()) + GitPkt.FLUSH
        val adv = RefAdvert.parse(body)
        assertEquals(id1, adv.refs["refs/heads/main"])
        assertEquals(id2, adv.refs["refs/heads/dev"])
        assertTrue("report-status" in adv.capabilities)
        assertFalse(adv.empty)
    }

    @Test
    fun anEmptyRepositoryAdvertisesNoRefs() {
        val body = GitPkt.encode("# service=git-receive-pack\n".toByteArray()) + GitPkt.FLUSH +
            GitPkt.encode("${GitHex.ZERO_ID} capabilities^{}\u0000report-status\n".toByteArray()) + GitPkt.FLUSH
        val adv = RefAdvert.parse(body)
        assertTrue(adv.empty)
        assertTrue("report-status" in adv.capabilities)
    }

    @Test
    fun readsThePushReport() {
        val ok = PushReport.parse(
            GitPkt.encode("unpack ok\n".toByteArray()) + GitPkt.encode("ok refs/heads/main\n".toByteArray()) + GitPkt.FLUSH
        )
        assertTrue(ok.accepted("refs/heads/main"))

        val refused = PushReport.parse(
            GitPkt.encode("unpack ok\n".toByteArray()) +
                GitPkt.encode("ng refs/heads/main protected branch\n".toByteArray()) + GitPkt.FLUSH
        )
        assertFalse(refused.accepted("refs/heads/main"))
        assertEquals("protected branch", refused.refs["refs/heads/main"])

        assertFalse(
            PushReport.parse(GitPkt.encode("unpack index-pack abnormal exit\n".toByteArray()) + GitPkt.FLUSH).accepted("x")
        )
    }

    @Test(expected = IOException::class)
    fun anAnswerWithoutAReportIsAnError() {
        PushReport.parse(GitPkt.FLUSH)
    }

    @Test
    fun theLevelDependsOnWhatIsInTheFile() {
        assertEquals(java.util.zip.Deflater.NO_COMPRESSION, PackFormat.levelFor("DCIM/IMG_1.JPG", 100))
        assertEquals(java.util.zip.Deflater.NO_COMPRESSION, PackFormat.levelFor("a/b.zip", 100))
        assertEquals(java.util.zip.Deflater.DEFAULT_COMPRESSION, PackFormat.levelFor("src/App.kt", 1000))
        assertEquals(java.util.zip.Deflater.BEST_SPEED, PackFormat.levelFor("data.csv", 50L shl 20))
    }

    // ----- the pack itself, read back without git ------------------------------------------

    private class PackObj(val type: Int, val content: ByteArray)

    /** A tiny pack reader: checks the checksum and inflates every object. */
    private fun readPack(pack: ByteArray): List<PackObj> {
        val body = pack.copyOfRange(0, pack.size - 20)
        assertArrayEquals(MessageDigest.getInstance("SHA-1").digest(body), pack.copyOfRange(pack.size - 20, pack.size))
        assertEquals("PACK", String(pack, 0, 4, Charsets.US_ASCII))
        fun int(at: Int) = ((pack[at].toInt() and 255) shl 24) or ((pack[at + 1].toInt() and 255) shl 16) or
            ((pack[at + 2].toInt() and 255) shl 8) or (pack[at + 3].toInt() and 255)
        assertEquals(2, int(4))
        val count = int(8)
        var pos = 12
        val out = ArrayList<PackObj>()
        repeat(count) {
            var b = pack[pos++].toInt() and 255
            val type = (b shr 4) and 7
            var size = (b and 15).toLong()
            var shift = 4
            while (b and 0x80 != 0) {
                b = pack[pos++].toInt() and 255
                size = size or ((b and 0x7F).toLong() shl shift)
                shift += 7
            }
            val inf = Inflater()
            inf.setInput(pack, pos, pack.size - 20 - pos)
            // one spare byte, and run until the stream ends: an empty file still has a zlib stream to consume
            val data = ByteArray(size.toInt() + 1)
            var got = 0
            while (!inf.finished()) {
                val n = inf.inflate(data, got, data.size - got)
                if (n == 0 && inf.needsInput()) break
                got += n
            }
            assertTrue(inf.finished())
            assertEquals(size.toInt(), got)
            pos += inf.totalIn.toInt()
            inf.end()
            out.add(PackObj(type, data.copyOf(size.toInt())))
        }
        assertEquals(pack.size - 20, pos)
        return out
    }

    @Test
    fun aPackReadsBackExactly() {
        val text = "some text ".repeat(500).toByteArray()
        val photo = ByteArray(5000) { (it * 31 + 7).toByte() }
        val files = listOf(
            Pair(UploadFile("a.txt", text.size.toLong()) { ByteArrayInputStream(text) }, GitObjects.id("blob", text)),
            Pair(UploadFile("p.jpg", photo.size.toLong()) { ByteArrayInputStream(photo) }, GitObjects.id("blob", photo)),
            Pair(UploadFile("empty", 0L) { ByteArrayInputStream(ByteArray(0)) }, GitObjects.id("blob", ByteArray(0)))
        )
        val tree = GitObjects.serializeTree(listOf(entry("a.txt", sha = files[0].second)))
        val commit = "tree x\n".toByteArray()

        val bos = ByteArrayOutputStream()
        val w = PackWriter(bos, 5)
        var progress = 0
        for ((f, id) in files) w.writeBlob(f, id) { progress += it }
        w.writeObject(GitObjects.TYPE_TREE, tree)
        w.writeObject(GitObjects.TYPE_COMMIT, commit)
        w.finish()

        assertEquals(text.size + photo.size, progress)
        val objs = readPack(bos.toByteArray())
        assertEquals(listOf(3, 3, 3, 2, 1), objs.map { it.type })
        assertArrayEquals(text, objs[0].content)
        assertArrayEquals(photo, objs[1].content)
        assertEquals(0, objs[2].content.size)
        assertArrayEquals(tree, objs[3].content)
        assertArrayEquals(commit, objs[4].content)
    }

    @Test(expected = LocalIoException::class)
    fun aFileThatChangedAfterTheCheckIsNotSent() {
        val a = "first version".toByteArray()
        val b = "other version".toByteArray() // same length, different bytes
        val f = UploadFile("x.txt", a.size.toLong()) { ByteArrayInputStream(b) }
        PackWriter(ByteArrayOutputStream(), 1).writeBlob(f, GitObjects.id("blob", a)) {}
    }

    @Test(expected = LocalIoException::class)
    fun aFileThatShrankIsNotSent() {
        val f = UploadFile("x.txt", 10L) { ByteArrayInputStream(ByteArray(4)) }
        PackWriter(ByteArrayOutputStream(), 1).writeBlob(f, GitHex.ZERO_ID) {}
    }

    @Test
    fun headersCarryBigSizes() {
        // a 3 MB "file": the size field needs several continuation bytes
        val big = ByteArray(3_000_000) { (it % 7).toByte() }
        val f = UploadFile("big.bin", big.size.toLong()) { ByteArrayInputStream(big) }
        val bos = ByteArrayOutputStream()
        val w = PackWriter(bos, 1)
        w.writeBlob(f, GitObjects.id("blob", big)) {}
        w.finish()
        assertArrayEquals(big, readPack(bos.toByteArray())[0].content)
    }
}
