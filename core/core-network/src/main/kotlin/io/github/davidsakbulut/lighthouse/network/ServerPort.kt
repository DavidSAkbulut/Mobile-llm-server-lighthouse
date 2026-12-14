package io.github.davidsakbulut.lighthouse.network

/** The TCP port the server listens on, as the user may type it. */
object ServerPort {
    const val DEFAULT = 8080

    /** Apps cannot listen below 1024 on Android (those ports need root). */
    const val MIN = 1024
    const val MAX = 65535

    /** The port in [text], or null when it is not a whole number from [MIN] to [MAX]. */
    fun parse(text: String): Int? = text.trim().takeIf { it.isNotEmpty() && it.all(Char::isDigit) && it.length <= 5 }
        ?.toInt()?.takeIf { it in MIN..MAX }
}
