package com.example.rotaryisolator

import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.Locale
import kotlin.math.*

/** Passive stereo monitor. The audio thread only copies PCM and publishes a
 * bounded snapshot; FFT, statistics and formatting run on a separate worker.
 * Transport-aligned dry/wet is an ESTIMATE, not the physical Android mix. */
internal class AudioCheck(private val rate: Int) : AutoCloseable {
    private val n = 2048
    private val capacity = rate * 2 + n + 1024
    private val dryHistory = ShortArray(capacity * 2)
    private val wetHistory = ShortArray(capacity * 2)
    private val dry = ShortArray(n * 2)
    private val wet = ShortArray(n * 2)
    private var cursor = 0
    private var available = 0
    private var since = 0
    private var previousKey = ""
    private val busy = AtomicBoolean(false)
    private val executor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "Frequalizer-AudioCheck").apply { isDaemon = true; priority = Thread.MIN_PRIORITY }
    }
    private val analyzer = Analyzer(n, rate)
    @Volatile var report = "In attesa di audio e calibrazione..."
        private set
    private var closed = false
    private val recent = ArrayDeque<String>()
    fun resetHistory() { cursor = 0; available = 0; since = 0; previousKey = "" }
    fun offer(input: ShortArray, output: ShortArray, count: Int, latencyMs: Float,
              division: Int, mode: Int, bpm: Float, feedback: Int, tone: Int,
              bands: Int, mix: Int, delay: Boolean, reverb: Boolean,
              limiterMin: Float, limiterFraction: Float, limiterTest: Int, safetyFraction: Float, rawTapMs: Float, rawHandoff: Float, rawReadStats: String, prePeak: Float, regenPeak: Float,
              dspNs: Long, underruns: Int, framesIn: Long, framesOut: Long) {
        if (closed) return
        val key = "$division/$mode/$feedback/$tone/$bands/$mix/$delay/$reverb/$limiterTest"
        if (key != previousKey) {
            resetHistory()
            previousKey = key
        }
        for (i in 0 until count) {
            val p = cursor * 2
            dryHistory[p] = input[i*2]; dryHistory[p+1] = input[i*2+1]
            wetHistory[p] = output[i*2]; wetHistory[p+1] = output[i*2+1]
            if (++cursor == capacity) cursor = 0
        }
        available = min(capacity, available + count)
        since += count
        if (!latencyMs.isFinite() || latencyMs < 0f || latencyMs > 2000f) return
        val lag = (latencyMs * rate / 1000f).roundToInt()
        if (available < n + lag || since < rate / 4 || !busy.compareAndSet(false,true)) return
        since = 0
        // At time t, compare present captured dry to the WET generated at t-L.
        // Never compare future output to an earlier dry sample as if simultaneous.
        for (i in 0 until n) {
            val a = ((cursor - n + i + capacity) % capacity) * 2
            val b = ((cursor - n - lag + i + capacity) % capacity) * 2
            dry[i*2] = dryHistory[a]; dry[i*2+1] = dryHistory[a+1]
            wet[i*2] = wetHistory[b]; wet[i*2+1] = wetHistory[b+1]
        }
        try {
            executor.execute {
                try {
                    val result = analyzer.measure(dry,wet)
                    val divisionName = arrayOf("1/16","1/8","1/4","1/2","3/4","1","2","4","8","16")[division.coerceIn(0,9)]
                    val modeName = arrayOf("SHORT","LONG","DUB")[mode.coerceIn(0,2)]
                    val testName = arrayOf("NORMAL","A ON -8dB","B BYPASS -8dB","C RAW PCM -1dB","D RAW + LR4 -1dB","E RAW + LR4 + SYNC -1dB","F RAW + LR4 + SINGLE -1dB","G RAW + LR4 + INTEGER -1dB","H RAW + MID/HIGH DIRECT -1dB","L HISTORICAL 1404 / CURRENT SYNC","M HISTORICAL / PRE-LIMITER -12 dB","N M / POST-LIMITER +6 dB","O M / POST-LIMITER +9 dB")[limiterTest.coerceIn(0,12)]
                    val detail = String.format(Locale.US,
                        "%s %s | BPM %.2f | FB %d | TONE %d | BANDS %d | MIX %d | DELAY %s REVERB %s\nDRY RMS %.1f / peak %.1f dBFS\nWET RMS %.1f / peak %.1f dBFS\nSUM EST. RMS %.1f / peak %.1f dBFS | >FS %.2f%%\nCORR %.3f | LAT %.2f ms (%d frames)\nTEST FX %s | EMERGENCY ceiling %.2f%%\nLIMITER FX applicato ultimo blocco: min %.1f dB / attivo %.1f%%\nPRE-LIMITER peak %.1f dBFS | REGEN peak %.1f dBFS\nDSP ultimo blocco %.2f ms / budget %.2f ms | UNDERRUN %d | frame delta %d",
                        modeName,divisionName,bpm,feedback,tone,bands,mix,delay,reverb,
                        result.dryRms,result.dryPeak,result.wetRms,result.wetPeak,
                        result.sumRms,result.sumPeak,result.over*100,result.correlation,latencyMs,lag,
                        testName,safetyFraction*100,db(limiterMin.toDouble()),limiterFraction*100,db(prePeak.toDouble()),db(regenPeak.toDouble()),
                        dspNs/1e6,count*1000.0/rate,underruns,framesIn-framesOut)
                    val bandNames = arrayOf("250-500","500-1k","1-2k","2-3k","3-5k","5-10k")
                    val spectral = bandNames.indices.joinToString(" | ") { i ->
                        bandNames[i] + ": " + if (result.bands[i].isFinite()) String.format(Locale.US,"%+.1f dB",result.bands[i]) else "n/d"
                    }
                    val compact = String.format(Locale.US,"%s %s %s FB%d corr %.2f sumPk %.1f lim %.1f dB safety %.1f%% XRUN %d",testName,modeName,divisionName,feedback,result.correlation,result.sumPeak,db(limiterMin.toDouble()),safetyFraction*100,underruns)
                    recent.addLast(compact)
                    while (recent.size > 12) recent.removeFirst()
                    report = "AUDIO CHECK — STIMA DRY/WET (non mixer reale)\n" + detail +
                        (if (limiterTest in 9..12) "\nSTORICO 1404: coordinate attuali ${rawTapMs} ms | FB/TONE/LIMITER storici attivi | pad ${if(limiterTest>=10) "-12 dB" else "0 dB"} | makeup ${if(limiterTest==12) "+9 dB" else if(limiterTest==11) "+6 dB" else "0 dB"} | limiter Delay misurato; regen non misurata; PRE-LIMITER dopo pad" else if (limiterTest >= 3) "\nRAW TAP ${if(limiterTest==8) "DINAMICO SINGOLO / MID+HIGH DIRETTO" else if(limiterTest==7) "DINAMICO INTERO" else if(limiterTest==6) "DINAMICO SINGOLO" else if(limiterTest==5) "DINAMICO DOPPIO" else "FISSO"}: ${rawTapMs} ms | HANDOFF scheduler ultimo blocco ${rawHandoff*100}% | FB/TONE/REVERB esclusi | BANDS ${if (limiterTest >= 4) "LR4 attive" else "escluse"} | safety=clamp PCM" else "") + (if(limiterTest in 6..8) "\nREAD STATS (cumulativo): $rawReadStats" else "") +
                        "\nINTERFERENZA PER BANDA:\n" + spectral + "\n\nUltimi 12 snapshot:\n" + recent.joinToString("\n")
                } finally { busy.set(false) }
            }
        } catch (_: java.util.concurrent.RejectedExecutionException) { busy.set(false) }
    }
    override fun close() { closed = true; executor.shutdownNow() }
    companion object {
        fun db(x: Double) = 20 * log10(max(1e-6,x))
    }
    internal data class Result(val dryRms: Double,val dryPeak: Double,val wetRms: Double,val wetPeak: Double,
                               val sumRms: Double,val sumPeak: Double,val over: Double,val correlation: Double,val bands: DoubleArray)
    internal class Analyzer(private val n:Int,private val rate:Int) {
        private val dr = DoubleArray(n); private val di = DoubleArray(n)
        private val wr = DoubleArray(n); private val wi = DoubleArray(n)
        private val window = DoubleArray(n) { 0.5-0.5*cos(2*PI*it/(n-1)) }
        private val edges = intArrayOf(250,500,1000,2000,3000,5000,10000)
        private fun fft(r:DoubleArray, im:DoubleArray) {
            var j=0
            for(i in 1 until n) {
                var bit=n shr 1
                while ((j and bit)!=0) { j=j xor bit; bit=bit shr 1 }
                j=j xor bit
                if(i<j) { val v=r[i];r[i]=r[j];r[j]=v;val q=im[i];im[i]=im[j];im[j]=q }
            }
            var len=2
            while(len<=n) {
                val angle=-2*PI/len; val cr=cos(angle);val ci=sin(angle)
                for(start in 0 until n step len) {
                    var ar=1.0;var ai=0.0
                    for(k in 0 until len/2) {
                        val a=start+k;val b=a+len/2
                        val tr=r[b]*ar-im[b]*ai;val ti=r[b]*ai+im[b]*ar
                        r[b]=r[a]-tr;im[b]=im[a]-ti;r[a]+=tr;im[a]+=ti
                        val nr=ar*cr-ai*ci;ai=ar*ci+ai*cr;ar=nr
                    }
                }
                len*=2
            }
        }
        fun measure(d:ShortArray,w:ShortArray):Result {
            require(d.size==n*2 && w.size==n*2)
            var dp=0.0;var wp=0.0;var sp=0.0;var de=0.0;var we=0.0;var se=0.0;var cross=0.0;var over=0
            for(i in d.indices) {
                val a=d[i]/32768.0;val b=w[i]/32768.0;val c=a+b
                dp=max(dp,abs(a));wp=max(wp,abs(b));sp=max(sp,abs(c))
                de+=a*a;we+=b*b;se+=c*c;cross+=a*b
                if(c>=1.0 || c< -1.0) over++
            }
            val independent=DoubleArray(6);val combined=DoubleArray(6)
            for(ch in 0..1) {
                for(i in 0 until n) { dr[i]=d[2*i+ch]/32768.0*window[i];wr[i]=w[2*i+ch]/32768.0*window[i];di[i]=0.0;wi[i]=0.0 }
                fft(dr,di);fft(wr,wi)
                for(k in 1 until n/2) {
                    val f=k.toDouble()*rate/n
                    for(b in 0..5) if(f>=edges[b] && f<edges[b+1]) {
                        independent[b]+=dr[k]*dr[k]+di[k]*di[k]+wr[k]*wr[k]+wi[k]*wi[k]
                        combined[b]+=(dr[k]+wr[k]).pow(2)+(di[k]+wi[k]).pow(2)
                        break
                    }
                }
            }
            val floor=independent.sum()*1e-6
            return Result(db(sqrt(de/d.size)),db(dp),db(sqrt(we/d.size)),db(wp),db(sqrt(se/d.size)),db(sp),
                over.toDouble()/d.size,if(de*we>1e-12) (cross/sqrt(de*we)).coerceIn(-1.0,1.0) else Double.NaN,
                DoubleArray(6){if(independent[it]>max(1e-9,floor)) 10*log10(max(1e-12,combined[it]/independent[it])) else Double.NaN})
        }
    }
}


