package com.openradio.twrmessenger.ble

/** Reasons a fragment can be rejected (BLE_PROTOCOL.md §2 rule 2-4). */
enum class FragmentError {
    TRUNCATED,
    BAD_MAGIC,
    BAD_VERSION,
    EMPTY_PAYLOAD,
    INVALID_COUNT,
    INDEX_OUT_OF_RANGE,
    INVALID_TOTAL_LENGTH,
    FRAGMENT_TOO_LARGE,
    UNEXPECTED_INDEX,
    TRANSFER_MISMATCH,
    LENGTH_OVERFLOW,
    LENGTH_MISMATCH,
}

sealed interface ReassemblyResult {
    data class InProgress(val transferId: Int, val nextIndex: Int, val count: Int) : ReassemblyResult
    data class Complete(val transferId: Int, val payload: ByteArray) : ReassemblyResult
    data class Rejected(val error: FragmentError) : ReassemblyResult
}

data class FragmentHeader(
    val transferId: Int,
    val index: Int,
    val count: Int,
    val totalLength: Int,
)

/**
 * Fragment format of BLE_PROTOCOL.md §2:
 *
 * ```
 * offset 0  size 2  magic 0x54 0x57 ("TW")
 * offset 2  size 1  protocol version 0x01
 * offset 3  size 2  transfer ID (uint16 BE, 1..65535)
 * offset 5  size 1  fragment index (0-based)
 * offset 6  size 1  fragment count (1..255)
 * offset 7  size 2  total transfer length (uint16 BE, 1..512)
 * offset 9  size n  fragment payload (n >= 1, 9 + n <= ATT_MTU - 3)
 * ```
 */
object BleFragmentCodec {
    const val HEADER_LEN = 9
    const val MAGIC_0 = 0x54
    const val MAGIC_1 = 0x57
    const val VERSION = 1
    const val MIN_ENVELOPE = 1
    const val MAX_ENVELOPE = 512
    const val MIN_MTU = 23
    const val DEFAULT_MTU = 23
    const val ATT_OVERHEAD = 3
    const val MAX_TRANSFER_ID = 0xFFFF
    const val REASSEMBLY_TIMEOUT_MS = 3000L

    /** Maximum GATT value size (write payload / notification) for [mtu]: ATT_MTU - 3. */
    fun maxValueLength(mtu: Int): Int = mtu - ATT_OVERHEAD

    /** Maximum envelope bytes carried by one fragment for [mtu]: ATT_MTU - 3 - 9. */
    fun maxPayloadLength(mtu: Int): Int = mtu - ATT_OVERHEAD - HEADER_LEN

    fun fragmentCount(envelopeLength: Int, mtu: Int = DEFAULT_MTU): Int {
        require(mtu >= MIN_MTU) { "ATT MTU must be >= $MIN_MTU, was $mtu" }
        require(envelopeLength in MIN_ENVELOPE..MAX_ENVELOPE) {
            "Envelope length must be $MIN_ENVELOPE..$MAX_ENVELOPE, was $envelopeLength"
        }
        val perFragment = maxPayloadLength(mtu)
        return (envelopeLength + perFragment - 1) / perFragment
    }

