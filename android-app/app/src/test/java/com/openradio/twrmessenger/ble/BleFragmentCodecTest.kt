package com.openradio.twrmessenger.ble

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class BleFragmentCodecTest {

    // ------------------------------------------------------------------ encode

    @Test
    fun encode_mtu23_matchesDocumentedHeaderAndChunking() {
        // A 57-byte envelope: count = ceil(57 / 11) = 6, transferId = 0x0007.
        val envelope = ByteArray(57) { ('A'.code + it % 26).toByte() }
        val fragments = BleFragmentCodec.encode(envelope, mtu = 23, transferId = 0x0007)

        assertEquals(6, fragments.size)
        // First value: 54 57 01 00 07 00 06 00 39 + first 11 envelope bytes.
        val expectedHeader = byteArrayOf(0x54, 0x57, 0x01, 0x00, 0x07, 0x00, 0x06, 0x00, 0x39)
        assertArrayEquals(expectedHeader, fragments[0].copyOfRange(0, 9))
        assertArrayEquals(envelope.copyOfRange(0, 11), fragments[0].copyOfRange(9, 20))

        fragments.forEachIndexed { index, fragment ->
            // Full chunks use the whole 20-byte notification (23 - 3); the last chunk is short.
            val expectedPayload = if (index < 5) 11 else 2
            assertEquals(9 + expectedPayload, fragment.size)
            assertTrue(fragment.size <= BleFragmentCodec.maxValueLength(23))
            val header = BleFragmentCodec.parseHeader(fragment)
            assertNotNull(header)
            assertEquals(FragmentHeader(7, index, 6, 57), header)
            assertTrue(fragment.size <= BleFragmentCodec.maxValueLength(23))
            assertTrue(fragment.size - 9 >= 1)
        }
        // Last fragment carries the remaining 2 bytes.
        assertEquals(2, fragments.last().size - 9)
        assertArrayEquals(envelope.copyOfRange(55, 57), fragments.last().copyOfRange(9, 11))
    }

    @Test
    fun encode_requestLocalStatusEnvelope_atMtu23_reassembles() {
        val envelope = """{"v":1,"type":"REQUEST_LOCAL_STATUS"}""".toByteArray(Charsets.UTF_8)
        assertEquals(37, envelope.size)
        val fragments = BleFragmentCodec.encode(envelope, mtu = 23, transferId = 1)
        assertEquals(BleFragmentCodec.fragmentCount(envelope.size, 23), fragments.size)
        assertEquals(4, fragments.size) // ceil(37 / 11)
        fragments.forEach { assertTrue(it.size <= 20) }

        val reassembler = BleFragmentReassembler()
        var result: ReassemblyResult? = null
        fragments.forEachIndexed { index, fragment ->
            result = reassembler.accept(fragment, nowMs = 1000L + index, mtu = 23)
        }
        result as ReassemblyResult.Complete
        assertEquals(1, result.transferId)
        assertArrayEquals(envelope, result.payload)
    }

    @Test
    fun encode_mtu247_uses235BytePayloadChunks() {
        assertEquals(235, BleFragmentCodec.maxPayloadLength(247))
        assertEquals(244, BleFragmentCodec.maxValueLength(247))

        val envelope = ByteArray(512) { (it * 31 + 7).toByte() }
        val fragments = BleFragmentCodec.encode(envelope, mtu = 247, transferId = 0x1234)
        assertEquals(3, fragments.size) // ceil(512 / 235) = 3
        assertEquals(listOf(244, 244, 51), fragments.map { it.size })
        assertEquals(listOf(235, 235, 42), fragments.map { it.size - 9 })

        fragments.forEachIndexed { index, fragment ->
            assertTrue(fragment.size <= 244)
            val header = BleFragmentCodec.parseHeader(fragment)
            assertEquals(FragmentHeader(0x1234, index, 3, 512), header)
        }

        val reassembler = BleFragmentReassembler()
        var last: ReassemblyResult? = null
        fragments.forEachIndexed { index, fragment ->
            last = reassembler.accept(fragment, nowMs = 500L + index, mtu = 247)
        }
        last as ReassemblyResult.Complete
        assertEquals(0x1234, last.transferId)
        assertArrayEquals(envelope, last.payload)
    }

    @Test
    fun encode_exactMultipleOfChunkSize_hasNoEmptyTrailingFragment() {
        val envelope = ByteArray(235) { 0x5A }
        val fragments = BleFragmentCodec.encode(envelope, mtu = 247, transferId = 9)
        assertEquals(1, fragments.size)
        assertEquals(244, fragments[0].size)

        val twoFragments = BleFragmentCodec.encode(ByteArray(236) { 1 }, mtu = 247, transferId = 9)
        assertEquals(2, twoFragments.size)
        assertEquals(listOf(235, 1), twoFragments.map { it.size - 9 })
    }

    @Test
    fun encode_maxEnvelopeAtMtu23_needs47FragmentsAndRoundTrips() {
        val envelope = ByteArray(512) { (it % 251).toByte() }
        val fragments = BleFragmentCodec.encode(envelope, mtu = 23, transferId = 0xFFFF)
        assertEquals(47, fragments.size)
        assertEquals(47, BleFragmentCodec.fragmentCount(512, 23))
        assertTrue(fragments.all { it.size <= 20 && it.size >= 10 })

        val reassembler = BleFragmentReassembler()
        var complete: ReassemblyResult.Complete? = null
        fragments.forEachIndexed { index, fragment ->
            val result = reassembler.accept(fragment, nowMs = index.toLong(), mtu = 23)
            when (result) {
                is ReassemblyResult.InProgress -> assertEquals(index + 1, result.nextIndex)
                is ReassemblyResult.Complete -> complete = result
                is ReassemblyResult.Rejected -> throw AssertionError("Unexpected rejection: ${result.error}")
            }
        }
        assertNotNull(complete)
        assertEquals(0xFFFF, complete!!.transferId)
        assertArrayEquals(envelope, complete!!.payload)
        assertFalse(reassembler.hasActiveTransfer)
    }

    @Test
    fun encode_singleFragmentTransfer_completesImmediately() {
        val envelope = """{"v":1,"type":"REQUEST_PEER_STATUS"}""".toByteArray()
        val fragments = BleFragmentCodec.encode(envelope, mtu = 247, transferId = 3)
        assertEquals(1, fragments.size)
        val reassembler = BleFragmentReassembler()
        val result = reassembler.accept(fragments[0], nowMs = 0L, mtu = 247)
        assertTrue(result is ReassemblyResult.Complete)
        assertArrayEquals(envelope, (result as ReassemblyResult.Complete).payload)
    }

    @Test
    fun encode_rejectsInvalidArguments() {
        assertThrows(IllegalArgumentException::class.java) { BleFragmentCodec.encode(ByteArray(0), 23, 1) }
        assertThrows(IllegalArgumentException::class.java) { BleFragmentCodec.encode(ByteArray(513), 23, 1) }
        assertThrows(IllegalArgumentException::class.java) { BleFragmentCodec.encode(ByteArray(10), 22, 1) }
        assertThrows(IllegalArgumentException::class.java) { BleFragmentCodec.encode(ByteArray(10), 23, 0) }
        assertThrows(IllegalArgumentException::class.java) { BleFragmentCodec.encode(ByteArray(10), 23, 0x10000) }
        assertThrows(IllegalArgumentException::class.java) { BleFragmentCodec.fragmentCount(0, 23) }
        assertThrows(IllegalArgumentException::class.java) { BleFragmentCodec.fragmentCount(513, 23) }
        assertThrows(IllegalArgumentException::class.java) { BleFragmentCodec.fragmentCount(10, 23 - 1) }
    }

    @Test
    fun transferIdGenerator_incrementsWrapsAndSkipsZero() {
        val generator = TransferIdGenerator(start = 0xFFFE)
        assertEquals(0xFFFE, generator.next())
        assertEquals(0xFFFF, generator.next())
        assertEquals(1, generator.next()) // wraps past 0
        assertEquals(2, generator.next())

        val fromZero = TransferIdGenerator(start = 0)
        assertEquals(1, fromZero.next())
        assertEquals(2, fromZero.next())

        // A full cycle visits every non-zero uint16 exactly once, then restarts at 1.
        val fullCycle = TransferIdGenerator()
        val ids = (1..0xFFFF).map { fullCycle.next() }
        assertTrue(ids.none { it == 0 })
        assertTrue(ids.all { it in 1..0xFFFF })
        assertEquals(0xFFFF, ids.toSet().size)
        assertEquals(1, ids.first())
        assertEquals(0xFFFF, ids.last())
        assertEquals(1, fullCycle.next())
    }

    // ------------------------------------------------------------------ reassembly: valid

    @Test
    fun reassembly_acceptsFragmentsWithArbitraryContentAtMtu247() {
        val envelope = ByteArray(500) { (it * 7 + 3).toByte() }
        val fragments = BleFragmentCodec.encode(envelope, mtu = 247, transferId = 0xABCD)
        val reassembler = BleFragmentReassembler()

        assertTrue(reassembler.accept(fragments[0], nowMs = 10L, mtu = 247) is ReassemblyResult.InProgress)
        assertTrue(reassembler.hasActiveTransfer)
        assertTrue(reassembler.accept(fragments[1], nowMs = 20L, mtu = 247) is ReassemblyResult.InProgress)
        val done = reassembler.accept(fragments[2], nowMs = 2990L, mtu = 247) // < 3000 ms after the first fragment
        assertTrue(done is ReassemblyResult.Complete)
        assertArrayEquals(envelope, (done as ReassemblyResult.Complete).payload)
        assertFalse(reassembler.hasActiveTransfer)
        assertNull(reassembler.remainingTimeoutMs(2990L))
    }

    // ------------------------------------------------------------------ reassembly: missing / out of order / duplicate

    @Test
    fun missingFragment_gapRejectsAndDiscardsTransfer() {
        val envelope = ByteArray(57) { it.toByte() }
        val fragments = BleFragmentCodec.encode(envelope, mtu = 23, transferId = 5)
        val reassembler = BleFragmentReassembler()

        assertTrue(reassembler.accept(fragments[0], 100L, 23) is ReassemblyResult.InProgress)
        assertTrue(reassembler.accept(fragments[1], 110L, 23) is ReassemblyResult.InProgress)
        // Fragment 2 is missing; fragment 3 arrives next.
        val gap = reassembler.accept(fragments[3], 120L, 23)
        assertEquals(ReassemblyResult.Rejected(FragmentError.UNEXPECTED_INDEX), gap)
        assertFalse(reassembler.hasActiveTransfer)

        // Anything that is not index 0 cannot start a transfer now.
        assertEquals(ReassemblyResult.Rejected(FragmentError.UNEXPECTED_INDEX), reassembler.accept(fragments[2], 130L, 23))
        assertEquals(ReassemblyResult.Rejected(FragmentError.UNEXPECTED_INDEX), reassembler.accept(fragments[4], 140L, 23))

        // A fresh transfer from index 0 succeeds.
        var complete: ReassemblyResult.Complete? = null
        fragments.forEachIndexed { index, fragment ->
            val result = reassembler.accept(fragment, 200L + index, 23)
            if (result is ReassemblyResult.Complete) complete = result
        }
        assertNotNull(complete)
        assertArrayEquals(envelope, complete!!.payload)
    }

    @Test
    fun outOfOrderFragments_rejected() {
        val envelope = ByteArray(57) { it.toByte() }
        val fragments = BleFragmentCodec.encode(envelope, mtu = 23, transferId = 5)
        val reassembler = BleFragmentReassembler()

        assertTrue(reassembler.accept(fragments[0], 0L, 23) is ReassemblyResult.InProgress)
        assertEquals(ReassemblyResult.Rejected(FragmentError.UNEXPECTED_INDEX), reassembler.accept(fragments[2], 10L, 23))
        assertFalse(reassembler.hasActiveTransfer)
        // Fragment 1 alone (no index 0) is also out of order.
        assertEquals(ReassemblyResult.Rejected(FragmentError.UNEXPECTED_INDEX), reassembler.accept(fragments[1], 20L, 23))
    }

    @Test
    fun duplicateFragment_rejected() {
        val envelope = ByteArray(57) { it.toByte() }
        val fragments = BleFragmentCodec.encode(envelope, mtu = 23, transferId = 5)
        val reassembler = BleFragmentReassembler()

        assertTrue(reassembler.accept(fragments[0], 0L, 23) is ReassemblyResult.InProgress)
        assertTrue(reassembler.accept(fragments[1], 10L, 23) is ReassemblyResult.InProgress)
        assertEquals(ReassemblyResult.Rejected(FragmentError.UNEXPECTED_INDEX), reassembler.accept(fragments[1], 20L, 23))
        assertFalse(reassembler.hasActiveTransfer)
    }

    @Test
    fun duplicateIndexZero_startsANewTransfer() {
        val envelope = ByteArray(30) { it.toByte() }
        val fragments = BleFragmentCodec.encode(envelope, mtu = 23, transferId = 11)
        val reassembler = BleFragmentReassembler()

        assertTrue(reassembler.accept(fragments[0], 0L, 23) is ReassemblyResult.InProgress)
        assertTrue(reassembler.accept(fragments[1], 10L, 23) is ReassemblyResult.InProgress)
        // Index 0 again discards the partial transfer and starts over.
        val restart = reassembler.accept(fragments[0], 20L, 23)
        assertEquals(ReassemblyResult.InProgress(11, 1, 3), restart)
        assertTrue(reassembler.accept(fragments[1], 30L, 23) is ReassemblyResult.InProgress)
        val done = reassembler.accept(fragments[2], 40L, 23)
        assertTrue(done is ReassemblyResult.Complete)
        assertArrayEquals(envelope, (done as ReassemblyResult.Complete).payload)
    }

    @Test
    fun indexZeroOfNewTransfer_discardsOlderIncompleteTransfer() {
        val fragmentsA = BleFragmentCodec.encode(ByteArray(30) { 0x11 }, mtu = 23, transferId = 1)
        val envelopeB = ByteArray(25) { 0x22 }
        val fragmentsB = BleFragmentCodec.encode(envelopeB, mtu = 23, transferId = 2)
        val reassembler = BleFragmentReassembler()

        assertTrue(reassembler.accept(fragmentsA[0], 0L, 23) is ReassemblyResult.InProgress)
        assertTrue(reassembler.accept(fragmentsA[1], 10L, 23) is ReassemblyResult.InProgress)
        // A new transfer (index 0) preempts the old one.
        assertEquals(ReassemblyResult.InProgress(2, 1, 3), reassembler.accept(fragmentsB[0], 20L, 23))
        // A stale fragment of the old transfer is rejected as a mismatch and discards the new one too.
        assertEquals(ReassemblyResult.Rejected(FragmentError.TRANSFER_MISMATCH), reassembler.accept(fragmentsA[2], 30L, 23))
        assertFalse(reassembler.hasActiveTransfer)
    }

    // ------------------------------------------------------------------ reassembly: malformed headers

    @Test
    fun badMagic_rejectedAndDiscardsInProgressTransfer() {
        val fragments = BleFragmentCodec.encode(ByteArray(30) { it.toByte() }, mtu = 23, transferId = 4)
        val reassembler = BleFragmentReassembler()
        assertTrue(reassembler.accept(fragments[0], 0L, 23) is ReassemblyResult.InProgress)

        val badMagic = fragments[1].copyOf().also { it[0] = 0x00 }
        assertEquals(ReassemblyResult.Rejected(FragmentError.BAD_MAGIC), reassembler.accept(badMagic, 10L, 23))
        assertFalse(reassembler.hasActiveTransfer)
        assertEquals(ReassemblyResult.Rejected(FragmentError.UNEXPECTED_INDEX), reassembler.accept(fragments[1], 20L, 23))

        val badSecondMagicByte = fragments[0].copyOf().also { it[1] = 0x58 }
        assertEquals(ReassemblyResult.Rejected(FragmentError.BAD_MAGIC), reassembler.accept(badSecondMagicByte, 30L, 23))
    }

    @Test
    fun badVersion_rejectedAndDiscardsInProgressTransfer() {
        val fragments = BleFragmentCodec.encode(ByteArray(30) { it.toByte() }, mtu = 23, transferId = 4)
        val reassembler = BleFragmentReassembler()
        assertTrue(reassembler.accept(fragments[0], 0L, 23) is ReassemblyResult.InProgress)

        val badVersion = fragments[1].copyOf().also { it[2] = 0x02 }
        assertEquals(ReassemblyResult.Rejected(FragmentError.BAD_VERSION), reassembler.accept(badVersion, 10L, 23))
        assertFalse(reassembler.hasActiveTransfer)
    }

    @Test
    fun oversizeTotalLength_rejected() {
        val payload = ByteArray(5) { 1 }
        assertEquals(
            ReassemblyResult.Rejected(FragmentError.INVALID_TOTAL_LENGTH),
            BleFragmentReassembler().accept(fragment(totalLength = 513, payload = payload), 0L, 23),
        )
        assertEquals(
            ReassemblyResult.Rejected(FragmentError.INVALID_TOTAL_LENGTH),
            BleFragmentReassembler().accept(fragment(totalLength = 0, payload = payload), 0L, 23),
        )
        // 512 is the maximum allowed length: accepted as a new in-progress transfer.
        val ok = BleFragmentReassembler().accept(fragment(totalLength = 512, count = 2, payload = payload), 0L, 23)
        assertEquals(ReassemblyResult.InProgress(7, 1, 2), ok)
    }

    @Test
    fun invalidCountAndIndex_rejected() {
        val payload = ByteArray(3) { 1 }
        assertEquals(
            ReassemblyResult.Rejected(FragmentError.INVALID_COUNT),
            BleFragmentReassembler().accept(fragment(count = 0, payload = payload), 0L, 23),
        )
        assertEquals(
            ReassemblyResult.Rejected(FragmentError.INDEX_OUT_OF_RANGE),
            BleFragmentReassembler().accept(fragment(index = 2, count = 2, payload = payload), 0L, 23),
        )
        assertEquals(
            ReassemblyResult.Rejected(FragmentError.INDEX_OUT_OF_RANGE),
            BleFragmentReassembler().accept(fragment(index = 255, count = 1, payload = payload), 0L, 23),
        )
        // count == 0 is invalid regardless of the index.
        assertEquals(
            ReassemblyResult.Rejected(FragmentError.INVALID_COUNT),
            BleFragmentReassembler().accept(fragment(index = 1, count = 0, payload = payload), 0L, 23),
        )
    }

    @Test
    fun truncatedEmptyAndToolargeFragments_rejected() {
        val reassembler = BleFragmentReassembler()
        assertEquals(ReassemblyResult.Rejected(FragmentError.TRUNCATED), reassembler.accept(byteArrayOf(0x54, 0x57, 0x01), 0L, 23))
        assertEquals(
            ReassemblyResult.Rejected(FragmentError.EMPTY_PAYLOAD),
            reassembler.accept(fragment(totalLength = 10, count = 1, payload = ByteArray(0)), 0L, 23),
        )
        // 12 payload bytes -> 21-byte GATT value > ATT_MTU(23) - 3 = 20.
        val tooLargeForMtu23 = fragment(totalLength = 12, count = 1, payload = ByteArray(12) { 1 })
        assertEquals(ReassemblyResult.Rejected(FragmentError.FRAGMENT_TOO_LARGE), reassembler.accept(tooLargeForMtu23, 0L, 23))
        // The same value is fine once the MTU is 247.
        val result = BleFragmentReassembler().accept(tooLargeForMtu23, 0L, 247)
        assertTrue(result is ReassemblyResult.Complete)
        assertEquals(12, (result as ReassemblyResult.Complete).payload.size)
    }

    // ------------------------------------------------------------------ reassembly: consistency + length

    @Test
    fun transferIdCountOrLengthMismatch_rejected() {
        val fragments = BleFragmentCodec.encode(ByteArray(30) { it.toByte() }, mtu = 23, transferId = 4)

        // Transfer ID mismatch.
        var reassembler = BleFragmentReassembler()
        reassembler.accept(fragments[0], 0L, 23)
        val wrongId = fragments[1].copyOf().also { it[3] = 0x00; it[4] = 0x05 }
        assertEquals(ReassemblyResult.Rejected(FragmentError.TRANSFER_MISMATCH), reassembler.accept(wrongId, 10L, 23))
        assertFalse(reassembler.hasActiveTransfer)

        // Fragment count mismatch.
        reassembler = BleFragmentReassembler()
        reassembler.accept(fragments[0], 0L, 23)
        val wrongCount = fragments[1].copyOf().also { it[6] = 4 }
        assertEquals(ReassemblyResult.Rejected(FragmentError.TRANSFER_MISMATCH), reassembler.accept(wrongCount, 10L, 23))
        assertFalse(reassembler.hasActiveTransfer)

        // Total length mismatch.
        reassembler = BleFragmentReassembler()
        reassembler.accept(fragments[0], 0L, 23)
        val wrongLength = fragments[1].copyOf().also { it[7] = 0x00; it[8] = 29 }
        assertEquals(ReassemblyResult.Rejected(FragmentError.TRANSFER_MISMATCH), reassembler.accept(wrongLength, 10L, 23))
        assertFalse(reassembler.hasActiveTransfer)
    }

    @Test
    fun lengthMismatch_shorterThanDeclared_rejectedOnFinalFragment() {
        // count = 2, totalLength = 25, but only 11 + 11 = 22 bytes are delivered.
        val reassembler = BleFragmentReassembler()
        assertTrue(reassembler.accept(fragment(index = 0, count = 2, totalLength = 25, payload = ByteArray(11) { 1 }), 0L, 23) is ReassemblyResult.InProgress)
        val result = reassembler.accept(fragment(index = 1, count = 2, totalLength = 25, payload = ByteArray(11) { 2 }), 10L, 23)
        assertEquals(ReassemblyResult.Rejected(FragmentError.LENGTH_MISMATCH), result)
        assertFalse(reassembler.hasActiveTransfer)
    }

    @Test
    fun lengthOverflow_rejectedEarlyBeforeTransferCompletes() {
        // totalLength = 15, but fragment 0 already delivers 11 and fragment 1 tries to deliver 11 more.
        val reassembler = BleFragmentReassembler()
        assertTrue(reassembler.accept(fragment(index = 0, count = 3, totalLength = 15, payload = ByteArray(11) { 1 }), 0L, 23) is ReassemblyResult.InProgress)
        val result = reassembler.accept(fragment(index = 1, count = 3, totalLength = 15, payload = ByteArray(11) { 2 }), 10L, 23)
        assertEquals(ReassemblyResult.Rejected(FragmentError.LENGTH_OVERFLOW), result)
        assertFalse(reassembler.hasActiveTransfer)
    }

    @Test
    fun totalLengthReachedBeforeLastFragment_nextFragmentOverflows() {
        // totalLength = 11 is fully delivered by fragment 0, but count says 2 fragments.
        val reassembler = BleFragmentReassembler()
        assertTrue(reassembler.accept(fragment(index = 0, count = 2, totalLength = 11, payload = ByteArray(11) { 1 }), 0L, 23) is ReassemblyResult.InProgress)
        val result = reassembler.accept(fragment(index = 1, count = 2, totalLength = 11, payload = ByteArray(1) { 2 }), 10L, 23)
        assertEquals(ReassemblyResult.Rejected(FragmentError.LENGTH_OVERFLOW), result)
    }

    // ------------------------------------------------------------------ timeout bookkeeping

    @Test
    fun timeout_expiresAtExactly3000MsAfterFirstFragment() {
        val envelope = ByteArray(30) { it.toByte() }
        val fragments = BleFragmentCodec.encode(envelope, mtu = 23, transferId = 8)
        val reassembler = BleFragmentReassembler()

        assertTrue(reassembler.accept(fragments[0], nowMs = 1_000L, mtu = 23) is ReassemblyResult.InProgress)
        assertEquals(3_000L, reassembler.remainingTimeoutMs(1_000L))
        assertEquals(1_500L, reassembler.remainingTimeoutMs(2_500L))

        assertFalse(reassembler.expireIfTimedOut(3_999L)) // 2999 ms elapsed
        assertTrue(reassembler.hasActiveTransfer)
        assertTrue(reassembler.expireIfTimedOut(4_000L)) // 3000 ms elapsed
        assertFalse(reassembler.hasActiveTransfer)
        assertFalse(reassembler.expireIfTimedOut(4_001L)) // nothing left to expire
    }

    @Test
    fun timeout_fragmentArrivingAfterTimeoutCannotCompleteOldTransfer() {
        val envelope = ByteArray(30) { it.toByte() }
        val fragments = BleFragmentCodec.encode(envelope, mtu = 23, transferId = 8)
        val reassembler = BleFragmentReassembler()

        assertTrue(reassembler.accept(fragments[0], nowMs = 1_000L, mtu = 23) is ReassemblyResult.InProgress)
        assertTrue(reassembler.accept(fragments[1], nowMs = 3_999L, mtu = 23) is ReassemblyResult.InProgress) // 2999 ms
        // The final fragment arrives 1 ms too late: the transfer is discarded and the fragment rejected.
        assertEquals(ReassemblyResult.Rejected(FragmentError.UNEXPECTED_INDEX), reassembler.accept(fragments[2], nowMs = 4_001L, mtu = 23))
        assertFalse(reassembler.hasActiveTransfer)
    }

    @Test
    fun timeout_newTransferStartingAfterOldOneTimedOut_isAccepted() {
        val oldEnvelope = ByteArray(30) { 0x01 }
        val newEnvelope = ByteArray(25) { 0x02 }
        val oldFragments = BleFragmentCodec.encode(oldEnvelope, mtu = 23, transferId = 1)
        val newFragments = BleFragmentCodec.encode(newEnvelope, mtu = 23, transferId = 2)
        val reassembler = BleFragmentReassembler()

        assertTrue(reassembler.accept(oldFragments[0], nowMs = 0L, mtu = 23) is ReassemblyResult.InProgress)
        // Index 0 of a new transfer after the timeout window: old transfer discarded, new one starts.
        assertEquals(ReassemblyResult.InProgress(2, 1, 3), reassembler.accept(newFragments[0], nowMs = 3_500L, mtu = 23))
        assertTrue(reassembler.accept(newFragments[1], nowMs = 3_600L, mtu = 23) is ReassemblyResult.InProgress)
        val done = reassembler.accept(newFragments[2], nowMs = 3_700L, mtu = 23)
        assertTrue(done is ReassemblyResult.Complete)
        assertArrayEquals(newEnvelope, (done as ReassemblyResult.Complete).payload)
    }

    @Test
    fun reset_discardsInProgressTransfer() {
        val fragments = BleFragmentCodec.encode(ByteArray(30) { it.toByte() }, mtu = 23, transferId = 8)
        val reassembler = BleFragmentReassembler()
        reassembler.accept(fragments[0], nowMs = 0L, mtu = 23)
        assertTrue(reassembler.hasActiveTransfer)
        reassembler.reset()
        assertFalse(reassembler.hasActiveTransfer)
        assertEquals(ReassemblyResult.Rejected(FragmentError.UNEXPECTED_INDEX), reassembler.accept(fragments[1], nowMs = 10L, mtu = 23))
    }

    // ------------------------------------------------------------------ helpers

    private fun fragment(
        transferId: Int = 7,
        index: Int = 0,
        count: Int = 1,
        totalLength: Int = 10,
        payload: ByteArray,
    ): ByteArray {
        val out = ByteArray(9 + payload.size)
        out[0] = 0x54
        out[1] = 0x57
        out[2] = 0x01
        out[3] = (transferId ushr 8).toByte()
        out[4] = transferId.toByte()
        out[5] = index.toByte()
        out[6] = count.toByte()
        out[7] = (totalLength ushr 8).toByte()
        out[8] = totalLength.toByte()
        System.arraycopy(payload, 0, out, 9, payload.size)
        return out
    }
}