/** One local, finite audition of the exact outgoing PCM and captured dry.
 * Match dry at t with wet generated at t-lag, using the existing latency
 * estimate. Not a recording of AudioFlinger or the physical speaker mix.
 * The capture thread only copies samples. No DSP, gain or tap is modified.
 */
internal class DiagnosticAudition(val rate:Int, val lagFrames:Int, val totalFrames:Int, val key:String="") {
    init { require(rate>0 && lagFrames in 0..rate*2 && totalFrames>0) }
    private val ring=ShortArray(maxOf(1,lagFrames)*2)
    private val dry=ShortArray(totalFrames*2)
    private val wet=ShortArray(totalFrames*2)
    private var cursor=0
    private var warm=0
    private var recorded=0
    fun offer(input:ShortArray,output:ShortArray,count:Int):Boolean {
        require(count>=0 && count*2<=input.size && count*2<=output.size)
        for(i in 0 until count) {
            if(recorded==totalFrames) break
            if(warm>=lagFrames) {
                val j=recorded*2
                dry[j]=input[i*2];dry[j+1]=input[i*2+1]
                wet[j]=if(lagFrames==0) output[i*2] else ring[cursor*2]
                wet[j+1]=if(lagFrames==0) output[i*2+1] else ring[cursor*2+1]
                recorded++
            }
            if(lagFrames>0) {
                ring[cursor*2]=output[i*2];ring[cursor*2+1]=output[i*2+1]
                if(++cursor==lagFrames) cursor=0
                if(warm<lagFrames) warm++
            }
        }
        return recorded==totalFrames
    }
    fun commonGain():Double {
        check(recorded==totalFrames)
        var peak=1
        for(i in dry.indices) peak=maxOf(peak,abs(dry[i].toInt()),abs(wet[i].toInt()),abs(dry[i].toInt()+wet[i].toInt()))
        return minOf(1.0,32767.0*0.92/peak)
    }
    // 0=DRY, 1=WET, 2=linear sum. All three share the same fixed gain.
    // 3=WET at original PCM level as a separate loudness control.
    // Short, identical boundary fades only; never filter or limit the excerpt.
    fun render(kind:Int,edgeFade:Boolean=true):ShortArray {
        require(kind in 0..3)
        val gain=if(kind==3) 1.0 else commonGain()
        check(recorded==totalFrames)
        val fade=maxOf(1,rate/200)
        return ShortArray(dry.size){i ->
            val x=when(kind){0->dry[i].toInt();1,3->wet[i].toInt();else->dry[i].toInt()+wet[i].toInt()}
            val frame=i/2
            val env=if(edgeFade) minOf(1.0,frame.toDouble()/fade,(totalFrames-1-frame).toDouble()/fade) else 1.0
            (x*gain*env).roundToInt().coerceIn(-32768,32767).toShort()
        }
    }
}
