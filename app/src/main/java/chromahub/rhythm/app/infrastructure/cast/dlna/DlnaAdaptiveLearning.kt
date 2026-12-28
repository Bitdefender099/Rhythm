/*
 * SPDX-FileCopyrightText: 2026 Rhythm contributors
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package chromahub.rhythm.app.infrastructure.cast.dlna

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import org.json.JSONObject
import kotlinx.coroutines.CompletableDeferred
import java.security.MessageDigest

/** Persistent adaptive profiles keyed by the exact renderer fingerprint and output tuple. */
internal object DlnaAdaptiveLearning {
    const val CLOSE_DELIMITED = "http-close-delimited"
    const val CHUNKED = "http-chunked"
    private const val PREFS = "rhythm_dlna_adaptive_learning_v2"
    private const val NO_GET_MS = 20_000L
    // Sony BDV may report STOPPED transiently before its first HTTP GET.
    // Wait at least ten seconds after Play before classifying it as a failure.
    private const val STOPPED_WITHOUT_GET_GRACE_MS = 10_000L
    private const val STALL_MS = 12_000L
    private const val MIN_BYTES = 128 * 1024L
    private const val MIN_DURATION_MS = 3_000L

    data class Candidate(val protocolInfo: String, val sampleRate: Int, val transferMethod: String) {
        val mime: String get() = protocolInfo.split(':', limit = 4).getOrNull(2).orEmpty().substringBefore(';').lowercase()
        val format: String get() = if (mime == "audio/l16") "L16" else "WAV"
        val id: String get() = sha256(protocolInfo + "|" + sampleRate + "|" + transferMethod)
    }
    private data class Stats(val attempts:Int, val successes:Int, val failures:Int, val stalls:Int, val disconnects:Int, val silent:Int) {
        val score:Int get() = successes*6 - failures*3 - stalls*4 - disconnects*2 - silent*5
    }
    private data class Attempt(
        val renderer:String, val model:String, val candidate:Candidate, val start:Long,
        var get:Boolean=false, var bytes:Long=0, var state:String="UNKNOWN", var established:Boolean=false,
        var lastPcmAtMs:Long=0,
        val completion:CompletableDeferred<String> = CompletableDeferred()
    )
    private val handler=Handler(Looper.getMainLooper())
    @Volatile private var appContext:Context?=null
    @Volatile private var active:Attempt?=null
    @Volatile private var lastAttemptEstablished = false
    @Volatile private var establishedPlayingStream = false
    private var timeout:Runnable?=null

    /** True only after a successful live PCM attempt has reached AVTransport PLAYING. */
    val isPlayingStreamEstablished: Boolean
        get() = establishedPlayingStream
    private val forcedFallbacks = mutableMapOf<String, Candidate>()
    private var lastWatchdogRecoveryAtMs = 0L

    fun initialize(context:Context) { appContext=context.applicationContext }

    /** Clear adaptive outcomes recorded under the broken HTTP/session implementation. */
    @Synchronized fun resetLearnedProfiles(context: Context? = appContext) {
        forcedFallbacks.clear()
        val prefs = context?.applicationContext?.getSharedPreferences(PREFS, Context.MODE_PRIVATE) ?: return
        val editor = prefs.edit()
        prefs.all.keys.filter { it.startsWith("profile.") || it.startsWith("model.") }
            .forEach(editor::remove)
        editor.apply()
        DlnaDiagnosticLog.record("Reset persisted DLNA adaptive profiles and historical failures")
    }

