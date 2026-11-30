package dev.kifranei.ampp.media

import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * AI DJ 过渡规划器——模拟 Apple Music AutoMix 的核心管线：
 *
 *   1. 调性兼容性先行判断（Camelot 轮连续评分 0~1），兼容性 < 0.35 时退化为简单交叉淡化
 *   2. 动态过渡时长决策：基于调性兼容性 + BPM 差距，兼容性高→长（最多 40s），低→短（最少 4s）
 *   3. 节拍网格对齐：在"结尾前 crossfade_sec 附近"找到最接近的强拍点，淡化在节拍上开始/结束
 *   4. BPM 对拍（时间拉伸）：±10% 内且非低能量时启用（默认关闭，防杂音）
 *   5. 能量驱动曲线：高能量用陡曲线，低能量用缓曲线
 *
 * 与传统固定时长 crossfade 的区别：淡化时长随每首歌的调性/BPM/能量动态变化，
 * 且对齐到节拍网格，听感像 DJ 现场混音而非机械淡入淡出。
 */
internal object TransitionPlanner {
    private var lastEntryLog = ""

    /** 4/4 拍下一个乐句的拍数（4 小节 × 4 拍）。淡化时长对齐到该值的整数倍。 */
    private const val BEATS_PER_PHRASE = 16

    /** 调性兼容性阈值：低于此值退化为简单交叉淡化（不做变速、短时长、线性曲线）。 */
    private const val DEGRADE_THRESHOLD = 0.35f

    /** 过渡时长下限（秒）。上限不再按 40s 截断，而是按小节数计算。 */
    private const val MIN_DURATION = 4
    /** 仅作为引擎/内存安全兜底，正常不会碰到。 */
    private const val SAFETY_MAX_DURATION = 180
    /** 自动模式 0~30 秒；0 = 这一首跳过过渡。 */
    private const val MAX_AUTO_DURATION = 30
    /** 允许跳过上一首尾部/下一首头部的最大小节数。 */
    private const val MAX_SKIP_BARS = 2

    /** Camelot Wheel：音乐调性 → 编号+大小调。常见调性映射，未覆盖的返回 null。 */
    private val CAMELOT = mapOf(
        "C major" to "8B", "G major" to "9B", "D major" to "10B", "A major" to "11B",
        "E major" to "12B", "B major" to "1B", "F# major" to "2B", "Db major" to "3B",
        "Ab major" to "4B", "Eb major" to "5B", "Bb major" to "6B", "F major" to "7B",
        "A minor" to "8A", "E minor" to "9A", "B minor" to "10A", "F# minor" to "11A",
        "C# minor" to "12A", "G# minor" to "1A", "D# minor" to "2A", "Bb minor" to "3A",
        "F minor" to "4A", "C minor" to "5A", "G minor" to "6A", "D minor" to "7A",
    )

    /** 把 BPM 归一到 80~160，消除宿主/本地算法的半拍/双拍八度误判。 */
    private fun normalizeBpm(bpm: Float?): Float? {
        var b = bpm?.takeIf { it > 0f } ?: return null
        while (b < 80f) b *= 2f
        while (b > 160f) b /= 2f
        return b
    }

