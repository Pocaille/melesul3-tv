package com.pocaille.mediaplayer.menu

import com.pocaille.mediaplayer.settings.Defaults

/** Last digits only; a monotonic clock is supplied by the caller (real remote and adb share it). */
class KeyComboDetector(code: String = "0000") {
    var code: String = code
        set(value) {
            require(Defaults.isMenuCode(value))
            if (value != field) { field = value; reset() }
        }
    private var digits = ""
    private var lastKeyMs: Long? = null

    init { require(Defaults.isMenuCode(code)) }

    fun reset() { digits = ""; lastKeyMs = null }

    /** Call for every key down, including non-digits. Repeated digit downs must pass null. */
    fun key(digit: Int?, nowMs: Long): Boolean {
        val previous = lastKeyMs
        if (previous != null && (nowMs - previous >= IDLE_MS || nowMs < previous)) digits = ""
        lastKeyMs = nowMs
        if (digit == null || digit !in 0..9) return false
        digits = (digits + digit).takeLast(code.length)
        if (digits != code) return false
        reset()
        return true
    }

    companion object { const val IDLE_MS = 3_000L }
}
