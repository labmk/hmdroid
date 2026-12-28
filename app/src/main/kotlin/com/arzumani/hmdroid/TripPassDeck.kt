package com.arzumani.hmdroid

import android.graphics.Bitmap
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateListOf
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.serialization.json.JsonObject
import com.arzumani.hmdroid.sdk.HttpException

/** One selected trip, with one scoped metadata walk and two speculative image lanes. */
internal class TripPassDeck(private val model: NativeViewsModel, val trip: String, val ids: List<String>) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val lanes = Semaphore(3)
    private val loading = mutableSetOf<String>()
    private val fetching = mutableSetOf<String>()
    private val wanted = ids.toSet()
    private var metadata: Job? = null
    val cards = mutableStateMapOf<String, JsonObject>()
    val images = mutableStateMapOf<String, Bitmap>()
    val errors = mutableStateListOf<String>()
    var selected = 0

    fun prepare() {
        metadata = scope.launch {
            if (!model.tripDeclaration.filtered("pass")) return@launch
            val answer = runCatching { withContext(Dispatchers.IO) { model.client.listAll("pass", filters = mapOf("trip" to trip)) } }
            ensureActive()
            answer.getOrDefault(emptyList()).forEach { card ->
                val id = card.word("id")
                if (id != null && id in wanted && valid(card)) cards[id] = card
            }
        }
        scope.launch {
            metadata?.join()
            val initial = ids.take(8)
            coroutineScope {
                initial.chunked(2).forEach { pair ->
                    pair.map { async { loadCard(it, allowDetail = false) } }.awaitAll()
                }
            }
        }
    }

    fun load(id: String, retry: Boolean = false) {
        scope.launch {
            metadata?.join()
            if (retry) {
                errors.remove(id)
                cards[id]?.word("symbol")?.let { errors.remove(it) }
            }
            loadCard(id, allowDetail = true)
        }
    }

    private suspend fun loadCard(id: String, allowDetail: Boolean) {
        if (id in errors || !loading.add(id)) return
        try {
            if (cards[id] == null && allowDetail) {
                val card = lanes.withPermit { withContext(Dispatchers.IO) { model.client.detail("pass", id) } }
                ensureActiveInScope()
                check(valid(card))
                cards[id] = card
            }
            cards[id]?.word("symbol")?.let { symbol(it) }
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (failure: Exception) {
            errors.add(id)
            if (failure is HttpException && failure.status == 401) model.expiredSession(failure)
        } finally { loading.remove(id) }
    }

    private suspend fun symbol(path: String) {
        if (images.containsKey(path) || path in errors || !fetching.add(path)) return
        try {
            val bitmap = lanes.withPermit { withContext(Dispatchers.IO) { decodeNativePicture(model.imageBytes(path), 1024) } }
            ensureActiveInScope()
            if (images.size >= 12) {
                val visible = ids.subList(maxOf(0, selected - 1), minOf(ids.size, selected + 2))
                    .mapNotNull { cards[it]?.word("symbol") }.toSet()
                images.keys.firstOrNull { it !in visible }?.let { images.remove(it) }
            }
            images[path] = bitmap
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (failure: Exception) {
            errors.add(path)
            if (failure is HttpException && failure.status == 401) model.expiredSession(failure)
        } finally { fetching.remove(path) }
    }

    private fun valid(card: JsonObject) = !card.word("title").isNullOrBlank() && !card.word("who").isNullOrBlank()
    private fun ensureActiveInScope() = scope.coroutineContext.ensureActive()
    fun close() { scope.cancel(); cards.clear(); images.clear(); errors.clear() }
}
