package com.vaulthome.app.ask

/**
 * Turns an [AskOutcome] into markdown for the home note panel (rendered by `RenderedNote` / `MarkdownText`).
 * Provenance is shown once by the panel header ([sourceLabel]), not in the body. A Nitro answer carries
 * its own sources (the proxy's `vault_search` cites `…/vault/<path>` links, opened in-app from the local
 * vault by `VaultLinkOpener`), so no on-device Sources footer is added — the phone's EmbeddingGemma hits
 * were a different search and contradicted it. Local / search-only outcomes list the local hits as wikilinks.
 */
object AskMarkdown {
    /** Status line under the progress bar; [host] is the provider being tried (generic text when unknown). */
    fun phaseText(phase: AskPhase, host: String? = null) = when (phase) {
        AskPhase.CheckingNitro -> host?.takeIf { it.isNotBlank() }?.let { "Checking $it…" } ?: "Checking providers…"
        AskPhase.AskingNitro -> (host?.takeIf { it.isNotBlank() }?.let { "Asking $it…" } ?: "Asking…") + " can take a minute"
        AskPhase.Searching -> "Searching the vault…"
        AskPhase.Generating -> "Answering on the phone…"
    }

    /** Status line while a coding-agent turn runs. */
    fun agentPhaseText(job: AgentJob): String = when (job.phase) {
        AgentJob.Phase.Waiting -> "Asking ${job.workerId}…"
        AgentJob.Phase.Running -> "${job.workerId} is working…"
        AgentJob.Phase.Fetching -> "Fetching the answer from ${job.workerId}…"
        else -> job.workerId
    }

    /** Body of the pending agent bubble: the question and the live tool steps. */
    fun agentPending(job: AgentJob, nowMs: Long): String = buildString {
        append("*Q: ").append(escapeInline(oneLine(job.prompt))).append("*\n\n")
        val steps = job.steps.takeLast(12)
        if (steps.isEmpty()) append("- waiting for ").append(escapeInline(job.workerId)).append('\n')
        else steps.forEach { append("- ").append(escapeInline(it)).append('\n') }
        append("\n*").append(SwitchJob.elapsed(nowMs - job.startedMs)).append("*\n")
    }

    /** One-line source label, also used as the panel badge. */
    fun sourceLabel(outcome: AskOutcome): String = when (outcome) {
        is AskOutcome.Nitro -> outcome.host + (shortModel(outcome.model)?.let { " · $it" } ?: "")
        is AskOutcome.Local -> "On-device"
        is AskOutcome.SearchOnly -> "Matching notes"
        is AskOutcome.Agent -> outcome.worker + (if (outcome.ok) "" else " · ${outcome.status}")
    }

    /** Model id or file path → short name: basename without `.gguf`; null when blank. */
    fun shortModel(model: String?): String? {
        val m = model?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        return m.substringAfterLast('/').substringAfterLast('\\').removeSuffix(".gguf").takeIf { it.isNotEmpty() }
    }

    /** Provenance lives only in the panel header row, so the body starts with the question/answer. */
    fun format(question: String, outcome: AskOutcome): String = buildString {
        if (question.isNotBlank()) append("*Q: ").append(escapeInline(oneLine(question))).append("*\n\n")
        when (outcome) {
            is AskOutcome.Nitro -> {
                append(body(outcome.answer)).append("\n\n")
                outcome.sizingNote?.let { append("*").append(escapeInline(it)).append("*\n\n") }
            }
            is AskOutcome.Agent -> {
                if (!outcome.ok) {
                    append("> ").append(escapeInline(outcome.status))
                    outcome.reason?.let { append(": ").append(escapeInline(oneLine(it))) }
                    append("\n\n")
                }
                if (outcome.answer.isNotBlank() || outcome.ok) append(body(outcome.answer)).append("\n\n")
                if (outcome.truncated) append("*Answer cut at 64 KiB; the full text is in the result note.*\n\n")
                return@buildString
            }
            is AskOutcome.Local -> {
                append("> Remote skipped: ").append(escapeInline(oneLine(outcome.nitroDetail))).append("\n\n")
                append(body(outcome.answer)).append("\n\n")
            }
            is AskOutcome.SearchOnly -> {
                append("> Remote: ").append(escapeInline(oneLine(outcome.nitroDetail)))
                if (outcome.localDetail.isNotBlank()) append(" · On-device: ").append(escapeInline(oneLine(outcome.localDetail)))
                append("\n\n")
            }
        }
        if (outcome is AskOutcome.Nitro || outcome is AskOutcome.Agent) return@buildString
        outcome.searchError?.let { append("*Local search failed: ").append(escapeInline(oneLine(it))).append("*\n\n") }
        if (outcome.citations.isNotEmpty()) {
            append("---\n\n### Sources\n\n")
            outcome.citations.forEach { c -> append("- ").append(citationLink(c)).append('\n') }
        } else if (outcome.searchError == null) {
            append("*No matching notes in the local index.*\n")
        }
    }.trimEnd() + "\n"

    /** `[[path|path › heading]]`; paths that would break wikilink syntax fall back to code text. */
    fun citationLink(c: Citation): String {
        val label = if (c.heading.isBlank()) c.path else "${c.path} › ${c.heading}"
        val safeLabel = label.replace("]", "").replace("|", "/").replace("[", "")
        return if (c.path.contains("]") || c.path.contains("|") || c.path.contains("[") || c.path.contains("#")) "`${c.path.replace("`", "'")}`"
        else "[[${c.path}|$safeLabel]]"
    }

    /** Model text is usually plain or light markdown: normalise newlines; a leading `---` must not read as frontmatter. */
    fun body(answer: String): String {
        val t = answer.replace("\r\n", "\n").replace('\r', '\n').trim()
        if (t.isEmpty()) return "*(empty answer)*"
        return if (t.startsWith("---")) "\u200B$t" else t
    }

    private fun oneLine(s: String) = s.replace(Regex("\\s+"), " ").trim()

    /** The inline parser has no backslash escapes: neutralise emphasis, code and wikilink markers instead. */
    fun escapeInline(s: String) = s.replace("*", "\u2217").replace("__", "_\u200B_").replace("`", "'")
        .replace("[[", "[\u200B[")
}
