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

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.plus
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import kotlin.coroutines.CoroutineContext
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

class AsyncHaulerTest {
    private fun box(
        level: Level = Level.INFO,
        loggerName: String = "com.example.Test",
        message: String = "test message",
        timestamp: Long = 1000L,
        threadName: String? = "main",
    ) = Box(level, loggerName, message, timestamp, threadName)

    @Test
    fun asyncHauler_emitsToUnderlying() =
        runTest {
            val collected = mutableListOf<Box>()
            val hauler = Hauler { collected.add(it) }
            val async = hauler.asAsync(this)

            val testBox = box(message = "async test")
            async.emit(testBox)
            withTimeout(2.seconds) {
                while (collected.isEmpty()) delay(10)
            }
            assertEquals(1, collected.size)
            assertEquals("async test", collected[0].message)
        }

    @Test
    fun asyncHauler_multipleEmissions() =
        runTest {
            val collected = mutableListOf<Box>()
            val hauler = Hauler { collected.add(it) }
            val async = hauler.asAsync(this)

            repeat(5) { i ->
                async.emit(box(message = "msg$i"))
            }
            withTimeout(2.seconds) {
                while (collected.size < 5) delay(10)
            }
            assertEquals(5, collected.size)
        }

    @Test
    fun asyncHauler_shipSetsLevel() =
        runTest {
            val collected = mutableListOf<Box>()
            val hauler = Hauler { collected.add(it) }
            val async = hauler.asAsync(this)

            async.ship(Level.ERROR, "error msg")
            withTimeout(2.seconds) {
                while (collected.isEmpty()) delay(10)
            }
            assertEquals(Level.ERROR, collected[0].level)
            assertTrue(collected[0].message.contains("error msg"))
        }

    @Test
    fun asyncHauler_levelShortcuts() =
        runTest {
            val collected = mutableListOf<Box>()
            val hauler = Hauler { collected.add(it) }
            val async = hauler.asAsync(this)

            async.error("e")
            async.warn("w")
            async.info("i")
            async.debug("d")
            async.trace("t")

            withTimeout(2.seconds) {
                while (collected.size < 5) delay(10)
            }
            assertEquals(Level.ERROR, collected[0].level)
            assertEquals(Level.WARN, collected[1].level)
            assertEquals(Level.INFO, collected[2].level)
            assertEquals(Level.DEBUG, collected[3].level)
            assertEquals(Level.TRACE, collected[4].level)
        }

    @Test
    fun asyncHauler_shipWithMetadata() =
        runTest {
            val collected = mutableListOf<Box>()
            val hauler = Hauler { collected.add(it) }
            val async = hauler.asAsync(this)

            async.ship(Level.INFO, "meta", metadata = mapOf("key" to "val"))
            withTimeout(2.seconds) {
                while (collected.isEmpty()) delay(10)
            }
            assertEquals(mapOf("key" to "val"), collected[0].metadata)
        }

    @Test
    fun asyncHauler_shipWithThrowable() =
        runTest {
            val collected = mutableListOf<Box>()
            val hauler = Hauler { collected.add(it) }
            val async = hauler.asAsync(this)

            async.ship(Level.ERROR, "oops", RuntimeException("boom"))
            withTimeout(2.seconds) {
                while (collected.isEmpty()) delay(10)
            }
            assertTrue(collected[0].message.contains("oops"))
            assertTrue(collected[0].message.contains("boom"))
        }

    /** A later box must not overtake one whose downstream emit is suspended (#62). */
    @Test
    fun asyncHauler_keepsOrder_whenDownstreamSuspends() =
        runTest {
            val messages = mutableListOf<String>()
            val hauler =
                Hauler {
                    if (it.message == "0") delay(100)
                    messages.add(it.message)
                }
            // Also covers that the AsyncHauler does not keep the scope from completing.
            coroutineScope {
                val async = hauler.asAsync(this)
                repeat(5) { async.emit(box(message = "$it")) }
            }
            assertEquals(List(5) { "$it" }, messages)
        }

