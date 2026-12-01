/*
 * YukiHook - A modern hook API and Xposed module solution.
 * Copyright (C) 2019 HighCapable
 * https://github.com/HighCapable/YukiHook
 *
 * Apache License Version 2.0
 *
 * Licensed under the Apache License, Version 2.0 (the "License").
 * You may not use this file except in compliance with the License.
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
 * This file is created by fankes on 2026/9/6.
 */
package com.highcapable.yukihookapi.runtime.xposed82

import android.content.Context
import android.content.SharedPreferences
import android.system.Os
import android.system.OsConstants
import com.highcapable.kavaref.KavaRef.Companion.resolve
import com.highcapable.kavaref.extension.lazyClass
import com.highcapable.yukihookapi.runtime.YukiHookBridge
import com.highcapable.yukihookapi.runtime.bridge.PreferencesBridge
import com.highcapable.yukihookapi.runtime.bridge.hooker.ClassicHookerBridge
import com.highcapable.yukihookapi.runtime.bridge.hooker.HookPoint
import com.highcapable.yukihookapi.runtime.bridge.hooker.HookerBridge
import de.robv.android.xposed.XSharedPreferences
import java.io.File
import java.lang.reflect.InvocationTargetException
import java.util.concurrent.ConcurrentHashMap

/**
 * Framework-readable module storage shared through [XSharedPreferences].
 */
internal object Xposed82Preferences {

    private val ContextImplClass by lazyClass("android.app.ContextImpl")

    private val readableFiles = ConcurrentHashMap<String, Boolean>()
    private var hooksInstalled = false

    fun open(hostEnvironment: Boolean) = if (hostEnvironment) Host else Module

    /**
     * Installs permission compatibility only in the injected module process.
     * @param packageName the package name of the module.
     */
    @Synchronized
    fun installHooks(packageName: String) {
        if (hooksInstalled) return

        val scope = ContextImplClass.resolve().optional(silent = true)
        val permissions = scope.firstMethodOrNull {
            name = "setFilePermissionsFromMode"
            parameters(String::class, Int::class, Int::class)
        }?.self ?: return
        val preferences = scope.firstMethodOrNull {
            name = "getSharedPreferences"
            parameters(File::class, Int::class)
        }?.self ?: return
        val deletePreferences = scope.firstMethodOrNull {
            name = "deleteSharedPreferences"
            parameters(String::class)
        }?.self ?: return
        val preferencePath = scope.firstMethodOrNull {
            name = "getSharedPreferencesPath"
            parameters(String::class)
        } ?: return

        val registration = YukiHookBridge.hookRegistration
        val permissionHook = registration.hook(HookPoint.Executable(permissions), registration.defaultPriority, object : ClassicHookerBridge {
            override fun beforeHooked(param: ClassicHookerBridge.Param) {
                val path = param.args[0] as? String ?: return
                if (!readableFiles.containsKey(path)) return

                @Suppress("DEPRECATION", "WorldReadableFiles")
                param.args[1] = (param.args[1] as Int) or Context.MODE_WORLD_READABLE
            }
        })

        var deleteHook: HookerBridge? = null
        @Suppress("DEPRECATION", "WorldReadableFiles", "SetWorldReadable") try {
            deleteHook = registration.hook(HookPoint.Executable(deletePreferences), registration.defaultPriority, object : ClassicHookerBridge {
                override fun beforeHooked(param: ClassicHookerBridge.Param) {
                    val context = param.instance as? Context ?: return
                    if (context.packageName != packageName) return

                    val name = param.args[0] as? String ?: return
                    val file = preferencePath.of(context).invoke<File>(name) ?: return
                    readableFiles.remove(file.path)
                }
            })
            registration.hook(HookPoint.Executable(preferences), registration.defaultPriority, object : ClassicHookerBridge {
                override fun afterHooked(param: ClassicHookerBridge.Param) {
                    val context = param.instance as? Context ?: return
                    if (context.packageName != packageName) return

                    val file = param.args[0] as? File ?: return
                    val mode = param.args[1] as? Int ?: return
                    if (mode and Context.MODE_WORLD_READABLE == 0) return

                    // Only retry Android's mode rejection, not unrelated storage or security failures.
                    val failure = param.throwable as? SecurityException ?: return
                    if (failure.message != "MODE_WORLD_READABLE no longer supported") return

                    runCatching {
                        val result = Xposed82ExecutableInvoker.invokeOriginal(
                            param.member, context, arrayOf<Any?>(file, mode and Context.MODE_WORLD_READABLE.inv())
                        )
                        readableFiles[file.path] = true

                        // Loading may restore a private backup over the XML before the first read.
                        (result as SharedPreferences).contains("")
                        // Hosts need to traverse the module data directory to reach the shared file.
                        val dataDir = context.applicationInfo.dataDir
                        Os.chmod(dataDir, Os.stat(dataDir).st_mode or OsConstants.S_IXOTH)
                        // Existing files may be read without another disk write reaching the permission hook.
                        check(!file.exists() || file.setReadable(true, false)) {
                            "Cannot make module preferences readable: ${file.path}"
                        }
                        param.result = result
                    }.onFailure {
                        readableFiles.remove(file.path)
                        param.throwable = if (it is InvocationTargetException)
                            it.targetException
                        else it
                    }
                }
            })
            hooksInstalled = true
        } finally {
            if (!hooksInstalled) {
                deleteHook?.remove()
                permissionHook.remove()
            }
        }
    }