    @Synchronized fun chooseCandidate(renderer:String, candidates:List<Candidate>, model: String = ""):Candidate? {
        if(candidates.isEmpty()) return null
        forcedFallbacks.remove(renderer)?.let { forced ->
            if (forced in candidates) {
                DlnaDiagnosticLog.record("Applying previously selected safe fallback: " + forced.format + "/" + forced.sampleRate + "Hz/" + forced.transferMethod)
                return forced
            }
        }
        val prefs=appContext?.getSharedPreferences(PREFS,Context.MODE_PRIVATE) ?: return candidates.first()
        val sonyPrefersChunkedAfterSilentFailure = modelIsSony(model) &&
            candidates.any { it.transferMethod == CHUNKED } &&
            candidates.any { it.transferMethod == CLOSE_DELIMITED &&
                stats(prefs, renderer, it).silent > 0 }
        val orderedCandidates = if (sonyPrefersChunkedAfterSilentFailure) {
            candidates.sortedBy { if (it.transferMethod == CHUNKED) 0 else 1 }
        } else candidates
        if (sonyPrefersChunkedAfterSilentFailure) {
            DlnaDiagnosticLog.record("Sony BDV adaptive transport: prior silent failure on close-delimited; preferring http-chunked WAV")
        }
        val ranked=orderedCandidates.mapIndexed { i,c -> Triple(c,stats(prefs,renderer,c),i) }
        val first=ranked.first()
        val proven=ranked.filter { it.second.successes>0 &&
            it.second.successes>it.second.failures+it.second.stalls+it.second.disconnects+it.second.silent }
        val firstIsUnreliable = first.second.attempts >= 1 &&
            first.second.successes <= first.second.failures + first.second.stalls + first.second.disconnects + first.second.silent
        if (firstIsUnreliable) {
            val stable=proven.maxWithOrNull(compareBy<Triple<Candidate,Stats,Int>>{it.second.score}
                .thenBy{it.second.successes}.thenBy{-it.third})
            if(stable!=null) {
                DlnaDiagnosticLog.record("Adaptive rollback to stable "+stable.first.format+"/"+stable.first.sampleRate+"Hz/"+stable.first.transferMethod)
                return stable.first
            }
            val unexplored = ranked.firstOrNull { it.second.attempts == 0 }
            if (unexplored != null) return unexplored.first
            return ranked.maxWithOrNull(compareBy<Triple<Candidate,Stats,Int>> { it.second.score }
                .thenBy { it.second.successes }.thenBy { -it.third })?.first ?: first.first
        }
        return proven.maxWithOrNull(compareBy<Triple<Candidate,Stats,Int>>{it.second.score}
            .thenBy{it.second.successes}.thenBy{-it.third})?.first ?: first.first
    }

    @Synchronized fun beginPlayAttempt(renderer:String,model:String,candidate:Candidate):CompletableDeferred<String> {
        lastAttemptEstablished = false
        establishedPlayingStream = false
        val previous = active
        cancelLocked()
        if (previous != null) {
            persist(previous.renderer, previous.model, previous.candidate, "disconnect", "superseded by a new renderer Play request")
            previous.completion.complete("superseded")
        }
        lastWatchdogRecoveryAtMs = 0L
        val attempt=Attempt(renderer,model,candidate,SystemClock.elapsedRealtime())
        active=attempt
        schedule(NO_GET_MS) {
            val a=active ?: return@schedule
            if(a!==attempt)return@schedule
            when {
                !a.get -> finish("silent_failure","Play accepted but no HTTP GET")
                a.bytes<MIN_BYTES -> finish("stall","GET opened but PCM stalled below minimum transfer")
                a.state=="PLAYING" || a.state=="UNKNOWN" -> finish("stream_established","post-DSP PCM delivered; transport="+a.state)
                else -> finish("silent_failure","PCM arrived but AVTransport state="+a.state)
            }
        }
        DlnaDiagnosticLog.record("Adaptive attempt: "+model+"; "+candidate.format+"; "+candidate.sampleRate+"Hz; "+candidate.transferMethod)
        return attempt.completion
    }

    @Synchronized fun onHttpGetOpened() {
        val a=active ?: return
        a.get=true
        stallTimer(a)
        DlnaDiagnosticLog.record("Adaptive evidence: HTTP GET opened")
    }

    @Synchronized fun onPcmBytesDelivered(count:Int) {
        if(count<=0)return
        val a=active ?: return
        a.bytes+=count
        a.lastPcmAtMs=SystemClock.elapsedRealtime()
        if(!a.established && a.bytes>=MIN_BYTES &&
            SystemClock.elapsedRealtime()-a.start>=MIN_DURATION_MS) {
            a.established=true
            if(a.state=="PLAYING" || a.state=="UNKNOWN")
                finish("stream_established","post-DSP PCM bytes="+a.bytes+"; transport="+a.state)
        } else stallTimer(a)
    }

