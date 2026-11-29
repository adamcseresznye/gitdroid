package dev.gitdroid

import org.eclipse.jgit.api.Git
import org.eclipse.jgit.dircache.DirCache
import org.eclipse.jgit.dircache.DirCacheCheckout
import org.eclipse.jgit.dircache.DirCacheEntry
import org.eclipse.jgit.lib.CommitBuilder
import org.eclipse.jgit.lib.Constants
import org.eclipse.jgit.lib.FileMode
import org.eclipse.jgit.lib.NullProgressMonitor
import org.eclipse.jgit.lib.ObjectId
import org.eclipse.jgit.lib.ObjectInserter
import org.eclipse.jgit.lib.PersonIdent
import org.eclipse.jgit.lib.ProgressMonitor
import org.eclipse.jgit.lib.Repository
import org.eclipse.jgit.merge.MergeAlgorithm
import org.eclipse.jgit.merge.MergeChunk
import org.eclipse.jgit.diff.RawText
import org.eclipse.jgit.diff.RawTextComparator
import org.eclipse.jgit.revwalk.RevCommit
import org.eclipse.jgit.revwalk.RevWalk
import org.eclipse.jgit.revwalk.filter.RevFilter
import org.eclipse.jgit.storage.file.FileRepositoryBuilder
import org.eclipse.jgit.submodule.SubmoduleWalk
import org.eclipse.jgit.transport.CredentialsProvider
import org.eclipse.jgit.transport.RefSpec
import org.eclipse.jgit.transport.RemoteRefUpdate
import org.eclipse.jgit.transport.Transport
import org.eclipse.jgit.transport.URIish
import org.eclipse.jgit.treewalk.TreeWalk
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

const val MAX_FILE_BYTES = 100L * 1024 * 1024

class SyncError(message: String) : Exception(message)

/** The folder lost many files; the caller must confirm before they are deleted on GitHub. */
class NeedsConfirm(val deletions: Int) : Exception("$deletions deleted files need confirmation")

data class SyncResult(
    val conflictCopies: List<String>,
    val skippedLarge: List<String>,
    val pulled: Boolean,
    val pushed: Boolean,
)

private data class Entry(val mode: FileMode, val id: ObjectId)

/**
 * Two-way sync of one branch. [gitDir] must be app-private: its config is trusted, and other apps can
 * write to [workDir]. For the same reason the remote is always [url], never one read from config.
 */
