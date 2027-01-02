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
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class WarehouseTest {
    private fun box(
        level: Level = Level.INFO,
        loggerName: String = "com.example.Test",
        message: String = "test message",
        timestamp: Long = 1000L,
        threadName: String? = "main",
    ) = Box(level, loggerName, message, timestamp, threadName)

    @Test
    fun dropBox_sendsToDelivery() =
        runTest {
            withContext(Dispatchers.Default) {
                val warehouse = Warehouse(DeliveryRates())
                val dropBox = warehouse.requestPickup()
                val deliveryService = warehouse.deliveries()

                val received = mutableListOf<Box>()
                val collectJob =
                    launch {
                        deliveryService.streamDeliveries().collect { received.add(it) }
                    }
                delay(50) // let collection settle

                val testBox = box(message = "hello")
                dropBox.log(testBox)
                awaitCondition("the logged box to arrive") { received.isNotEmpty() }
                // Join before asserting (#52). assertEquals(listOf(..), received) is an
                // exact-count read expressed as list equality, and it ITERATES a bare list
                // the collector is still appending to -- the same CME shape #49 fixed.
                collectJob.cancelAndJoin()
                assertEquals(listOf(testBox), received)
                warehouse.close()
            }
        }

    @Test
    fun loadingDock_sendsToDelivery() =
        runTest {
            withContext(Dispatchers.Default) {
                val warehouse = Warehouse(DeliveryRates())
                val dock = warehouse.requestDockPickup()
                val deliveryService = warehouse.deliveries()

                val received = mutableListOf<Box>()
                val boxes = listOf(box(message = "a"), box(message = "b"))
                val collectJob =
                    launch {
                        deliveryService.streamDeliveries().collect { received.add(it) }
                    }
                delay(50)

                dock.bulkLog(boxes.pack())
                awaitCondition("both logged boxes to arrive") { received.size >= 2 }
                collectJob.cancelAndJoin()
                assertEquals(boxes, received)
                warehouse.close()
            }
        }

    @Test
    fun replayCache_returnsHistoricalLogs() =
        runTest {
            val warehouse = Warehouse(DeliveryRates(defaultBoxRetention = 100))
            val dropBox = warehouse.requestPickup()
            val testBox = box(message = "historical")
            dropBox.log(testBox)

            val deliveryService = warehouse.deliveries()
            val received = deliveryService.dumpDeliveries().toList()
            assertEquals(listOf(testBox), received)
            warehouse.close()
        }

    @Test
    fun multipleDropBoxes_allFeedSameFlow() =
        runTest {
            withContext(Dispatchers.Default) {
                val warehouse = Warehouse(DeliveryRates())
                val drop1 = warehouse.requestPickup()
                val drop2 = warehouse.requestPickup()
                val deliveryService = warehouse.deliveries()

                val received = mutableListOf<Box>()
                val collectJob =
                    launch {
                        deliveryService.streamDeliveries().collect { received.add(it) }
                    }
                delay(50)

                drop1.log(box(message = "from1"))
                drop2.log(box(message = "from2"))
                awaitCondition { received.size >= 2 }
                collectJob.cancelAndJoin()
                assertEquals(2, received.size)
                assertTrue(received.any { it.message == "from1" })
                assertTrue(received.any { it.message == "from2" })
                warehouse.close()
            }
        }

    private suspend fun CustomerPickup.messages(): List<String> = get().unpack().map { it.message }

    /**
     * Two pickups on one Warehouse: log a box, run [close], log another. Returns what the first
     * pickup collected after [close], and the second pickup for the caller to check.
     */
    private suspend fun collectedAfter(close: suspend (Warehouse, CustomerPickup) -> Unit): Pair<List<String>, CustomerPickup> {
        val warehouse = Warehouse(DeliveryRates())
        val dropBox = warehouse.requestPickup()
        val service = warehouse.deliveries()
        val pickup = service.recurringCustomerPickup()
        val sibling = service.recurringCustomerPickup()
        dropBox.log(box(message = "before"))
        awaitCondition("the pickup to collect a box") { pickup.messages() == listOf("before") }
        awaitCondition("the sibling to collect a box") { sibling.messages() == listOf("before") }

        close(warehouse, pickup)
        dropBox.log(box(message = "after"))
        delay(100) // time for a collector that wrongly survived to buffer the box
        return pickup.messages() to sibling
    }

    // #66: a pickup's collector used to outlive its Warehouse.
    @Test
    fun close_stopsEveryPickup() =
        runTest {
            withContext(Dispatchers.Default) {
                val (after, sibling) = collectedAfter { warehouse, _ -> warehouse.close() }
                assertEquals(emptyList(), after, "collected after Warehouse.close()")
                assertEquals(emptyList(), sibling.messages(), "collected by the sibling after Warehouse.close()")
            }
        }

    // Control for close_stopsEveryPickup: closing one pickup stops that one only.
    @Test
    fun closingAPickup_stopsOnlyThatPickup() =
        runTest {
            withContext(Dispatchers.Default) {
                val (after, sibling) = collectedAfter { _, pickup -> pickup.close() }
                assertEquals(emptyList(), after, "collected after CustomerPickup.close()")
                awaitCondition("the sibling to keep collecting") { sibling.messages() == listOf("after") }
                sibling.close()
            }
        }

    // close() stops pickups, not the Warehouse's flow: a DropBox still logs and the replay still
    // dumps, but a CustomerPickup requested now is handed out and never collects anything (#38).
    @Test
    fun close_leavesNewPickupsEmpty() =
        runTest {
            withContext(Dispatchers.Default) {
                val warehouse = Warehouse(DeliveryRates())
                warehouse.close()
                warehouse.requestPickup().log(box(message = "after close"))

                val service = warehouse.deliveries()
                assertEquals(listOf("after close"), service.dumpDeliveries().toList().map { it.message })
                val recurring = service.recurringCustomerPickup()
                val dump = service.dumpCustomerPickup()
                delay(100) // time for a collector that wrongly started to buffer the replay
                assertEquals(emptyList(), recurring.messages(), "recurring pickup requested after close()")
                assertEquals(emptyList(), dump.messages(), "dump pickup requested after close()")
            }
        }
}