    /**
     * Debounce transport recovery across watchdog ticks. Recovery is allowed only after
     * this renderer was known to be PLAYING and then reports a stalled transport state.
     */
    @Synchronized fun shouldRecoverTransportStall(state: String, wasPlaying: Boolean): Boolean {
        if (!wasPlaying || state.trim().uppercase() !in setOf("STOPPED", "PAUSED_PLAYBACK", "NO_MEDIA_PRESENT")) {
            return false
        }
        val now = SystemClock.elapsedRealtime()
        if (now - lastWatchdogRecoveryAtMs < 15_000L) return false
        lastWatchdogRecoveryAtMs = now
        return true
    }

    @Synchronized fun onTransportStateObserved(state:String): Boolean {
        val normalizedState = state.trim().uppercase()
        val a=active
        if (a == null) {
            if (lastAttemptEstablished && normalizedState == "PLAYING") {
                establishedPlayingStream = true
                DlnaDiagnosticLog.record("Adaptive evidence: established stream later reached PLAYING")
            }
            return false
        }
        a.state=normalizedState
        val pcmIsHealthy = a.get && a.established &&
            SystemClock.elapsedRealtime() - a.lastPcmAtMs <= STALL_MS
        if (pcmIsHealthy && a.state in setOf("STOPPED", "NO_MEDIA_PRESENT", "PAUSED_PLAYBACK")) {
            DlnaDiagnosticLog.record("Ignoring transient AVTransport $normalizedState while healthy HTTP GET/PCM remains active")
            return true
        }
        if (a.state in setOf("STOPPED", "NO_MEDIA_PRESENT") && !a.get &&
            SystemClock.elapsedRealtime() - a.start >= STOPPED_WITHOUT_GET_GRACE_MS) {
            finish(
                "silent_failure",
                "AVTransport state=" + a.state + " before HTTP GET; renderer rejected or abandoned the resource"
            )
        } else if(a.state in setOf("STOPPED","NO_MEDIA_PRESENT","PAUSED_PLAYBACK") && a.get && a.bytes>0) {
            finish("silent_failure","AVTransport state="+a.state+" during PCM stream")
        } else if(a.state=="PLAYING" && a.established) {
            finish("stream_established","AVTransport PLAYING with post-DSP PCM")
        }
        return active === a
    }

    @Synchronized fun onHttpStreamClosed(reason:String) {
        val a=active ?: return
        when {
            !a.established -> finish(if(a.get)"disconnect" else "silent_failure",reason)
            a.state=="PLAYING" || a.state=="UNKNOWN" -> finish("stream_established","stream closed after sufficient post-DSP PCM: "+reason)
            else -> finish("silent_failure","stream closed without PLAYING state; state="+a.state+"; "+reason)
        }
    }

    @Synchronized fun recordFailure(renderer:String,model:String,candidate:Candidate,reason:String) {
        if(active?.renderer==renderer && active?.candidate==candidate) finish("failure",reason)
        else persist(renderer,model,candidate,"failure",reason)
    }

    @Synchronized fun cancelPending(reason:String) {
        val attempt = active
        if (attempt != null) {
            // Persist failed probes so the next selection can explore another advertised tuple.
            val outcome = when {
                attempt.established -> "stream_established"
                !attempt.get -> "silent_failure"
                attempt.bytes < MIN_BYTES -> "stall"
                else -> "disconnect"
            }
            persist(attempt.renderer, attempt.model, attempt.candidate, outcome,
                reason + "; bytes=" + attempt.bytes + "; get=" + attempt.get)
            DlnaDiagnosticLog.record("Adaptive attempt cancelled: " + reason + "; recorded=" + outcome)
        }
        cancelLocked()
        attempt?.completion?.complete("cancelled")
    }

