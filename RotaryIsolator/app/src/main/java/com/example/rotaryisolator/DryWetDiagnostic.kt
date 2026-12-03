package com.example.rotaryisolator

import java.io.OutputStream
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.min

// Diagnostic capture only: no alteration of the live PCM, timing or DSP.
internal class DryWetDiagnostic(val latencyMs: Float, private val rate: Int = 48000, seconds: Int = 12) {
    private val shift = (latencyMs * rate / 1000f).roundToInt()
    private val frames = rate * seconds
    private val dry = ShortArray((frames + shift) * 2)
    private val wet = ShortArray(dry.size)
    private var filled = 0
    init { require(shift in 0..rate*2 && seconds in 1..30) }
    // Called on the audio worker only. Arrays become immutable after completion.
    fun append(input: ShortArray, output: ShortArray, shorts: Int): Boolean {
        require(shorts >= 0 && shorts % 2 == 0 && shorts <= input.size && shorts <= output.size)
        val n = min(shorts, dry.size - filled)
        input.copyInto(dry, filled, 0, n)
        output.copyInto(wet, filled, 0, n)
        filled += n
        return filled == dry.size
    }
    data class Stats(val peak: Int, val over: Int, val total: Int)
    private fun sample(index: Int, mode: Int): Int {
        val x = dry[index + shift * 2].toInt()
        val y = wet[index].toInt()
        return when(mode) { 0 -> x; 1 -> y; else -> x+y }
    }
    fun stats(): Stats {
        check(filled == dry.size)
        var peak = 0; var over = 0
        for(i in 0 until frames*2) {
            val v = sample(i,2)
            peak = maxOf(peak, abs(v))
            if(v > 32767 || v < -32768) over++
        }
        return Stats(peak,over,frames*2)
    }
    // Three identical passages: dry, wet, then sample-aligned sum.
    // Common -6.94 dB headroom for all sections, preserving dry/wet ratio.
    // Transport is estimated from existing timestamps, not the physical output.
    fun writeWav(out: OutputStream) {
        check(filled == dry.size)
        val gapFrames = rate
        val dataBytes = (frames*3+gapFrames*2)*4
        fun le16(v:Int) { out.write(v and 255); out.write((v ushr 8) and 255) }
        fun le32(v:Int) { le16(v and 65535); le16(v ushr 16) }
        fun ascii(v:String) { out.write(v.toByteArray(Charsets.US_ASCII)) }
        ascii("RIFF"); le32(36+dataBytes); ascii("WAVE"); ascii("fmt "); le32(16)
        le16(1); le16(2); le32(rate); le32(rate*4); le16(4); le16(16)
        ascii("data"); le32(dataBytes)
        val ramp = maxOf(1,rate/100)
        for(mode in 0..2) {
            for(i in 0 until frames*2) {
                val frame = i/2
                val fade = minOf(1f, frame.toFloat()/ramp, (frames-1-frame).toFloat()/ramp)
                le16((sample(i,mode)*0.45f*fade).roundToInt().coerceIn(-32768,32767))
            }
            if(mode != 2) repeat(gapFrames*2) { le16(0) }
        }
    }
}