    fun plan(current: SongAudioAnalysis?, next: SongAudioAnalysis?, defaultDurationSec: Int): TransitionPlan {
        val autoDuration = defaultDurationSec <= 0
        val requestedDuration = defaultDurationSec.coerceIn(2, 60)
        if (current == null || !current.usable) {
            return TransitionPlan(enabled = autoDuration, durationSec = if (autoDuration) 6 else requestedDuration, speedRatio = 1f,
                curve = FadeCurve.LINEAR, reason = "音频分析数据不足，退化为普通交叉淡化")
        }
        val eC = (current.energy ?: 0.5f).coerceIn(0f, 1f)
        val dC = (current.danceability ?: 0.3f).coerceIn(0f, 1f)
        val bpmC = current.bpm?.takeIf { it > 0f } ?: 120f

        // next 没有可用数据：按当前曲的“性格”选过渡模式，不再按固定类型拍脑袋。
        if (next == null || !next.usable) {
            val mode = when {
                eC > 0.62f && dC > 0.45f -> TransitionMode.BASS_SWAP
                eC < 0.30f -> TransitionMode.FILTER_MIX
                dC > 0.55f -> TransitionMode.HARMONIC_BLEND
                else -> TransitionMode.FILTER_MIX
            }
            val mixability = (0.35f + 0.35f * eC + 0.30f * dC).coerceIn(0f, 1f)
            val targetBpm = bpmC
            val phraseMs = phraseMsFrom(current)
            val baseSec = when (mode) {
                TransitionMode.HARMONIC_BLEND -> 24
                TransitionMode.BASS_SWAP -> 18
                TransitionMode.FILTER_MIX -> 12
                TransitionMode.QUICK_CUT -> 8
            }
            val bars = maxOf(1, (baseSec * 1000f / (phraseMs / 4f)).roundToInt())
            val phrases = maxOf(1, (bars / 4f).roundToInt())
            val computed = (bars * (phraseMs / 4f) / 1000f).roundToInt()
                .coerceIn(MIN_DURATION, SAFETY_MAX_DURATION)
            val duration = if (autoDuration) computed.coerceIn(2, MAX_AUTO_DURATION) else requestedDuration
            val introSkip = (duration * 0.22f).coerceIn(3f, 6f)
            val eqDepth = when (mode) {
                TransitionMode.HARMONIC_BLEND -> 4f
                TransitionMode.BASS_SWAP -> 9f
                TransitionMode.FILTER_MIX -> 11f
                TransitionMode.QUICK_CUT -> 0f
            }
            val curve = when (mode) {
                TransitionMode.HARMONIC_BLEND -> FadeCurve.GENTLE
                TransitionMode.BASS_SWAP -> FadeCurve.STEEP
                TransitionMode.FILTER_MIX -> FadeCurve.STEEP
                TransitionMode.QUICK_CUT -> FadeCurve.LINEAR
            }
            return TransitionPlan(
                enabled = true, durationSec = duration, speedRatio = 1f, needsSpeedMatch = false,
                curve = curve, keyCompatibility = KeyCompatibility.FAIR, currentBpm = current.bpm,
                nextBpm = null, phraseCount = phrases, phraseMs = phraseMs, keyCompatScore = 0.5f,
                mode = mode, mixability = mixability, targetBpm = targetBpm,
                eqDepthDb = eqDepth, introSkipSec = introSkip,
                reason = "单曲模式 ${mode.name}，mixability=${"%.2f".format(mixability)} " +
                    "BPM=${bpmC.roundToInt()} 能量=${"%.2f".format(eC)} 舞曲=${"%.2f".format(dC)} " +
                    "→ ${duration}s/${phrases}乐句，EQ ${eqDepth}dB，跳前奏${"%.1f".format(introSkip)}s，曲线${curve.name}",
            )
        }

        // 两首歌都有数据：按“这一对歌”的 mixability 选过渡模式、时长、EQ 和入口。
        val keyScore = camelotCompatibilityScore(current.key, next.key)
        val keyCompat = keyCompatibilityFromScore(keyScore)
        val eN = (next.energy ?: 0.5f).coerceIn(0f, 1f)
        val dN = (next.danceability ?: 0.3f).coerceIn(0f, 1f)
        val curBpm = normalizeBpm(current.bpm)
        val nxtBpm = normalizeBpm(next.bpm)
        val hasBothBpm = curBpm != null && nxtBpm != null
        val ratio = if (hasBothBpm) (nxtBpm!! / curBpm!!) else 1f
        val tempoDelta = if (hasBothBpm && ratio > 0f) abs(ratio - 1f) else 0f
        // 半拍/双拍关系（83↔166、90↔180）不需要 time-stretch，按共同拍网格处理即可。
        val doubleTime = hasBothBpm && (abs(ratio - 2f) <= 0.06f || abs(ratio - 0.5f) <= 0.04f)
        val effectiveTempoDelta = if (doubleTime) 0f else tempoDelta
        // 元数据 BPM 常八度错；优先用真实小节线间隔算相对速度。
        val barTempoDelta = run {
            val cb = current.barTimesSec?.takeIf { it.size >= 3 }?.let { bars ->
                FloatArray(bars.size - 1) { bars[it + 1] - bars[it] }.filter { it in 0.8f..8f }.sorted()
                    .takeIf { it.isNotEmpty() }?.let { it[it.size / 2] }
            }
            val nb = next.barTimesSec?.takeIf { it.size >= 3 }?.let { bars ->
                FloatArray(bars.size - 1) { bars[it + 1] - bars[it] }.filter { it in 0.8f..8f }.sorted()
                    .takeIf { it.isNotEmpty() }?.let { it[it.size / 2] }
            }
            if (cb != null && nb != null && cb > 0f) abs(nb / cb - 1f) else null
        }
        val timingDelta = barTempoDelta ?: effectiveTempoDelta
        val bpmScore = if (hasBothBpm && ratio > 0f) {
            (1f - abs(kotlin.math.ln(ratio)) / 0.18f).coerceIn(0f, 1f)
        } else 0.4f
        // 中频占比粗估主唱能量；两首都高时避免长叠唱。
        val curVocal = current.vocalBandRatio ?: 0f
        val nxtVocal = next.vocalBandRatio ?: 0f
        val vocalConflict = curVocal > 0.45f && nxtVocal > 0.45f
        val energyScore = (1f - abs(eC - eN)).coerceIn(0f, 1f)
        val danceScore = ((dC + dN) / 2f).coerceIn(0f, 1f)
        val mixability = (0.40f * keyScore + 0.30f * bpmScore + 0.20f * energyScore + 0.10f * danceScore)
            .coerceIn(0f, 1f)

        val mode = when {
            // 只有“明显混不起来 + 真实小节速度差很大”才短切；BPM 元数据错误不背锅。
            mixability < 0.32f && timingDelta > 0.12f -> TransitionMode.QUICK_CUT
            mixability >= 0.72f && eC > 0.35f -> TransitionMode.HARMONIC_BLEND
            mixability >= 0.52f && (eC > 0.45f || eN > 0.45f) -> TransitionMode.BASS_SWAP
            mixability >= 0.32f -> TransitionMode.FILTER_MIX
            else -> TransitionMode.QUICK_CUT
        }
        val targetBpm = if (hasBothBpm) (curBpm!! + nxtBpm!!) / 2f else (curBpm ?: 120f)
        val phraseMs = 16f * 60000f / targetBpm.coerceIn(60f, 200f)
        // 时长按“整小节”算：兼容性越高，过渡覆盖的小节越多。
        // 不再使用 40s 上限；一首歌的过渡可以从它最后几个小节一路铺到下一首开头。
        val barMs = phraseMs / 4f
        // 过渡主体固定为 8~16 小节；2 小节只作为接点容差（在 applyAppleCue 里）。
        val targetBars = when (mode) {
            // 实测 AutoMix 音频：过渡主体约 5~7 小节；这里取 6~12 小节，
            // 兼容度高时偏长，避免之前“4~9 秒一眨眼就过去”。
            TransitionMode.HARMONIC_BLEND -> (8 + ((mixability - 0.72f) * 20f).roundToInt()).coerceIn(8, 12)
            TransitionMode.BASS_SWAP -> (6 + ((mixability - 0.52f) * 20f).roundToInt()).coerceIn(6, 10)
            TransitionMode.FILTER_MIX -> (4 + ((mixability - 0.32f) * 16f).roundToInt()).coerceIn(4, 8)
            // 不兼容组合保持短切，不要硬拉成 8 小节。
            TransitionMode.QUICK_CUT -> (2 + (mixability * 3f).roundToInt()).coerceIn(2, 4)
        }
        // BPM 差越大，可安全重叠的小节越少（没有实时对拍）。
        val tempoCapBars = when {
            !hasBothBpm -> 16
            timingDelta <= 0.025f -> 16
            timingDelta <= 0.05f -> 12
            timingDelta <= 0.10f -> 10
            else -> 8
        }
        val vocalCapBars = if (vocalConflict) 8 else 12
        val safeTargetBars = minOf(targetBars, tempoCapBars, vocalCapBars)
        val phrases = (safeTargetBars / 4f).roundToInt().coerceAtLeast(1)
        val minDuration = MIN_DURATION
        var duration = (safeTargetBars * barMs / 1000f).roundToInt()
            .coerceIn(minDuration, SAFETY_MAX_DURATION)
        if (mode == TransitionMode.QUICK_CUT) duration = (barMs / 1000f).roundToInt().coerceAtLeast(2)
        // 结尾静音：静音段不需要长淡化，但仍至少保留 2 小节
        val endSilence = current.endSilenceSec
        if (endSilence > 2f) duration = maxOf((2 * barMs / 1000f).roundToInt(), duration - endSilence.toInt())

        val lowEnergy = eC < 0.3f || eN < 0.3f
        // 不做实时变速（会引入 Sonic time-stretch 杂音）。BPM 差距通过
        // “缩短/加长小节窗口 + 不兼容时短切”来消化。
        val needsSpeedMatch = false
        val speedRatio = 1f

        val curve = when (mode) {
            TransitionMode.HARMONIC_BLEND -> FadeCurve.GENTLE
            TransitionMode.BASS_SWAP -> FadeCurve.STEEP
            TransitionMode.FILTER_MIX -> FadeCurve.STEEP
            TransitionMode.QUICK_CUT -> FadeCurve.LINEAR
        }
        val eqDepth = when (mode) {
            TransitionMode.HARMONIC_BLEND -> 3f
            TransitionMode.BASS_SWAP -> 6f
            TransitionMode.FILTER_MIX -> 6f
            TransitionMode.QUICK_CUT -> 0f
        }
        val analyzedSkip = maxOf(next.startSilenceSec, next.introEndSec)
        val appleIntroSec = (next.introFadeStartMs ?: 0f) / 1000f
        // 用下一首的小节线选 musical entry：不同 BPM/模式落在不同小节上。
        val barEntry = chooseBarEntry(next, mode)
        val entrySource = when {
            appleIntroSec > 0.5f -> "apple-fadeIn"
            barEntry > 0f -> "bar"
            analyzedSkip > 1f -> "silence/intro"
            else -> "fallback-mode"
        }
        val introSkip = when (entrySource) {
            "apple-fadeIn" -> appleIntroSec
            "bar" -> barEntry
            "silence/intro" -> analyzedSkip
            // 没有任何静音/intro/fade/小节证据时不要主动切掉下一首开头。
            else -> 0f
        }
        val introSkipClamped = introSkip.coerceIn(0f, minOf(MAX_SKIP_BARS * barSecFrom(next), duration * 0.55f))
        val entryLog = "${next.barTimesSec?.size ?: 0}|${mode.name}|${introSkipClamped}|$entrySource"
        if (entryLog != lastEntryLog) {
            lastEntryLog = entryLog
            FileLogger.log(
                "entry: bars=${next.barTimesSec?.size ?: 0} mode=${mode.name} " +
                    "target=${"%.1f".format(entryTarget(mode))} chosen=${"%.2f".format(introSkipClamped)}s " +
                    "source=$entrySource",
            )
        }
        val mixEntryBeat = findNearestBeat(current.beats, duration)

        val energyDrop = eC - eN
        val outgoingDuck = if (eC > 0.62f && eN < 0.50f && energyDrop > 0.22f) 1.8f else 1f
        val bpmNote = when {
            !hasBothBpm -> "BPM数据不全"
            effectiveTempoDelta <= 0.025f -> "BPM接近，小节对齐"
            effectiveTempoDelta <= 0.06f -> "BPM差%.1f%%，收窄过渡".format(tempoDelta * 100f)
            else -> "BPM差%.1f%%，短切".format(tempoDelta * 100f)
        }
        val finalDuration = if (autoDuration) duration.coerceIn(0, MAX_AUTO_DURATION) else requestedDuration
        return TransitionPlan(
            enabled = true, durationSec = finalDuration, speedRatio = speedRatio,
            needsSpeedMatch = needsSpeedMatch, curve = curve, keyCompatibility = keyCompat,
            currentBpm = current.bpm, nextBpm = next.bpm, phraseCount = phrases, phraseMs = phraseMs,
            keyCompatScore = keyScore, mode = mode, mixability = mixability, targetBpm = targetBpm,
            eqDepthDb = eqDepth, introSkipSec = introSkipClamped, mixEntryBeatSec = mixEntryBeat,
            reason = "组合 ${mode.name}，mixability=${"%.2f".format(mixability)} " +
                "(key=${"%.2f".format(keyScore)} bpm=${"%.2f".format(bpmScore)} energy=${"%.2f".format(energyScore)})，" +
                "BPM ${current.bpm?.roundToInt() ?: "?"}→${next.bpm?.roundToInt() ?: "?"}(归一 ${curBpm?.roundToInt() ?: "?"}→${nxtBpm?.roundToInt() ?: "?"}，$bpmNote)，" +
                "→ ${duration}s/${phrases}乐句@${"%.1f".format(phraseMs / 1000f)}s，vocal=$vocalConflict，EQ ${eqDepth}dB，" +
                "跳前奏${"%.1f".format(introSkipClamped)}s，曲线${curve.name}，outDuck=${"%.1f".format(outgoingDuck)}",
            outroFadeStartMs = current.outroFadeStartMs,
            introFadeStartMs = next.introFadeStartMs,
            outgoingDuck = outgoingDuck,
        )
    }