    /** Return only a previously successful candidate, never an untested fallback. */
    @Synchronized fun knownStableFallback(
        renderer:String, candidates:List<Candidate>, excluding:Candidate
    ):Candidate? {
        val prefs=appContext?.getSharedPreferences(PREFS,Context.MODE_PRIVATE) ?: return null
        val stable = candidates.asSequence().filter { it != excluding }
            .map { it to stats(prefs,renderer,it) }
            .filter { (_,s) -> s.successes>0 &&
                s.successes>s.failures+s.stalls+s.disconnects+s.silent }
            .maxByOrNull { (_,s) -> s.score }?.first
        if (stable != null) forcedFallbacks[renderer] = stable
        return stable
    }

    private fun stallTimer(attempt:Attempt) {
        schedule(STALL_MS) {
            val a=active ?: return@schedule
            if(a!==attempt || a.established)return@schedule
            finish("stall","no PCM progress within "+STALL_MS+"ms; bytes="+a.bytes)
        }
    }
    private fun schedule(ms:Long,block:()->Unit) {
        timeout?.let(handler::removeCallbacks)
        val r=Runnable(block); timeout=r; handler.postDelayed(r,ms)
    }
    private fun cancelLocked() {
        active=null; timeout?.let(handler::removeCallbacks); timeout=null
    }
    @Synchronized private fun finish(outcome:String,reason:String) {
        val a=active ?: return
        if (outcome == "stream_established") {
            lastAttemptEstablished = true
            if (a.state == "PLAYING") establishedPlayingStream = true
        }
        cancelLocked()
        persist(a.renderer,a.model,a.candidate,outcome,reason)
        a.completion.complete(outcome)
        DlnaDiagnosticLog.record("Adaptive outcome="+outcome+"; model="+a.model+
            "; format="+a.candidate.format+"; rate="+a.candidate.sampleRate+
            "; transfer="+a.candidate.transferMethod+"; bytes="+a.bytes+"; "+reason)
    }
    private fun persist(renderer:String,model:String,c:Candidate,outcome:String,reason:String) {
        val prefs=appContext?.getSharedPreferences(PREFS,Context.MODE_PRIVATE) ?: return
        val key="profile."+renderer+"."+c.id
        val old=runCatching{JSONObject(prefs.getString(key,"{}").orEmpty())}.getOrDefault(JSONObject())
        val success=outcome=="stream_established"
        val value=JSONObject().put("rendererKey",renderer).put("modelKey",model)
            .put("protocolInfo",c.protocolInfo).put("format",c.format)
            .put("sampleRate",c.sampleRate).put("transferMethod",c.transferMethod)
            .put("attempts",old.optInt("attempts")+1)
            .put("successes",old.optInt("successes")+if(success)1 else 0)
            .put("failures",old.optInt("failures")+if(outcome=="failure")1 else 0)
            .put("stalls",old.optInt("stalls")+if(outcome=="stall")1 else 0)
            .put("disconnects",old.optInt("disconnects")+if(outcome=="disconnect")1 else 0)
            .put("silentFailures",old.optInt("silentFailures")+if(outcome=="silent_failure")1 else 0)
            .put("lastOutcome",outcome).put("lastReason",reason.take(300))
            .put("updatedAtMs",System.currentTimeMillis())
        val modelIndex=JSONObject().put("modelKey",model).put("lastProfileKey",key)
            .put("lastOutcome",outcome).put("updatedAtMs",System.currentTimeMillis())
        prefs.edit().putString(key,value.toString())
            .putString("model."+sha256(model),modelIndex.toString()).apply()
    }
    private fun modelIsSony(model: String): Boolean {
        val fingerprint = model.lowercase()
        return "sony" in fingerprint || Regex("\\bb[dv]v\\b").containsMatchIn(fingerprint)
    }

    private fun stats(prefs:android.content.SharedPreferences,renderer:String,c:Candidate):Stats {
        val j=runCatching{JSONObject(prefs.getString("profile."+renderer+"."+c.id,"{}").orEmpty())}
            .getOrDefault(JSONObject())
        return Stats(j.optInt("attempts"),j.optInt("successes"),j.optInt("failures"),
            j.optInt("stalls"),j.optInt("disconnects"),j.optInt("silentFailures"))
    }
    private fun sha256(s:String):String=MessageDigest.getInstance("SHA-256")
        .digest(s.toByteArray(Charsets.UTF_8)).joinToString(""){"%02x".format(it)}
}
