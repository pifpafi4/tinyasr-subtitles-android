package com.tinyasr.overlay.service

/** Process-wide snapshot of the foreground service, observed by MainActivity. */
enum class Phase { IDLE, PREPARING, LOADING, LISTENING, ERROR }

object OverlayState {
    const val ACTION_STATE_CHANGED = "com.tinyasr.overlay.action.STATE_CHANGED"

    @Volatile
    var phase: Phase = Phase.IDLE
        private set

    @Volatile
    var message: String = ""
        private set

    @Volatile
    var progress: Int = -1
        private set

    @Volatile
    var error: String? = null
        private set

    @Volatile
    var language: String = "ru"
        private set

    val isRunning: Boolean
        get() = phase == Phase.PREPARING || phase == Phase.LOADING || phase == Phase.LISTENING

    @Synchronized
    fun update(
        phase: Phase,
        message: String = "",
        progress: Int = -1,
        error: String? = null,
        language: String = this.language,
    ) {
        this.phase = phase
        this.message = message
        this.progress = progress
        this.error = error
        this.language = language
    }
}
