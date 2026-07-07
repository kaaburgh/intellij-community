// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.ide.plugins.newui

import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.common.waitUntil
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import kotlin.time.Duration.Companion.seconds

internal class SearchAttributeValuesCacheTest {
  private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

  @AfterEach
  fun tearDown() {
    scope.cancel()
  }

  @Test
  fun `getCachedOrScheduleLoad does not wait for a slow load and returns values once loaded`(): Unit = timeoutRunBlocking {
    val slowResponse = CompletableDeferred<List<String>>()
    val onLoadedValues = CopyOnWriteArrayList<List<String>>()
    val cache = SearchAttributeValuesCache(scope, load = { slowResponse.await() }, onLoaded = { onLoadedValues.add(it) })

    assertThat(cache.getCachedOrScheduleLoad())
      .describedAs("the first call must return immediately with no values while the load is stalled")
      .isNull()

    slowResponse.complete(listOf("Tag1", "Tag2"))
    waitUntil("values become available after the load completes", 10.seconds) {
      cache.getCachedOrScheduleLoad() != null
    }

    assertThat(cache.getCachedOrScheduleLoad()).containsExactly("Tag1", "Tag2")
    assertThat(onLoadedValues)
      .describedAs("onLoaded is invoked exactly once with the loaded values")
      .containsExactly(listOf("Tag1", "Tag2"))
  }

  @Test
  fun `repeated calls while a load is in flight do not start extra loads`(): Unit = timeoutRunBlocking {
    val loadStarted = CompletableDeferred<Unit>()
    val slowResponse = CompletableDeferred<List<String>>()
    val loadCount = AtomicInteger()
    val cache = SearchAttributeValuesCache(
      scope,
      load = {
        loadCount.incrementAndGet()
        loadStarted.complete(Unit)
        slowResponse.await()
      },
      onLoaded = {},
    )

    assertThat(cache.getCachedOrScheduleLoad()).isNull()
    withTimeout(10.seconds) { loadStarted.await() }

    assertThat(cache.getCachedOrScheduleLoad()).isNull()
    assertThat(cache.getCachedOrScheduleLoad()).isNull()
    assertThat(loadCount.get()).describedAs("in-flight load is reused").isEqualTo(1)

    slowResponse.complete(listOf("value"))
    waitUntil("values become available after the load completes", 10.seconds) {
      cache.getCachedOrScheduleLoad() != null
    }
    assertThat(cache.getCachedOrScheduleLoad()).containsExactly("value")
    assertThat(loadCount.get()).describedAs("cached values do not trigger a reload").isEqualTo(1)
  }

  @Test
  fun `empty and failed loads are not cached and are retried on the next call`(): Unit = timeoutRunBlocking {
    val attempts = AtomicInteger()
    val onLoadedValues = CopyOnWriteArrayList<List<String>>()
    val cache = SearchAttributeValuesCache(
      scope,
      load = {
        when (attempts.incrementAndGet()) {
          1 -> emptyList()
          2 -> throw IOException("network is down")
          else -> listOf("Tag")
        }
      },
      onLoaded = { onLoadedValues.add(it) },
    )

    // each call returns null and schedules a retry until a load finally succeeds
    waitUntil("empty and failed loads are retried until values are cached", 10.seconds) {
      cache.getCachedOrScheduleLoad() == listOf("Tag")
    }

    assertThat(attempts.get()).describedAs("empty and failed results are not cached").isEqualTo(3)
    assertThat(onLoadedValues)
      .describedAs("onLoaded is not invoked for empty or failed loads")
      .containsExactly(listOf("Tag"))
  }

  @Test
  fun `reset discards the result of an already started load`(): Unit = timeoutRunBlocking {
    val loadStarted = CompletableDeferred<Unit>()
    val slowResponse = CompletableDeferred<Unit>()
    val attempts = AtomicInteger()
    val onLoadedValues = CopyOnWriteArrayList<List<String>>()
    val cache = SearchAttributeValuesCache(
      scope,
      load = {
        if (attempts.incrementAndGet() == 1) {
          loadStarted.complete(Unit)
          // emulates a blocking request that still completes after the cache was reset
          withContext(NonCancellable) { slowResponse.await() }
          listOf("stale")
        }
        else {
          listOf("fresh")
        }
      },
      onLoaded = { onLoadedValues.add(it) },
    )

    assertThat(cache.getCachedOrScheduleLoad()).isNull()
    withTimeout(10.seconds) { loadStarted.await() }

    cache.reset()
    slowResponse.complete(Unit)

    waitUntil("a fresh load replaces the discarded stale result", 10.seconds) {
      cache.getCachedOrScheduleLoad() == listOf("fresh")
    }
    assertThat(onLoadedValues)
      .describedAs("the stale result must not be published")
      .containsExactly(listOf("fresh"))
  }

  @Test
  fun `reset drops cached values and the next call reloads`(): Unit = timeoutRunBlocking {
    val attempts = AtomicInteger()
    val cache = SearchAttributeValuesCache(scope, load = { listOf("attempt-${attempts.incrementAndGet()}") }, onLoaded = {})

    waitUntil("initial values are loaded", 10.seconds) {
      cache.getCachedOrScheduleLoad() == listOf("attempt-1")
    }

    cache.reset()
    assertThat(cache.getCachedOrScheduleLoad()).describedAs("reset drops cached values").isNull()
    waitUntil("values are reloaded after reset", 10.seconds) {
      cache.getCachedOrScheduleLoad() == listOf("attempt-2")
    }
  }
}
