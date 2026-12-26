package com.vaulthome.app.ui

/** Where the query field sits: Search keeps it at the top; Ask uses a bottom prompt like the multi-turn chat view. */
enum class QueryFieldSlot { Top, Bottom }

/** Whether the Ask prompt box is compact (auto-growing multi-line) or expanded (full-height composer). */
enum class AskComposerMode { Compact, Expanded }

object SearchAskLayout {
    fun fieldSlot(askMode: Boolean) = if (askMode) QueryFieldSlot.Bottom else QueryFieldSlot.Top

    /**
     * Whether the Ask conversation should replace the note body.
     *
     * The conversation is an overlay on the landing note. When the user has just opened a specific file
     * (the graph page, a notification), that file must stay visible even if Ask still has a cached thread.
     * Otherwise tapping a TTL file looks like a return to the Ask page.
     */
    fun showsAskThread(askMode: Boolean, askVisibleOrBusy: Boolean, viewingOpenedFile: Boolean): Boolean =
        askMode && askVisibleOrBusy && !viewingOpenedFile
}

/** Pure layout & transition rules for the expandable Ask prompt composer. */
object AskComposerPolicy {
    const val COMPACT_MIN_LINES = 1
    const val COMPACT_MAX_LINES = 5

    fun canSubmit(question: String, busy: Boolean): Boolean = !busy && question.isNotBlank()

    fun toggle(current: AskComposerMode): AskComposerMode =
        if (current == AskComposerMode.Compact) AskComposerMode.Expanded else AskComposerMode.Compact

    fun afterModeChange(askMode: Boolean, current: AskComposerMode): AskComposerMode =
        if (!askMode) AskComposerMode.Compact else current

    fun afterSubmit(): AskComposerMode = AskComposerMode.Compact

    fun statsLabel(question: String): String {
        if (question.isEmpty()) return "0 chars"
        val lines = question.count { it == '\n' } + 1
        val lineWord = if (lines == 1) "line" else "lines"
        return "$lines $lineWord · ${question.length} chars"
    }
}
