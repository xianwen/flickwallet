package app.flickwallet.data.send

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class SendSession<T>(
    private val scope: CoroutineScope,
    private val planning: CoroutineDispatcher = Dispatchers.Default,
    private val publish: (T?) -> Unit,
) {
    private var job: Job? = null

    fun replan(block: (() -> T)?) {
        job?.cancel()
        if (block == null) {
            job = null
            publish(null)
            return
        }
        job = scope.launch {
            val r = withContext(planning) { block() }
            publish(r)
        }
    }

    val busy: Boolean get() = job?.isActive == true

    fun cancel() {
        job?.cancel()
    }
}
