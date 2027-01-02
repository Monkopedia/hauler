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
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.yield

/**
 * Launched coroutines can start in any order, or be cancelled before they start, so a [Box] is
 * not tied to the one launched for it: whichever holds [delivering] delivers everything
 * [pending], oldest first. The lock is held across [Hauler.emit], so a later box cannot overtake
 * one whose emit suspends (#62).
 *
 * If deliveries are cancelled but the scope lives on (`cancelChildren`), the boxes still pending
 * go out, in order, with the next [emit].
 */
internal class AsyncHaulerImpl(
    private val hauler: Hauler,
    private val scope: CoroutineScope,
) : AsyncHauler {
    private val pending = Channel<Box>(Channel.UNLIMITED)
    private val delivering = Mutex()

    override fun emit(box: Box) {
        // Nothing launched in a cancelled scope runs, so pending would only grow.
        if (!scope.isActive) return
        pending.trySend(box)
        launchDelivery()
    }

    private fun launchDelivery() {
        scope.launch {
            delivering.withLock {
                while (true) {
                    val box = pending.tryReceive().getOrNull() ?: break
                    try {
                        hauler.emit(box)
                    } catch (error: Throwable) {
                        // The failure ends this coroutine, and it may be the only one left.
                        if (isActive) launchDelivery()
                        throw error
                    }
                    // Stop if cancelled, and don't hog the dispatcher for a whole backlog.
                    yield()
                }
            }
        }
    }
}