    /**
     * Splits one envelope into fragments carrying [transferId].
     * @throws IllegalArgumentException if the envelope, MTU or transfer ID is out of range.
     */
    fun encode(envelope: ByteArray, mtu: Int = DEFAULT_MTU, transferId: Int): List<ByteArray> {
        require(mtu >= MIN_MTU) { "ATT MTU must be >= $MIN_MTU, was $mtu" }
        require(envelope.size in MIN_ENVELOPE..MAX_ENVELOPE) {
            "Envelope length must be $MIN_ENVELOPE..$MAX_ENVELOPE, was ${envelope.size}"
        }
        require(transferId in 1..MAX_TRANSFER_ID) { "Transfer ID must be 1..$MAX_TRANSFER_ID, was $transferId" }

        val perFragment = maxPayloadLength(mtu)
        val totalLength = envelope.size
        val count = (totalLength + perFragment - 1) / perFragment
        val fragments = ArrayList<ByteArray>(count)
        var offset = 0
        for (index in 0 until count) {
            val n = minOf(perFragment, totalLength - offset)
            val fragment = ByteArray(HEADER_LEN + n)
            fragment[0] = MAGIC_0.toByte()
            fragment[1] = MAGIC_1.toByte()
            fragment[2] = VERSION.toByte()
            fragment[3] = (transferId ushr 8).toByte()
            fragment[4] = transferId.toByte()
            fragment[5] = index.toByte()
            fragment[6] = count.toByte()
            fragment[7] = (totalLength ushr 8).toByte()
            fragment[8] = totalLength.toByte()
            System.arraycopy(envelope, offset, fragment, HEADER_LEN, n)
            fragments += fragment
            offset += n
        }
        return fragments
    }

    /** Parses the header without validating index/count/length semantics. Returns null if truncated or bad magic/version. */
    fun parseHeader(fragment: ByteArray): FragmentHeader? {
        if (fragment.size < HEADER_LEN) return null
        if ((fragment[0].toInt() and 0xFF) != MAGIC_0 || (fragment[1].toInt() and 0xFF) != MAGIC_1) return null
        if ((fragment[2].toInt() and 0xFF) != VERSION) return null
        return FragmentHeader(
            transferId = ((fragment[3].toInt() and 0xFF) shl 8) or (fragment[4].toInt() and 0xFF),
            index = fragment[5].toInt() and 0xFF,
            count = fragment[6].toInt() and 0xFF,
            totalLength = ((fragment[7].toInt() and 0xFF) shl 8) or (fragment[8].toInt() and 0xFF),
        )
    }
}

/** Sender-side Transfer ID sequence: uint16, incremented per transfer, wraps from 0xFFFF to 1 (0 is skipped). */
class TransferIdGenerator(start: Int = 1) {
    private var current: Int = (start and 0xFFFF).let { if (it == 0) 1 else it }

    @Synchronized
    fun next(): Int {
        val id = current
        current = if (current >= BleFragmentCodec.MAX_TRANSFER_ID) 1 else current + 1
        return id
    }
}

/**
 * Single inbound reassembly buffer (512 bytes + metadata), per BLE_PROTOCOL.md §2.
 * Not thread-safe on its own: public methods are synchronized.
 */
class BleFragmentReassembler(private val timeoutMs: Long = BleFragmentCodec.REASSEMBLY_TIMEOUT_MS) {

    private var transferId = NO_TRANSFER
    private var count = 0
    private var totalLength = 0
    private var nextIndex = 0
    private var startedAtMs = 0L
    private var received = 0
    private val buffer = ByteArray(BleFragmentCodec.MAX_ENVELOPE)

    val hasActiveTransfer: Boolean
        @Synchronized get() = transferId != NO_TRANSFER

    @Synchronized
    fun reset() {
        transferId = NO_TRANSFER
        count = 0
        totalLength = 0
        nextIndex = 0
        startedAtMs = 0L
        received = 0
    }

    /** Milliseconds left until the in-progress transfer expires, or null if none is in progress. */
    @Synchronized
    fun remainingTimeoutMs(nowMs: Long): Long? {
        if (transferId == NO_TRANSFER) return null
        return (startedAtMs + timeoutMs - nowMs).coerceAtLeast(0L)
    }

    /**
     * Discards the in-progress transfer if it was not completed within [timeoutMs] of its first
     * fragment. Returns true if a transfer was discarded. A transfer is expired once
     * `nowMs - firstFragmentAt >= timeoutMs`.
     */
    @Synchronized
    fun expireIfTimedOut(nowMs: Long): Boolean {
        if (transferId == NO_TRANSFER) return false
        if (nowMs - startedAtMs >= timeoutMs) {
            reset()
            return true
        }
        return false
    }

