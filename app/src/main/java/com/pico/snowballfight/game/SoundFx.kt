package com.pico.snowballfight.game

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.os.Handler
import android.os.Looper
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.sin
import kotlin.random.Random

/**
 * 现场合成的音效，不往安装包里塞音频文件：
 * 轻柔背景音乐（循环）、砸冰块声、喝彩声、特效提示音。
 */
object SoundFx {

    private const val RATE = 22050
    private var started = false
    private val handler = Handler(Looper.getMainLooper())

    @Volatile
    private var musicRunning = false
    private var musicTrack: AudioTrack? = null
    private var musicThread: Thread? = null

    /** 当前曲目编号：每打倒一只 BOSS 换下一首。 */
    @Volatile
    private var musicIndex = 0

    /** 进游戏时调一次，循环放背景音乐。 */
    fun init() {
        if (started) return
        started = true
        startMusic()
    }

    /** 换一首背景音乐（纯音乐、有节奏），编号对应 5 种曲风循环。 */
    fun playBossMusic(index: Int) {
        val next = ((index % MUSIC_STYLES.size) + MUSIC_STYLES.size) % MUSIC_STYLES.size
        if (next == musicIndex && musicRunning) return
        musicIndex = next
        stopMusic()
        musicRunning = false
        startMusic()
    }

    @Volatile
    private var musicGeneration = 0

    fun startMusic() {
        if (musicRunning) return
        musicRunning = true
        val gen = ++musicGeneration
        val pcm = buildMusicLoop(musicIndex)
        val track = createStreamTrack()
        musicTrack = track
        val thread = Thread {
            runCatching { track.play() }
            var offset = 0
            while (musicRunning && gen == musicGeneration) {
                val chunk = 2048
                if (offset >= pcm.size) offset = 0
                val count = minOf(chunk, pcm.size - offset)
                runCatching { track.write(pcm, offset, count) }
                offset += count
            }
            runCatching { track.stop() }
            runCatching { track.release() }
        }
        thread.isDaemon = true
        musicThread = thread
        thread.start()
    }

    fun stopMusic() {
        musicRunning = false
    }

    /** 雪球砸中积木：干脆的冰块碎裂声。 */
    fun playHit() = play(buildIceCrack())

    /** 一击全倒：一片喝彩。 */
    fun playCheer() = play(buildCheer())

    /** 触发隐藏特效：上行的清脆提示音。 */
    fun playPower() = play(buildChime(listOf(880f, 1174f, 1568f), 0.12f))

    /** 买下/换上装备：轻快两音。 */
    fun playBuy() = play(buildChime(listOf(988f, 1318f), 0.1f))

    // ------------------------------------------------------------ 播放

    private fun play(samples: ShortArray) {
        val track = createStaticTrack(samples.size)
        runCatching {
            track.write(samples, 0, samples.size)
            track.play()
        }
        val durationMs = samples.size * 1000L / RATE + 120
        handler.postDelayed({
            runCatching { track.stop() }
            runCatching { track.release() }
        }, durationMs)
    }

