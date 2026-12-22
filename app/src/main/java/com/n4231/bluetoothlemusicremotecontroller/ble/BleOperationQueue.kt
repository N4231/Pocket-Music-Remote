package com.n4231.bluetoothlemusicremotecontroller.ble

import android.util.Log
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

/**
 * Serializes all Android BLE GATT / GATT Server asynchronous operations.
 *
 * Prevents concurrent BLE stack errors and eliminates priority inversion:
 * High-priority operations (user transport/volume commands, state updates, CCCD setup)
 * always preempt low-priority chunk streams (album artwork binary notifications) between packets.
 */
class BleOperationQueue(
    private val tagName: String = "BleOpQueue"
) {
    private class QueuedOp(
        val description: String,
        val generation: Long,
        val timeoutMs: Long,
        val resultDeferred: CompletableDeferred<Boolean>,
        val starter: () -> Boolean
    )

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val executionMutex = Mutex()
    private val activeCallbackWaiter = AtomicReference<CompletableDeferred<Boolean>?>(null)

    private val highPriorityChannel = Channel<QueuedOp>(Channel.UNLIMITED)
    private val lowPriorityChannel = Channel<QueuedOp>(Channel.UNLIMITED)

    private val highGeneration = AtomicLong(0L)
    private val lowGeneration = AtomicLong(0L)

    init {
        scope.launch {
            processLoop()
        }
    }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    private suspend fun processLoop() {
        while (true) {
            // Always drain high-priority operations first to prevent priority inversion
            val nextOp: QueuedOp = highPriorityChannel.tryReceive().getOrNull()
                ?: select {
                    highPriorityChannel.onReceive { it }
                    lowPriorityChannel.onReceive { it }
                }

            executeSingleOp(nextOp)
        }
    }

    private suspend fun executeSingleOp(op: QueuedOp) {
        executionMutex.withLock {
            val isLow = op.description.startsWith("low:")
            val validGen = if (isLow) lowGeneration.get() else highGeneration.get()
            if (op.generation != validGen) {
                op.resultDeferred.complete(false)
                return@withLock
            }

            val callbackSignal = CompletableDeferred<Boolean>()
            activeCallbackWaiter.set(callbackSignal)

            val started = try {
                op.starter()
            } catch (t: Throwable) {
                Log.w(tagName, "BLE op '${op.description}' threw exception", t)
                false
            }

            if (!started) {
                activeCallbackWaiter.compareAndSet(callbackSignal, null)
                op.resultDeferred.complete(false)
                return@withLock
            }

            val completedOk = withTimeoutOrNull(op.timeoutMs) {
                callbackSignal.await()
            } ?: run {
                Log.w(tagName, "BLE op '${op.description}' timed out after ${op.timeoutMs}ms")
                false
            }

            activeCallbackWaiter.compareAndSet(callbackSignal, null)
            op.resultDeferred.complete(completedOk)
        }
    }

    /**
     * Enqueues a high-priority GATT operation (Command writes, MTU, CCCD, state notifications)
     * and suspends until the GATT callback fires or times out.
     */
    suspend fun enqueueHighPriority(
        description: String,
        timeoutMs: Long = 2500L,
        starter: () -> Boolean
    ): Boolean {
        val deferred = CompletableDeferred<Boolean>()
        val op = QueuedOp(
            description = "high:$description",
            generation = highGeneration.get(),
            timeoutMs = timeoutMs,
            resultDeferred = deferred,
            starter = starter
        )
        highPriorityChannel.trySend(op)
        return deferred.await()
    }

    /**
     * Fire-and-forget enqueue for high-priority operations from non-suspending callbacks.
     */
    fun launchHighPriority(
        description: String,
        timeoutMs: Long = 2500L,
        starter: () -> Boolean
    ) {
        val deferred = CompletableDeferred<Boolean>()
        val op = QueuedOp(
            description = "high:$description",
            generation = highGeneration.get(),
            timeoutMs = timeoutMs,
            resultDeferred = deferred,
            starter = starter
        )
        highPriorityChannel.trySend(op)
    }

    /**
     * Enqueues a low-priority GATT operation (e.g. a single ArtworkChunk packet).
     * Automatically yields between packets whenever high-priority operations arrive.
     */
    suspend fun enqueueLowPriority(
        description: String,
        timeoutMs: Long = 2000L,
        starter: () -> Boolean
    ): Boolean {
        val deferred = CompletableDeferred<Boolean>()
        val op = QueuedOp(
            description = "low:$description",
            generation = lowGeneration.get(),
            timeoutMs = timeoutMs,
            resultDeferred = deferred,
            starter = starter
        )
        lowPriorityChannel.trySend(op)
        return deferred.await()
    }

    /**
     * Called from BluetoothGattCallback / BluetoothGattServerCallback when an in-flight
     * BLE operation finishes.
     */
    fun onOperationCallback(success: Boolean = true) {
        activeCallbackWaiter.getAndSet(null)?.complete(success)
    }

    /**
     * Drops all queued low-priority operations (e.g. obsolete artwork chunks when track changes).
     */
    fun cancelPendingLowPriority() {
        lowGeneration.incrementAndGet()
        while (true) {
            val dropped = lowPriorityChannel.tryReceive().getOrNull() ?: break
            dropped.resultDeferred.complete(false)
        }
    }

    /**
     * Flushes all queued operations and releases any waiting GATT callback (on disconnect or role switch).
     */
    fun clearAll() {
        highGeneration.incrementAndGet()
        lowGeneration.incrementAndGet()
        while (true) {
            val dropped = highPriorityChannel.tryReceive().getOrNull() ?: break
            dropped.resultDeferred.complete(false)
        }
        while (true) {
            val dropped = lowPriorityChannel.tryReceive().getOrNull() ?: break
            dropped.resultDeferred.complete(false)
        }
        activeCallbackWaiter.getAndSet(null)?.complete(false)
    }
}