    @Test
    fun asyncHauler_deliversInline_onUnconfined() {
        val messages = mutableListOf<String>()
        val async = Hauler { messages.add(it.message) }.asAsync(CoroutineScope(Dispatchers.Unconfined))
        repeat(5) { async.emit(box(message = "$it")) }
        assertEquals(List(5) { "$it" }, messages)
    }

    /** Like `Dispatchers.Main.immediate`, where anything dispatched waits for the turn to end. */
    @Test
    fun asyncHauler_deliversInline_onImmediateDispatcher() {
        val immediate =
            object : CoroutineDispatcher() {
                override fun isDispatchNeeded(context: CoroutineContext) = false

                // The turn never ends here, so a dispatched block never runs.
                override fun dispatch(
                    context: CoroutineContext,
                    block: Runnable,
                ) = Unit
            }
        val messages = mutableListOf<String>()
        val async = Hauler { messages.add(it.message) }.asAsync(CoroutineScope(immediate))
        repeat(5) { async.emit(box(message = "$it")) }
        assertEquals(List(5) { "$it" }, messages)
    }

    @Test
    fun asyncHauler_failedEmit_doesNotLoseLaterBoxes() =
        runTest {
            val messages = mutableListOf<String>()
            val failures = mutableListOf<String?>()
            val hauler =
                Hauler {
                    check(it.message != "0") { "boom" }
                    messages.add(it.message)
                }
            val handler = CoroutineExceptionHandler { _, error -> failures.add(error.message) }
            val async = hauler.asAsync(backgroundScope + SupervisorJob() + handler)
            repeat(5) { async.emit(box(message = "$it")) }
            testScheduler.runCurrent()
            assertEquals(listOf<String?>("boom"), failures)
            assertEquals(List(4) { "${it + 1}" }, messages)
        }

    /** Boxes whose coroutine was cancelled must not hold back later ones (#62). */
    @Test
    fun asyncHauler_cancelledDeliveries_goOutWithNextBox() =
        runTest {
            val messages = mutableListOf<String>()
            val scope = backgroundScope + SupervisorJob()
            val async = Hauler { messages.add(it.message) }.asAsync(scope)
            async.info("before")
            scope.coroutineContext.cancelChildren()
            async.info("after")
            testScheduler.runCurrent()
            assertEquals(listOf("before", "after"), messages)
        }

    @Test
    fun asyncHauler_cancelledMidBacklog_deliversRestWithNextBox() =
        runTest {
            val messages = mutableListOf<String>()
            val hauler =
                Hauler {
                    if (it.message == "1") delay(100)
                    messages.add(it.message)
                }
            val scope = backgroundScope + SupervisorJob()
            val async = hauler.asAsync(scope)
            repeat(3) { async.info("$it") }
            testScheduler.runCurrent()
            scope.coroutineContext.cancelChildren()
            async.info("3")
            testScheduler.runCurrent()
            // "1" was already being emitted when it was cancelled.
            assertEquals(listOf("0", "2", "3"), messages)
        }

    @Test
    fun asyncHauler_failedEmitMidBacklog_stillDeliversRest() =
        runTest {
            val messages = mutableListOf<String>()
            val failures = mutableListOf<String?>()
            val hauler =
                Hauler {
                    check(it.message != "1") { "boom" }
                    messages.add(it.message)
                }
            val handler = CoroutineExceptionHandler { _, error -> failures.add(error.message) }
            val scope = backgroundScope + SupervisorJob() + handler
            val async = hauler.asAsync(scope)
            repeat(3) { async.info("$it") }
            // Leaves only the coroutine launched for "3" to deliver all four.
            scope.coroutineContext.cancelChildren()
            async.info("3")
            testScheduler.runCurrent()
            assertEquals(listOf<String?>("boom"), failures)
            assertEquals(listOf("0", "2", "3"), messages)
        }

    @Test
    fun asyncHauler_stopsDelivering_whenScopeCancelled() =
        runTest {
            val messages = mutableListOf<String>()
            val scope = backgroundScope + SupervisorJob()
            val hauler =
                Hauler {
                    messages.add(it.message)
                    if (it.message == "1") scope.cancel()
                }
            val async = hauler.asAsync(scope)
            repeat(5) { async.info("$it") }
            testScheduler.runCurrent()
            assertEquals(listOf("0", "1"), messages)
        }
}