    /**
     * 自动模式（0~30 秒）：按曲目尾段响度/安静尾奏/Apple outro 精修时长。
     * - 结尾响度持续、没有安静尾奏：低契合度直接跳过，高契合度压到 2 秒；
     * - Apple 尾奏极短：低契合度跳过；
     * - 否则按模式下目标秒数 + 0.7×安静尾奏，在小节线上选 1~30 秒接点。
     */
    fun refineAutoDurationWithTail(
        plan: TransitionPlan,
        current: SongAudioAnalysis?,
        totalDurationMs: Long,
        requestedDurationSec: Int,
    ): TransitionPlan {
        if (requestedDurationSec > 0 || plan.durationSec <= 0) return plan
        if (totalDurationMs <= 0L || current == null) return plan
        val durationSec = totalDurationMs / 1000f
        if (durationSec <= 2f) return plan
        val loudness = current.loudnessCurve
        var avg = 0f; var n = 0
        var quietTailSec = current.endSilenceSec.coerceAtLeast(0f)
        var finalTailDeltaDb: Float? = null
        if (loudness != null && loudness.size >= 8) {
            val startIdx = (loudness.size * 0.35f).toInt().coerceIn(0, loudness.size - 2)
            val endIdx = (loudness.size * 0.95f).toInt().coerceIn(startIdx + 1, loudness.size)
            for (i in startIdx until endIdx) { avg += loudness[i]; n++ }
            if (n > 0) {
                avg /= n
                val secPerSample = durationSec / loudness.size.toFloat()
                val quietThreshold = minOf(avg - 14f, -30f)
                var tailCount = 0
                for (k in loudness.indices.reversed()) { if (loudness[k] < quietThreshold) tailCount++ else break }
                quietTailSec = (tailCount * secPerSample).coerceIn(0f, 12f)
                val finalSamples = kotlin.math.ceil((2.5f / secPerSample).toDouble()).toInt().coerceIn(1, loudness.size)
                var finalSum = 0f
                for (k in (loudness.size - finalSamples) until loudness.size) finalSum += loudness[k]
                finalTailDeltaDb = (finalSum / finalSamples.toFloat()) - avg
            }
        }
        val appleOutroTailSec = current.outroFadeStartMs?.let { durationSec - it / 1000f }?.takeIf { it >= 0f }
        val maxOverlap = when {
            quietTailSec < 0.6f && finalTailDeltaDb != null && finalTailDeltaDb > -4.5f -> {
                if (plan.mixability < 0.55f) return plan.copy(enabled = false, durationSec = 0, introSkipSec = 0f,
                    reason = plan.reason + "，尾段人声/响度持续至结尾自动跳过")
                2
            }
            appleOutroTailSec != null && appleOutroTailSec < 1.2f && plan.mixability < 0.50f ->
                return plan.copy(enabled = false, durationSec = 0, introSkipSec = 0f,
                    reason = plan.reason + "，尾段极短自动跳过")
            plan.mixability < 0.40f -> 4
            else -> MAX_AUTO_DURATION
        }
        val bars = current.barTimesSec ?: current.beatTimesSec
        if (bars == null || bars.size < 8) {
            val capped = plan.durationSec.coerceIn(0, maxOverlap)
            if (capped <= 0) return plan.copy(enabled = false, durationSec = 0, introSkipSec = 0f,
                reason = plan.reason + "，尾段压缩后自动跳过")
            val nextSkip = if (capped <= 1) 0f else plan.introSkipSec.coerceAtMost(capped * 0.55f)
            return plan.copy(durationSec = capped, introSkipSec = nextSkip,
                reason = plan.reason + "，尾段压缩至${capped}s")
        }
        val target = when (plan.mode) {
            TransitionMode.HARMONIC_BLEND -> 12f to 4f
            TransitionMode.BASS_SWAP -> 10f to 3f
            TransitionMode.FILTER_MIX -> 7f to 3f
            TransitionMode.QUICK_CUT -> minOf(5f, plan.durationSec.toFloat()) to 2f
        }
        val baseDesired = if (plan.durationSec < 4) plan.durationSec.toFloat() else target.first + quietTailSec * 0.7f
        val desiredOverlap = baseDesired.coerceIn(1f, maxOverlap.toFloat())
        val from = bars.indexOfFirst { it > durationSec * 0.35f }.let { if (it < 0) 0 else it }
        var bestCue: Float? = null; var bestScore = -Float.MAX_VALUE
        for (i in from until bars.size) {
            val cue = bars[i]
            if (cue >= durationSec - 0.8f) continue
            val overlap = durationSec - cue
            if (overlap < 1f || overlap > maxOverlap.toFloat()) continue
            val durationScore = 1f - (abs(overlap - desiredOverlap) / (target.second * 2f)).coerceIn(0f, 1f)
            val energyScore = if (loudness != null && n > 0) {
                val idx = ((cue / durationSec) * loudness.size).toInt().coerceIn(0, loudness.size - 1)
                ((avg - loudness[idx]) / (abs(avg) + 1f)).coerceIn(0f, 1f)
            } else 0.4f
            val phrase = (60000f * 8f / (plan.targetBpm ?: 120f)) / 1000f
            val phraseScore = if (overlap >= phrase * 0.8f) 1f else 0.6f
            val score = durationScore * 0.45f + energyScore * 0.25f + phraseScore * 0.15f + plan.mixability * 0.15f
            if (score > bestScore) { bestScore = score; bestCue = cue }
        }
        val overlap = if (bestCue != null) (durationSec - bestCue).roundToInt().coerceIn(1, maxOverlap)
            else plan.durationSec.coerceIn(0, maxOverlap)
        if (overlap <= 0) return plan.copy(enabled = false, durationSec = 0, introSkipSec = 0f,
            reason = plan.reason + "，无合适重叠区间自动跳过")
        val nextSkip = if (overlap <= 1) 0f else plan.introSkipSec.coerceAtMost(overlap * 0.55f)
        val suffix = if (bestCue != null) "，接歌点=${"%.1f".format(bestCue)}s" else "，尾段缩短至${overlap}s"
        return plan.copy(durationSec = overlap, introSkipSec = nextSkip, reason = plan.reason + suffix)
    }
    /**
     * Camelot 轮调性兼容性连续评分（0~1）。
     * 规则（参考 PyCamelot）：
     *   - 同调（8A → 8A）：1.0
     *   - 同字母 ±1（8A → 7A / 9A，环形）：0.85
     *   - 大小调互换（8A → 8B）：0.7
     *   - 同字母距离 2：0.55
     *   - 同字母距离 3：0.4
     *   - 其他（跨字母且非互换）：0.2~0.3
     */
    private fun entryTarget(mode: TransitionMode): Float = when (mode) {
        TransitionMode.HARMONIC_BLEND -> 12f
        TransitionMode.BASS_SWAP -> 10f
        TransitionMode.FILTER_MIX -> 6f
        TransitionMode.QUICK_CUT -> 4f
    }