class RepoSync(
    private val gitDir: File,
    private val workDir: File,
    private val url: String,
    private val branch: String,
    private val credentials: CredentialsProvider? = null,
    private val monitor: ProgressMonitor = NullProgressMonitor.INSTANCE,
) {
    private val localRef = Constants.R_HEADS + branch
    private val trackingRef = "refs/remotes/origin/$branch"

    fun sync(who: PersonIdent, allowedDeletions: Int = 0): SyncResult {
        // A missing or unreadable folder must never look like "every file was deleted".
        if (workDir.list() == null) throw SyncError("Folder is missing or unreadable: $workDir")
        open().use { repo ->
            val skipped = commitLocal(repo, who, allowedDeletions)
            val copies = mutableListOf<String>()
            var pulled = false
            repeat(3) {
                fetch(repo)
                val head = repo.resolve(localRef)
                val remote = repo.resolve(trackingRef)
                if (remote == null) {
                    if (repo.refDatabase.getRefsByPrefix("refs/remotes/origin/").isNotEmpty()) {
                        throw SyncError("Branch '$branch' no longer exists on GitHub")
                    }
                    if (head == null) return SyncResult(copies, skipped, pulled, false)
                } else {
                    val target = merge(repo, who, head, remote, copies)
                    if (target != null) {
                        apply(repo, head, target)
                        pulled = true
                    }
                    if (repo.resolve(localRef) == remote) return SyncResult(copies, skipped, pulled, false)
                }
                if (push(repo)) return SyncResult(copies, skipped, pulled, true)
            }
            throw SyncError("GitHub kept changing during the sync. Try again.")
        }
    }

    private fun open(): Repository {
        // Only one sync runs at a time, so any lock file is left over from a killed run.
        gitDir.walk().filter { it.isFile && it.name.endsWith(".lock") }.forEach { it.delete() }
        val repo = FileRepositoryBuilder().setGitDir(gitDir).setWorkTree(workDir).build()
        if (!File(gitDir, "config").exists()) {
            repo.create(false)
            // JGit may leave a pointer to the private git dir in the user's folder; nothing needs it.
            File(workDir, Constants.DOT_GIT).takeIf { it.isFile }?.delete()
        }
        repo.config.apply {
            // Android shared storage has no exec bits or symlinks.
            setBoolean("core", null, "filemode", false)
            setBoolean("core", null, "symlinks", false)
            setBoolean("core", null, "autocrlf", false)
            setInt("gc", null, "auto", 0)
            save()
        }
        repo.updateRef(Constants.HEAD).link(localRef)
        return repo
    }

    /** Commits every change in the folder. Returns the files left out for being too large. */
    private fun commitLocal(repo: Repository, who: PersonIdent, allowedDeletions: Int): List<String> {
        val git = Git(repo)
        fun status() = git.status().setIgnoreSubmodules(SubmoduleWalk.IgnoreSubmoduleMode.ALL).call()

        val index = repo.readDirCache()
        val entries = (0 until index.entryCount).map { index.getEntry(it) }
        val submodules = entries.filter { it.fileMode == FileMode.GITLINK }.map { it.pathString }.toSet()
        val before = status()
        val deleted = (before.missing + before.removed) - submodules
        val many = deleted.size > 10 || (deleted.size > 1 && deleted.size * 2 >= entries.size)
        if (many && deleted.size > allowedDeletions) throw NeedsConfirm(deleted.size)

        val (large, changed) = ((before.untracked + before.modified) - submodules)
            .partition { File(workDir, it).length() > MAX_FILE_BYTES }
        // Removals first: a file that became a folder (or the reverse) cannot be added over its old entry.
        val missing = before.missing - submodules
        if (missing.isNotEmpty()) git.rm().setCached(true).apply { missing.forEach { addFilepattern(it) } }.call()
        if (changed.isNotEmpty()) git.add().apply { changed.forEach { addFilepattern(it) } }.call()

        val staged = status()
        if (staged.added.isNotEmpty() || staged.changed.isNotEmpty() || staged.removed.isNotEmpty()) {
            git.commit().setAuthor(who).setCommitter(who).setMessage(message()).setSign(false).call()
        }
        return large.sorted()
    }

    private fun message() = "Sync from phone, " + SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).format(Date())

    private fun transport(repo: Repository) = Transport.open(repo, URIish(url)).also {
        it.credentialsProvider = credentials
        it.timeout = 60
    }

    private fun fetch(repo: Repository) {
        transport(repo).use {
            it.isRemoveDeletedRefs = true
            it.fetch(monitor, listOf(RefSpec("+refs/heads/*:refs/remotes/origin/*")))
        }
    }

    /** False when GitHub moved on since the fetch, so the caller should fetch and merge again. */
    private fun push(repo: Repository): Boolean {
        val update = RemoteRefUpdate(repo, localRef, localRef, false, null, null)
        transport(repo).use { it.push(monitor, listOf(update)) }
        return when (update.status) {
            RemoteRefUpdate.Status.OK, RemoteRefUpdate.Status.UP_TO_DATE -> true
            RemoteRefUpdate.Status.REJECTED_NONFASTFORWARD, RemoteRefUpdate.Status.REJECTED_REMOTE_CHANGED -> false
            else -> throw SyncError("Push rejected: ${update.message ?: update.status}")
        }
    }

    /** The commit the folder should move to, or null when local already contains [remoteId]. */
    private fun merge(
        repo: Repository,
        who: PersonIdent,
        headId: ObjectId?,
        remoteId: ObjectId,
        copies: MutableList<String>,
    ): RevCommit? = RevWalk(repo).use { walk ->
        val theirs = walk.parseCommit(remoteId)
        if (headId == null) return theirs
        val ours = walk.parseCommit(headId)
        if (walk.isMergedInto(theirs, ours)) return null
        if (walk.isMergedInto(ours, theirs)) return theirs
        validate(repo, theirs)

        walk.reset()
        walk.revFilter = RevFilter.MERGE_BASE
        walk.markStart(walk.parseCommit(headId))
        walk.markStart(walk.parseCommit(remoteId))
        val base = walk.next()?.let { walk.parseCommit(it) }

        val found = mutableListOf<String>()
        repo.newObjectInserter().use { inserter ->
            val files = mergeFiles(repo, inserter, read(repo, base), read(repo, ours), read(repo, theirs), found)
            val cache = DirCache.newInCore()
            val builder = cache.builder()
            files.forEach { (path, entry) ->
                builder.add(DirCacheEntry(path).apply { fileMode = entry.mode; setObjectId(entry.id) })
            }
            builder.finish()
            val tree = cache.writeTree(inserter)
            // Nothing of ours survives that GitHub doesn't already have: no merge commit needed.
            if (tree == theirs.tree.id) return theirs
            val commit = CommitBuilder().apply {
                setTreeId(tree)
                setParentIds(ours, theirs)
                author = who
                committer = who
                message = message()
            }
            val id = inserter.insert(commit)
            inserter.flush()
            copies += found
            walk.reset()
            walk.parseCommit(id)
        }
    }

    private fun read(repo: Repository, commit: RevCommit?): Map<String, Entry> {
        if (commit == null) return emptyMap()
        val files = LinkedHashMap<String, Entry>()
        RevWalk(repo).use { walk ->
            TreeWalk(repo).use { tree ->
                tree.addTree(walk.parseCommit(commit).tree)
                tree.isRecursive = true
                while (tree.next()) files[tree.pathString] = Entry(tree.getFileMode(0), tree.getObjectId(0))
            }
        }
        return files
    }

    /**
     * Three-way merge. Where both sides changed a text file, the edits are merged line by line when
     * they do not overlap. Otherwise (overlapping edits, binary or added/deleted files, mode changes)
     * GitHub's version keeps the name and the phone's is stored beside it. Phone paths that clash with GitHub's (file against folder, or
     * names differing only in case, which shared storage cannot hold) are renamed the same way.
     */
    private fun mergeFiles(
        repo: Repository,
        inserter: ObjectInserter,
        base: Map<String, Entry>,
        ours: Map<String, Entry>,
        theirs: Map<String, Entry>,
        copies: MutableList<String>,
    ): Map<String, Entry> {
        val keep = LinkedHashMap<String, Entry>()
        val phoneOnly = mutableListOf<Pair<String, Entry>>()
        val conflicts = mutableListOf<Pair<String, Entry>>()
        for (path in base.keys + ours.keys + theirs.keys) {
            val b = base[path]
            val o = ours[path]
            val t = theirs[path]
            val winner = when {
                o == t -> o
                o == b -> t
                t == b -> o
                else -> lineMerge(repo, inserter, b, o, t) ?: t.also { if (o != null) conflicts += path to o }
            } ?: continue
            if (t != null) keep[path] = winner else phoneOnly += path to winner
        }

        // lower-case path -> (exact spelling, is a folder)
        val taken = HashMap<String, Pair<String, Boolean>>()
        fun claim(path: String) {
            val parts = path.split('/')
            for (i in parts.indices) {
                val prefix = parts.subList(0, i + 1).joinToString("/")
                taken[prefix.lowercase()] = prefix to (i < parts.lastIndex)
            }
        }
        keep.keys.forEach(::claim)

        fun place(path: String, entry: Entry, isConflict: Boolean) {
            val parts = path.split('/')
            var placed = ""
            for ((i, name) in parts.withIndex()) {
                val leaf = i == parts.lastIndex
                var candidate = placed + name
                var n = if (leaf && isConflict) 1 else 0
                if (n == 1) candidate = placed + copyName(name, 1)
                while (true) {
                    val existing = taken[candidate.lowercase()]
                    if (existing == null || (!leaf && existing == candidate to true)) break
                    candidate = placed + copyName(name, ++n)
                }
                placed = if (leaf) candidate else "$candidate/"
            }
            claim(placed)
            keep[placed] = entry
            if (placed != path) copies += placed
        }
        phoneOnly.forEach { place(it.first, it.second, false) }
        conflicts.forEach { place(it.first, it.second, true) }
        return keep
    }

    /**
     * Both sides' edits to one regular text file, merged line by line. Where they touch the same lines,
     * GitHub's lines are kept followed by the phone's, so nothing is lost and no copy is made. Null
     * for binary files, added/deleted files and mode changes.
     */
    private fun lineMerge(repo: Repository, inserter: ObjectInserter, b: Entry?, o: Entry?, t: Entry?): Entry? {
        if (b == null || o == null || t == null) return null
        val mode = b.mode
        if (o.mode != mode || t.mode != mode) return null
        if (mode != FileMode.REGULAR_FILE && mode != FileMode.EXECUTABLE_FILE) return null
        val bytes = listOf(b, o, t).map { repo.open(it.id, Constants.OBJ_BLOB).bytes }
        if (bytes.any { RawText.isBinary(it) }) return null
        val texts = bytes.map { RawText(it) }
        val result = MergeAlgorithm().merge(RawTextComparator.DEFAULT, texts[0], texts[1], texts[2])
        val out = java.io.ByteArrayOutputStream()
        var noNewline = false
        var phoneSide: MergeChunk? = null
        val ordered = result.flatMap { chunk ->
            when {
                chunk.conflictState == MergeChunk.ConflictState.NO_CONFLICT -> listOf(chunk)
                chunk.sequenceIndex == 1 -> { phoneSide = chunk; emptyList() }
                chunk.sequenceIndex == 2 -> listOfNotNull(chunk, phoneSide).also { phoneSide = null }
                else -> emptyList() // base side of a conflict
            }
        }
        for (chunk in ordered) {
            val text = texts[chunk.sequenceIndex]
            for (i in chunk.begin until chunk.end) {
                text.writeLine(out, i)
                out.write(10) // '\n'
                noNewline = text.isMissingNewlineAtEnd && i == text.size() - 1
            }
        }
        val merged = out.toByteArray().let { if (noNewline) it.copyOf(it.size - 1) else it }
        return Entry(mode, inserter.insert(Constants.OBJ_BLOB, merged))
    }

    private fun copyName(name: String, n: Int): String {
        val dot = name.lastIndexOf('.').takeIf { it > 0 } ?: name.length
        val tag = if (n == 1) " (phone copy)" else " (phone copy $n)"
        return name.substring(0, dot) + tag + name.substring(dot)
    }

    /**
     * Refuses trees that shared storage cannot hold. A partial checkout would otherwise be committed
     * by the next sync as deletions or overwrites.
     */
    private fun validate(repo: Repository, commit: RevCommit) {
        val seen = HashMap<String, String>()
        for (path in read(repo, commit).keys) {
            var prefix = ""
            for (name in path.split('/')) {
                if (name.any { it < ' ' || it in "\"*:<>?\\|" } || name.toByteArray().size > 255) {
                    throw SyncError("This repo has a file name Android cannot store: $path")
                }
                prefix += "/$name"
                val other = seen.put(prefix.lowercase(), prefix)
                if (other != null && other != prefix) {
                    throw SyncError("This repo has names differing only in upper/lower case: ${other.drop(1)} and ${prefix.drop(1)}")
                }
            }
        }
    }

    private fun apply(repo: Repository, headId: ObjectId?, target: RevCommit) {
        validate(repo, target)
        // Git ignores empty folders, but one left where a file now belongs would block the checkout.
        read(repo, target).keys.map { File(workDir, it) }
            .filter { folder -> folder.isDirectory && folder.walk().all { it.isDirectory } }
            .forEach { it.deleteRecursively() }
        val oldTree = headId?.let { id -> RevWalk(repo).use { it.parseCommit(id).tree.id } }
        val cache = repo.lockDirCache()
        try {
            val checkout =
                if (oldTree == null) DirCacheCheckout(repo, cache, target.tree)
                else DirCacheCheckout(repo, oldTree, cache, target.tree)
            checkout.setFailOnConflict(true)
            checkout.setProgressMonitor(monitor)
            checkout.checkout()
        } catch (e: org.eclipse.jgit.errors.CheckoutConflictException) {
            throw SyncError("Local files are in the way (changed during sync, ignored, or too large): ${e.message}")
        } finally {
            cache.unlock()
        }
        val update = repo.updateRef(localRef)
        update.setNewObjectId(target)
        val result = update.forceUpdate()
        if (result.name.startsWith("REJECTED") || result.name.endsWith("FAILURE")) {
            throw SyncError("Could not update the local branch: $result")
        }
    }
}
