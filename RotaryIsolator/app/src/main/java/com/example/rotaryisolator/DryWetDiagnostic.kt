package com.example.rotaryisolator

import java.io.OutputStream
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.min

// Diagnostic capture only. Preserve both PCM streams at their original frame
// ordinals. The comparison offset is a post-capture audition parameter, NOT
// the clock correction or a measurement of the actual Android mixer output.
internal class DryWetDiagnostic(val latencyMs: Float, private val rate: Int = 48000, seconds: Int = 12) {
    init { require(rate > 0 && latencyMs.isFinite() && latencyMs in 0f..2000f && seconds in 1..30) }
    private val frames = rate * seconds
    private val pad = (rate * 2.25).roundToInt()
    private val capturedFrames = frames + pad * 2
    private val dry = ShortArray(capturedFrames * 2)
    private val wet = ShortArray(dry.size)
    private var filled = 0

    fun append(input: ShortArray, output: ShortArray, shorts: Int): Boolean {
        require(shorts >= 0 && shorts % 2 == 0 && shorts <= input.size && shorts <= output.size)
        val n = min(shorts, dry.size - filled)
        input.copyInto(dry, filled, 0, n)
        output.copyInto(wet, filled, 0, n)
        filled += n
        return filled == dry.size
    }
    private fun shift(correctionMs: Int): Int {
        require(correctionMs in -250..250)
        return ((latencyMs + correctionMs) * rate / 1000f).roundToInt().also { require(it in -pad..pad) }
    }
    data class Stats(val peak: Int, val over: Int, val total: Int)
    private fun sample(index: Int, mode: Int, shift: Int): Int {
        val x = dry[index + (pad + shift) * 2].toInt()
        val y = wet[index + pad * 2].toInt()
        return when(mode) { 0 -> x; 1 -> y; else -> x+y }
    }
    fun stats(correctionMs: Int = 0): Stats {
        check(filled == dry.size)
        val shift = shift(correctionMs)
        var peak = 0; var over = 0
        for(i in 0 until frames*2) {
            val v = sample(i,2,shift)
            peak = maxOf(peak, abs(v))
            if(v > 32767 || v < -32768) over++
        }
        return Stats(peak,over,frames*2)
    }
    private class Wav(private val out: OutputStream, rate: Int, frames: Int) {
        fun le16(v:Int) { out.write(v and 255); out.write((v ushr 8) and 255) }
        private fun le32(v:Int) { le16(v and 65535); le16(v ushr 16) }
        private fun ascii(v:String) { out.write(v.toByteArray(Charsets.US_ASCII)) }
        init {
            val bytes = frames * 4
            ascii("RIFF"); le32(36+bytes); ascii("WAVE"); ascii("fmt "); le32(16)
            le16(1); le16(2); le32(rate); le32(rate*4); le16(4); le16(16)
            ascii("data"); le32(bytes)
        }
    }
    // Both raw files start at the identical input/output buffer ordinal and
    // preserve every PCM sample, including the padding used for offline shifts.
    fun writeRaw(out: OutputStream, isWet: Boolean) {
        check(filled == dry.size)
        val writer = Wav(out, rate, capturedFrames)
        for(v in if(isWet) wet else dry) writer.le16(v.toInt())
    }
    // Audition only: estimated transport plus a manually selected offset.
    // Common gain preserves the DRY/WET ratio without clipping the WAV.
    fun writeWav(out: OutputStream, correctionMs: Int = 0) {
        check(filled == dry.size)
        val shift = shift(correctionMs)
        val writer = Wav(out,rate,frames*3+rate*2)
        val ramp = maxOf(1,rate/100)
        for(mode in 0..2) {
            for(i in 0 until frames*2) {
                val frame = i/2
                val fade = minOf(1f, frame.toFloat()/ramp, (frames-1-frame).toFloat()/ramp)
                writer.le16((sample(i,mode,shift)*0.45f*fade).roundToInt().coerceIn(-32768,32767))
            }
            if(mode != 2) repeat(rate*2) { writer.le16(0) }
        }
    }
}
