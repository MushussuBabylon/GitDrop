package com.mushussubabylon.gitdropuploader

import org.json.JSONException
import java.io.IOException
import java.util.TimeZone

/**
 * The fast path: uploads files the way GitHub Desktop does, with a Git push over HTTPS. Everything new
 * (files, folders, commit) travels in ONE compressed pack per push, so there is no Base64 inflation,
 * no one-second spacing between requests and no 100-files-per-request limit.
 *
 * It is deliberately conservative. A push either updates the branch completely or not at all, so when
 * anything is unusual (an unexpected answer, a rejected push, a file that clashes with a folder, a branch
 * that moved ...) [push] simply returns the files it has not committed, and the REST/GraphQL engine
 * carries on with exactly those files. Nothing is ever force-pushed, deleted or renamed.
 *
 * Commits made this way are authored by the token's owner (GitHub's no-reply address) and are not signed;
 * a branch that requires signed commits refuses them and the other engine, whose commits GitHub signs,
 * takes over.
 */
class GitPusher(
    private val cfg: EngineConfig,
    private val client: GitHubClient,
    private val repo: String,
    private val branch: String,
    private val message: String,
    private val sink: Sink
) {
    interface Sink {
        fun phase(phase: Phase, current: Int, total: Int)

        /** A file is not part of the upload after all (unchanged, unreadable). */
        fun dropped(file: UploadFile, reason: SkipReason)

        /** A push worked: [files] files are now in commit [sha] (whose root tree is [tree]). */
        fun committed(sha: String, tree: String, files: Int)

        fun bytesSent(n: Int)
        fun bytesRolledBack(n: Long)
    }

    private class Who(val login: String, val name: String, val email: String)
    private class Hashed(val file: UploadFile, val sha: String, val mode: String)
    private class Listing(val entries: List<Pair<String, GitTreeEntry>>, val truncated: Boolean)

    /** Files that no push has taken care of yet. */
    private var pending: List<UploadFile> = emptyList()
    private var tip: String? = null
    private var commitsMade = 0

    /**
     * Uploads [files] and returns the ones that still need to be uploaded by the other engine
     * (empty when everything is done). [knownHead] / [knownTree] are what the caller already learned
     * about the branch (null head: the repository has no commit yet).
     */
    fun push(files: List<UploadFile>, knownHead: String?, knownTree: String?): List<UploadFile> {
        pending = files
        try {
            doPush(files, knownHead, knownTree)
            return pending
        } catch (e: UploadCancelled) {
            throw e
        } catch (e: UploadError) {
            if (e.kind == ErrorKind.RATE_LIMIT) throw e
            return pending
        } catch (e: IOException) {
            return pending
        } catch (e: JSONException) {
            return pending
        } catch (e: IllegalArgumentException) {
            return pending
        }
    }

    // ----- driver ----------------------------------------------------------------------------

    private fun doPush(files: List<UploadFile>, knownHead: String?, knownTree: String?) {
        val who = identity() ?: return
        val old = discover(who) ?: return
        val rootTree: String? = when {
            old == GitHex.ZERO_ID -> null
            old == knownHead && knownTree != null -> knownTree
            else -> treeOfCommit(old) ?: return
        }
        val model = loadModel(rootTree, files) ?: return

        tip = if (old == GitHex.ZERO_ID) null else old
        val batches = batches(files)
        for ((i, batch) in batches.withIndex()) {
            val failed = pushBatch(batch, i, batches.size, batches.size > 1, model, who)
            if (failed != null) {
                pending = failed + batches.drop(i + 1).flatten()
                return
            }
            pending = batches.drop(i + 1).flatten()
        }
    }

    // ----- who is pushing, and what the server says -----------------------------------------

    private fun identity(): Who? {
        val r = client.get("/user")
        if (!r.ok) return null
        val j = r.json()
        val login = j.optString("login", "")
        val id = j.optLong("id", 0L)
        if (login.isEmpty() || id <= 0L) return null
        val name = if (j.isNull("name")) "" else j.optString("name", "")
        return Who(login, name.ifEmpty { login }, "$id+$login@users.noreply.github.com")
    }

    /** The commit the branch points to ([GitHex.ZERO_ID] for an empty repository), or null when pushing is not possible. */
    private fun discover(who: Who): String? {
        val res = client.get(
            "/$repo.git/info/refs?service=git-receive-pack",
            CallOptions(git = true, accept = "application/x-git-receive-pack-advertisement", gitUser = who.login)
        )
        if (!res.ok) return null
        val adv = try {
            RefAdvert.parse(res.text.toByteArray(Charsets.UTF_8))
        } catch (e: IOException) {
            return null
        }
        if ("report-status" !in adv.capabilities) return null
        if (adv.capabilities.any { it.startsWith("object-format=") && it != "object-format=sha1" }) return null
        adv.refs["refs/heads/$branch"]?.let { return it }
        return if (adv.empty) GitHex.ZERO_ID else null
    }

    private fun treeOfCommit(sha: String): String? {
        val c = client.get("/repos/$repo/git/commits/$sha")
        if (!c.ok) return null
        return c.json().getJSONObject("tree").getString("sha")
    }

    // ----- what the branch already holds -----------------------------------------------------

    /**
     * Loads the folders that this upload changes. Null when pushing is not safe: a file would have to
     * replace a folder (or the other way round), or a name cannot be stored without risking damage.
     */
    private fun loadModel(rootTree: String?, files: List<UploadFile>): TreeModel? {
        val touched = HashSet<String>()
        touched.add("")
        val filePaths = HashSet<String>()
        for (f in files) {
            filePaths.add(f.path)
            var d = TreeModel.dirOf(f.path)
            while (d.isNotEmpty()) {
                touched.add(d)
                d = TreeModel.dirOf(d)
            }
        }
        // "a" cannot be a file and a folder at the same time.
        for (d in touched) if (d.isNotEmpty() && d in filePaths) return null

        val folders = HashMap<String, HashMap<String, GitTreeEntry>>()
        if (rootTree != null && !fill(folders, rootTree, touched, files)) return null

        for (d in touched) {
            if (d.isEmpty()) continue
            val e = folders[TreeModel.dirOf(d)]?.get(TreeModel.nameOf(d))
            if (e != null && !e.isTree) return null // a file is in the way of a new folder
        }
        for (p in filePaths) {
            val e = folders[TreeModel.dirOf(p)]?.get(TreeModel.nameOf(p))
            if (e != null && e.isTree) return null // a folder is in the way of a new file
        }
        return TreeModel(folders)
    }

    private fun join(dir: String, name: String) = if (dir.isEmpty()) name else "$dir/$name"

    private fun commonDir(files: List<UploadFile>): List<String> {
        var common: List<String>? = null
        for (f in files) {
            val dir = f.path.split('/').dropLast(1)
            common = if (common == null) dir else common.zip(dir).takeWhile { it.first == it.second }.map { it.first }
            if (common.isEmpty()) break
        }
        return common ?: emptyList()
    }

    private fun fill(
        folders: HashMap<String, HashMap<String, GitTreeEntry>>,
        rootTree: String,
        touched: Set<String>,
        files: List<UploadFile>
    ): Boolean {
        // Walk down to the folder that holds every file, listing each folder on the way.
        var cur = rootTree
        var curPath = ""
        for (seg in commonDir(files)) {
            val list = fetchTree(cur, false) ?: return false
            if (list.truncated) return false
            folders[curPath] = toMap(list)
            val e = folders[curPath]!![seg] ?: return true // the folder is new: nothing below it to load
            if (!e.isTree) return true // the caller reports the clash
            cur = e.sha
            curPath = join(curPath, seg)
        }

        // One recursive listing of that folder gives every file and subfolder below it.
        val rec = try {
            fetchTree(cur, true)
        } catch (e: ResponseTooLarge) {
            null
        }
        if (rec != null && !rec.truncated) {
            for ((rel, entry) in rec.entries) {
                val sub = TreeModel.dirOf(rel)
                val parent = if (sub.isEmpty()) curPath else join(curPath, sub)
                if (parent in touched) folders.getOrPut(parent) { HashMap() }[entry.name] = entry
            }
            return true
        }

        // Too big for one listing: fetch only the folders that change, one by one, as long as that stays cheap.
        val below = touched.filter { it == curPath || (curPath.isEmpty() && it.isNotEmpty()) || it.startsWith("$curPath/") }
            .sortedBy { if (it.isEmpty()) 0 else it.count { c -> c == '/' } + 1 }
        val ids = HashMap<String, String>()
        ids[curPath] = cur
        var fetches = 0
        for (d in below) {
            val id = ids[d] ?: continue // this folder does not exist yet
            if (++fetches > cfg.pushMaxFolderFetches) return false
            val list = fetchTree(id, false) ?: return false
            if (list.truncated) return false
            val map = toMap(list)
            folders[d] = map
            for (e in map.values) if (e.isTree) ids[join(d, e.name)] = e.sha
        }
        return true
    }

    private fun toMap(l: Listing): HashMap<String, GitTreeEntry> {
        val m = HashMap<String, GitTreeEntry>(l.entries.size * 2)
        for ((_, e) in l.entries) m[e.name] = e
        return m
    }

    private fun fetchTree(sha: String, recursive: Boolean): Listing? {
        val opts = if (recursive) CallOptions(maxResponseBytes = cfg.maxRemoteIndexBytes) else CallOptions()
        val r = client.get("/repos/$repo/git/trees/$sha" + if (recursive) "?recursive=1" else "", opts)
        if (!r.ok) return null
        val j = r.json()
        val arr = j.optJSONArray("tree") ?: return null
        val out = ArrayList<Pair<String, GitTreeEntry>>(arr.length())
        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            val path = o.getString("path")
            // A name that is not valid text would be written back damaged: leave such a repository to the other engine.
            if (path.indexOf('\uFFFD') >= 0) return null
            val sha1 = o.getString("sha")
            if (!GitHex.isId(sha1)) return null
            val mode = o.getString("mode").trimStart('0')
            out.add(Pair(path, GitTreeEntry(TreeModel.nameOf(path), mode, sha1, o.optLong("size", -1L))))
        }
        return Listing(out, j.optBoolean("truncated", false))
    }

    // ----- pushing ---------------------------------------------------------------------------

    private fun batches(files: List<UploadFile>): List<List<UploadFile>> {
        val out = ArrayList<List<UploadFile>>()
        var cur = ArrayList<UploadFile>()
        var bytes = 0L
        for (f in files) {
            if (cur.isNotEmpty() && (cur.size >= cfg.pushMaxFiles || bytes + f.size > cfg.pushMaxBytes)) {
                out.add(cur)
                cur = ArrayList()
                bytes = 0
            }
            cur.add(f)
            bytes += f.size
        }
        if (cur.isNotEmpty()) out.add(cur)
        return out
    }

    /**
     * Commits one batch. Returns null when the batch is dealt with (pushed, or nothing in it needed to be),
     * or the files of the batch that are still to be uploaded when the push did not work.
     */
    private fun pushBatch(
        batch: List<UploadFile>,
        index: Int,
        total: Int,
        multi: Boolean,
        model: TreeModel,
        who: Who
    ): List<UploadFile>? {
        // 1. Read every file once to learn its Git id; files that are already up to date are left out.
        sink.phase(Phase.COMPARING, 0, batch.size)
        val hashed = ArrayList<Hashed>(batch.size)
        for ((i, f) in batch.withIndex()) {
            client.checkCancelled()
            val sha = try {
                f.open().use { GitHash.blobSha(f.size, it) }
            } catch (e: UploadCancelled) {
                throw e
            } catch (e: Exception) {
                sink.dropped(f, SkipReason.UNREADABLE)
                continue
            }
            val existing = model.entry(f.path)
            if (cfg.dedupe && existing != null && existing.isRegularFile && existing.sha == sha) {
                sink.dropped(f, SkipReason.UNCHANGED)
                continue
            }
            // An existing file keeps its mode (100755 = executable); anything else becomes a plain file.
            val mode = if (existing != null && existing.isRegularFile) existing.mode else GitObjects.MODE_FILE
            hashed.add(Hashed(f, sha, mode))
            if ((i + 1) % 25 == 0) sink.phase(Phase.COMPARING, i + 1, batch.size)
        }
        if (hashed.isEmpty()) return null

        var restarts = 0
        while (true) {
            client.checkCancelled()
            sink.phase(Phase.UPLOADING, index + 1, total)

            // 2. The new trees and the commit, computed here: their ids are known before anything is sent.
            val update = model.plan(hashed.map { TreeChange(it.file.path, it.mode, it.sha, it.file.size) })
            val nowMs = System.currentTimeMillis()
            val commitBytes = GitObjects.commit(
                update.rootSha, tip, who.name, who.email, nowMs / 1000,
                TimeZone.getDefault().getOffset(nowMs) / 60000, headline(multi)
            )
            val commitId = GitObjects.id("commit", commitBytes)

            // 3. Every object once, even when two files have the same content.
            val blobs = LinkedHashMap<String, Hashed>()
            for (h in hashed) blobs.putIfAbsent(h.sha, h)
            val trees = LinkedHashMap<String, NewTree>()
            for (t in update.trees) trees.putIfAbsent(t.sha, t)
            val objectCount = blobs.size + trees.size + 1

            val ref = "refs/heads/$branch"
            val command = GitPkt.encode(
                "${tip ?: GitHex.ZERO_ID} $commitId $ref\u0000 report-status agent=gitdrop/1.0".toByteArray(Charsets.UTF_8)
            )
            val body = GitPushBody(command) { out, progress ->
                val pack = PackWriter(out, objectCount)
                for (h in blobs.values) pack.writeBlob(h.file, h.sha, progress)
                for (t in trees.values) pack.writeObject(GitObjects.TYPE_TREE, t.content)
                pack.writeObject(GitObjects.TYPE_COMMIT, commitBytes)
                pack.finish()
            }

            var confirmed = false
            // Progress that was counted for this attempt and not yet taken back (the HTTP layer takes it back
            // itself when the request fails, but not when GitHub answers 200 and refuses the push in the body).
            var counted = 0L
            try {
                val res = client.post(
                    "/$repo.git/git-receive-pack", body,
                    CallOptions(
                        git = true, accept = "application/x-git-receive-pack-result", gitUser = who.login,
                        retryTransient = false,
                        onBytes = { counted += it; sink.bytesSent(it) },
                        onRollback = { counted -= it; sink.bytesRolledBack(it) }
                    )
                )
                if (res.ok) {
                    confirmed = try {
                        PushReport.parse(res.text.toByteArray(Charsets.UTF_8)).accepted(ref)
                    } catch (e: IOException) {
                        false
                    }
                }
            } catch (e: UploadCancelled) {
                throw e
            } catch (e: LocalIoException) {
                // A file could not be read (or changed) while it was being sent. Nothing was applied: leave it out and start over.
                val bad = hashed.firstOrNull { it.file.path == e.path } ?: return hashed.map { it.file }
                hashed.remove(bad)
                sink.dropped(bad.file, SkipReason.UNREADABLE)
                restarts++
                if (hashed.isEmpty()) return null
                if (restarts > MAX_RESTARTS) return hashed.map { it.file }
                continue
            } catch (e: UploadError) {
                if (e.kind == ErrorKind.RATE_LIMIT) throw e
            } catch (e: IOException) {
                // The connection broke: the branch may or may not have moved. Look before deciding.
            }

            if (confirmed || branchPointsTo(commitId)) {
                model.accept(update)
                tip = commitId
                commitsMade++
                sink.committed(commitId, update.rootSha, hashed.size)
                return null
            }
            if (counted > 0) sink.bytesRolledBack(counted)
            return hashed.map { it.file }
        }
    }

    /** True when GitHub reports [commitId] as the head of the branch (a push whose answer got lost still counts). */
    private fun branchPointsTo(commitId: String): Boolean {
        return try {
            val r = client.get("/repos/$repo/git/ref/heads/${GitHubClient.encodePath(branch)}")
            r.ok && r.json().getJSONObject("object").getString("sha") == commitId
        } catch (e: UploadCancelled) {
            throw e
        } catch (e: UploadError) {
            if (e.kind == ErrorKind.RATE_LIMIT) throw e
            false
        } catch (e: Exception) {
            false
        }
    }

    /** First line of the commit message, numbered when the upload needs several pushes. */
    private fun headline(multi: Boolean): String {
        val (h, body) = Uploader.splitMessage(message)
        val head = if (multi || commitsMade > 0) "$h (part ${commitsMade + 1})" else h
        return if (body == null) head else "$head\n\n$body"
    }

    private companion object {
        const val MAX_RESTARTS = 5
    }
}
