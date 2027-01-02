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

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

internal class CustomerPickupImpl(
    private val deliveries: Deliveries,
    private val deliveryRates: DeliveryRates,
    parentScope: CoroutineScope,
) : CustomerPickup {
    // A child of parentScope's job, so closing the Warehouse stops the collector (#66); a supervisor,
    // so a collector that fails does not cancel parentScope or the other pickups on it.
    private val job = SupervisorJob(parentScope.coroutineContext[Job])
    private val lock = Mutex()
    private val circBuffer = CircularBuffer<Box>(maxOf(deliveryRates.defaultBoxRetention, deliveryRates.defaultPaletteSize))

    init {
        CoroutineScope(parentScope.coroutineContext + job).launch {
            deliveries
                .catch { deliveryRates.onDeliveryError(it) }
                .collect { box ->
                    lock.withLock {
                        circBuffer.add(box)
                    }
                }
        }
        // Finish along with the collector, so a dump pickup nobody closes does not stay attached to
        // parentScope after its replay ends.
        job.complete()
    }

    override suspend fun get(maxEntries: Int): Palette {
        // maxEntries arrives over RPC: reject a bad value before the buffer is emptied, so a
        // failed call cannot discard what the pickup is holding (#68).
        require(maxEntries >= 0) { "maxEntries must be >= 0, was $maxEntries" }
        val items =
            lock.withLock {
                val all = circBuffer.toListAndClear()
                if (all.size > maxEntries) {
                    all.drop(maxEntries).forEach { circBuffer.add(it) }
                    all.take(maxEntries)
                } else {
                    all
                }
            }
        return items.pack()
    }

    override suspend fun close() {
        try {
            super.close()
        } finally {
            job.cancel()
        }
    }
}
