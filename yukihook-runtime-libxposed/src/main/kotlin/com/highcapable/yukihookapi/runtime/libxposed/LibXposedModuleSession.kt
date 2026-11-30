/*
 * YukiHook - A modern hook API and Xposed module solution.
 * Copyright (C) 2019 HighCapable
 * https://github.com/HighCapable/YukiHook
 *
 * Apache License Version 2.0
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     https://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 *
 * This file is created by fankes on 2026/9/27.
 */
package com.highcapable.yukihookapi.runtime.libxposed

import android.util.Log
import com.highcapable.yukihookapi.runtime.bridge.session.ModuleSessionBridge
import com.highcapable.yukihookapi.runtime.libxposed.generated.YukiHookProperties
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * Tracks managed uses and freezes an idle module instance without blocking callback admission while waiting.
 */
internal class LibXposedModuleSession : ModuleSessionBridge {

    private val lock = ReentrantLock()
    private val idle = lock.newCondition()
    private var uses = 0
    private var frozen = false

    override fun enter() = lock.withLock {
        if (!frozen) {
            uses++
            true
        } else false
    }

    override fun leave() {
        lock.withLock {
            check(uses > 0) { "Unbalanced module session use." }
            uses--
            if (uses == 0) idle.signalAll()
        }
    }

    override fun freeze() = freeze(0)

    override fun freeze(timeoutMillis: Long): Boolean {
        require(timeoutMillis >= 0) {
            "The module session wait must not be negative."
        }

        var reason: String? = null
        val retired = lock.withLock {
            val budget = TimeUnit.MILLISECONDS.toNanos(timeoutMillis)
            val started = System.nanoTime()

            while (uses != 0) {
                val remaining = budget - (System.nanoTime() - started)
                if (remaining <= 0) {
                    reason = "Module reload refused: $uses managed use(s) still active after a wait of up to $timeoutMillis ms."
                    return@withLock false
                }

                try {
                    // Keep admission open until idle; a failed wait must not skip host callbacks.
                    idle.awaitNanos(remaining)
                } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                }

                // A signal can win the interruption race, leaving the flag set without throwing.
                if (Thread.currentThread().isInterrupted) {
                    reason = "Module reload refused: interrupted while waiting for $uses managed use(s) to finish."
                    return@withLock false
                }
                if (System.nanoTime() - started >= budget) {
                    reason = "Module reload refused: the $timeoutMillis ms idle wait expired ($uses managed use(s) active)."
                    return@withLock false
                }
            }

            frozen = true
            true
        }

        reason?.let { Log.w(YukiHookProperties.PROJECT_YUKIHOOK_RUNTIME_NAME, it) }
        return retired
    }

    override fun resume() {
        lock.withLock { frozen = false }
    }

    override fun close() {
        lock.withLock { frozen = true }
    }
}