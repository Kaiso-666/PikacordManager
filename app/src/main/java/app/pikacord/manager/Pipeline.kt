package app.pikacord.manager

import android.content.Intent
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** UI-visible state of the install pipeline (shared by InstallService and MainActivity). */
sealed interface PipelineState {
    data object Idle : PipelineState
    /** [progress] is 0..100 for a downloading stage, null while the stage has no measurable progress. */
    data class Running(val stage: String, val progress: Int?) : PipelineState
    data class AwaitingConfirm(val confirmIntent: Intent) : PipelineState
    data class Installed(val message: String) : PipelineState
    data class Failed(val message: String) : PipelineState
}

object Pipeline {
    private val _state = MutableStateFlow<PipelineState>(PipelineState.Idle)
    val state: StateFlow<PipelineState> = _state

    @Volatile
    private var confirmShownByActivity = false

    fun set(value: PipelineState) {
        if (value !is PipelineState.AwaitingConfirm) confirmShownByActivity = false
        _state.value = value
    }

    /** True once per confirmation round so the activity opens the system dialog only once. */
    fun consumeConfirmForActivity(): Boolean {
        if (confirmShownByActivity) return false
        confirmShownByActivity = true
        return true
    }
}
