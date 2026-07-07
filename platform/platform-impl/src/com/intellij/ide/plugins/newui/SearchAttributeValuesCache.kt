// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.ide.plugins.newui

import com.intellij.openapi.diagnostic.logger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import org.jetbrains.annotations.ApiStatus

private val LOG = logger<SearchAttributeValuesCache>()

/**
 * Non-blocking cache for search attribute-value completion variants (for example, Marketplace tags or vendors)
 * that have to be fetched from a remote repository.
 *
 * [getCachedOrScheduleLoad] never waits for the network: it either returns already loaded values or starts
 * a background load and returns `null`, so a slow or stalled connection cannot freeze the caller (usually the EDT).
 * At most one load runs at a time; an empty or failed load is not cached, so a later call retries it.
 * After a successful load [onLoaded] is invoked in [coroutineScope] with the values, letting the caller
 * refresh the search popup if it is still relevant.
 */
@ApiStatus.Internal
class SearchAttributeValuesCache(
  private val coroutineScope: CoroutineScope,
  private val load: suspend () -> List<String>,
  private val onLoaded: suspend (List<String>) -> Unit,
) {
  private val lock = Any()
  private var values: List<String>? = null
  private var loadJob: Job? = null
  private var generation = 0

  fun getCachedOrScheduleLoad(): List<String>? {
    synchronized(lock) {
      values?.let { return it }
      if (loadJob?.isActive != true) {
        val startGeneration = generation
        loadJob = coroutineScope.launch { doLoad(startGeneration) }
      }
    }
    return null
  }

  /**
   * Drops the cached values and cancels an in-flight load, so that already started requests
   * cannot overwrite the cache with stale data.
   */
  fun reset() {
    synchronized(lock) {
      generation++
      values = null
      loadJob?.cancel()
      loadJob = null
    }
  }

  private suspend fun doLoad(startGeneration: Int) {
    val loaded = try {
      load()
    }
    catch (e: CancellationException) {
      throw e
    }
    catch (e: Exception) {
      LOG.info("Failed to load search attribute values: ${e.message}")
      return
    }
    if (loaded.isEmpty()) {
      return
    }
    synchronized(lock) {
      if (generation != startGeneration) {
        return
      }
      values = loaded
    }
    onLoaded(loaded)
  }
}
