package com.insav.data

import com.insav.data.model.JavCode
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.assertThrows

class ModelTest {
    @Test
    fun javCodeParse() {
        assertEquals("AST-039", JavCode.parse("ast-039")?.full)
        assertEquals("SSIS-123", JavCode.parse("SSIS 123 full movie")?.full)
        assertEquals("MIDE-882", JavCode.parse("[MIDE-882] title")?.full)
        assertNull(JavCode.parse("no code here 12345"))
    }

    @Test
    fun javCodePrefixVariants() {
        // 前缀最长匹配 2-6 字母
        assertEquals("IPX-456", JavCode.parse("IPX-456")?.full)
        assertEquals("SQTE-111", JavCode.parse("sqte_111")?.full)
    }
}