    /**
     * 下一首的进入点只能落在它的小节线上，并且最多跳过前 2 小节。
     * 这样 incoming 一定从整小节开始，不会落在半拍/半小节。
     */
    private fun chooseBarEntry(song: SongAudioAnalysis, mode: TransitionMode): Float {
        val bars = song.barTimesSec ?: return 0f
        if (bars.size < 2) return 0f
        val barSec = barSecFrom(song)
        val maxEntry = (MAX_SKIP_BARS * barSec).coerceAtLeast(barSec)
        val candidates = bars.filter { it in 0f..maxEntry }
        if (candidates.isEmpty()) return 0f
        // 默认不跳；只有首段明显是静音/前奏时才取窗口里最靠后的小节线。
        val intro = maxOf(song.startSilenceSec, song.introEndSec,
            (song.introFadeStartMs ?: 0f) / 1000f)
        if (intro <= 0.5f) return 0f
        return candidates.minByOrNull { abs(it - intro) } ?: 0f
    }

    /** 从实际小节线间隔或 BPM 估算一小节秒数（4/4 拍）。 */
    private fun barSecFrom(song: SongAudioAnalysis): Float {
        val bars = song.barTimesSec
        if (bars != null && bars.size >= 3) {
            val intervals = FloatArray(bars.size - 1) { bars[it + 1] - bars[it] }
                .filter { it in 0.8f..8f }
            if (intervals.size >= 2) return intervals.sorted()[intervals.size / 2]
        }
        val bpm = (song.bpm ?: 120f).coerceIn(60f, 200f)
        return 4f * 60f / bpm
    }

