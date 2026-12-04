package com.vaulthome.app.ui

/** Where the query field sits: Search keeps it at the top; Ask uses a bottom prompt like the multi-turn chat view. */
enum class QueryFieldSlot { Top, Bottom }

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
