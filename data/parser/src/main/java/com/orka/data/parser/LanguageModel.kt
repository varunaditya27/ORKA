package com.orka.data.parser

import androidx.annotation.VisibleForTesting
import com.orka.core.model.ModelEngineStatus
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.DelicateCoroutinesApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** Reads a model file into memory. Blocks for seconds to minutes; throws if the phone can't run it. */
interface ModelLoader {
    /** [retry] forgets earlier failures: the user asked for another try. */
    fun load(modelPath: String, retry: Boolean): LoadedModel
}

interface LoadedModel : AutoCloseable {
    /**
     * Blocks until the model has finished, or until [isEnough] (called with everything written so
     * far) or [stop] ends it early. Returns what was written.
     */
    fun reply(instructions: String, message: String, isEnough: (String) -> Boolean): String

    /** Ends a running [reply] soon. Safe to call from any thread, and when nothing is running. */
    fun stop()
}

/**
 * The one on-device model the whole app shares.
 *
 * Its rules follow from what goes wrong with a multi-gigabyte model on a phone:
 *  - loading runs on its own, so whoever waits for it can stop waiting without throwing it away;
 *  - a model that couldn't start is not tried again on every question, only when asked to;
 *  - one reply at a time, and a suggestion nobody asked for gives way to a question someone did ask;
 *  - no question can wait forever, even if the native code never returns.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@Singleton
class LanguageModel @Inject constructor(loader: ModelLoader) {
    @VisibleForTesting
    var loader: ModelLoader = loader

    @VisibleForTesting
    var replyLimitMillis: Long = REPLY_LIMIT_MILLIS

    private class Loading(val path: String, val model: Deferred<LoadedModel?>)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    // Held for the whole of a reply: closing a model that is still writing crashes in native code.
    private val inUse = Mutex()
    private val lock = Any()
    private var loading: Loading? = null
    private var suggestion: Deferred<String?>? = null
    private var failuresInARow = 0
    private var hasBeenReloaded = false

    @Volatile
    private var stoppedAt: Long? = null

    private val _status = MutableStateFlow(ModelEngineStatus.IDLE)
    val status = _status.asStateFlow()

    /** Loads the model unless that is done, under way, or known not to work. */
    suspend fun load(path: String, retry: Boolean = false) {
        modelAt(path, retry).await()
    }

    /**
     * What the model answers, or null if there is no usable answer. A [isSuggestion] is optional: it
     * never causes the model to be loaded, and is dropped as soon as something else is asked.
     */
    suspend fun ask(path: String, instructions: String, message: String, isSuggestion: Boolean = false): String? {
        if (isSuggestion && status.value != ModelEngineStatus.READY) return null
        val model = modelAt(path, retry = false).await() ?: return null

        val reply = synchronized(lock) {
            if (!isSuggestion) suggestion?.cancel()
            scope.async { inUse.withLock { write(model, instructions, message) } }
                .also { if (isSuggestion) suggestion = it }
        }
        return try {
            withTimeoutOrNull(replyLimitMillis + STOP_LIMIT_MILLIS) { reply.await() }
                .also { if (it == null) giveUpIfStuck() }
        } catch (_: CancellationException) {
            // Either the caller is gone, or this suggestion had to make way.
            currentCoroutineContext().ensureActive()
            null
        } finally {
            reply.cancel()
        }
    }

    /** Frees the memory, after any reply in progress. */
    suspend fun unload() {
        val current = synchronized(lock) { loading.also { loading = null } } ?: return
        close(current)
        _status.value = ModelEngineStatus.IDLE
    }

    private suspend fun close(old: Loading) = withContext(NonCancellable) {
        val model = old.model.await() ?: return@withContext
        inUse.withLock { runCatching { model.close() } }
    }

    private fun modelAt(path: String, retry: Boolean): Deferred<LoadedModel?> = synchronized(lock) {
        val current = loading
        if (current != null && current.path == path && !(retry && status.value == ModelEngineStatus.FAILED)) {
            current.model
        } else {
            hasBeenReloaded = false
            start(path, retry, replacing = current)
        }
    }

    // Call with [lock] held.
    private fun start(path: String, retry: Boolean, replacing: Loading?): Deferred<LoadedModel?> {
        _status.value = ModelEngineStatus.LOADING
        failuresInARow = 0
        val model = scope.async {
            // Two of these don't fit in a phone's memory at once.
            replacing?.let { close(it) }
            try {
                loader.load(path, retry).also { _status.value = ModelEngineStatus.READY }
            } catch (e: Throwable) {
                e.printStackTrace()
                _status.value = ModelEngineStatus.FAILED
                null
            }
        }
        loading = Loading(path, model)
        return model
    }

    /**
     * The native call checks neither for cancellation nor for time, so a watchdog tells it to stop,
     * both when time is up and when nobody is waiting any more.
     */
    @OptIn(ExperimentalCoroutinesApi::class, DelicateCoroutinesApi::class) // ATOMIC: the finally block must always run
    private suspend fun write(model: LoadedModel, instructions: String, message: String): String? = coroutineScope {
        val finished = AtomicBoolean(false)
        val stopping = AtomicBoolean(false)
        val outOfTime = AtomicBoolean(false)
        val watchdog = launch(Dispatchers.Default, start = CoroutineStart.ATOMIC) {
            try {
                delay(replyLimitMillis)
                outOfTime.set(true)
            } finally {
                if (!finished.get()) {
                    stopping.set(true)
                    stoppedAt = System.nanoTime()
                    runCatching { model.stop() }
                }
            }
        }
        try {
            val text = withContext(Dispatchers.IO) {
                try {
                    // Asked again with every word, in case stop() came just before the start.
                    model.reply(instructions, message) { stopping.get() || it.length > MAX_REPLY_LENGTH || hasAnswer(it) }
                } finally {
                    finished.set(true)
                    stoppedAt = null
                }
            }
            failuresInARow = 0
            hasBeenReloaded = false
            // Cut off mid-answer is no answer, but one that was complete by then still counts.
            text.takeIf { !outOfTime.get() || hasAnswer(it) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            e.printStackTrace()
            if (++failuresInARow >= FAILURES_BEFORE_RELOAD) replaceBroken(model)
            null
        } finally {
            watchdog.cancelAndJoin()
        }
    }

    /** An engine that has started failing keeps failing. A fresh one may not, but one try has to do. */
    private fun replaceBroken(model: LoadedModel) = synchronized(lock) {
        val broken = loading ?: return
        if (broken.model.isCompleted && broken.model.getCompleted() !== model) return
        if (hasBeenReloaded) {
            loading = Loading(broken.path, CompletableDeferred(value = null))
            _status.value = ModelEngineStatus.FAILED
            scope.launch { close(broken) }
        } else {
            hasBeenReloaded = true
            start(broken.path, retry = false, replacing = broken)
        }
        Unit
    }

    /** Told to stop and still not back: the native side is stuck, and only a restart can fix that. */
    private fun giveUpIfStuck() {
        val since = stoppedAt ?: return
        if (System.nanoTime() - since < STOP_LIMIT_MILLIS * 900_000) return
        synchronized(lock) {
            val path = loading?.path ?: return
            loading = Loading(path, CompletableDeferred(value = null))
            _status.value = ModelEngineStatus.FAILED
        }
    }

    private companion object {
        /** Generous: a short answer from a 4B model has been seen to take most of a minute on a busy phone. */
        const val REPLY_LIMIT_MILLIS = 60_000L
        const val STOP_LIMIT_MILLIS = 10_000L
        const val FAILURES_BEFORE_RELOAD = 2

        /** Several times the longest valid answer. Beyond it the model is rambling. */
        const val MAX_REPLY_LENGTH = 6_000
    }
}
