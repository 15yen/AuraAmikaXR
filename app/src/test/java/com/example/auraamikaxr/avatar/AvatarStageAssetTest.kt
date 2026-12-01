package com.example.auraamikaxr.avatar

import java.nio.file.Files
import java.nio.file.Path
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AvatarStageAssetTest {
    @Test
    fun canvasMaskKeepsTheUpperAreaOpaqueAndFadesTheBottomToTransparent() {
        val html = Files.readString(Path.of(System.getProperty("avatar.stage.html")))
        assertTrue(Regex("<canvas\\b[^>]*\\bid=\"canvas\"").containsMatchIn(html))
        val rules = Regex("#canvas\\s*\\{([^}]+)}").find(html)!!.groupValues[1]
        assertTrue(rules.contains("-webkit-mask-image: var(--bottom-fade);"))
        assertTrue(rules.lineSequence().any { it.trim() == "mask-image: var(--bottom-fade);" })
        assertTrue(rules.contains("mask-mode: alpha;"))
        val gradient = Regex("--bottom-fade:\\s*linear-gradient\\(to bottom,([^;]+)\\);")
            .find(rules)!!.groupValues[1]
        val stops = Regex("rgba\\(0, 0, 0, ([\\d.]+)\\) (\\d+)%(?: (\\d+)%)?")
            .findAll(gradient)
            .flatMap { stop -> stop.groupValues.drop(2).filter(String::isNotEmpty).map { it.toInt() to stop.groupValues[1].toDouble() } }
            .toList()
        assertEquals(listOf(0 to 1.0, 84 to 1.0, 87 to 0.96, 90 to 0.78, 95 to 0.35, 98 to 0.10, 100 to 0.0), stops)
    }
}
