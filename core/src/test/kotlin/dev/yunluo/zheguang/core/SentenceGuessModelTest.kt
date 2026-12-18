// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.core

import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SentenceGuessModelTest {

    private fun makeValidOnnxHeader(): ByteArray {
        // Protobuf ModelProto:
        // field 1 (ir_version = 8): 0x08 0x08
        // field 2 (producer_name = "pytorch"): 0x12 0x07 "pytorch"
        // field 3 (producer_version = "2.2"): 0x1A 0x03 "2.2"
        // field 4 (domain = "v1"): 0x22 0x02 "v1"
        return byteArrayOf(
            0x08, 0x08,
            0x12, 0x07, 'p'.code.toByte(), 'y'.code.toByte(), 't'.code.toByte(), 'o'.code.toByte(),
            'r'.code.toByte(), 'c'.code.toByte(), 'h'.code.toByte(),
            0x1A, 0x03, '2'.code.toByte(), '.'.code.toByte(), '2'.code.toByte(),
            0x22, 0x02, 'v'.code.toByte(), '1'.code.toByte(),
        )
    }

    @Test
    fun `valid onnx protobuf header passes validation`() {
        val header = makeValidOnnxHeader()
        assertTrue(OnnxHeaderValidator.isValid(header, SentenceGuessModels.MODEL_MIN_BYTES))
        assertTrue(OnnxHeaderValidator.isValid(header, SentenceGuessModels.MODEL_APPROX_BYTES))
    }

    @Test
    fun `truncated size or too short header fails validation`() {
        val header = makeValidOnnxHeader()
        assertFalse(OnnxHeaderValidator.isValid(header, SentenceGuessModels.MODEL_MIN_BYTES - 1))
        assertFalse(OnnxHeaderValidator.isValid(ByteArray(8), SentenceGuessModels.MODEL_APPROX_BYTES))
    }

    @Test
    fun `html or json error page fails onnx header validation`() {
        val html = "<!DOCTYPE html><html><body>502 Bad Gateway</body></html>".toByteArray(Charsets.UTF_8)
        assertFalse(OnnxHeaderValidator.isValid(html, SentenceGuessModels.MODEL_APPROX_BYTES))

        val json = """{"error":"rate limited","status":429}""".toByteArray(Charsets.UTF_8)
        assertFalse(OnnxHeaderValidator.isValid(json, SentenceGuessModels.MODEL_APPROX_BYTES))
    }

    @Test
    fun `invalid ir version or unsupported protobuf wire type fails validation`() {
        val badIr = makeValidOnnxHeader().copyOf()
        badIr[1] = 120 // ir_version > 100
        assertFalse(OnnxHeaderValidator.isValid(badIr, SentenceGuessModels.MODEL_APPROX_BYTES))

        val badWire = ByteArray(24) { 0x0B } // wire type 3 (deprecated start-group)
        assertFalse(OnnxHeaderValidator.isValid(badWire, SentenceGuessModels.MODEL_APPROX_BYTES))
    }

    @Test
    fun `bert vocab loads valid lines and marks single han tokens`() {
        val lines = ArrayList<String>(BertVocab.MIN_TOKENS)
        lines.add("[PAD]")
        lines.add("[UNK]")
        lines.add("[CLS]")
        lines.add("[SEP]")
        lines.add("我")
        lines.add("的")
        lines.add("坏")
        lines.add("花")
        lines.add("a")
        lines.add("##ing")
        while (lines.size < BertVocab.MIN_TOKENS) {
            lines.add("tok_${lines.size}")
        }

        val vocab = BertVocab.fromLines(lines)
        assertNotNull(vocab)
        assertEquals(1, vocab.unkId)
        assertEquals(2, vocab.clsId)
        assertEquals(3, vocab.sepId)
        assertEquals(4, vocab.idOfChar('我'))
        assertEquals(8, vocab.idOfChar('A')) // lowercases ASCII
        assertEquals(vocab.unkId, vocab.idOfChar('囧'))

        assertTrue(vocab.singleHanMask[4])
        assertEquals('我', vocab.singleHanChar[4])
        assertFalse(vocab.singleHanMask[0])
        assertFalse(vocab.singleHanMask[8])
        assertFalse(vocab.singleHanMask[9])
    }

    @Test
    fun `bert vocab rejects missing special tokens or too few lines`() {
        val missingSep = MutableList(BertVocab.MIN_TOKENS) { i ->
            when (i) {
                0 -> "[PAD]"
                1 -> "[UNK]"
                2 -> "[CLS]"
                else -> "tok_$i"
            }
        }
        assertNull(BertVocab.fromLines(missingSep))
        assertNull(BertVocab.fromLines(listOf("[PAD]", "[UNK]", "[CLS]", "[SEP]")))
    }

    @Test
    fun `onnx and vocab file validators check disk files`() {
        val dir = Files.createTempDirectory("zg_guess_model_test_").toFile()
        try {
            val vocabFile = File(dir, SentenceGuessModels.VOCAB_FILE_NAME)
            val lines = buildString {
                appendLine("[PAD]")
                appendLine("[UNK]")
                appendLine("[CLS]")
                appendLine("[SEP]")
                for (i in 4 until BertVocab.MIN_TOKENS) {
                    appendLine("tok_$i")
                }
            }
            vocabFile.writeText(lines, Charsets.UTF_8)
            assertTrue(BertVocab.isValidFile(vocabFile))

            val onnxFile = File(dir, SentenceGuessModels.MODEL_FILE_NAME)
            // ModelProto.doc_string，长度 512 用 varint 编为 0x80 0x04。
            val payload = makeValidOnnxHeader() + byteArrayOf(0x32, 0x80.toByte(), 0x04) + ByteArray(512)
            onnxFile.writeBytes(payload)
            assertFalse(OnnxHeaderValidator.isValidFile(onnxFile, minBytes = 1024L))
            assertTrue(OnnxHeaderValidator.isValidFile(onnxFile, minBytes = 256L))
            onnxFile.writeBytes(makeValidOnnxHeader() + ByteArray(512))
            assertFalse(OnnxHeaderValidator.isValidFile(onnxFile, minBytes = 256L))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `ort header validator checks ORTM magic and size`() {
        val valid = byteArrayOf(
            0x10, 0x00, 0x00, 0x00, 'O'.code.toByte(), 'R'.code.toByte(), 'T'.code.toByte(), 'M'.code.toByte(),
            0x00, 0x00, 0x00, 0x00, 0x01, 0x00, 0x00, 0x00,
        )
        assertTrue(OrtHeaderValidator.isValid(valid, SentenceGuessModels.RERANKER_MIN_BYTES))
        assertFalse(OrtHeaderValidator.isValid(valid, SentenceGuessModels.RERANKER_MIN_BYTES - 1))
        assertFalse(OrtHeaderValidator.isValid(makeValidOnnxHeader(), SentenceGuessModels.RERANKER_APPROX_BYTES))
    }

    @Test
    fun `bert vocab supports sentencepiece special tokens`() {
        val lines = ArrayList<String>(BertVocab.MIN_TOKENS)
        lines.add("<pad>")
        lines.add("<s>")
        lines.add("</s>")
        lines.add("<unk>")
        lines.add("<mask>")
        lines.add("天")
        while (lines.size < BertVocab.MIN_TOKENS) {
            lines.add("sp_${lines.size}")
        }
        val vocab = BertVocab.fromLines(lines)
        assertNotNull(vocab)
        assertEquals(1, vocab.clsId)
        assertEquals(2, vocab.sepId)
        assertEquals(3, vocab.unkId)
        assertEquals(4, vocab.maskId)
        assertEquals(5, vocab.idOfChar('天'))
    }

    @Test
    fun `reranker vocab parses tokens and config json`() {
        val vocabJson = buildString {
            append("{\"tokens\":[\"<pad>\",\"<unk>\",\"<bos>\"")
            for (cp in 0x4E00 until (0x4E00 + 1100)) {
                append(",\"")
                append(cp.toChar())
                append('"')
            }
            append("]}")
        }
        val configJson = """{"layers":8,"heads":8,"head_dim":56,"width":448,"context_chars":64,"bos":2,"unk":1}"""
        val rv = RerankerVocab.fromJsonStrings(vocabJson, configJson)
        assertNotNull(rv)
        assertEquals(8, rv.config.layers)
        assertEquals(64, rv.config.contextChars)
        assertEquals(2L, rv.config.bosId)
        assertEquals(3L, rv.idOfChar('\u4E00'))
    }
}
