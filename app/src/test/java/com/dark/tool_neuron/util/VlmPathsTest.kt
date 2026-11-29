package com.dark.tool_neuron.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class VlmPathsTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun detectsMmprojFilesCaseInsensitively() {
        assertTrue(VlmPaths.isMmprojFileName("mmproj-model-f16.gguf"))
        assertTrue(VlmPaths.isMmprojFileName("Qwen3VL-MMPROJ-Q8_0.GGUF"))
        assertFalse(VlmPaths.isMmprojFileName("Qwen3VL-8B-Q4_K_M.gguf"))
    }

    @Test
    fun detectsMmprojInRepoFileList() {
        assertTrue(
            VlmPaths.hasMmprojFile(
                listOf("README.md", "qwen3-vl-q4_k_m.gguf", "mmproj-q8_0.gguf")
            )
        )
        assertFalse(
            VlmPaths.hasMmprojFile(
                listOf("mmproj-readme.txt", "qwen3-vl-q4_k_m.gguf")
            )
        )
    }

    @Test
    fun sanitizesVlmFolderNamesAndChecksContainment() {
        assertEquals("Qwen3-VL_8B", VlmPaths.vlmFolderName("Qwen/Qwen3-VL:8B"))
        val modelsDir = tempFolder.newFolder("models")
        val vlmDir = VlmPaths.vlmFolder(modelsDir, "org/model-vlm")
        val inside = File(vlmDir, "weights.gguf")
        val outside = File(modelsDir, "plain.gguf")
        assertTrue(VlmPaths.isInsideVlmFolder(inside.absolutePath, modelsDir))
        assertFalse(VlmPaths.isInsideVlmFolder(outside.absolutePath, modelsDir))
    }

    @Test
    fun resolvesPreferredOrFirstColocatedMmproj() {
        val dir = tempFolder.newFolder("vlm_bundle")
        val base = File(dir, "model-q4_k_m.gguf").apply { writeText("base") }
        val projB = File(dir, "mmproj-q8_0.gguf").apply { writeText("p8") }
        val projA = File(dir, "mmproj-f16.gguf").apply { writeText("pf16") }
        File(dir, "mmproj-notes.txt").writeText("ignored")

        val listed = VlmPaths.listColocatedMmprojs(base)
        assertEquals(listOf(projA.name, projB.name), listed.map { it.name })
        assertEquals(projA.name, VlmPaths.resolveProjector(base, null)?.name)
        assertEquals(projB.name, VlmPaths.resolveProjector(base, "MMPROJ-Q8_0.GGUF")?.name)
        assertEquals(projA.name, VlmPaths.resolveProjector(base, "missing.gguf")?.name)
    }

    @Test
    fun returnsNullWhenNoColocatedProjectorExists() {
        val dir = tempFolder.newFolder("plain_model")
        val base = File(dir, "llama4-q4.gguf").apply { writeText("base") }
        assertNull(VlmPaths.colocatedMmproj(base))
        assertNull(VlmPaths.resolveProjector(base, null))
    }
}
