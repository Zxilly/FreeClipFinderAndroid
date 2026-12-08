package com.example.freeclipfinder.data

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import androidx.room.*
import com.example.freeclipfinder.protocol.fromHex
import com.example.freeclipfinder.protocol.toHex
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.inject.Inject
import javax.inject.Singleton

@Entity(tableName = "pairing_keys", indices = [Index("sn"), Index("mac")])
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
)

@Dao
interface PairingKeyDao {
  @Upsert suspend fun put(rows: List<PairingKeyEntity>)
  @Query("SELECT * FROM pairing_keys WHERE fid = :id OR sn = :id ORDER BY fid") suspend fun byId(id: String): List<PairingKeyEntity>
  @Query("SELECT * FROM pairing_keys ORDER BY pairingTime, fid") suspend fun all(): List<PairingKeyEntity>
  @Query("DELETE FROM pairing_keys WHERE fid = :fid") suspend fun delete(fid: String)
}

@Database(entities = [PairingKeyEntity::class], version = 1, exportSchema = false)
abstract class PairingDatabase : RoomDatabase() {
  abstract fun keys(): PairingKeyDao
}

class PairingKey(
  val fid: String, val sn: String, val mac: String, val mkTO: ByteArray, val n: ByteArray, val r: ByteArray,
  val bindTime: Long, val pairingTime: Long, val productId: String, val displayName: String,
)

@Singleton
class PairingKeys @Inject constructor(private val dao: PairingKeyDao, private val cipher: LocalSecretCipher) {
  suspend fun forDevice(seq: String): List<PairingKey> = dao.byId(seq).map(::decrypt)
  suspend fun delete(fid: String) = dao.delete(fid)
  suspend fun put(values: List<PairingKey>) = dao.put(values.map { key ->
    PairingKeyEntity(key.fid, key.sn, key.mac,
      cipher.encrypt(key.fid, "mkTO", key.mkTO), cipher.encrypt(key.fid, "n", key.n),
      cipher.encrypt(key.fid, "r", key.r), key.bindTime, key.pairingTime, key.productId, key.displayName)
  })

  private fun decrypt(row: PairingKeyEntity) = PairingKey(row.fid, row.sn, row.mac,
    cipher.decrypt(row.fid, "mkTO", row.mkTO), cipher.decrypt(row.fid, "n", row.n), cipher.decrypt(row.fid, "r", row.r),
    row.bindTime, row.pairingTime, row.productId, row.displayName)
}

@Singleton
class LocalSecretCipher @Inject constructor() {
  private val storeKey by lazy {
    val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
    (store.getKey(ALIAS, null) as? SecretKey) ?: KeyGenerator.getInstance("AES", "AndroidKeyStore").run {
      init(KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
        .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
        .setKeySize(256).build())
      generateKey()
    }
  }

  fun encrypt(fid: String, column: String, plaintext: ByteArray): String {
    val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, storeKey) }
    cipher.updateAAD((column + ":" + fid).encodeToByteArray())
    check(cipher.iv.size == 12)
    return (cipher.iv + cipher.doFinal(plaintext)).toHex()
  }

  fun decrypt(fid: String, column: String, value: String): ByteArray {
    val bytes = value.fromHex()
    require(bytes.size >= 28)
    val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply {
      init(Cipher.DECRYPT_MODE, storeKey, GCMParameterSpec(128, bytes, 0, 12))
    }
    cipher.updateAAD((column + ":" + fid).encodeToByteArray())
    return cipher.doFinal(bytes, 12, bytes.size - 12)
  }

  companion object { private const val ALIAS = "finder.room.keys" }
}
