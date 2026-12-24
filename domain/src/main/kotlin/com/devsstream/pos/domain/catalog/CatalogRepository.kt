package com.devsstream.pos.domain.catalog

import com.devsstream.pos.domain.server.PosApi
import com.devsstream.pos.domain.store.CatalogCache
import com.devsstream.pos.domain.time.ServerTimeKeeper
import com.devsstream.pos.engine.Catalog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

class CatalogRepository(
    private val api: PosApi,
    private val cache: CatalogCache,
    private val keeper: ServerTimeKeeper,
) {
    private val _catalog = MutableStateFlow<Catalog?>(null)
    val catalog: StateFlow<Catalog?> = _catalog.asStateFlow()

    suspend fun loadCached() {
        cache.load()?.let { _catalog.value = it }
    }

    suspend fun refresh(): Result<Catalog> = try {
        val sent = keeper.elapsed()
        val response = api.getCatalog()
        val received = keeper.elapsed()
        keeper.onServerTime(response.serverTime, sent, received)
        cache.save(response.catalog)
        _catalog.value = response.catalog
        Result.success(response.catalog)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Result.failure(e)
    }

    suspend fun refreshWithRetry(attempts: Int = 5): Result<Catalog> {
        var last: Result<Catalog> = Result.failure(IllegalStateException("not tried"))
        repeat(attempts) {
            last = refresh()
            if (last.isSuccess) return last
        }
        return last
    }
}
