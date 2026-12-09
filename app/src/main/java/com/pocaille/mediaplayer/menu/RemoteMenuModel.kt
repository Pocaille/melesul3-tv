package com.pocaille.mediaplayer.menu

enum class MenuKey { UP, DOWN, LEFT, RIGHT, OK, BACK, OTHER }
data class MenuRow(val id: String, val label: String, val value: String = "", val adjustable: Boolean = false)

/** Navigation and inactivity only. No Android, clock, I/O or view dependency. */
class RemoteMenuModel {
    enum class Screen { MAIN, WIFI, NETWORK, FORGET, KEYBOARD }
    sealed class Effect {
        object None : Effect()
        object Closed : Effect()
        object Back : Effect()
        data class Change(val id: String, val direction: Int) : Effect()
        data class Activate(val id: String) : Effect()
    }
    private data class Page(val screen: Screen, val rows: List<MenuRow>, val selected: Int)
    private val stack = mutableListOf<Page>()
    var screen = Screen.MAIN
        private set
    var rows: List<MenuRow> = emptyList()
        private set
    var selected = 0
        private set
    var isOpen = false
        private set
    var lastKeyMs = 0L
        private set

    fun open(rows: List<MenuRow>, nowMs: Long) {
        stack.clear(); screen = Screen.MAIN; selected = 0; isOpen = true
        this.rows = rows; touch(nowMs)
    }

    fun replace(rows: List<MenuRow>) {
        val id = this.rows.getOrNull(selected)?.id
        this.rows = rows
        selected = rows.indexOfFirst { it.id == id }.takeIf { it >= 0 } ?: selected.coerceIn(0, (rows.size - 1).coerceAtLeast(0))
    }

    fun push(screen: Screen, rows: List<MenuRow>) {
        stack += Page(this.screen, this.rows, selected)
        this.screen = screen; this.rows = rows; selected = 0
    }

    fun close() { isOpen = false; stack.clear(); rows = emptyList(); selected = 0; screen = Screen.MAIN }
    fun touch(nowMs: Long) { lastKeyMs = nowMs }
    fun expire(nowMs: Long): Boolean {
        if (!isOpen || nowMs - lastKeyMs < IDLE_MS) return false
        close(); return true
    }

    fun key(key: MenuKey, nowMs: Long): Effect {
        if (!isOpen) return Effect.None
        touch(nowMs)
        when (key) {
            MenuKey.BACK -> {
                if (stack.isEmpty()) { close(); return Effect.Closed }
                val p = stack.removeAt(stack.lastIndex)
                screen = p.screen; rows = p.rows; selected = p.selected
                return Effect.Back
            }
            MenuKey.UP -> if (rows.isNotEmpty()) selected = (selected + rows.size - 1) % rows.size
            MenuKey.DOWN -> if (rows.isNotEmpty()) selected = (selected + 1) % rows.size
            MenuKey.LEFT, MenuKey.RIGHT -> rows.getOrNull(selected)?.takeIf { it.adjustable }?.let {
                return Effect.Change(it.id, if (key == MenuKey.RIGHT) 1 else -1)
            }
            MenuKey.OK -> rows.getOrNull(selected)?.let { return Effect.Activate(it.id) }
            MenuKey.OTHER -> Unit
        }
        return Effect.None
    }

    companion object { const val IDLE_MS = 30_000L }
}
