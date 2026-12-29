package id.raihanevermore.musefarm

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.math.BigInteger

/** Contoh dibuat oleh cloud/src/pair.rs, supaya HP dan laptop pasti cocok. */
class PairTest {
    private val id = "00112233445566778899aabbccddeeff"
    private val public = "BB4YUy_UdUwC8wQdnHXOszuD_9gax85P6ILMscmLxYlupGwxHE4v9A3ZajZT5uRURdMt_khuztdcepDGoYiBwKM"

    @Test fun membukaKotakDariRust() {
        val private = PairCrypto.privateKey(BigInteger(1, ByteArray(32) { 7 }))
        assertEquals("190573", PairCrypto.code(id, public))
        assertEquals("halo dari rust", PairCrypto.open(id, private, "BNKnVGGCBBVGURtQpx6XHWqSRM6m1yy1RXeeCeHhPB_lg86AhydYxDAqh6EtaoY6SsH1TgVrAMcmc0rxxSYLJq7XhPqQUtvBmKEuXaV1wepmybIhJQCXPTKemURRNvT3lRJusK5FpzeKq5s")?.decodeToString())
    }

    @Test fun hanyaPenerimaYangBisaMembuka() {
        val keys = PairCrypto.newKeys()
        val sealed = PairCrypto.seal(id, PairCrypto.publicText(keys.public), "rahasia".toByteArray())
        assertEquals("rahasia", PairCrypto.open(id, keys.private, sealed)?.decodeToString())
        assertNull(PairCrypto.open(id, PairCrypto.newKeys().private, sealed))
    }
}
