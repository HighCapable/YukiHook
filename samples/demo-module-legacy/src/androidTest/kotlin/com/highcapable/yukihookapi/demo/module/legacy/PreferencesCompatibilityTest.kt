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
 * This file is created by fankes on 2026/12/1.
 */
package com.highcapable.yukihookapi.demo.module.legacy

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import android.system.Os
import android.system.OsConstants
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import com.highcapable.yukihookapi.YukiHook
import com.highcapable.yukihookapi.hook.factory.preferences
import org.junit.Assert
import org.junit.Assume
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID

/**
 * Checks preference compatibility in an activated legacy demo on an Xposed device.
 */
@RunWith(AndroidJUnit4::class)
@SdkSuppress(minSdkVersion = 24)
class PreferencesCompatibilityTest {

    @Test
    fun activatedModuleRetriesRejectedWorldModeAndPropagatesPrivateFailure() {
        Assume.assumeTrue("The legacy demo must be activated before this test runs.", YukiHook.Status.isModuleActive)
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val name = "fallback_${UUID.randomUUID()}"
        val modes = mutableListOf<Int>()
        val privateFailure = SecurityException("Private storage access denied")
        var rejectPrivate = false
        val wrapped = object : ContextWrapper(context) {
            @Suppress("DEPRECATION", "WorldReadableFiles")
            override fun getSharedPreferences(name: String, mode: Int): SharedPreferences {
                modes += mode
                if (mode == MODE_WORLD_READABLE) throw SecurityException("MODE_WORLD_READABLE no longer supported")
                if (rejectPrivate) throw privateFailure
                return super.getSharedPreferences(name, mode)
            }
        }

        try {
            Assert.assertTrue(wrapped.preferences(name).edit().putString("key", "fallback").commit())
            Assert.assertEquals("fallback", context.getSharedPreferences(name, Context.MODE_PRIVATE).getString("key", null))
            @Suppress("DEPRECATION")
            Assert.assertEquals(listOf(Context.MODE_WORLD_READABLE, Context.MODE_PRIVATE), modes)

            modes.clear()
            rejectPrivate = true
            val thrown = Assert.assertThrows(SecurityException::class.java) {
                wrapped.preferences("${name}_failure").getBoolean("key")
            }
            Assert.assertSame(privateFailure, thrown)
            @Suppress("DEPRECATION")
            Assert.assertEquals(listOf(Context.MODE_WORLD_READABLE, Context.MODE_PRIVATE), modes)
        } finally {
            context.deleteSharedPreferences(name)
        }
    }

    @Test
    fun customSharedPreferencesPersistAndBecomeReadableWithoutExposingPrivateFiles() {
        Assume.assumeTrue("The legacy demo must be activated before this test runs.", YukiHook.Status.isModuleActive)
        Assume.assumeTrue("This test uses the original XSharedPreferences storage path.", YukiHook.Status.Executor.apiVersion < 93)
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val name = "compatibility_${UUID.randomUUID()}"
        val privateName = "private_${UUID.randomUUID()}"
        val sharedFile = File(context.applicationInfo.dataDir, "shared_prefs/$name.xml")
        val privateFile = File(context.applicationInfo.dataDir, "shared_prefs/$privateName.xml")
        val dataDirMode = Os.stat(context.applicationInfo.dataDir).st_mode

        try {
            val preferences = context.preferences(name)
            Assert.assertTrue(preferences.edit().putString("key", "shared").commit())
            Assert.assertEquals("shared", preferences.getString("key"))

            @Suppress("DEPRECATION", "WorldReadableFiles")
            val native = context.getSharedPreferences(name, Context.MODE_WORLD_READABLE)
            Assert.assertEquals("shared", native.getString("key", null))
            Assert.assertTrue(native.edit().putString("key", "updated").commit())
            Assert.assertEquals("updated", preferences.getString("key"))
            Assert.assertTrue(Os.stat(sharedFile.path).st_mode and OsConstants.S_IROTH != 0)
            Assert.assertEquals(dataDirMode or OsConstants.S_IXOTH, Os.stat(context.applicationInfo.dataDir).st_mode)

            Assert.assertTrue(context.getSharedPreferences(privateName, Context.MODE_PRIVATE).edit().putBoolean("private", true).commit())
            Assert.assertEquals(0, Os.stat(privateFile.path).st_mode and OsConstants.S_IROTH)

            Assert.assertTrue(context.deleteSharedPreferences(name))
            val recreated = context.getSharedPreferences(name, Context.MODE_PRIVATE)
            Assert.assertTrue(recreated.edit().putString("key", "private").commit())
            Assert.assertEquals("private", recreated.getString("key", null))
            Assert.assertEquals(0, Os.stat(sharedFile.path).st_mode and OsConstants.S_IROTH)
        } finally {
            context.deleteSharedPreferences(name)
            context.deleteSharedPreferences(privateName)
        }
    }
}