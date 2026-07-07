// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.ide.plugins

import com.intellij.ide.plugins.marketplace.PluginSearchResult
import com.intellij.testFramework.common.timeoutRunBlocking
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.io.IOException

internal class MarketplacePluginsTabTest {
  @Test
  fun `marketplace queries are executed concurrently`(): Unit = timeoutRunBlocking(context = Dispatchers.Default) {
    val queries = listOf("orderBy=downloads", "orderBy=rating")
    val started = queries.associateWith { CompletableDeferred<Unit>() }

    // each query waits until every other query has started: this only completes if the queries
    // run concurrently; sequential execution deadlocks and fails via the test timeout
    val results = executeMarketplaceQueries(queries) { query ->
      started.getValue(query).complete(Unit)
      started.values.forEach { it.await() }
      PluginSearchResult(error = null)
    }

    assertThat(results.keys).containsExactlyInAnyOrderElementsOf(queries)
  }

  @Test
  fun `a failed query does not drop the results of other queries`(): Unit = timeoutRunBlocking {
    val results = executeMarketplaceQueries(listOf("first", "failing", "last")) { query ->
      if (query == "failing") {
        throw IOException("connection reset")
      }
      PluginSearchResult(error = null)
    }

    assertThat(results.keys)
      .describedAs("only the failed query is skipped")
      .containsExactlyInAnyOrder("first", "last")
  }

  @Test
  fun `all successful results are returned keyed by their query`(): Unit = timeoutRunBlocking {
    val results = executeMarketplaceQueries(listOf("q1", "q2")) { query ->
      PluginSearchResult(error = query)
    }

    assertThat(results.mapValues { it.value.error }).isEqualTo(mapOf("q1" to "q1", "q2" to "q2"))
  }
}
