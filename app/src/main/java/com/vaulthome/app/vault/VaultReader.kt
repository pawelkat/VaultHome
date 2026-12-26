package com.vaulthome.app.vault

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import android.util.Log
import androidx.documentfile.provider.DocumentFile

data class VaultFile(
    val relativePath: String,
    val mtime: Long,
    val uri: Uri,
    val size: Long = 0L,
)

/**
 * Read-only view of the granted vault tree.
 * This class never creates, renames, or writes a vault file.
 */
class VaultReader(
    private val context: Context,
    private val store: VaultStore,
) {
    private var cache: List<VaultFile>? = null

    private var imageCache: List<VaultFile>? = null

    private var turtleCache: List<VaultFile>? = null

    fun invalidate() {
        cache = null
        imageCache = null
        turtleCache = null
    }

    /** All image files in the vault tree (for Obsidian attachment embeds). Cached like [scan]. */
    fun scanImages(): List<VaultFile> {
        imageCache?.let { return it }
        val rootUri = store.treeUri() ?: return emptyList()
        val root = DocumentFile.fromTreeUri(context, rootUri) ?: return emptyList()
        val found = mutableListOf<VaultFile>()
        walk(root, "", found) { com.vaulthome.app.markdown.Images.isImage(it) }
        return found.also { imageCache = it }
    }

    /** Forget only the .ttl list (the graph page's reload), leaving the markdown and image scans cached. */
    fun invalidateTurtle() {
        turtleCache = null
    }

    /**
     * All .ttl files (ontology and shapes). Cached like [scan]. Not embedded. Looks in `Ontology/` first, and only when
     * that holds none walks the whole tree. Both use one DocumentsContract children query per directory
     * ([FastTreeScan]) instead of the `DocumentFile` walk, which costs about three provider queries per file.
     */
    fun scanTurtle(): List<VaultFile> {
        turtleCache?.let { return it }
        val tree = store.treeUri() ?: return emptyList()
        val t0 = System.nanoTime()
        var queries = 0
        val list = { docId: String -> queries++; queryChildren(tree, docId) }
        val rootId = DocumentsContract.getTreeDocumentId(tree)
        val rootEntries = list(rootId)
        val entries = FastTreeScan.findTurtle(rootId, rootEntries, list)
        val found = entries.map { VaultFile(it.path, it.mtime, DocumentsContract.buildDocumentUriUsingTree(tree, it.id)) }
        Log.i(GRAPH_TAG, "scanTurtle: ${found.size} .ttl in ${"%.0f".format((System.nanoTime() - t0) / 1e6)} ms, $queries provider queries")
        return found.also { turtleCache = it }
    }

    /**
     * Every `.ttl`, `.md` and `.markdown` file of the vault (hidden dot-folders skipped), for the vault graph
     * (Step 3). One DocumentsContract children query per directory ([FastTreeScan]); not cached, so each graph
     * sync sees the current mtimes.
     */
    fun scanGraphFiles(): List<VaultFile> {
        val tree = store.treeUri() ?: return emptyList()
        val t0 = System.nanoTime()
        var queries = 0
        val list = { docId: String -> queries++; queryChildren(tree, docId) }
        val rootId = DocumentsContract.getTreeDocumentId(tree)
        val found = mutableListOf<FoundDoc>()
        FastTreeScan.walk(list(rootId), "", list, { VaultFiles.isTurtle(it) || VaultFiles.isMarkdown(it) }, found)
        Log.i(GRAPH_TAG, "scanGraphFiles: ${found.size} files in ${"%.0f".format((System.nanoTime() - t0) / 1e6)} ms, $queries provider queries")
        return found.map { VaultFile(it.path, it.mtime, DocumentsContract.buildDocumentUriUsingTree(tree, it.id)) }
    }

    /**
     * Fast Markdown listing via [FastTreeScan] (one provider query per directory, includes file sizes).
     * When [folderPrefix] is given (e.g. `Agents/Threads`), walks only that subtree; when null/blank, walks the vault.
     */
    fun scanMarkdownFast(folderPrefix: String? = null): List<VaultFile> {
        val tree = store.treeUri() ?: return emptyList()
        val list = { docId: String -> queryChildren(tree, docId) }
        val rootId = DocumentsContract.getTreeDocumentId(tree)
        val found = FastTreeScan.listSubtree(rootId, folderPrefix.orEmpty(), list, VaultFiles::isMarkdown)
        return found.map { VaultFile(it.path, it.mtime, DocumentsContract.buildDocumentUriUsingTree(tree, it.id), it.size) }
    }

    /** One query for a directory's children: id, name, mime, mtime, size. */
    private fun queryChildren(tree: Uri, docId: String): List<DocEntry> {
        val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, docId)
        val projection = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE,
            DocumentsContract.Document.COLUMN_LAST_MODIFIED,
            DocumentsContract.Document.COLUMN_SIZE,
        )
        val out = mutableListOf<DocEntry>()
        context.contentResolver.query(children, projection, null, null, null)?.use { c ->
            while (c.moveToNext()) {
                out += DocEntry(
                    c.getString(0),
                    c.getString(1) ?: continue,
                    c.getString(2),
                    if (c.isNull(3)) 0L else c.getLong(3),
                    if (c.isNull(4)) 0L else c.getLong(4),
                )
            }
        }
        return out
    }

    fun scan(): List<VaultFile> {
        cache?.let { return it }
        val rootUri = store.treeUri() ?: return emptyList()
        val root = DocumentFile.fromTreeUri(context, rootUri) ?: return emptyList()
        val found = mutableListOf<VaultFile>()
        walk(root, "", found, VaultFiles::isMarkdown)
        return found.also { cache = it }
    }

    fun readText(uri: Uri): String? {
        val bytes = context.contentResolver.openInputStream(uri)?.use { it.readBytes() } ?: return null
        if (bytes.size > MAX_BYTES) return null
        if (bytes.any { it == 0.toByte() }) return null
        return bytes.toString(Charsets.UTF_8)
    }

    fun readNote(relativePath: String): String? {
        val file = locate(relativePath) ?: return null
        return readText(file.uri)
    }

    /**
     * Resolve [relativePath] to a vault file. Exact DocumentFile walk first, then the markdown and
     * Turtle listings (case-insensitive), then a case-insensitive tree walk. Never throws.
     */
    fun locate(relativePath: String): VaultFile? {
        findByPath(relativePath, ignoreCase = false)?.let { return it }
        val listed = buildList {
            addAll(runCatching { scan() }.getOrDefault(emptyList()))
            addAll(runCatching { scanTurtle() }.getOrDefault(emptyList()))
        }
        val resolved = VaultPaths.resolve(relativePath, listed.map { it.relativePath })
        if (resolved != null) {
            listed.firstOrNull { it.relativePath == resolved }?.let { return it }
            findByPath(resolved, ignoreCase = false)?.let { return it }
        }
        return findByPath(relativePath, ignoreCase = true)
    }


    /**
     * One file by relative vault path, looked up on the tree (not the [scan] cache). Used so today's
     * `Daily/yyyy-MM-dd.md` is found even when the last index run is a few days old.
     */
    fun findByPath(relativePath: String, ignoreCase: Boolean = false): VaultFile? {
        val parts = relativePath.split('/').filter { it.isNotEmpty() }
        if (parts.isEmpty()) return null
        val rootUri = store.treeUri() ?: return null
        val root = DocumentFile.fromTreeUri(context, rootUri) ?: return null
        var dir = root
        val built = mutableListOf<String>()
        for ((i, part) in parts.withIndex()) {
            val child = findChild(dir, part, ignoreCase) ?: return null
            val name = child.name ?: return null
            built += name
            if (i == parts.lastIndex) {
                val path = built.joinToString("/")
                return if (child.isFile) VaultFile(path, child.lastModified(), child.uri) else null
            }
            if (!child.isDirectory) return null
            dir = child
        }
        return null
    }

    private fun findChild(dir: DocumentFile, name: String, ignoreCase: Boolean): DocumentFile? {
        dir.findFile(name)?.let { return it }
        if (!ignoreCase) return null
        return dir.listFiles().firstOrNull { it.name?.equals(name, ignoreCase = true) == true }
    }

    /** Markdown files directly in [folder] (e.g. `Daily`), without walking the rest of the vault. */
    fun listFolder(folder: String): List<VaultFile> {
        val rootUri = store.treeUri() ?: return emptyList()
        val root = DocumentFile.fromTreeUri(context, rootUri) ?: return emptyList()
        var dir = root
        if (folder.isNotEmpty()) {
            for (part in folder.split('/').filter { it.isNotEmpty() }) {
                dir = dir.findFile(part) ?: return emptyList()
                if (!dir.isDirectory) return emptyList()
            }
        }
        return dir.listFiles().mapNotNull { child ->
            val name = child.name ?: return@mapNotNull null
            if (child.isFile && VaultFiles.isMarkdown(name)) {
                val path = if (folder.isEmpty()) name else "$folder/$name"
                VaultFile(path, child.lastModified(), child.uri)
            } else null
        }
    }

    private fun walk(directory: DocumentFile, prefix: String, out: MutableList<VaultFile>, accept: (String) -> Boolean) {
        for (child in directory.listFiles()) {
            val name = child.name ?: continue
            if (name.startsWith(".")) continue
            val path = if (prefix.isEmpty()) name else "$prefix/$name"
            when {
                child.isDirectory -> walk(child, path, out, accept)
                child.isFile && accept(name) -> out += VaultFile(path, child.lastModified(), child.uri)
            }
        }
    }

    private companion object {
        const val MAX_BYTES = 1_000_000
        const val GRAPH_TAG = "VaultHome-Graph"
    }
}

