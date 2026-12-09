package dev.zxilly.freeclipfinder.protocol

import dev.zxilly.freeclipfinder.model.ProtocolException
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
    suspend fun write(command: Int, payload: ByteArray)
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
            val cloudFids = prep.fid.split(';').map(String::trim).filter(String::isNotEmpty)
            if (cloudFids.isEmpty() || cloudFids.any { it !in c2.fids }) malformed("preparation.fid")
            // Match PairCalcOperator.updateFidsToBean (line 375) and libfindnetwork_service.z.so:
            // proxy/primary FID is the first FID extracted from V (c2.fids.first()), not cloudFids.first().
            val initialFid = c2.fids.first()
            val timestamp = prep.timestamp.takeUnless { it == 0L } ?: clock()
            val time = PairingCrypto.bindBaseTime(timestamp, previousPairingTime(c2.uid, initialFid))
            val ephP = crypto.p224()
            val c3y = crypto.c3(y, c2, timestamp, ephP)
            val c4c5 = responseValue(link.exchange(BleCommands.CONFIGURATION_FINAL, field(BleCommands.CONFIGURATION_FINAL_TLV, c3y)), "C4C5")
            var primaryFid = c2.fids.first()
            var masters = c2.fids.associateWith { crypto.masterTag(c2, it, componentType = 1) }
            var c4: VerifiedC4C5? = null
            var lastAuth: ProtocolException? = null
            outer@ for (compType in intArrayOf(1, 0)) {
                val candidateMasters = c2.fids.associateWith { crypto.masterTag(c2, it, componentType = compType) }
                for (candidateFid in c2.fids) {
                    try {
                        c4 = crypto.openC4C5(candidateMasters.getValue(candidateFid), candidateFid, c2.fids, c4c5, nonce)
                        primaryFid = candidateFid
                        masters = candidateMasters
                        break@outer
                    } catch (error: ProtocolException) {
                        if (error.code == "GCM_AUTH") {
                            lastAuth = error
                        } else {
                            throw error
                        }
                    }
                }
            }
            val verifiedC4 = c4 ?: throw checkNotNull(lastAuth)
            val tagKeys = verifiedC4.keys.map { crypto.combine224(ephP, it) }
            network.complete(session, verifiedC4.c5)

            // config.json sets haveReply=false: the write itself is the completion.
            link.write(BleCommands.FINISH_CONFIGURATION, field(BleCommands.CONFIGURATION_FINISH_TLV, byteArrayOf(0)))
            val bindTime = network.end(session, clock())
            ended = true
            val records = c2.fids.zip(tagKeys).map { (fid, tag) ->
                PairingRecord(
                    c2.uid, fid, primaryFid, tag.publicKey, tag.privateKey, c2.masterOs,
                    masters.getValue(fid), nonce, c2.random, time, bindTime, prep.productId, prep.displayName.ifBlank { displayName }
                )
            }
            stage(PairingStage.KEY_ROLL)
            var rollError: Exception? = null
            try {
                roll(link, records.first { it.fid == primaryFid })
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
        val roll = crypto.shortPeriodRoll(record.keyP, record.mkTO, record.fid, record.nonce, record.random, period)
        val payload = KeyRoll.payload(now, record.pairingTime, timezone(now), roll.publicKeyPrefix, roll.previous)
        try {
            link.send(BleCommands.KEY_ROLL, payload, roll.longKey)
        } finally {
            roll.clear()
        }
    }

    private fun responseValue(payload: ByteArray, name: String): ByteArray = BleFrames.decodeTlvs(payload).singleOrNull()?.value ?: malformed(name)

    private fun field(type: Int, value: ByteArray) = BleFrames.encodeTlvs(listOf(Tlv(type, value)))

    private fun decodeVersion(value: ByteArray): String {
        val trimmed = value.dropLastWhile { it == 0.toByte() }.toByteArray()
        if (trimmed.isEmpty()) malformed("findNetworkVersion")
        if (trimmed.all { it in 0x20..0x7e }) {
            val text = trimmed.decodeToString().trim()
            if (text.isNotEmpty()) return text
        }
        if (trimmed.size > 4) malformed("findNetworkVersion")
        return trimmed.wireSource().apply { repeat(Int.SIZE_BYTES - trimmed.size) { writeByte(0) } }
            .readIntLe().toUInt().toString()
    }
}