    /**
     * Feeds one fragment (the complete GATT value of one notification) into the reassembler.
     * Any rejection discards the in-progress transfer (BLE_PROTOCOL.md §2 rules 2-4).
     * [mtu] is the negotiated ATT MTU of this connection (23 if unknown / not negotiated).
     */
    @Synchronized
    fun accept(fragment: ByteArray, nowMs: Long, mtu: Int = BleFragmentCodec.DEFAULT_MTU): ReassemblyResult {
        // Rule 5: a transfer that timed out is discarded before the next fragment is looked at.
        if (transferId != NO_TRANSFER && nowMs - startedAtMs >= timeoutMs) reset()

        val effectiveMtu = if (mtu < BleFragmentCodec.MIN_MTU) BleFragmentCodec.DEFAULT_MTU else mtu
        val maxValueLength = BleFragmentCodec.maxValueLength(effectiveMtu)

        if (fragment.size < BleFragmentCodec.HEADER_LEN) return reject(FragmentError.TRUNCATED)
        if ((fragment[0].toInt() and 0xFF) != BleFragmentCodec.MAGIC_0 ||
            (fragment[1].toInt() and 0xFF) != BleFragmentCodec.MAGIC_1
        ) {
            return reject(FragmentError.BAD_MAGIC)
        }
        if ((fragment[2].toInt() and 0xFF) != BleFragmentCodec.VERSION) return reject(FragmentError.BAD_VERSION)

        val id = ((fragment[3].toInt() and 0xFF) shl 8) or (fragment[4].toInt() and 0xFF)
        val index = fragment[5].toInt() and 0xFF
        val fragCount = fragment[6].toInt() and 0xFF
        val total = ((fragment[7].toInt() and 0xFF) shl 8) or (fragment[8].toInt() and 0xFF)
        val payloadLength = fragment.size - BleFragmentCodec.HEADER_LEN

        if (fragCount == 0) return reject(FragmentError.INVALID_COUNT)
        if (index >= fragCount) return reject(FragmentError.INDEX_OUT_OF_RANGE)
        if (total < BleFragmentCodec.MIN_ENVELOPE || total > BleFragmentCodec.MAX_ENVELOPE) {
            return reject(FragmentError.INVALID_TOTAL_LENGTH)
        }
        if (payloadLength < 1) return reject(FragmentError.EMPTY_PAYLOAD)
        if (fragment.size > maxValueLength) return reject(FragmentError.FRAGMENT_TOO_LARGE)

        if (index == 0) {
            // Rule 3: index 0 always starts a new reassembly, discarding any older incomplete one.
            transferId = id
            count = fragCount
            totalLength = total
            nextIndex = 0
            startedAtMs = nowMs
            received = 0
        } else {
            if (transferId == NO_TRANSFER) return reject(FragmentError.UNEXPECTED_INDEX)
            if (id != transferId || fragCount != count || total != totalLength) {
                return reject(FragmentError.TRANSFER_MISMATCH)
            }
            if (index != nextIndex) return reject(FragmentError.UNEXPECTED_INDEX)
        }

        // Rule 3: reject early when the running total exceeds the declared transfer length.
        if (received + payloadLength > totalLength) return reject(FragmentError.LENGTH_OVERFLOW)

        System.arraycopy(fragment, BleFragmentCodec.HEADER_LEN, buffer, received, payloadLength)
        received += payloadLength
        nextIndex += 1

        if (nextIndex == count) {
            if (received != totalLength) return reject(FragmentError.LENGTH_MISMATCH)
            val completedTransferId = transferId
            val completedPayload = buffer.copyOf(received)
            reset()
            return ReassemblyResult.Complete(completedTransferId, completedPayload)
        }
        return ReassemblyResult.InProgress(transferId, nextIndex, count)
    }

    private fun reject(error: FragmentError): ReassemblyResult.Rejected {
        reset()
        return ReassemblyResult.Rejected(error)
    }

    private companion object {
        const val NO_TRANSFER = -1
    }
}