    private object Module : PreferencesBridge {

        private val modulePreferences = mutableMapOf<String, SharedPreferences>()

        override val isAvailable get() = YukiHookBridge.isModuleActive

        @Synchronized
        override fun open(context: Context?, packageName: String, name: String): SharedPreferences {
            if (context == null) return Host.open(context, packageName, name)

            return modulePreferences.getOrPut(context.toString() + name) {
                try {
                    @Suppress("DEPRECATION", "WorldReadableFiles")
                    context.getSharedPreferences(name, Context.MODE_WORLD_READABLE)
                } catch (e: SecurityException) {
                    if (!isAvailable || e.message != "MODE_WORLD_READABLE no longer supported") throw e
                    context.getSharedPreferences(name, Context.MODE_PRIVATE)
                }
            }
        }
    }

    /**
     * Isolated because [XSharedPreferences] is not present in an ordinary module process.
     */
    private object Host : PreferencesBridge {

        private val hostPreferences = mutableMapOf<String, Pair<XSharedPreferences, SharedPreferences>>()

        override val isAvailable get() = YukiHookBridge.isAvailable

        @Synchronized
        override fun open(context: Context?, packageName: String, name: String): SharedPreferences {
            check(YukiHookBridge.isAvailable) {
                "XSharedPreferences requires an attached Xposed host or a module context."
            }
            val (preferences, storage) = hostPreferences.getOrPut("$packageName/$name") {
                val preferences = XSharedPreferences(packageName, name)
                preferences to ReadOnlyPreferences(preferences)
            }

            @Suppress("DEPRECATION")
            preferences.makeWorldReadable()
            preferences.reload()

            return storage
        }
    }

    private class ReadOnlyPreferences(private val preferences: SharedPreferences) : SharedPreferences by preferences {

        override fun registerOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener) {
            try {
                preferences.registerOnSharedPreferenceChangeListener(listener)
            } catch (_: UnsupportedOperationException) {
                // Original `XSharedPreferences` has no change notifications, compatible forks may support them.
            }
        }

        override fun unregisterOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener) {
            try {
                preferences.unregisterOnSharedPreferenceChangeListener(listener)
            } catch (_: UnsupportedOperationException) {
                // Original `XSharedPreferences` has no change notifications, compatible forks may support them.
            }
        }

        override fun edit() = throw UnsupportedOperationException("Module shared preferences are read-only in a host process.")
    }
}