/** One child row from a DocumentsContract children query. */
data class DocEntry(val id: String, val name: String, val mime: String?, val mtime: Long, val size: Long = 0L) {
    val isDir: Boolean get() = mime == DocumentsContract.Document.MIME_TYPE_DIR
}

/** A found file: vault-relative path, document id, mtime and size. */
data class FoundDoc(val path: String, val id: String, val mtime: Long, val size: Long = 0L)

/**
 * The directory walk behind [VaultReader.scanTurtle], with the children query injected so it runs in JVM tests.
 * [list] returns a directory's children in one call; hidden entries (leading ".") are skipped before descending.
 */
object FastTreeScan {
    const val ONTOLOGY_DIR = "Ontology"

    /** `.ttl` files under [ONTOLOGY_DIR] when there are any, else under the whole tree. [rootEntries] = `list(rootId)`. */
    fun findTurtle(rootId: String, rootEntries: List<DocEntry>, list: (String) -> List<DocEntry>): List<FoundDoc> {
        val ontology = rootEntries.firstOrNull { it.isDir && it.name == ONTOLOGY_DIR }
        if (ontology != null) {
            val inOntology = mutableListOf<FoundDoc>()
            walk(list(ontology.id), ONTOLOGY_DIR, list, VaultFiles::isTurtle, inOntology)
            if (inOntology.isNotEmpty()) return inOntology
        }
        val all = mutableListOf<FoundDoc>()
        walk(rootEntries, "", list, VaultFiles::isTurtle, all)
        return all
    }

