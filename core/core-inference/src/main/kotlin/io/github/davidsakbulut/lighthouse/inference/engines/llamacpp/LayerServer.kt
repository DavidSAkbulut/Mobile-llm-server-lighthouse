package io.github.davidsakbulut.lighthouse.inference.engines.llamacpp

/**
 * Lends this phone's CPU and RAM to another phone's split model (llama.cpp RPC). [serve] blocks
 * for good, and a lost connection may abort it: call it only in a process of its own, and stop it
 * by ending that process.
 */
object LayerServer {
    fun serve(port: Int, threads: Int) {
        require(port in 1..65535) { "port must be a port" }
        LlamaCppJni.nativeServeLayers("127.0.0.1:$port", threads)
    }
}
