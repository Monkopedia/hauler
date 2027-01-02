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
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.plus
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.Executor
import java.util.concurrent.RejectedExecutionException
import kotlin.test.Test
import kotlin.test.assertEquals

/** JVM-only because these need a multi-threaded or an executor-backed dispatcher. */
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

    @Test
    fun asyncHauler_rejectedTask_doesNotHoldBackLaterBoxes() =
        runTest {
            val messages = ConcurrentLinkedQueue<String>()
            var rejecting = true
            val executor =
                Executor {
                    if (rejecting) throw RejectedExecutionException()
                    it.run()
                }
            withContext(Dispatchers.Default) {
                coroutineScope {
                    val async = Hauler { messages.add(it.message) }.asAsync(this + executor.asCoroutineDispatcher())
                    async.info("rejected")
                    rejecting = false
                    async.info("accepted")
                }
            }
            assertEquals(listOf("rejected", "accepted"), messages.toList())
        }
}
