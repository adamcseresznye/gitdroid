package dev.gitdroid

import org.eclipse.jgit.lib.CommitBuilder
import org.eclipse.jgit.lib.Constants
import org.eclipse.jgit.lib.FileMode
import org.eclipse.jgit.lib.PersonIdent
import org.eclipse.jgit.lib.TreeFormatter
import org.eclipse.jgit.storage.file.FileRepositoryBuilder
import java.io.File
import java.io.RandomAccessFile
import kotlin.system.exitProcess

/**
 * Runs the sync engine on the device against a local bare "remote". See test-on-phone.ps1.
 * args: <scratch dir on shared storage> <private scratch dir>
 */
fun main(args: Array<String>) {
    try {
        selfTest(File(args[0]), File(args[1]))
        println("SELFTEST PASSED")
        exitProcess(0)
    } catch (e: Throwable) {
        e.printStackTrace()
        println("SELFTEST FAILED")
        exitProcess(1)
    }
}

private fun selfTest(shared: File, private: File) {
    shared.deleteRecursively()
    private.deleteRecursively()
    check(shared.mkdirs() && private.mkdirs()) { "cannot create scratch dirs" }
    System.setProperty("user.home", private.path)

    val remoteDir = File(private, "remote.git")
    val remote = FileRepositoryBuilder().setGitDir(remoteDir).setBare().build()
    remote.create(true)
    remote.updateRef(Constants.HEAD).link("refs/heads/main")
    val who = PersonIdent("Test", "test@example.invalid")

    class Device(name: String) {
        val dir = File(shared, name).apply { mkdirs() }
        private val engine = RepoSync(File(private, "$name.git"), dir, remoteDir.path, "main")
        fun sync(allowed: Int = 0) = engine.sync(who, allowed)
        fun write(path: String, text: String) = File(dir, path).apply { parentFile!!.mkdirs() }.writeText(text)
        fun read(path: String) = File(dir, path).takeIf { it.isFile }?.readText()
        fun delete(path: String) = check(File(dir, path).delete()) { "delete $path" }
        fun names() = dir.walk().filter { it.isFile }.map { it.relativeTo(dir).path }.toSortedSet()
    }

    fun <T> expect(label: String, actual: T, wanted: T) {
        check(actual == wanted) { "$label: expected $wanted, got $actual" }
        println("ok  $label")
    }

    val phone = Device("phone")
    val laptop = Device("laptop")

    expect("empty remote, empty folder", phone.sync().pushed, false)
    (1..6).forEach { phone.write("keep$it.txt", "keep $it") }
    phone.write("notes.md", "one")
    phone.write("sub dir/é ü.txt", "unicode")
    File(phone.dir, "blob.bin").writeBytes(ByteArray(4096) { it.toByte() })
    expect("first push", phone.sync().pushed, true)
    laptop.sync()
    expect("clone has same files", laptop.names(), phone.names())
    expect("binary intact", File(laptop.dir, "blob.bin").readBytes().contentEquals(ByteArray(4096) { it.toByte() }), true)
    expect("idle sync changes nothing", phone.sync().let { it.pushed || it.pulled }, false)

    laptop.write("keep1.txt", "laptop edit")
    laptop.sync()
    phone.write("keep2.txt", "phone edit")
    val merged = phone.sync()
    expect("separate edits make no copies", merged.conflictCopies, emptyList<String>())
    expect("remote edit arrived", phone.read("keep1.txt"), "laptop edit")
    laptop.sync()
    expect("phone edit arrived", laptop.read("keep2.txt"), "phone edit")

    phone.write("lines.txt", "a\nb\nc\nd\n")
    phone.write("tail.txt", "x\ny\nz")
    phone.sync()
    laptop.sync()
    phone.write("lines.txt", "A\nb\nc\nd\n")
    phone.write("tail.txt", "X\ny\nz")
    laptop.write("lines.txt", "a\nb\nC\nd\n")
    laptop.write("tail.txt", "x\ny\nZ")
    laptop.sync()
    expect("line merge makes no copies", phone.sync().conflictCopies, emptyList<String>())
    expect("line merge keeps both edits", phone.read("lines.txt"), "A\nb\nC\nd\n")
    expect("line merge without trailing newline is byte-exact", phone.read("tail.txt"), "X\ny\nZ")
    laptop.sync()
    expect("merged file reaches the other side", laptop.read("lines.txt"), "A\nb\nC\nd\n")
    expect("merged no-newline file reaches the other side", laptop.read("tail.txt"), "X\ny\nZ")

    laptop.write("notes.md", "from laptop")
    laptop.sync()
    phone.write("notes.md", "from phone")
    expect("same-line edits make no copy", phone.sync().conflictCopies, emptyList<String>())
    expect("same-line edits keep both, GitHub first", phone.read("notes.md"), "from laptop\nfrom phone")
    laptop.sync()
    expect("both edits reach the other side", laptop.read("notes.md"), "from laptop\nfrom phone")

    phone.write("end.md", "top\nlast")
    phone.sync()
    laptop.sync()
    laptop.write("end.md", "top\nlast\nPC edit\n")
    laptop.sync()
    phone.write("end.md", "top\nlast\nphone edit")
    expect("both appends make no copy", phone.sync().conflictCopies, emptyList<String>())
    expect("both appends kept", phone.read("end.md"), "top\nlast\nPC edit\nphone edit")

    laptop.write("notes.bin", "laptop\u0000")
    laptop.sync()
    phone.sync()
    laptop.write("notes.bin", "from laptop\u0000")
    laptop.sync()
    phone.write("notes.bin", "from phone\u0000")
    expect("binary conflict reported", phone.sync().conflictCopies, listOf("notes (phone copy).bin"))
    expect("GitHub keeps the name", phone.read("notes.bin"), "from laptop\u0000")
    expect("phone version kept", phone.read("notes (phone copy).bin"), "from phone\u0000")
    laptop.sync()
    expect("copy reaches the other side", laptop.read("notes (phone copy).bin"), "from phone\u0000")

    laptop.delete("keep3.txt")
    laptop.write("keep4.txt", "laptop keeps")
    laptop.sync()
    phone.write("keep3.txt", "edited while deleted")
    phone.delete("keep4.txt")
    phone.sync()
    expect("edit of a deleted file survives as copy", phone.read("keep3 (phone copy).txt"), "edited while deleted")
    expect("edit beats a phone delete", phone.read("keep4.txt"), "laptop keeps")

    laptop.sync()
    laptop.write("Case.txt", "laptop upper")
    laptop.write("clash", "laptop file")
    laptop.sync()
    phone.write("case.txt", "phone lower")
    phone.write("clash/inner.txt", "phone folder")
    phone.sync()
    expect("case clash keeps GitHub's", phone.read("Case.txt"), "laptop upper")
    expect("case clash keeps phone's", phone.read("case (phone copy).txt"), "phone lower")
    expect("folder clash keeps GitHub's", phone.read("clash"), "laptop file")
    expect("folder clash keeps phone's", phone.read("clash (phone copy)/inner.txt"), "phone folder")

    laptop.sync()
    phone.delete("clash")
    phone.write("clash/new.md", "was a file")
    phone.sync()
    laptop.sync()
    expect("file turned into folder", laptop.read("clash/new.md"), "was a file")
    laptop.delete("clash/new.md")
    check(File(laptop.dir, "clash").delete())
    laptop.write("clash", "file again")
    laptop.sync()
    phone.sync()
    expect("folder turned into file", phone.read("clash"), "file again")

    // Shared storage ignores a direct case-only rename, so go through another name.
    check(File(laptop.dir, "Case.txt").renameTo(File(laptop.dir, "other")))
    check(File(laptop.dir, "other").renameTo(File(laptop.dir, "CASE.txt")))
    expect("rename uploaded", laptop.sync().pushed, true)
    phone.sync()
    expect("case-only rename arrives", "CASE.txt" in phone.names() && "Case.txt" !in phone.names(), true)
    expect("case-only rename keeps content", phone.read("CASE.txt"), "laptop upper")
    expect("stable after rename", phone.sync().let { it.pushed || it.pulled }, false)

    phone.write(".gitignore", "*.tmp\n")
    phone.write("scratch.tmp", "ignored")
    RandomAccessFile(File(phone.dir, "huge.dat"), "rw").use { it.setLength(MAX_FILE_BYTES + 1) }
    expect("large file skipped", phone.sync().skippedLarge, listOf("huge.dat"))
    laptop.sync()
    expect("large file not uploaded", laptop.read("huge.dat"), null)
    expect("ignored file not uploaded", laptop.read("scratch.tmp"), null)
    phone.delete("huge.dat")

    phone.names().filter { it.endsWith(".txt") }.forEach { phone.delete(it) }
    val asked = runCatching { phone.sync() }.exceptionOrNull()
    expect("mass delete asks first", asked is NeedsConfirm, true)
    laptop.sync()
    expect("nothing deleted before confirming", laptop.read("keep1.txt"), "laptop edit")
    phone.sync((asked as NeedsConfirm).deletions)
    laptop.sync()
    expect("confirmed delete propagates", laptop.read("keep1.txt"), null)

    val moved = File(shared, "moved")
    check(phone.dir.renameTo(moved))
    expect("missing folder is an error", runCatching { phone.sync() }.exceptionOrNull() is SyncError, true)
    check(moved.renameTo(phone.dir))

    // A removed repo added again: a folder with files but no history of its own.
    laptop.sync()
    val again = Device("again")
    laptop.dir.copyRecursively(again.dir, overwrite = true)
    val onGitHub = again.names()
    expect("re-adding identical files changes nothing", again.sync().let { it.pushed || it.conflictCopies.isNotEmpty() }, false)
    val returned = Device("returned")
    laptop.dir.copyRecursively(returned.dir, overwrite = true)
    returned.write("clash", "changed while removed")
    returned.write("added.md", "new while removed")
    returned.delete("blob.bin")
    expect("re-adding keeps a differing file", returned.sync().conflictCopies, listOf("clash (phone copy)"))
    expect("re-adding restores a missing file", File(returned.dir, "blob.bin").isFile, true)
    laptop.sync()
    expect("re-adding uploads a new file", laptop.read("added.md"), "new while removed")
    expect("re-adding deletes nothing", laptop.names().containsAll(onGitHub), true)
    phone.sync()

    // A name Android cannot store can only be created directly in the remote.
    remote.newObjectInserter().use { inserter ->
        val blob = inserter.insert(Constants.OBJ_BLOB, "x".toByteArray())
        val tree = inserter.insert(TreeFormatter().apply { append("bad:name", FileMode.REGULAR_FILE, blob) })
        val commit = inserter.insert(CommitBuilder().apply {
            setTreeId(tree)
            setParentId(remote.resolve("refs/heads/main"))
            author = who
            committer = who
            message = "bad"
        })
        inserter.flush()
        remote.updateRef("refs/heads/main").apply { setNewObjectId(commit) }.update()
    }
    val before = phone.names()
    expect("unstorable name refused", runCatching { phone.sync() }.exceptionOrNull() is SyncError, true)
    expect("folder untouched after refusal", phone.names(), before)

    // Real HTTPS transport, anonymously, against GitHub's public sample repo.
    val web = File(shared, "web").apply { mkdirs() }
    RepoSync(File(private, "web.git"), web, "https://github.com/octocat/Hello-World.git", "master").sync(who)
    expect("HTTPS download from GitHub", File(web, "README").isFile, true)

    shared.deleteRecursively()
    private.deleteRecursively()
}
