package com.vaulthome.app.debug

import org.junit.Assert.assertTrue
import org.junit.Test

class OxigraphDiagnosticsTest {
    @Test
    fun chainTextIncludesCauseAndType() {
        val err = RuntimeException("probe failed", UnsatisfiedLinkError("dlopen failed: cannot locate symbol __cxa_throw"))
        val text = OxigraphNative.chainText(err)
        assertTrue(text, text.contains("RuntimeException"))
        assertTrue(text, text.contains("probe failed"))
        assertTrue(text, text.contains("UnsatisfiedLinkError"))
        assertTrue(text, text.contains("dlopen failed: cannot locate symbol __cxa_throw"))
    }
}
