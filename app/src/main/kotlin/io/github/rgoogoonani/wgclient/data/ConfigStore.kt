package io.github.rgoogoonani.wgclient.data

import android.database.sqlite.SQLiteDatabase
import io.github.rgoogoonani.wgclient.core.config.Protocol
import io.github.rgoogoonani.wgclient.core.importer.ImportedConfig
import io.github.rgoogoonani.wgclient.core.quality.Grade
import io.github.rgoogoonani.wgclient.core.quality.Quality
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext

/** A saved VPN configuration. */
data class VpnConfig(
    val id: Long,
    val name: String,
    val protocol: Protocol,
    val body: String,
    val username: String? = null,
    val password: String? = null,
    val created: Long = 0,
    val sort: Int = 0,
    val favorite: Boolean = false,
    val subscriptionId: Long? = null,
    /** Monthly data cap in bytes, null = none. */
    val capBytes: Long? = null,
    val lastTest: TestSummary? = null,
)

/** Last quality test of a config (used for ordering and smart connect). */
data class TestSummary(val medianMs: Double, val jitterMs: Double, val lossPct: Double, val at: Long, val error: String?) {
    val ok: Boolean get() = error == null && medianMs >= 0
    val grade: Grade get() = if (ok) Quality.grade(medianMs, jitterMs, lossPct) else Grade.POOR
    val score: Double get() = if (ok) Quality.score(medianMs, jitterMs, lossPct) else Double.POSITIVE_INFINITY
}

data class Subscription(val id: Long, val name: String, val url: String, val updatedAt: Long?, val lastError: String?)

class ConfigStore(private val db: Db) {

    val all: Flow<List<VpnConfig>> = db.changes
        .map { list() }
        .distinctUntilChanged()
        .flowOn(Dispatchers.IO)

    fun list(): List<VpnConfig> = db.readableDatabase
        .rawQuery("SELECT * FROM configs ORDER BY favorite DESC, sort, id", null)
        .mapAll(::fromCursor)

    fun get(id: Long): VpnConfig? = db.readableDatabase
        .rawQuery("SELECT * FROM configs WHERE id = ?", arrayOf(id.toString()))
        .mapAll(::fromCursor).firstOrNull()

    fun names(): List<String> = db.readableDatabase.rawQuery("SELECT name FROM configs", null).mapAll { it.getString(0) }

    suspend fun addAll(configs: List<ImportedConfig>, subscriptionId: Long? = null): List<Long> = withContext(Dispatchers.IO) {
        val now = System.currentTimeMillis()
        db.write {
            val maxSort = rawQuery("SELECT COALESCE(MAX(sort), 0) FROM configs", null).use { it.moveToFirst(); it.getInt(0) }
            configs.mapIndexed { i, c ->
                insertOrThrow(
                    "configs", null,
                    values(
                        "name" to c.name, "protocol" to c.protocol.id, "body" to c.text,
                        "username" to c.username, "password" to c.password,
                        "created" to now, "sort" to maxSort + i + 1, "subscription_id" to subscriptionId,
                    )
                )
            }
        }
    }

    suspend fun update(c: VpnConfig) = withContext(Dispatchers.IO) {
        db.write {
            update(
                "configs",
                values(
                    "name" to c.name, "body" to c.body, "username" to c.username, "password" to c.password,
                    "favorite" to c.favorite, "cap_bytes" to c.capBytes, "sort" to c.sort,
                ),
                "id = ?", arrayOf(c.id.toString())
            )
        }
    }

    suspend fun delete(ids: Collection<Long>) = withContext(Dispatchers.IO) {
        db.write { ids.forEach { delete("configs", "id = ?", arrayOf(it.toString())) } }
    }

    suspend fun reorder(idsInOrder: List<Long>) = withContext(Dispatchers.IO) {
        db.write {
            idsInOrder.forEachIndexed { i, id -> update("configs", values("sort" to i), "id = ?", arrayOf(id.toString())) }
        }
    }

    suspend fun saveTest(id: Long, t: TestSummary) = withContext(Dispatchers.IO) {
        db.write {
            update(
                "configs",
                values("last_ms" to t.medianMs, "last_jitter" to t.jitterMs, "last_loss" to t.lossPct, "last_at" to t.at, "last_error" to t.error),
                "id = ?", arrayOf(id.toString())
            )
        }
    }

