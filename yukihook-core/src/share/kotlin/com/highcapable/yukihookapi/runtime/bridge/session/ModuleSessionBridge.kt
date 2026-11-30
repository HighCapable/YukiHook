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
package com.highcapable.yukihookapi.runtime.bridge.session

import androidx.annotation.RestrictTo

/**
 * Coordinates managed callbacks with the current module instance's retirement.
 * Locks cover state changes only, user callbacks never run while holding them.
 */
@RestrictTo(RestrictTo.Scope.LIBRARY_GROUP)
interface ModuleSessionBridge {

    /**
     * Acquires one use of this module instance, or returns false when it is retiring.
     * @return [Boolean] true if the use was acquired, false if the module instance is retiring.
     */
    fun enter(): Boolean

    /** Releases one acquired use. */
    fun leave()

    /**
     * Confirms that this module instance can retire, stopping new uses when no managed callback is running.
     *
     * A busy module instance remains active.
     * @return [Boolean] true if no managed callback is running, false if the instance is busy.
     */
    fun freeze(): Boolean

    /**
     * Waits for an idle module instance before stopping new uses.
     *
     * New uses remain allowed while waiting. A failed wait leaves the admission state unchanged.
     * Runtimes without timed coordination check immediately.
     * @param timeoutMillis the maximum time to wait for active uses to finish, zero to check immediately.
     * @return [Boolean] true if the instance can retire, false if it is busy or the wait is interrupted.
     */
    fun freeze(timeoutMillis: Long) = freeze()

    /** Reopens a module instance after a refused request, before disposal has started. */
    fun resume()

    /**
     * Rejects new uses permanently, leaving in-flight callbacks to finish.
     *
     * A failed restore closes its session before its retirement is scheduled.
     */
    fun close()
}