    fun camelotCompatibilityScore(keyA: String?, keyB: String?): Float {
        val a = toCamelot(keyA) ?: return 0.5f
        val b = toCamelot(keyB) ?: return 0.5f
        if (a == b) return 1.0f
        val (numA, modeA) = a
        val (numB, modeB) = b
        // 环形距离（12 进制）
        val rawDiff = abs(numA - numB)
        val ringDiff = minOf(rawDiff, 12 - rawDiff)

        return when {
            // 大小调互换（同编号 A↔B）
            numA == numB && modeA != modeB -> 0.7f
            // 同字母相邻
            modeA == modeB && ringDiff == 1 -> 0.85f
            // 同字母距离 2
            modeA == modeB && ringDiff == 2 -> 0.55f
            // 同字母距离 3
            modeA == modeB && ringDiff == 3 -> 0.4f
            // 同字母更远
            modeA == modeB -> maxOf(0.2f, 1.0f - ringDiff * 0.15f)
            // 跨字母且非互换：按距离衰减
            else -> maxOf(0.2f, 0.5f - ringDiff * 0.1f)
        }
    }

    /** 从连续评分映射到离散兼容等级（用于日志/UI）。 */
    private fun keyCompatibilityFromScore(score: Float): KeyCompatibility = when {
        score >= 0.85f -> KeyCompatibility.PERFECT
        score >= 0.6f -> KeyCompatibility.GOOD
        score >= 0.4f -> KeyCompatibility.FAIR
        else -> KeyCompatibility.POOR
    }

