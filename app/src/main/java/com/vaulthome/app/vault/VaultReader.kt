package com.vaulthome.app.vault

import android.content.Context
import android.net.Uri
import androidx.documentfile.provider.DocumentFile

data class VaultFile(
    val relativePath: String,
    val mtime: Long,
    val uri: Uri,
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

    /** All .ttl files in the vault tree (ontology and shapes). Cached like [scan]. Not embedded. */
    fun scanTurtle(): List<VaultFile> {
        turtleCache?.let { return it }
        val rootUri = store.treeUri() ?: return emptyList()
        val root = DocumentFile.fromTreeUri(context, rootUri) ?: return emptyList()
        val found = mutableListOf<VaultFile>()
        walk(root, "", found, VaultFiles::isTurtle)
        return found.also { turtleCache = it }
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
    }
}
