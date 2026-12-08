package dev.zxilly.freeclipfinder.model

class PairingKey(
    val fid: String,
    val sn: String,
    val mac: String,
    val mkTO: ByteArray,
    val n: ByteArray,
    val r: ByteArray,
    val bindTime: Long,
    val pairingTime: Long,
    val productId: String,
    val displayName: String,
    val uid: ByteArray? = null,
    val keyP: ByteArray? = null,
    val skc: ByteArray? = null,
    val mkOs: ByteArray? = null,
    val ownerId: String? = null
)
