import com.landosol.toolbox.desktop.device.DeviceFrame
import com.landosol.toolbox.desktop.device.DeviceService
import com.landosol.toolbox.desktop.device.TouchResult
import java.util.function.Consumer
import kotlinx.coroutines.delay

/** Only measure the wrapped operation. Keep the device's original coroutine and dispatch permits. */
class TransitionCapture(private val device: DeviceService) {
    @Volatile private var settleUntil = Long.MIN_VALUE
    private var stale = 0
    private val samples = linkedMapOf<String,MutableList<Long>>()
    private var pendingFeedback: Long? = null
    private var report: Consumer<String>? = null
    fun reporter(callback: Consumer<String>) { report = callback }

    @Synchronized fun pageChanging() {
        settleUntil = System.nanoTime() + 750_000_000L
    }

    @Synchronized fun filterChanged() {
        // Drop an in-flight screenshot, without a fixed sleep for roster taps.
        settleUntil = maxOf(settleUntil, System.nanoTime())
    }

    @Synchronized fun record(name: String, start: Long) {
        val values = samples.getOrPut(name) { mutableListOf() }
        values.add((System.nanoTime() - start) / 1_000_000)
        if (name == "截图" && values.size >= 90) flush()
    }

    @Synchronized fun flush() {
        if (samples.isEmpty()) return
        val parts = samples.map { (label, observations) ->
            val v = observations.sorted()
            "$label${v.size}次 ${v[v.size/2]}/${v[(v.size*95-1)/100]}"
        }
        report?.accept("耗时 p50/p95 毫秒 · " + parts.joinToString(" · ") + " · 丢弃旧帧 $stale")
        stale = 0
        samples.clear()
    }

    @Synchronized private fun dispatched(name: String, start: Long, result: TouchResult?, filter: Boolean): TouchResult? {
        if (result is TouchResult.Completed) {
            if (filter) filterChanged()
            pendingFeedback = System.nanoTime()
            record(name, start)
        }
        return result
    }

    suspend fun tap(x: Float, y: Float, pkg: String, filter: Boolean): TouchResult? {
        val start = System.nanoTime()
        return dispatched(if (filter) "筛选点击" else "点击", start, device.tap(x, y, pkg), filter)
    }
    suspend fun swipe(x: Float, y: Float, u: Float, v: Float, duration: Long, hold: Long, pkg: String): TouchResult? {
        val start = System.nanoTime()
        return dispatched("滑动", start, device.swipe(x, y, u, v, duration, hold, pkg), false)
    }

    suspend fun capture(): DeviceFrame? {
        while (true) {
            val until = settleUntil
            if (until != Long.MIN_VALUE) {
                val remaining = until - System.nanoTime()
                if (remaining > 0) delay(remaining / 1_000_000L + 1)
            }
            val started = System.nanoTime()
            val frame = device.capture()
            synchronized(this) {
                record("截图", started)
                if (started >= settleUntil) {
                    pendingFeedback?.takeIf { started >= it }?.let {
                        record("动作后新帧", it)
                        pendingFeedback = null
                    }
                    return frame
                }
                stale++
            }
        }
    }
}
