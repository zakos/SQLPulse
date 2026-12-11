package hu.laurel.sqlpulse.ui.flows.fakes

import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.core.app.ActivityOptionsCompat

/**
 * An activity-result registry that launches nothing and remembers what it was asked for, so a
 * test can see that a button opened the file picker (and with what), and answer it with
 * [answer] as the picker would.
 */
class RecordingResults : ActivityResultRegistryOwner {

    data class Launch(val requestCode: Int, val contract: ActivityResultContract<*, *>, val input: Any?)

    val launches = mutableListOf<Launch>()

    override val activityResultRegistry = object : ActivityResultRegistry() {
        override fun <I, O> onLaunch(
            requestCode: Int,
            contract: ActivityResultContract<I, O>,
            input: I,
            options: ActivityOptionsCompat?,
        ) {
            launches += Launch(requestCode, contract, input)
        }
    }

    /** Answers the last launch with [result], as if the user had picked it. */
    fun <O> answer(result: O) {
        val last = launches.last()
        activityResultRegistry.dispatchResult(last.requestCode, result)
    }
}
