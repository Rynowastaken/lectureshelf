package com.ryno.classrecorder.core

import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import com.ryno.classrecorder.ui.screens.CaptureMarks
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer

/**
 * Losslessly concatenates multiple `.m4a` (AAC/MPEG-4) recordings into a single `.m4a`
 * using Android's [MediaExtractor] and [MediaMuxer], and merges their notes/tags.
 */
object RecordingMerger {

    fun defaultOrder(records: List<RecordingRecord>): List<RecordingRecord> =
        records.sortedBy { it.startedAt }

    fun mergeNotes(records: List<RecordingRecord>, offsetsMs: List<Long> = List(records.size) { 0L }): String {
        require(records.size == offsetsMs.size)
        return records.mapIndexedNotNull { index, rec ->
            val offset = offsetsMs[index].coerceAtLeast(0L)
            val text = if (offset == 0L) rec.notes else rec.notes.lineSequence().joinToString("\n") { line ->
                val mark = CaptureMarks.parseLine(line)
                if (mark == null || mark.first > Long.MAX_VALUE - offset) line
                else CaptureMarks.formatLine(mark.first + offset, mark.second)
            }
            text.trim().takeIf(String::isNotEmpty)
        }.joinToString("\n\n")
    }

    /** A failed destination must never be followed by a destructive source deletion. */
    internal fun commitBeforeSourceDeletion(complete: () -> Boolean, persistNotes: () -> Boolean, onCommitted: () -> Unit) {
        if (!complete()) throw IOException("Could not finalize the combined recording. Originals were kept.")
        if (!persistNotes()) throw IOException("Could not save combined notes and tags. Originals were kept.")
        onCommitted()
    }

    data class MergeLayout(val durationMs: Long, val offsetsMs: List<Long>)


    fun mergeTags(records: List<RecordingRecord>): List<String> =
        records.flatMap { it.tags }
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinct()

    fun mergeM4aFiles(inputs: List<File>, outputFile: File): Long = mergeWithLayout(inputs, outputFile).durationMs