    private fun audioAttributes() = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_GAME)
        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
        .build()

    private fun format() = AudioFormat.Builder()
        .setSampleRate(RATE)
        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
        .build()

    private fun createStaticTrack(size: Int): AudioTrack = AudioTrack.Builder()
        .setAudioAttributes(audioAttributes())
        .setAudioFormat(format())
        .setBufferSizeInBytes(maxOf(size * 2, 4096))
        .setTransferMode(AudioTrack.MODE_STATIC)
        .build()

    private fun createStreamTrack(): AudioTrack {
        val buffer = AudioTrack.getMinBufferSize(
            RATE,
            AudioFormat.CHANNEL_OUT_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
        ).coerceAtLeast(8192)
        return AudioTrack.Builder()
            .setAudioAttributes(audioAttributes())
            .setAudioFormat(format())
            .setBufferSizeInBytes(buffer)
            .setTransferMode(AudioTrack.MODE_STREAM)
            .build()
    }

    // ------------------------------------------------------------ 合成

    private fun toShort(value: Float): Short =
        (value.coerceIn(-1f, 1f) * Short.MAX_VALUE * 0.8f).toInt().toShort()

    /** 冰块碎裂：高频短噪声 + 快速衰减。 */
    private fun buildIceCrack(): ShortArray {
        val length = (RATE * 0.28f).toInt()
        val data = ShortArray(length)
        var filtered = 0f
        for (i in 0 until length) {
            val t = i.toFloat() / RATE
            val noise = Random.nextFloat() * 2f - 1f
            filtered = filtered * 0.55f + noise * 0.45f
            val decay = exp(-t * 16f)
            val ping = sin(2.0 * PI * 2400f * t).toFloat() * exp(-t * 26f) * 0.25f
            data[i] = toShort(filtered * decay * 0.9f + ping)
        }
        return data
    }

    /** 喝彩：一团人声般的噪声，带缓慢起伏和掌声点缀。 */
    private fun buildCheer(): ShortArray {
        val length = (RATE * 1.8f).toInt()
        val data = ShortArray(length)
        var f1 = 0f
        var f2 = 0f
        for (i in 0 until length) {
            val t = i.toFloat() / RATE
            val noise = Random.nextFloat() * 2f - 1f
            f1 = f1 * 0.72f + noise * 0.28f
            f2 = f2 * 0.35f + f1 * 0.65f
            val swell = (exp(-t * 1.2f) - exp(-t * 6f)).coerceAtLeast(0f)
            val clap = if (Random.nextFloat() > 0.9985f) noise * 0.8f else 0f
            data[i] = toShort(f2 * swell * 1.5f + clap * exp(-t * 2f))
        }
        return data
    }

    /** 一串音阶：每段带衰减包络，像铃铛。 */
    private fun buildChime(freqs: List<Float>, step: Float): ShortArray {
        val noteLen = (RATE * step).toInt()
        val length = noteLen * freqs.size + (RATE * 0.25f).toInt()
        val data = ShortArray(length)
        freqs.forEachIndexed { index, freq ->
            val start = index * noteLen
            for (i in 0 until (RATE * 0.5f).toInt()) {
                val pos = start + i
                if (pos >= length) break
                val t = i.toFloat() / RATE
                val env = exp(-t * 6.5f) * (1f - exp(-t * 90f))
                val tone = sin(2.0 * PI * freq * t) * 0.6f + sin(2.0 * PI * freq * 2f * t) * 0.2f
                data[pos] = toShort(data[pos] / 32768f + tone.toFloat() * env)
            }
        }
        return data
    }

    /** 5 段纯音乐：不同音阶、速度、低音和鼓点，越往后越燃。 */
    private data class MusicStyle(
        val notes: List<Float>,
        val noteLen: Float,
        val bass: List<Float>,
        val bassLen: Float,
        val leadGain: Float,
        val padGain: Float,
        val bright: Boolean,
    )

    private val MUSIC_STYLES = listOf(
        // 1 雪原晨光：清亮五声音阶，轻快
        MusicStyle(
            listOf(523.25f, 659.25f, 783.99f, 1046.5f, 783.99f, 659.25f, 587.33f, 783.99f),
            0.42f,
            listOf(130.81f, 164.81f, 196f, 164.81f), 0.84f,
            0.52f, 0.10f, false,
        ),
        // 2 打雪仗进行曲：方波味的强拍
        MusicStyle(
            listOf(659.25f, 659.25f, 880f, 783.99f, 659.25f, 587.33f, 523.25f, 587.33f),
            0.36f,
            listOf(146.83f, 146.83f, 174.61f, 130.81f), 0.72f,
            0.56f, 0.09f, true,
        ),
        // 3 极光电子：高音区跑动
        MusicStyle(
            listOf(783.99f, 987.77f, 1174.66f, 987.77f, 880f, 783.99f, 1046.5f, 1318.5f),
            0.32f,
            listOf(196f, 196f, 220f, 174.61f), 0.64f,
            0.54f, 0.12f, true,
        ),
        // 4 雪原狂欢：节奏更密
        MusicStyle(
            listOf(587.33f, 783.99f, 880f, 1174.66f, 1046.5f, 880f, 783.99f, 659.25f),
            0.3f,
            listOf(146.83f, 196f, 220f, 174.61f), 0.6f,
            0.58f, 0.10f, true,
        ),
        // 5 决战雪人王：最快最燃
        MusicStyle(
            listOf(880f, 1046.5f, 1318.5f, 1046.5f, 1174.66f, 987.77f, 880f, 783.99f),
            0.26f,
            listOf(220f, 164.81f, 196f, 146.83f), 0.52f,
            0.62f, 0.12f, true,
        ),
    )

    /** 背景音乐：主旋律 + 低音 + 鼓点，段落更长，避免短时间重复同一句。 */
    private fun buildMusicLoop(variant: Int): ShortArray {
        val style = MUSIC_STYLES[((variant % MUSIC_STYLES.size) + MUSIC_STYLES.size) % MUSIC_STYLES.size]
        // 正反两遍拼成 16 小节，循环更长，不会听两下就腻
        val melody = style.notes + style.notes.reversed()
        val noteLen = style.noteLen
        val total = (RATE * noteLen * melody.size).toInt()
        val data = ShortArray(total)
        melody.forEachIndexed { index, freq ->
            val start = (index * noteLen * RATE).toInt()
            val noteSamples = (RATE * noteLen * 1.6f).toInt()
            for (i in 0 until noteSamples) {
                val pos = start + i
                if (pos >= total) break
                val t = i.toFloat() / RATE
                val env = exp(-t * 3.4f) * (1f - exp(-t * 80f)) * style.leadGain
                var tone = sin(2.0 * PI * freq * t) * 0.7f +
                    sin(2.0 * PI * freq * 2f * t) * 0.16f +
                    sin(2.0 * PI * freq * 0.5f * t) * 0.14f
                // 软饱和代替硬削顶，去掉刺耳的“噪音感”
                tone = tone / (1.0 + kotlin.math.abs(tone) * 0.9)
                data[pos] = toShort(data[pos] / 32768f + tone.toFloat() * env)
            }
        }
        // 低音线
        style.bass.forEachIndexed { index, freq ->
            val start = (index * style.bassLen * RATE).toInt()
            val noteSamples = (RATE * style.bassLen * 0.95f).toInt()
            for (i in 0 until noteSamples) {
                val pos = start + i
                if (pos >= total) break
                val t = i.toFloat() / RATE
                val env = exp(-t * 2.6f) * (1f - exp(-t * 40f))
                val tone = (sin(2.0 * PI * freq * t) * 0.8f + sin(2.0 * PI * freq * 2f * t) * 0.2f).toFloat()
                data[pos] = toShort(data[pos] / 32768f + tone * env * style.padGain * 2.2f)
            }
        }
        // 鼓点：每拍一个短促低频，音量收小，只要节奏不要吵
        if (style.bright) {
            val beat = noteLen
            var pos = 0
            while (pos < total) {
                val hitSamples = (RATE * 0.11f).toInt()
                for (i in 0 until hitSamples) {
                    val p = pos + i
                    if (p >= total) break
                    val t = i.toFloat() / RATE
                    val env = exp(-t * 30f).toFloat()
                    val kick = sin(2.0 * PI * 60.0 * t).toFloat() * env * 0.09f
                    data[p] = toShort(data[p] / 32768f + kick)
                }
                pos += (beat * RATE).toInt()
            }
        }
        return data
    }
}
