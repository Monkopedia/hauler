/*
 * Copyright (C) 2026 Jason Monk <monkopedia@gmail.com>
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
 */
package com.monkopedia.hauler

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentLinkedQueue
import kotlin.test.Test
import kotlin.test.assertEquals

/** JVM-only because it needs a multi-threaded dispatcher; on JS it could not fail. */
class AsyncHaulerOrderJvmTest {
    @Test
    fun asyncHauler_keepsOrder_onMultiThreadedDispatcher() =
        runTest {
            val expected = List(2000) { "$it" }
            var reorderedRuns = 0
            repeat(20) {
                val messages = ConcurrentLinkedQueue<String>()
                withContext(Dispatchers.Default) {
                    coroutineScope {
                        val async = Hauler { messages.add(it.message) }.asAsync(this)
                        expected.forEach { async.info(it) }
                    }
                }
                assertEquals(expected.size, messages.size)
                if (messages.toList() != expected) reorderedRuns++
            }
            assertEquals(0, reorderedRuns, "runs delivered out of order, of 20")
        }
}