    /**
     * Walk only [folderPath] (e.g. `Agents/Threads`), or the entire tree when [folderPath] is blank.
     * Case-insensitive segment match so `agents/threads` and `Agents/Threads` both resolve cleanly.
     */
    fun listSubtree(
        rootId: String,
        folderPath: String,
        list: (String) -> List<DocEntry>,
        accept: (String) -> Boolean,
    ): List<FoundDoc> {
        val parts = folderPath.split('/').filter { it.isNotEmpty() }
        var curEntries = list(rootId)
        val built = mutableListOf<String>()
        for (part in parts) {
            val dir = curEntries.firstOrNull { it.isDir && it.name == part }
                ?: curEntries.firstOrNull { it.isDir && it.name.equals(part, ignoreCase = true) }
                ?: return emptyList()
            built += dir.name
            curEntries = list(dir.id)
        }
        val out = mutableListOf<FoundDoc>()
        walk(curEntries, built.joinToString("/"), list, accept, out)
        return out
    }

    fun walk(entries: List<DocEntry>, prefix: String, list: (String) -> List<DocEntry>, accept: (String) -> Boolean, out: MutableList<FoundDoc>) {
        for (e in entries) {
            if (e.name.startsWith(".")) continue
            val path = if (prefix.isEmpty()) e.name else "$prefix/${e.name}"
            when {
                e.isDir -> walk(list(e.id), path, list, accept, out)
                accept(e.name) -> out += FoundDoc(path, e.id, e.mtime, e.size)
            }
        }
    }
}
