package com.orka.data.parser

import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Stands in for the native library: blocking, one word at a time, and stoppable from outside. */
internal class FakeModel(
    private val onLoad: (attempt: Int) -> Unit = {},
    private val answer: (message: String) -> String = { "" },
) : ModelLoader, LoadedModel {
    val loads = CopyOnWriteArrayList<Boolean>()
    val asked = CopyOnWriteArrayList<String>()
    @Volatile var written = ""
    @Volatile var closed = 0
    @Volatile var stops = 0
    @Volatile var ignoresStop = false

    /** While set, a reply writes nothing and waits, as a slow phone would. */
    @Volatile var hold: CountDownLatch? = null

    @Volatile private var stopped = false

    override fun load(modelPath: String, retry: Boolean): LoadedModel {
        loads += retry
        onLoad(loads.size)
        return this
    }

    override fun reply(instructions: String, message: String, isEnough: (String) -> Boolean): String {
        stopped = false
        asked += message
        hold?.let { while (!it.await(5, TimeUnit.MILLISECONDS)) if (stopped && !ignoresStop) return "" }
        val text = StringBuilder()
        for (piece in answer(message).chunked(7)) {
            text.append(piece)
            written = text.toString()
            if (stopped || isEnough(written)) break
        }
        return text.toString()
    }

    override fun stop() {
        stops++
        stopped = true
    }

    override fun close() {
        closed++
    }
}
