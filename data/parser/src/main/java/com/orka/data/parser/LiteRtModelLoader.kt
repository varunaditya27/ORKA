package com.orka.data.parser

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import com.google.ai.edge.litertlm.Backend
import com.google.ai.edge.litertlm.Content
import com.google.ai.edge.litertlm.Contents
import com.google.ai.edge.litertlm.Conversation
import com.google.ai.edge.litertlm.ConversationConfig
import com.google.ai.edge.litertlm.Engine
import com.google.ai.edge.litertlm.EngineConfig
import com.google.ai.edge.litertlm.Message
import com.google.ai.edge.litertlm.MessageCallback
import com.google.ai.edge.litertlm.SamplerConfig
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.util.concurrent.CountDownLatch
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Prompt and answer share this budget, and memory is set aside for all of it. The longest prompt is
 * about 1,300 tokens and an answer a few hundred.
 */
private const val MAX_TOKENS = 4096

/** More threads than fast cores makes the fast ones wait for the slow ones. */
private const val MAX_CPU_THREADS = 4

/**
 * Runs `.litertlm` models with LiteRT-LM: on the GPU where that works, otherwise on the CPU. There
 * is no NPU attempt, because that needs vendor libraries the app doesn't ship and a model compiled
 * for the exact chip.
 */
@Singleton
class LiteRtModelLoader @Inject constructor(
    @ApplicationContext private val context: Context,
) : ModelLoader {
    private val guard by lazy {
        BackendGuard(context.getSharedPreferences("orka_model_guard", Context.MODE_PRIVATE)) { lastExit(context) }
    }

    override fun load(modelPath: String, retry: Boolean): LoadedModel {
        val file = File(modelPath)
        val model = "${file.name}:${file.length()}"
        if (retry) guard.forgive()

        var failure: Throwable? = null
        for (name in guard.usable(model, listOf(GPU, CPU))) {
            val backend = if (name == GPU) Backend.GPU() else Backend.CPU(Runtime.getRuntime().availableProcessors().coerceIn(1, MAX_CPU_THREADS))
            guard.begin(model, name)
            var engine: Engine? = null
            try {
                engine = Engine(EngineConfig(modelPath = modelPath, backend = backend, maxNumTokens = MAX_TOKENS, cacheDir = context.cacheDir.absolutePath))
                engine.initialize()
                return LiteRtModel(engine, guard, model, name)
            } catch (e: Throwable) {
                // A failed start may still hold memory the next attempt needs.
                runCatching { engine?.close() }
                failure = e
            } finally {
                guard.end()
            }
        }
        throw IllegalStateException("The model can't run on this phone", failure)
    }

    private companion object {
        const val GPU = "gpu"
        const val CPU = "cpu"
    }
}

private class LiteRtModel(
    private val engine: Engine,
    private val guard: BackendGuard,
    private val model: String,
    private val backend: String,
) : LoadedModel {
    @Volatile
    private var current: Conversation? = null

    override fun reply(instructions: String, message: String, isEnough: (String) -> Boolean): String {
        val config = ConversationConfig(
            systemInstruction = Contents.of(instructions),
            // Always the likeliest word. The answers are data to be read back, not prose.
            samplerConfig = SamplerConfig(topK = 1, topP = 1.0, temperature = 0.0, seed = 0),
        )
        guard.begin(model, backend)
        try {
            return engine.createConversation(config).use { conversation ->
                val text = StringBuffer()
                val done = CountDownLatch(1)
                var stopped = false
                var error: Throwable? = null
                current = conversation
                conversation.sendMessageAsync(
                    message,
                    object : MessageCallback {
                        override fun onMessage(message: Message) {
                            text.append(message.text())
                            if (!stopped && isEnough(text.toString())) {
                                stopped = true
                                conversation.cancelProcess()
                            }
                        }

                        override fun onDone() = done.countDown()

                        override fun onError(throwable: Throwable) {
                            // Stopping early is reported as an error too, but what was written stands.
                            if (throwable !is java.util.concurrent.CancellationException) error = throwable
                            done.countDown()
                        }
                    },
                )
                done.await()
                current = null
                error?.let { throw it }
                guard.worked(model, backend)
                text.toString()
            }
        } finally {
            current = null
            guard.end()
        }
    }

    override fun stop() {
        current?.cancelProcess()
    }

    override fun close() = engine.close()

    private fun Message.text(): String = contents.contents.filterIsInstance<Content.Text>().joinToString("") { it.text }
}

internal data class ProcessExit(val reason: Int, val timestamp: Long)

private fun lastExit(context: Context): ProcessExit? = runCatching {
    context.getSystemService(ActivityManager::class.java)
        .getHistoricalProcessExitReasons(context.packageName, 0, 1)
        .firstOrNull()?.let { ProcessExit(it.reason, it.timestamp) }
}.getOrNull()

/**
 * A graphics driver that can't handle the model doesn't throw, it takes the whole app down, and the
 * model is loaded when the app starts. Without a memory of that, the app would never open again. So
 * a note is left on disk while native code runs; if it is still there on the next start, Android is
 * asked why the app ended, and whatever was being tried is dropped if it was to blame.
 */
internal class BackendGuard(
    private val prefs: SharedPreferences,
    private val clock: () -> Long = System::currentTimeMillis,
    private val lastExit: () -> ProcessExit?,
) {
    init {
        prefs.getString(RUNNING, null)?.let { key ->
            val exit = lastExit()?.takeIf { it.timestamp >= prefs.getLong(SINCE, 0) }
            val strikes = prefs.getInt(key, 0) + blame(exit)
            prefs.edit(commit = true) { remove(RUNNING).remove(SINCE).putInt(key, strikes) }
        }
    }

    fun usable(model: String, backends: List<String>): List<String> = backends.filter { prefs.getInt(key(model, it), 0) < STRIKES_OUT }

    // commit(), not apply(): the note has to be on disk before anything can go wrong.
    fun begin(model: String, backend: String) = prefs.edit(commit = true) { putString(RUNNING, key(model, backend)).putLong(SINCE, clock()) }

    fun end() = prefs.edit(commit = true) { remove(RUNNING).remove(SINCE) }

    fun worked(model: String, backend: String) {
        if (prefs.contains(key(model, backend))) prefs.edit { remove(key(model, backend)) }
    }

    fun forgive() = prefs.edit(commit = true) { clear() }

    private fun key(model: String, backend: String) = "$backend|$model"

    private fun blame(exit: ProcessExit?): Int = when (exit?.reason) {
        // Certain to happen again.
        ApplicationExitInfo.REASON_CRASH_NATIVE -> STRIKES_OUT
        // The user, an update or a settings change ended it; that says nothing about the model.
        ApplicationExitInfo.REASON_USER_REQUESTED,
        ApplicationExitInfo.REASON_USER_STOPPED,
        ApplicationExitInfo.REASON_PERMISSION_CHANGE,
        ApplicationExitInfo.REASON_DEPENDENCY_DIED,
        ApplicationExitInfo.REASON_PACKAGE_STATE_CHANGE,
        ApplicationExitInfo.REASON_PACKAGE_UPDATED,
        ApplicationExitInfo.REASON_EXIT_SELF,
        ApplicationExitInfo.REASON_CRASH,
        -> 0
        // Out of memory, most likely. Once can be bad luck, twice in a row is the model.
        else -> 1
    }

    private companion object {
        const val RUNNING = "running"
        const val SINCE = "since"
        const val STRIKES_OUT = 2
    }
}
