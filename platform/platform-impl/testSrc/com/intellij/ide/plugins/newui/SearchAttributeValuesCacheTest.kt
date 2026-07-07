// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.ide.plugins.newui

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.io.IOException

@OptIn(ExperimentalCoroutinesApi::class)
internal class SearchAttributeValuesCacheTest {
  @Test
  fun `getCachedOrScheduleLoad does not wait for a slow load and returns values once loaded`(): Unit = runTest {
    val slowResponse = CompletableDeferred<List<String>>()
    val onLoadedValues = mutableListOf<List<String>>()
    val cache = SearchAttributeValuesCache(backgroundScope, load = { slowResponse.await() }, onLoaded = { onLoadedValues.add(it) })

    // the load is stalled: the very first call must return immediately with no values
    assertThat(cache.getCachedOrScheduleLoad()).isNull()
    advanceUntilIdle()
    assertThat(cache.getCachedOrScheduleLoad())
      .describedAs("a stalled load must not block or publish values")
      .isNull()

    slowResponse.complete(listOf("Tag1", "Tag2"))
    advanceUntilIdle()

    assertThat(cache.getCachedOrScheduleLoad()).containsExactly("Tag1", "Tag2")
    assertThat(onLoadedValues)
      .describedAs("onLoaded is invoked exactly once with the loaded values")
      .containsExactly(listOf("Tag1", "Tag2"))
  }

  @Test
  fun `repeated calls while a load is in flight do not start extra loads`(): Unit = runTest {
    var loadCount = 0
    val slowResponse = CompletableDeferred<List<String>>()
    val cache = SearchAttributeValuesCache(backgroundScope, load = { loadCount++; slowResponse.await() }, onLoaded = {})

    cache.getCachedOrScheduleLoad()
    advanceUntilIdle()
    cache.getCachedOrScheduleLoad()
    cache.getCachedOrScheduleLoad()
    advanceUntilIdle()
    assertThat(loadCount).describedAs("in-flight load is reused").isEqualTo(1)

    slowResponse.complete(listOf("value"))
    advanceUntilIdle()
    assertThat(cache.getCachedOrScheduleLoad()).containsExactly("value")
    assertThat(loadCount).describedAs("cached values do not trigger a reload").isEqualTo(1)
  }

  @Test
  fun `empty and failed loads are not cached and are retried on the next call`(): Unit = runTest {
    var attempt = 0
    val onLoadedValues = mutableListOf<List<String>>()
    val cache = SearchAttributeValuesCache(
      backgroundScope,
      load = {
        when (attempt++) {
          0 -> emptyList()
          1 -> throw IOException("network is down")
          else -> listOf("Tag")
        }
      },
      onLoaded = { onLoadedValues.add(it) },
    )

    assertThat(cache.getCachedOrScheduleLoad()).isNull()
    advanceUntilIdle() // empty result: not cached, no callback
    assertThat(cache.getCachedOrScheduleLoad()).isNull()
    advanceUntilIdle() // failure: not cached, no callback
    assertThat(onLoadedValues).isEmpty()

    assertThat(cache.getCachedOrScheduleLoad()).isNull()
    advanceUntilIdle() // retry succeeds

    assertThat(cache.getCachedOrScheduleLoad()).containsExactly("Tag")
    assertThat(attempt).isEqualTo(3)
    assertThat(onLoadedValues).containsExactly(listOf("Tag"))
  }

  @Test
  fun `reset discards the result of an already started load`(): Unit = runTest {
    var attempt = 0
    val slowResponse = CompletableDeferred<Unit>()
    val onLoadedValues = mutableListOf<List<String>>()
    val cache = SearchAttributeValuesCache(
      backgroundScope,
      // NonCancellable emulates a blocking request that still completes after the cache was reset
      load = {
        withContext(NonCancellable) { slowResponse.await() }
        if (attempt++ == 0) listOf("stale") else listOf("fresh")
      },
      onLoaded = { onLoadedValues.add(it) },
    )

    assertThat(cache.getCachedOrScheduleLoad()).isNull()
    advanceUntilIdle()

    cache.reset()
    slowResponse.complete(Unit)
    advanceUntilIdle()

    // the stale result must not be published; the next call schedules a fresh load
    assertThat(cache.getCachedOrScheduleLoad()).isNull()
    advanceUntilIdle()

    assertThat(cache.getCachedOrScheduleLoad()).containsExactly("fresh")
    assertThat(onLoadedValues).containsExactly(listOf("fresh"))
  }

  @Test
  fun `reset drops cached values and the next call reloads`(): Unit = runTest {
    var attempt = 0
    val cache = SearchAttributeValuesCache(backgroundScope, load = { listOf("attempt-${attempt++}") }, onLoaded = {})

    cache.getCachedOrScheduleLoad()
    advanceUntilIdle()
    assertThat(cache.getCachedOrScheduleLoad()).containsExactly("attempt-0")

    cache.reset()
    assertThat(cache.getCachedOrScheduleLoad()).isNull()
    advanceUntilIdle()
    assertThat(cache.getCachedOrScheduleLoad()).containsExactly("attempt-1")
  }
}