    /**
     * 动态过渡时长决策：基于调性兼容性 + BPM 差距。
     * 兼容性高、BPM 接近 → 长过渡（最多 40s）；
     * 兼容性低、BPM 差距大 → 短过渡（最少 4s）。
     *
     * 公式：duration = base * (0.5 + compat * (1 - 0.5 * bpmPenalty))
     *   base = 20s（基准）
     *   bpmPenalty = min(1.0, bpmDiff / 30)（差距 30 BPM 时惩罚满额）
     */
    private fun decideDuration(compat: Float, bpmDiff: Float): Int {
        val base = 20f
        val bpmPenalty = minOf(1.0f, bpmDiff / 30f)
        val factor = compat * (1.0f - 0.5f * bpmPenalty)
        val duration = base * (0.5f + factor)
        return duration.roundToInt().coerceIn(MIN_DURATION, SAFETY_MAX_DURATION)
    }

    /**
     * 节拍网格对齐：在 beats 数组中找到最接近 targetSec 的节拍点。
     * 用于让 crossfade 在强拍上开始，而不是任意时间点。
     * 返回该节拍的时间（秒），无节拍数据时返回 null。
     */
    private fun findNearestBeat(beats: FloatArray?, targetSec: Int): Float? {
        if (beats == null || beats.isEmpty()) return null
        // 目标：crossfade 开始时间（歌曲末尾前 targetSec 处）的最近节拍
        // 由于我们不知道歌曲总时长，这里返回 beats 中最接近 targetSec 的节拍
        // （实际 crossfade 开始时间由引擎控制，这里仅作参考对齐）
        var best = beats[0]
        var bestDiff = abs(beats[0] - targetSec)
        for (b in beats) {
            val diff = abs(b - targetSec)
            if (diff < bestDiff) {
                bestDiff = diff
                best = b
            }
        }
        return best
    }

