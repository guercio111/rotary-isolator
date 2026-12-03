package com.example.rotaryisolator

import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ceil
import kotlin.math.roundToInt

/**
 * Experimental output-only peak guard. The original source is mixed outside
 * the app, so predict it from the previous musical cycle, not a future sample.
 * Never alter the delay history, timing, dry PCM, or feedback coefficients.
 */
internal class PredictedSumGuard(private val rate: Int) {
    private val history = ShortArray(rate * 4 * 2)
    private var position = 0
    private var filled = 0
    private var gain = 1f
    private val release = (1.0 - exp(-1.0 / (rate * 0.012))).toFloat()
    private val ceiling = 0.97f

    private fun allowed(dry: Float, wet: Float): Float {
        // Only constrain constructive peaks; never attenuate a cancellation.
        if (dry * wet <= 0f || abs(dry + wet) <= ceiling) return 1f
        return ((ceiling - abs(dry)).coerceAtLeast(0f) / abs(wet)).coerceIn(0f, 1f)
    }

    fun process(dry: ShortArray, wet: ShortArray, frames: Int, bpm: Float,
                latencyMs: Float, enabled: Boolean) {
        val period = rate * 60.0 / bpm.coerceIn(60f,180f)
        // The frame at the loudspeaker is in the future relative to capture.
        // For a repeating source, estimate it from an earlier beat. If no
        // latency measurement is available, use current input as rough proxy.
        val latency = if(latencyMs.isFinite()) latencyMs.coerceAtLeast(0f)*rate/1000.0 else 0.0
        val cycles = ceil((latency+1)/period).coerceAtLeast(1.0)
        val lag = (cycles*period-latency).roundToInt().coerceIn(1,history.size/2-1)
        for(i in 0 until frames) {
            val j=2*i
            val read = Math.floorMod(position-lag,history.size/2)*2
            val ready = filled>=lag
            val dL=(if(ready)history[read] else dry[j])/32768f
            val dR=(if(ready)history[read+1] else dry[j+1])/32768f
            history[position*2]=dry[j];history[position*2+1]=dry[j+1]
            position=(position+1)%(history.size/2)
            filled=(filled+1).coerceAtMost(history.size/2)
            if(!enabled) {gain=1f;continue}
            val target=minOf(allowed(dL,wet[j]/32768f),allowed(dR,wet[j+1]/32768f))
            gain=if(target<gain)target else minOf(target,gain+(1f-gain)*release)
            if(gain<1f) {
                wet[j]=(wet[j]*gain).roundToInt().coerceIn(-32768,32767).toShort()
                wet[j+1]=(wet[j+1]*gain).roundToInt().coerceIn(-32768,32767).toShort()
            }
        }
    }
}
