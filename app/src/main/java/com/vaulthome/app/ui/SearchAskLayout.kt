package com.vaulthome.app.ui

/** Where the query field sits: Search keeps it at the top; Ask uses a bottom prompt like the multi-turn chat view. */
enum class QueryFieldSlot { Top, Bottom }

object SearchAskLayout {
    fun fieldSlot(askMode: Boolean) = if (askMode) QueryFieldSlot.Bottom else QueryFieldSlot.Top
}
