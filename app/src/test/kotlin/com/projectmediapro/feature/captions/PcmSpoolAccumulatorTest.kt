package com.projectmediapro.feature.captions

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class PcmSpoolAccumulatorTest {

    @get:Rule
    val folder = TemporaryFolder()

    @Test
    fun shortAccumulator_inMemoryAndDiskSpooled_preserveExactSamplesAndCleanUpTempFiles() {
        val spoolDir = folder.newFolder("mono_spool")
        val count = ShortAccumulator.CHUNK_SIZE * 2 + 123
        val expected = ShortArray(count) { i -> ((i * 31) - 16_000).toShort() }

        val acc = ShortAccumulator(
            maxSamples = count + 50,
            spoolDirectory = spoolDir,
            inMemoryThresholdSamples = ShortAccumulator.CHUNK_SIZE,
        )
        for (s in expected) acc.add(s)

        assertEquals(
            "Mono spool temp file must be created on disk once threshold is exceeded.",
            1,
            spoolDir.listFiles().orEmpty().size,
        )

        val actual = acc.toShortArray()
        assertArrayEquals(expected, actual)
        assertTrue(
            "All mono spool temp files must be deleted after toShortArray().",
            spoolDir.listFiles().orEmpty().isEmpty(),
        )
        assertEquals("Second flatten after close must return empty.", 0, acc.toShortArray().size)
    }

    @Test
    fun shortAccumulator_closeWithoutFlatten_cleansUpSpoolFileAndHonorsMaxSamples() {
        val spoolDir = folder.newFolder("mono_spool_close")
        val maxSamples = ShortAccumulator.CHUNK_SIZE + 500
        val acc = ShortAccumulator(
            maxSamples = maxSamples,
            spoolDirectory = spoolDir,
            inMemoryThresholdSamples = ShortAccumulator.CHUNK_SIZE,
        )
        for (i in 0 until maxSamples + 1_000) {
            acc.add((i % 1000).toShort())
        }
        assertEquals(maxSamples, acc.size)
        assertTrue(acc.isFull)
        assertEquals(1, spoolDir.listFiles().orEmpty().size)

        acc.close()
        assertTrue(
            "Spool temp files must be deleted when close() runs on error/cancel.",
            spoolDir.listFiles().orEmpty().isEmpty(),
        )
        assertEquals("Flatten after close() must return empty.", 0, acc.toShortArray().size)
    }

    @Test
    fun shortAccumulator_unwritableSpoolDirectory_fallsBackToInMemorySafely() {
        val blockingFile = folder.newFile("not_a_directory")
        val count = 120
        val expected = ShortArray(count) { i -> (i * 7).toShort() }

        val acc = ShortAccumulator(
            maxSamples = count,
            spoolDirectory = blockingFile,
            inMemoryThresholdSamples = 16,
        )
        for (s in expected) acc.add(s)

        assertArrayEquals(expected, acc.toShortArray())
    }

    @Test
    fun stereoFloatAccumulator_diskSpooled_preservesChannelsClampsNonFiniteAndCleansUp() {
        val spoolDir = folder.newFolder("stereo_spool")
        val count = StereoFloatAccumulator.CHUNK_SIZE * 2 + 77
        val expectedL = FloatArray(count)
        val expectedR = FloatArray(count)

        val acc = StereoFloatAccumulator(
            maxFrames = count + 10,
            spoolDirectory = spoolDir,
            inMemoryThresholdFrames = StereoFloatAccumulator.CHUNK_SIZE,
        )
        for (i in 0 until count) {
            val rawL = when (i) {
                0 -> Float.NaN
                1 -> Float.POSITIVE_INFINITY
                2 -> 1.8f
                3 -> -2.5f
                else -> ((i % 200) - 100) / 100f
            }
            val rawR = when (i) {
                0 -> Float.NEGATIVE_INFINITY
                1 -> Float.NaN
                2 -> -1.4f
                3 -> 3.0f
                else -> ((100 - (i % 200)) / 100f)
            }
            expectedL[i] = if (rawL.isFinite()) rawL.coerceIn(-1f, 1f) else 0f
            expectedR[i] = if (rawR.isFinite()) rawR.coerceIn(-1f, 1f) else 0f
            acc.add(rawL, rawR)
        }

        assertEquals(
            "Both stereo channel spool files must exist on disk before flatten.",
            2,
            spoolDir.listFiles().orEmpty().size,
        )

        val buffer = acc.toStereoBuffer(44_100)
        assertEquals(44_100, buffer.sampleRateHz)
        assertEquals(count, buffer.frameCount)
        assertArrayEquals(expectedL, buffer.left, 0f)
        assertArrayEquals(expectedR, buffer.right, 0f)
        assertTrue(
            "All stereo spool temp files must be deleted after toStereoBuffer().",
            spoolDir.listFiles().orEmpty().isEmpty(),
        )
        assertTrue(
            "Second flatten after close must return EMPTY.",
            acc.toStereoBuffer(44_100).isEmpty,
        )
    }

    @Test
    fun stereoFloatAccumulator_closeWithoutFlatten_cleansUpBothChannelFiles() {
        val spoolDir = folder.newFolder("stereo_spool_close")
        val count = StereoFloatAccumulator.CHUNK_SIZE + 256
        val acc = StereoFloatAccumulator(
            maxFrames = count,
            spoolDirectory = spoolDir,
            inMemoryThresholdFrames = StereoFloatAccumulator.CHUNK_SIZE,
        )
        for (i in 0 until count + 100) {
            acc.add(0.25f, -0.25f)
        }
        assertEquals(count, acc.size)
        assertTrue(acc.isFull)
        assertEquals(2, spoolDir.listFiles().orEmpty().size)

        acc.close()
        assertTrue(
            "Stereo spool temp files must be deleted when close() runs on error/cancel.",
            spoolDir.listFiles().orEmpty().isEmpty(),
        )
        assertTrue(acc.toStereoBuffer(44_100).isEmpty)
    }

    @Test
    fun stereoFloatAccumulator_unwritableSpoolDirectory_fallsBackToInMemorySafely() {
        val blockingFile = folder.newFile("stereo_not_a_directory")
        val count = 120
        val expectedL = FloatArray(count) { i -> (i / 120f) - 0.5f }
        val expectedR = FloatArray(count) { i -> 0.5f - (i / 120f) }

        val acc = StereoFloatAccumulator(
            maxFrames = count,
            spoolDirectory = blockingFile,
            inMemoryThresholdFrames = 16,
        )
        for (i in 0 until count) acc.add(expectedL[i], expectedR[i])

        val buffer = acc.toStereoBuffer(44_100)
        assertArrayEquals(expectedL, buffer.left, 0f)
        assertArrayEquals(expectedR, buffer.right, 0f)
    }
}
