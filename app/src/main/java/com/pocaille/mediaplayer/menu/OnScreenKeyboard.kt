package com.pocaille.mediaplayer.menu

/** Pure keyboard model. The view displays [text] in clear, including every password character. */
class OnScreenKeyboard(val allowSaveOnly: Boolean = false, val maxLength: Int = 64) {
    enum class Result { CHANGED, SUBMIT, SAVE_ONLY, NONE }
    private val characters = listOf("abcdefghij", "klmnopqrst", "uvwxyz0123", "456789!@#$", "%^&*()-_=+", "[]{};:'\",.", "/?\\|`~<>")
    private val actions = if (allowSaveOnly) listOf("ABC", "Space", "Delete", "Connect", "Save only") else listOf("ABC", "Space", "Delete", "Done")
    val rowCount get() = characters.size + 1
    var row = 0
        private set
    var column = 0
        private set
    var uppercase = false
        private set
    var text = ""
        private set

    fun labels(): List<List<String>> = characters.map { line -> line.map { c ->
        (if (uppercase) c.uppercaseChar() else c).toString()
    } } + listOf(actions.mapIndexed { i, label -> if (i == 0 && uppercase) "abc" else label })

    private fun columns(r: Int) = if (r < characters.size) characters[r].length else actions.size

    fun digit(digit: Int): Result = if (digit in 0..9) append(('0'.code + digit).toChar()) else Result.NONE

    fun key(key: MenuKey): Result {
        when (key) {
            MenuKey.UP -> { row = (row + rowCount - 1) % rowCount; column = column.coerceAtMost(columns(row) - 1) }
            MenuKey.DOWN -> { row = (row + 1) % rowCount; column = column.coerceAtMost(columns(row) - 1) }
            MenuKey.LEFT -> column = (column + columns(row) - 1) % columns(row)
            MenuKey.RIGHT -> column = (column + 1) % columns(row)
            MenuKey.OK -> {
                if (row < characters.size) {
                    val c = characters[row][column]
                    return append(if (uppercase) c.uppercaseChar() else c)
                }
                when (column) {
                    0 -> uppercase = !uppercase
                    1 -> return append(' ')
                    2 -> text = text.dropLast(1)
                    3 -> return Result.SUBMIT
                    4 -> return Result.SAVE_ONLY
                }
            }
            else -> return Result.NONE
        }
        return Result.CHANGED
    }

    fun clear() { text = "" }
    private fun append(c: Char): Result {
        if (text.length >= maxLength) return Result.NONE
        text += c
        return Result.CHANGED
    }
}