    /** 从 beats 或 BPM 计算乐句时长（毫秒）。优先用实际节拍间隔的中位数。 */
    private fun phraseMsFrom(song: SongAudioAnalysis): Float {
        val beats = song.beats
        if (beats != null && beats.size >= 4) {
            // 计算相邻节拍间隔，取中位数（抗异常值）
            val intervals = FloatArray(beats.size - 1) { beats[it + 1] - beats[it] }
            intervals.sort()
            // 过滤异常间隔（<0.2s 或 >2s 视为噪声）
            val valid = intervals.filter { it in 0.2f..2f }
            if (valid.size >= 4) {
                val avgInterval = valid.average().toFloat()
                return BEATS_PER_PHRASE * avgInterval * 1000f
            }
        }
        // fallback：用 BPM 估算
        val bpm = (song.bpm ?: 120f).coerceIn(60f, 200f)
        return BEATS_PER_PHRASE * (60000f / bpm)
    }

    /** Camelot 调性兼容性（离散等级，保留用于向后兼容）。 */
    fun keyCompatibility(keyA: String?, keyB: String?): KeyCompatibility {
        return keyCompatibilityFromScore(camelotCompatibilityScore(keyA, keyB))
    }

    private fun toCamelot(key: String?): Pair<Int, Char>? {
        if (key.isNullOrBlank()) return null
        val normalized = key.trim().lowercase()
        val camelot = CAMELOT.entries.firstOrNull { it.key.lowercase() == normalized }?.value
            ?: CAMELOT.entries.firstOrNull { normalized.contains(it.key.lowercase()) }?.value
            ?: return null
        val num = camelot.dropLast(1).toIntOrNull() ?: return null
        return num to camelot.last()
    }

