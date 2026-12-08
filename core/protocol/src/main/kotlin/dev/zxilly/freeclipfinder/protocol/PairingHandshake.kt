package dev.zxilly.freeclipfinder.protocol

import java.util.TimeZone
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.io.readIntLe

interface PairingGateway {
    suspend fun pair(link: PairingLink, address: String, displayName: String, stage: (PairingStage) -> Unit): List<PairingRecord>
}

interface PairingLink {
    suspend fun exchange(command: Int, payload: ByteArray, key: ByteArray? = null): ByteArray
    suspend fun send(command: Int, payload: ByteArray, key: ByteArray)
}

enum class PairingStage { C0, REGISTER, KEY_ROLL }

class PairingRecord(
    val uid: ByteArray,
    val fid: String,
    val serial: String,
    val keyP: ByteArray,
    val skc: ByteArray,
    val mkOs: ByteArray,
    val mkTO: ByteArray,
    val nonce: ByteArray,
    val random: ByteArray,
    val pairingTime: Long,
    val bindTime: Long,
    val productId: String,
    val displayName: String
)

class PairingHandshake(
    private val network: FindNetworkApi,
    private val crypto: PairingCrypto = PairingCrypto(),
    private val random: WireRandom = WireRandom(),
    private val clock: () -> Long = System::currentTimeMillis,
    private val timezone: (Long) -> Int = { TimeZone.getDefault().getOffset(it) / 60_000 }
) {
    suspend fun bind(
        link: PairingLink,
        displayName: String,
        saveServerKey: suspend (String, ServerKeys) -> Unit,
        previousPairingTime: suspend (uid: ByteArray, serial: String) -> Long?,
        save: suspend (List<PairingRecord>) -> Unit,
        stage: (PairingStage) -> Unit = {}
    ): List<PairingRecord> {
        val detail = BleFrames.decodeTlvs(link.exchange(BleCommands.DEVICE_DETAIL, byteArrayOf()))
        val fnVersion = detail.singleOrNull { it.type == BleCommands.FIND_NETWORK_VERSION_TLV }
            ?.value?.let(::decodeVersion) ?: malformed("findNetworkVersion")
        val server = network.keys(fnVersion)
        saveServerKey(fnVersion, server)

        stage(PairingStage.C0)
        val nonce = random.bytes(PairingCrypto.NONCE_LEN)
        val c0 = responseValue(link.exchange(BleCommands.START_CONFIGURATION, field(BleCommands.CONFIGURATION_NONCE_TLV, nonce)), "C0")
        if (c0.size < PairingCrypto.C0_LEN) malformed("C0.length")
        val y = crypto.x25519()
        val c1 = crypto.eciesEncrypt(server.encryption, crypto.c1(nonce, y.publicKey, c0))
        val session = random.pairingSessionId()

        stage(PairingStage.REGISTER)
        var ended = false
        try {
            val prep = network.prepare(session, server.version, c1)
            val c2 = crypto.openC2(y, prep.message, server.signing)
            if (prep.fid !in c2.fids) malformed("preparation.fid")
            val timestamp = prep.timestamp.takeUnless { it == 0L } ?: clock()
            val time = PairingCrypto.bindBaseTime(timestamp, previousPairingTime(c2.uid, prep.fid))
            val masters = c2.fids.associateWith { crypto.masterTag(c2, it, componentType = 1) }
            val ephP = crypto.p224()
            val c3y = crypto.c3(y, c2, time, ephP)
            val c4c5 = responseValue(link.exchange(BleCommands.CONFIGURATION_FINAL, field(BleCommands.CONFIGURATION_FINAL_TLV, c3y)), "C4C5")
            val c4 = crypto.openC4C5(masters.getValue(prep.fid), prep.fid, c2.fids, c4c5, nonce)
            val tagKeys = c4.keys.map { crypto.combine224(ephP, it) }
            network.complete(session, c4.c5)

            val finish = link.exchange(BleCommands.FINISH_CONFIGURATION, field(BleCommands.CONFIGURATION_FINISH_TLV, byteArrayOf(0)))
            if (finish.isEmpty()) malformed("finishConfiguration")
            BleFrames.checkResult(finish.wireSource().readOctet())
            val bindTime = network.end(session, clock())
            ended = true
            val records = c2.fids.zip(tagKeys).map { (fid, tag) ->
                PairingRecord(
                    c2.uid, fid, prep.fid, tag.publicKey, tag.privateKey, c2.masterOs,
                    masters.getValue(fid), nonce, c2.random, time, bindTime, prep.productId, prep.displayName.ifBlank { displayName }
                )
            }
            stage(PairingStage.KEY_ROLL)
            var rollError: Exception? = null
            try {
                roll(link, records.first { it.fid == prep.fid })
            } catch (error: Exception) {
                rollError = error
                throw error
            } finally {
                // Once the cloud commits, keep the local keys even if the GATT write fails.
                withContext(NonCancellable) {
                    try {
                        save(records)
                    } catch (error: Exception) {
                        if (rollError != null) rollError.addSuppressed(error) else throw error
                    }
                }
            }
            return records
        } catch (error: Exception) {
            if (!ended) {
                withContext(NonCancellable) {
                    try {
                        withTimeoutOrNull(5_000) { network.closePairing(session, clock(), error is CancellationException) }
                    } catch (cleanup: Exception) {
                        error.addSuppressed(cleanup)
                    }
                }
            }
            throw error
        }
    }

    private suspend fun roll(link: PairingLink, record: PairingRecord) {
        val now = clock()
        val period = PairingCrypto.period(now, record.pairingTime)
        // The initial roll uses the newly combined public key. Historical roll values require additional wire vectors.
        val payload = KeyRoll.payload(now, record.pairingTime, timezone(now), record.keyP)
        val key = crypto.longKey(record.mkTO, record.fid, record.nonce, record.random, period)
        try {
            link.send(BleCommands.KEY_ROLL, payload, key)
        } finally {
            key.fill(0)
        }
    }

    private fun responseValue(payload: ByteArray, name: String): ByteArray = BleFrames.decodeTlvs(payload).singleOrNull()?.value ?: malformed(name)

    private fun field(type: Int, value: ByteArray) = BleFrames.encodeTlvs(listOf(Tlv(type, value)))

    private fun decodeVersion(value: ByteArray): String {
        if (value.isEmpty()) malformed("findNetworkVersion")
        if (value.all { it in 0x21..0x7e }) return value.decodeToString()
        if (value.size > 4) malformed("findNetworkVersion")
        return value.wireSource().apply { repeat(Int.SIZE_BYTES - value.size) { writeByte(0) } }
            .readIntLe().toUInt().toString()
    }
}
