package com.vaulthome.app.vault

/** Vault file types VaultHome can open in-app. */
object VaultFiles {
    fun isMarkdown(name: String): Boolean {
        val lower = name.lowercase()
        return lower.endsWith(".md") || lower.endsWith(".markdown")
    }

    fun isTurtle(name: String) = name.lowercase().endsWith(".ttl")

    fun isOpenable(name: String) = isMarkdown(name) || isTurtle(name)

    /**
     * Paths to try when resolving a link or wikilink target against the filesystem.
     * The target is tried as-is first, then with the openable extensions appended.
     */
    fun openCandidates(target: String): List<String> {
        val t = target.substringBefore('#').substringBefore('|').trim().trimStart('/')
        if (t.isEmpty()) return emptyList()
        return listOf(t, "$t.md", "$t.markdown", "$t.ttl").distinct()
    }
}