    fun mergeWithLayout(inputs: List<File>, outputFile: File): MergeLayout {
        require(inputs.size >= 2) { "Select at least two recordings to combine" }
        val canonicalOut = outputFile.canonicalFile
        for (file in inputs) {
            if (!file.exists() || file.length() <= 0L) {
                throw IOException("Missing audio file: ${file.name}")
            }
            require(file.canonicalFile != canonicalOut) {
                "Output file cannot match an input file: ${file.name}"
            }
        }

        outputFile.parentFile?.mkdirs()
        val tmpPrefix = "${outputFile.name}.".let { if (it.length >= 3) it else "${it}tmp" }
        val tmpFile = File.createTempFile(tmpPrefix, ".merge.tmp", outputFile.parentFile)

        var muxer: MediaMuxer? = null
        var muxerStarted = false
        var firstSpec: AudioTrackSpec? = null

        try {
            val openedFirst = openAudioTrack(inputs[0])
            firstSpec = openedFirst
            var bufferSize = openedFirst.maxInputSize.coerceIn(64 * 1024, 1024 * 1024)
            var buffer = ByteBuffer.allocateDirect(bufferSize)
            val bufferInfo = MediaCodec.BufferInfo()
            val frameDurationUs = (1024L * 1_000_000L) / openedFirst.sampleRate.coerceAtLeast(8_000)

            muxer = MediaMuxer(tmpFile.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            val outTrackIndex = muxer.addTrack(openedFirst.format)
            muxer.start()
            muxerStarted = true

            var hasWrittenSample = false
            var lastWrittenPtsUs = 0L

            val offsetsMs = mutableListOf<Long>()
            inputs.forEachIndexed { index, input ->
                val spec = if (index == 0) openedFirst else openAudioTrack(input)
                try {
                    if (index > 0) {
                        if (spec.mime != openedFirst.mime ||
                            spec.sampleRate != openedFirst.sampleRate ||
                            spec.channelCount != openedFirst.channelCount
                        ) {
                            throw IllegalArgumentException(
                                "Selected recordings use different audio formats (${openedFirst.sampleRate}Hz vs ${spec.sampleRate}Hz) and cannot be combined."
                            )
                        }
                        if (spec.maxInputSize > bufferSize) {
                            bufferSize = spec.maxInputSize.coerceAtMost(2 * 1024 * 1024)
                            buffer = ByteBuffer.allocateDirect(bufferSize)
                        }
                    }

                    val basePtsUs = if (hasWrittenSample) lastWrittenPtsUs + frameDurationUs else 0L
                    offsetsMs += basePtsUs / 1000L
                    var originPtsUs: Long? = null
                    while (true) {
                        buffer.clear()
                        val sampleSize = spec.extractor.readSampleData(buffer, 0)
                        if (sampleSize < 0) break

                        val rawPts = spec.extractor.sampleTime.coerceAtLeast(0L)
                        if (originPtsUs == null) originPtsUs = rawPts
                        var pts = basePtsUs + (rawPts - originPtsUs).coerceAtLeast(0L)
                        if (hasWrittenSample && pts <= lastWrittenPtsUs) {
                            pts = lastWrittenPtsUs + frameDurationUs
                        }

                        bufferInfo.set(0, sampleSize, pts, spec.extractor.sampleFlags)
                        muxer.writeSampleData(outTrackIndex, buffer, bufferInfo)
                        lastWrittenPtsUs = pts
                        hasWrittenSample = true
                        spec.extractor.advance()
                    }
                    if (originPtsUs == null) throw IOException("No audio samples in ${input.name}; originals were kept")
                } finally {
                    runCatching { spec.extractor.release() }
                    if (index == 0) {
                        firstSpec = null
                    }
                }
            }

            if (!hasWrittenSample) {
                throw IOException("Selected recordings contain no audio samples")
            }

            muxer.stop()
            muxerStarted = false
            muxer.release()
            muxer = null

            if (!tmpFile.renameTo(outputFile)) {
                if (outputFile.exists()) outputFile.delete()
                if (!tmpFile.renameTo(outputFile)) {
                    try {
                        tmpFile.copyTo(outputFile, overwrite = true)
                        tmpFile.delete()
                    } catch (copyError: Throwable) {
                        runCatching { outputFile.delete() }
                        throw copyError
                    }
                }
            }

            return MergeLayout(((lastWrittenPtsUs + frameDurationUs) / 1000L).coerceAtLeast(1L), offsetsMs)
        } catch (t: Throwable) {
            if (muxerStarted) {
                runCatching { muxer?.stop() }
            }
            runCatching { muxer?.release() }
            runCatching { tmpFile.delete() }
            throw t
        } finally {
            runCatching { firstSpec?.extractor?.release() }
        }
    }

    private data class AudioTrackSpec(
        val extractor: MediaExtractor,
        val format: MediaFormat,
        val mime: String,
        val sampleRate: Int,
        val channelCount: Int,
        val maxInputSize: Int
    )

    private fun openAudioTrack(file: File): AudioTrackSpec {
        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(file.absolutePath)
            for (i in 0 until extractor.trackCount) {
                val format = extractor.getTrackFormat(i)
                val mime = format.getString(MediaFormat.KEY_MIME).orEmpty()
                if (mime.startsWith("audio/")) {
                    extractor.selectTrack(i)
                    val sampleRate = if (format.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
                        format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                    } else 44_100
                    val channelCount = if (format.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
                        format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                    } else 1
                    val maxInputSize = if (format.containsKey(MediaFormat.KEY_MAX_INPUT_SIZE)) {
                        format.getInteger(MediaFormat.KEY_MAX_INPUT_SIZE)
                    } else 256 * 1024
                    return AudioTrackSpec(
                        extractor = extractor,
                        format = format,
                        mime = mime,
                        sampleRate = sampleRate,
                        channelCount = channelCount,
                        maxInputSize = maxInputSize
                    )
                }
            }
            throw IOException("No audio track found in ${file.name}")
        } catch (t: Throwable) {
            runCatching { extractor.release() }
            throw t
        }
    }
}
