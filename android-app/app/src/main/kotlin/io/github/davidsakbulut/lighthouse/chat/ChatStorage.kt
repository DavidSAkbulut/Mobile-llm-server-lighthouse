package io.github.davidsakbulut.lighthouse.chat

import java.io.File

/**
 * Keeps the in-app chat's saved data (conversations, chosen model, settings) in the app's own files.
 *
 * The browser's localStorage belongs to one origin, and the origin includes the port: after a port
 * change the chat page would start empty. This store does not depend on the port.
 */
class ChatStorage(private val dir: File) {

    fun get(key: String): String? {
        val file = fileFor(key) ?: return null
        return synchronized(this) { if (file.isFile) file.readText() else null }
    }

    /** Stores [value]; false when the key is not one the chat uses or the value is too large. */
    fun set(key: String, value: String): Boolean {
        val file = fileFor(key) ?: return false
        if (value.length > MAX_VALUE_CHARS) return false
        synchronized(this) {
            dir.mkdirs()
            // Write beside it, then swap, so a crash mid-write never leaves half a conversation list.
            val tmp = File(dir, file.name + ".tmp")
            tmp.writeText(value)
            if (!tmp.renameTo(file)) {
                file.delete()
                if (!tmp.renameTo(file)) {
                    tmp.delete()
                    return false
                }
            }
        }
        return true
    }

    fun remove(key: String) {
        val file = fileFor(key) ?: return
        synchronized(this) { file.delete() }
    }

    private fun fileFor(key: String): File? = if (KEY.matches(key)) File(dir, "$key.txt") else null

    companion object {
        /** Only the WebGUI's own keys ("lighthouse.chats"); never a path. */
        val KEY = Regex("""lighthouse\.[A-Za-z0-9_-]{1,64}""")

        /** Conversations can hold attached text; 32 MB of characters is far more than a chat needs. */
        const val MAX_VALUE_CHARS = 32 * 1024 * 1024
    }
}
