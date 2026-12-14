package app.mealsy.android.ui.chat

import app.mealsy.data.local.HabitCacheStore
import app.mealsy.data.repo.ConversationIdStore

/** In-memory [ConversationIdStore] for ChatViewModel tests — no DataStore/Robolectric needed. */
private class FakeConversationIdStore : ConversationIdStore {
    private var value: String? = null

    override suspend fun get(): String? = value

    override suspend fun set(id: String) {
        value = id
    }
}

internal fun fakeConversationIdStore(): ConversationIdStore = FakeConversationIdStore()

/** In-memory [HabitCacheStore] for chat unit tests — avoids Room/Robolectric. */
private class FakeHabitCacheStore : HabitCacheStore {
    private val map = LinkedHashMap<String, String>()

    override suspend fun read(key: String): String? = map[key]

    override suspend fun write(
        key: String,
        payloadJson: String,
    ) {
        map[key] = payloadJson
    }

    override suspend fun delete(key: String) {
        map.remove(key)
    }

    override suspend fun clearAll() {
        map.clear()
    }
}

internal fun fakeHabitCacheStore(): HabitCacheStore = FakeHabitCacheStore()
