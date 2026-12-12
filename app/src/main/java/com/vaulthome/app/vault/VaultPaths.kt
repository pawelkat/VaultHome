package com.vaulthome.app.vault

/**
 * Path lookup used for vault files, including the SAF / DocumentFile tree on the phone.
 * [DocumentFile.findFile] is an exact, case-sensitive match on the display name, so a second
 * case-insensitive pass is used when the exact name is missing (FAT/exFAT, or a typo in case).
 */
object VaultPaths {
    /** Exact path first, then a case-insensitive match among [listed]. */
    fun resolve(relativePath: String, listed: Iterable<String>): String? {
        val wanted = relativePath.trim().trimStart('/')
        if (wanted.isEmpty()) return null
        listed.firstOrNull { it == wanted }?.let { return it }
        return listed.firstOrNull { it.equals(wanted, ignoreCase = true) }
    }

    /** Exact child name first, then case-insensitive. */
    fun matchName(wanted: String, names: Iterable<String>): String? {
        names.firstOrNull { it == wanted }?.let { return it }
        return names.firstOrNull { it.equals(wanted, ignoreCase = true) }
    }

    /**
     * Walk a directory tree the same way [com.vaulthome.app.vault.VaultReader.findByPath] walks
     * DocumentFile: one path segment at a time, exact name then case-insensitive.
     * [childrenOf] is given the relative directory path ("" at the vault root) and returns child display names.
     * [isFile] is true for a file (not a folder) at that relative path.
     */
    fun findInTree(
        relativePath: String,
        childrenOf: (String) -> List<String>,
        isFile: (String) -> Boolean,
    ): String? {
        val parts = relativePath.split('/').filter { it.isNotEmpty() }
        if (parts.isEmpty()) return null
        var prefix = ""
        for ((i, part) in parts.withIndex()) {
            val match = matchName(part, childrenOf(prefix)) ?: return null
            prefix = if (prefix.isEmpty()) match else "$prefix/$match"
            if (i == parts.lastIndex) return if (isFile(prefix)) prefix else null
        }
        return null
    }
}
