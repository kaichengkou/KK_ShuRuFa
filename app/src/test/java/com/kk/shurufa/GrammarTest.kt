package com.kk.shurufa

import com.kk.shurufa.rime.Grammar
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 语法模型: the bundled 八股文 by default, 万象 once downloaded. */
class GrammarTest {
    @Test fun bundledModelWithContext() {
        val p = Grammar.patch(wanxiang = false)
        assertTrue(p.contains("grammar/language: ${Grammar.BUILTIN}"))
        assertTrue("上文感知", p.contains("translator/contextual_suggestions: true"))
        assertTrue(p.contains("translator/max_sentences: 3"))
        // a patch is lines of the schema's patch: map, two spaces in
        assertTrue(p.lines().filter { it.isNotBlank() }.all { it.startsWith("  ") && !it.startsWith("   ") })
    }

    @Test fun downloadedModelReplacesIt() {
        val p = Grammar.patch(wanxiang = true)
        assertTrue(p.contains("grammar/language: ${Grammar.NAME}"))
        assertFalse(p.contains(Grammar.BUILTIN))
        assertTrue("上文感知", p.contains("translator/contextual_suggestions: true"))
    }

    @Test fun bundledModelIsInTheRimeData() {
        // the build copies it with the rest of the Rime data (app/build.gradle.kts, prepareRimeData)
        val f = java.io.File("../rime-data/octagram/${Grammar.BUILTIN}.gram").takeIf { it.isFile }
            ?: java.io.File("rime-data/octagram/${Grammar.BUILTIN}.gram")
        assertTrue("rime-data/octagram is checked out", f.isFile)
        assertTrue(f.readBytes().copyOfRange(0, 14).toString(Charsets.US_ASCII) == "Rime::Grammar/")
    }
}
