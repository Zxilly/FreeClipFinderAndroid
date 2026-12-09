package dev.zxilly.freeclipfinder.data

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.RoomDatabase
import androidx.room.Upsert
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import dev.zxilly.freeclipfinder.model.PairingKey
import dev.zxilly.freeclipfinder.protocol.fromHex
import dev.zxilly.freeclipfinder.protocol.toHex
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.io.Buffer
import kotlinx.io.readByteArray

@Entity(tableName = "pairing_keys", indices = [Index("sn"), Index("mac"), Index("uid")])
data class PairingKeyEntity(
    @PrimaryKey val fid: String,
    val sn: String,
    val mac: String,
    val mkTO: String,
    val n: String,
    val r: String,
    val bindTime: Long,
    val pairingTime: Long,
    val productId: String,
    val displayName: String,
    val uid: String? = null,
    val keyP: String? = null,
    val skc: String? = null,
    val mkOs: String? = null,
    val ownerId: String? = null
)

@Dao
interface PairingKeyDao {
    @Upsert suspend fun put(rows: List<PairingKeyEntity>)

    @Query("SELECT * FROM pairing_keys WHERE (fid = :id OR sn = :id) AND (ownerId = :ownerId OR ownerId IS NULL) ORDER BY fid")
    suspend fun byId(id: String, ownerId: String): List<PairingKeyEntity>

    @Query("SELECT pairingTime FROM pairing_keys WHERE uid = :uid AND ownerId = :ownerId AND sn != :serial ORDER BY pairingTime, fid LIMIT 1")
    suspend fun previousPairingTime(uid: String, ownerId: String, serial: String): Long?

    @Query("SELECT * FROM pairing_keys WHERE ownerId = :ownerId OR ownerId IS NULL ORDER BY pairingTime, fid")
    suspend fun forOwner(ownerId: String): List<PairingKeyEntity>

    @Query("SELECT * FROM pairing_keys ORDER BY pairingTime, fid")
    suspend fun all(): List<PairingKeyEntity>

    @Query("DELETE FROM pairing_keys WHERE fid = :fid")
    suspend fun delete(fid: String)
}

@Database(entities = [PairingKeyEntity::class], version = 2, exportSchema = false)
abstract class PairingDatabase : RoomDatabase() {
    abstract fun keys(): PairingKeyDao

    companion object {
        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE pairing_keys ADD COLUMN uid TEXT")
                db.execSQL("ALTER TABLE pairing_keys ADD COLUMN keyP TEXT")
                db.execSQL("ALTER TABLE pairing_keys ADD COLUMN skc TEXT")
                db.execSQL("ALTER TABLE pairing_keys ADD COLUMN mkOs TEXT")
                db.execSQL("ALTER TABLE pairing_keys ADD COLUMN ownerId TEXT")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_pairing_keys_uid ON pairing_keys (uid)")
            }
        }
    }
}

@Singleton
class PairingKeys @Inject constructor(private val dao: PairingKeyDao, private val cipher: LocalSecretCipher) {
    suspend fun forDevice(id: String, ownerId: String): List<PairingKey> = dao.byId(id, ownerId).map(::decrypt)
    suspend fun forOwner(ownerId: String): List<PairingKey> = dao.forOwner(ownerId).map(::decrypt)
    suspend fun all(): List<PairingKey> = dao.all().map(::decrypt)
    suspend fun previousPairingTime(uid: ByteArray, ownerId: String, serial: String): Long? = dao.previousPairingTime(uid.toHex(), ownerId, serial)
    suspend fun delete(fid: String) = dao.delete(fid)
    suspend fun put(values: List<PairingKey>) = dao.put(
        values.map { key ->
            PairingKeyEntity(
                key.fid, key.sn, key.mac,
                cipher.encrypt(key.fid, "mkTO", key.mkTO), cipher.encrypt(key.fid, "n", key.n),
                cipher.encrypt(key.fid, "r", key.r), key.bindTime, key.pairingTime, key.productId, key.displayName,
                key.uid?.toHex(), key.keyP?.let { cipher.encrypt(key.fid, "keyP", it) },
                key.skc?.let { cipher.encrypt(key.fid, "skc", it) }, key.mkOs?.let { cipher.encrypt(key.fid, "mkOs", it) }, key.ownerId
            )
        }
    )

    private fun decrypt(row: PairingKeyEntity) = PairingKey(
        row.fid, row.sn, row.mac,
        cipher.decrypt(row.fid, "mkTO", row.mkTO), cipher.decrypt(row.fid, "n", row.n), cipher.decrypt(row.fid, "r", row.r),
        row.bindTime, row.pairingTime, row.productId, row.displayName,
        row.uid?.fromHex(), row.keyP?.let { cipher.decrypt(row.fid, "keyP", it) },
        row.skc?.let { cipher.decrypt(row.fid, "skc", it) }, row.mkOs?.let { cipher.decrypt(row.fid, "mkOs", it) }, row.ownerId
    )
}

@Singleton
class LocalSecretCipher @Inject constructor() {
    private val storeKey by lazy {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(ALIAS, null) as? SecretKey) ?: KeyGenerator.getInstance("AES", "AndroidKeyStore").run {
            init(
                KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setKeySize(256).build()
            )
            generateKey()
        }
    }

    fun encrypt(fid: String, column: String, plaintext: ByteArray): String {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, storeKey) }
        cipher.updateAAD((column + ":" + fid).encodeToByteArray())
        check(cipher.iv.size == 12)
        return Buffer().apply {
            write(cipher.iv)
            write(cipher.doFinal(plaintext))
        }.readByteArray().toHex()
    }

    fun decrypt(fid: String, column: String, value: String): ByteArray {
        val bytes = value.fromHex()
        require(bytes.size >= 28)
        val source = Buffer().apply { write(bytes) }
        val iv = source.readByteArray(12)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply {
            init(Cipher.DECRYPT_MODE, storeKey, GCMParameterSpec(128, iv))
        }
        cipher.updateAAD((column + ":" + fid).encodeToByteArray())
        return cipher.doFinal(source.readByteArray())
    }

    companion object {
        private const val ALIAS = "finder.room.keys"
    }
}