    private fun keyCompatibilityLabel(c: KeyCompatibility) = when (c) {
        KeyCompatibility.PERFECT -> "完美兼容"
        KeyCompatibility.GOOD -> "良好兼容"
        KeyCompatibility.FAIR -> "一般"
        KeyCompatibility.POOR -> "不兼容"
    }
}

internal enum class KeyCompatibility { PERFECT, GOOD, FAIR, POOR }
internal enum class FadeCurve { LINEAR, STEEP, GENTLE }

internal enum class TransitionMode { HARMONIC_BLEND, BASS_SWAP, FILTER_MIX, QUICK_CUT }

internal data class TransitionPlan(
    val enabled: Boolean,
    val durationSec: Int,
    val speedRatio: Float = 1f,
    val needsSpeedMatch: Boolean = false,
    val curve: FadeCurve = FadeCurve.LINEAR,
    val keyCompatibility: KeyCompatibility = KeyCompatibility.FAIR,
    val currentBpm: Float? = null,
    val nextBpm: Float? = null,
    /** 淡化覆盖的乐句数（1 乐句 = 16 拍）。 */
    val phraseCount: Int = 0,
    /** 单个乐句的时长（毫秒），用于封面动画/辉光节奏对齐。 */
    val phraseMs: Float = 0f,
    /** 调性兼容性连续评分（0~1），来自 Camelot 轮。 */
    val keyCompatScore: Float = 0.5f,
    /** 是否退化为简单交叉淡化（调性兼容性过低时）。 */
    val degraded: Boolean = false,
    /** 节拍对齐的进入点（秒），无节拍数据时为 null。 */
    val mixEntryBeatSec: Float? = null,
    val reason: String = "",
    val mode: TransitionMode = TransitionMode.FILTER_MIX,
    val mixability: Float = 0.5f,
    val targetBpm: Float? = null,
    val eqDepthDb: Float = 6f,
    val introSkipSec: Float = 0f,
    /** Apple 分析给出的尾部淡出起点（毫秒），实际接歌点。 */
    val outroFadeStartMs: Float? = null,
    /** Apple 分析给出的头部淡入起点（毫秒），实际 entry 点。 */
    val introFadeStartMs: Float? = null,
    /** 高能量结尾接低能量开头时，outgoing 额外加速衰减的指数（1=普通）。 */
    val outgoingDuck: Float = 1f,
)