    /**
     * Replaces a subscription's configs. One that is still there keeps its row
     * and with it its usage, cap and favorite mark: found by its content first
     * (the user may have renamed it), then by its name (new keys).
     */
    suspend fun replaceSubscriptionConfigs(subscriptionId: Long, fresh: List<ImportedConfig>) = withContext(Dispatchers.IO) {
        db.write {
            val left = rawQuery("SELECT id, name, body FROM configs WHERE subscription_id = ? ORDER BY sort, id", arrayOf(subscriptionId.toString()))
                .mapAll { Triple(it.getLong(0), it.getString(1), it.getString(2)) }.toMutableList()
            val ids = arrayOfNulls<Long>(fresh.size)
            fresh.forEachIndexed { i, c -> left.firstOrNull { it.third == c.text }?.let { ids[i] = it.first; left -= it } }
            fresh.forEachIndexed { i, c -> if (ids[i] == null) left.firstOrNull { it.second == c.name }?.let { ids[i] = it.first; left -= it } }
            val now = System.currentTimeMillis()
            fresh.forEachIndexed { i, c ->
                val content = arrayOf("protocol" to c.protocol.id, "body" to c.text)
                // A login typed into the app stays when the subscription brings none.
                val login = if (c.username == null) emptyArray() else arrayOf("username" to c.username, "password" to c.password)
                val id = ids[i]
                if (id != null) update("configs", values(*content, *login), "id = ?", arrayOf(id.toString()))
                else insertOrThrow(
                    "configs", null,
                    values("name" to c.name, *content, *login, "created" to now, "sort" to 100000 + i, "subscription_id" to subscriptionId)
                )
            }
            left.forEach { delete("configs", "id = ?", arrayOf(it.first.toString())) }
        }
    }

    // --- subscriptions

    val subscriptions: Flow<List<Subscription>> = db.changes.map { listSubscriptions() }.distinctUntilChanged().flowOn(Dispatchers.IO)

    fun listSubscriptions(): List<Subscription> = db.readableDatabase.rawQuery("SELECT * FROM subscriptions ORDER BY id", null).mapAll {
        Subscription(it.long("id")!!, it.str("name")!!, it.str("url")!!, it.long("updated_at"), it.str("last_error"))
    }

    suspend fun addSubscription(name: String, url: String): Long = withContext(Dispatchers.IO) {
        db.write { insertWithOnConflict("subscriptions", null, values("name" to name, "url" to url), SQLiteDatabase.CONFLICT_IGNORE) }
            .takeIf { it > 0 }
            ?: db.readableDatabase.rawQuery("SELECT id FROM subscriptions WHERE url = ?", arrayOf(url)).use { it.moveToFirst(); it.getLong(0) }
    }

    suspend fun markSubscription(id: Long, error: String?) = withContext(Dispatchers.IO) {
        db.write {
            update(
                "subscriptions",
                if (error == null) values("updated_at" to System.currentTimeMillis(), "last_error" to null) else values("last_error" to error),
                "id = ?", arrayOf(id.toString())
            )
        }
    }

    suspend fun deleteSubscription(id: Long, withConfigs: Boolean) = withContext(Dispatchers.IO) {
        db.write {
            if (withConfigs) delete("configs", "subscription_id = ?", arrayOf(id.toString()))
            delete("subscriptions", "id = ?", arrayOf(id.toString()))
        }
    }

    private fun fromCursor(c: android.database.Cursor): VpnConfig {
        val lastAt = c.long("last_at")
        return VpnConfig(
            id = c.long("id")!!,
            name = c.str("name")!!,
            protocol = Protocol.entries.firstOrNull { it.id == c.str("protocol") } ?: Protocol.WIREGUARD,
            body = c.str("body")!!,
            username = c.str("username"),
            password = c.str("password"),
            created = c.long("created") ?: 0,
            sort = (c.long("sort") ?: 0).toInt(),
            favorite = (c.long("favorite") ?: 0) != 0L,
            subscriptionId = c.long("subscription_id"),
            capBytes = c.long("cap_bytes"),
            lastTest = lastAt?.let {
                TestSummary(c.dbl("last_ms") ?: -1.0, c.dbl("last_jitter") ?: 0.0, c.dbl("last_loss") ?: 0.0, it, c.str("last_error"))
            },
        )
    }
}
