package com.ciallo.hyperbackground

/** Main-thread host transitions and ownership of asynchronous player callbacks. */
internal class BackgroundPlayback<T : Any> {
    var resumed = true
        private set
    var disposed = false
        private set
    var player: T? = null
        private set
    private var ready = false
    val preparedPlayer: T? get() = if (ready && !disposed) player else null

    fun resume(): Boolean {
        if (disposed || resumed) return false
        resumed = true
        return true
    }

    fun stop(): Boolean {
        if (disposed || !resumed) return false
        resumed = false
        return true
    }

    fun attach(value: T) {
        check(!disposed && player == null)
        player = value
    }

    fun isCurrent(value: T): Boolean = !disposed && player === value

    fun prepared(value: T): Boolean {
        if (!isCurrent(value) || ready) return false
        ready = true
        return true
    }

    fun detach(): T? {
        ready = false
        return player.also { player = null }
    }

    fun dispose(): Boolean {
        if (disposed) return false
        disposed = true
        resumed = false
        return true
    }
}
