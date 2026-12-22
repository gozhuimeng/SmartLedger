export interface VoiceServerEvent {
  type: string
  [key: string]: unknown
}

export interface VoiceClientHandlers {
  onEvent: (event: VoiceServerEvent) => void
}

interface CaptureState {
  ratio: number
  carry: Float32Array
  pos: number
  out: number[]
}

const TARGET_RATE = 16000
const FRAME_SAMPLES = 1600
const TTS_SAMPLE_RATE = 24000

export class VoiceClient {
  private ws: WebSocket | null = null

  private ctx: AudioContext | null = null

  private outputNode: AudioNode | null = null

  private relayAudio: HTMLAudioElement | null = null

  private nativeAudio: HTMLAudioElement | null = null

  private nativeQueue: string[] = []

  private nativePlaying = false

  private currentNativeUrl: string | null = null

  private currentTtsChunks: Uint8Array[] = []

  private primingNative = false

  private sources = new Set<AudioBufferSourceNode>()

  private nextStartTime = 0

  private playbackActive = false

  private micResumeTimer: number | null = null

  private readyForAudio = false

  private bufferedFrames: ArrayBuffer[] = []

  private micCtx: AudioContext | null = null

  private micStream: MediaStream | null = null

  private micSource: MediaStreamAudioSourceNode | null = null

  private workletNode: AudioWorkletNode | null = null

  private micSilentGain: GainNode | null = null

  private capture: CaptureState | null = null

  private micOn = false

  private closed = false

  private pendingStart: Record<string, unknown> | null = null

  private connectTimer: number | null = null

  private readonly isAndroid: boolean

  private readonly suppressMicDuringPlayback: boolean

  private readonly handlers: VoiceClientHandlers

  constructor(handlers: VoiceClientHandlers) {
    this.handlers = handlers
    this.isAndroid = /Android/i.test(navigator.userAgent || '')
    // Android WebView/Chrome 开启 AEC 会切到通话音频模式，导致媒体播放异常；
    // 因此在安卓上关闭音频处理约束，并在助手播报期间本地静音麦克风上行，用点击打断兜底。
    this.suppressMicDuringPlayback = this.isAndroid
  }

  async prepareAudio(withPlayback = true): Promise<AudioContext | null> {
    if (!withPlayback) return null
    if (this.isAndroid) {
      // 安卓 WebView/Chrome 下避免用 WebAudio 播放 TTS：
      // 直接使用原生 <audio> 播放 WAV，彻底绕开 WebAudio 在麦克风开启时的采样率/通话模式问题。
      this.ensureNativeAudio()
      this.primeNativeAudio()
      return null
    }
    if (this.ctx) {
      if (this.ctx.state === 'suspended') {
        await this.ctx.resume().catch(() => undefined)
      }
      return this.ctx
    }
    // 使用浏览器原生采样率，避免强制低采样率 AudioContext 在移动端造成播放速度/音调异常。
    this.ctx = new AudioContext()
    const ctx = this.ctx
    this.applyAudioSessionType('playback')
    // 保持在同一用户手势调用栈内触发 resume/audio.play，避免移动端自动播放策略拦截媒体通道。
    const resumePromise = ctx.state === 'suspended' ? ctx.resume().catch(() => undefined) : Promise.resolve()
    await this.setupMediaRelay(ctx)
    if (!this.outputNode) {
      this.outputNode = ctx.destination
    }
    await resumePromise
    return ctx
  }

  /**
   * 通过 MediaStreamAudioDestinationNode + 隐藏 <audio> 输出 TTS，
   * 让移动端尽量走媒体播放通道（扬声器/媒体音量），而不是语音通话听筒。
   */
  private async setupMediaRelay(ctx: AudioContext): Promise<void> {
    this.cleanupMediaRelay()
    try {
      if (
        typeof MediaStream === 'undefined' ||
        typeof ctx.createMediaStreamDestination !== 'function' ||
        typeof Audio !== 'function'
      ) {
        this.outputNode = ctx.destination
        return
      }
      const dest = ctx.createMediaStreamDestination()
      const audio = new Audio()
      audio.autoplay = true
      audio.setAttribute('playsinline', '')
      audio.setAttribute('webkit-playsinline', '')
      audio.srcObject = dest.stream
      audio.style.display = 'none'
      document.body.appendChild(audio)
      await audio.play()
      this.relayAudio = audio
      this.outputNode = dest
    } catch {
      this.cleanupMediaRelay()
      this.outputNode = ctx.destination
    }
  }

  private cleanupMediaRelay(): void {
    if (this.relayAudio) {
      try {
        this.relayAudio.pause()
        this.relayAudio.srcObject = null
        this.relayAudio.remove()
      } catch {
        // ignore
      }
      this.relayAudio = null
    }
  }

  private ensureNativeAudio(): HTMLAudioElement {
    if (this.nativeAudio) return this.nativeAudio
    const audio = new Audio()
    audio.autoplay = true
    audio.setAttribute('playsinline', '')
    audio.setAttribute('webkit-playsinline', '')
    audio.style.display = 'none'
    document.body.appendChild(audio)
    audio.addEventListener('ended', () => {
      this.nativePlaying = false
      this.releaseCurrentNativeUrl()
      if (this.nativeQueue.length > 0) {
        this.playNextNative()
      } else {
        this.schedulePlaybackIdle()
      }
    })
    audio.addEventListener('error', () => {
      if (this.primingNative) return
      this.nativePlaying = false
      this.releaseCurrentNativeUrl()
      if (this.nativeQueue.length > 0) {
        this.playNextNative()
      } else {
        this.schedulePlaybackIdle()
      }
    })
    this.nativeAudio = audio
    return audio
  }

  private primeNativeAudio(): void {
    const audio = this.ensureNativeAudio()
    if (this.nativePlaying || this.currentNativeUrl) return
    try {
      const silent = this.buildWav(new Uint8Array(480))
      const url = URL.createObjectURL(silent)
      this.primingNative = true
      audio.src = url
      const playPromise = audio.play()
      if (playPromise) {
        void playPromise
          .catch(() => undefined)
          .finally(() => {
            this.primingNative = false
            try {
              audio.pause()
              audio.removeAttribute('src')
              audio.load()
            } catch {
              // ignore
            }
            URL.revokeObjectURL(url)
            if (this.nativeQueue.length > 0) {
              this.playNextNative()
            }
          })
      } else {
        this.primingNative = false
        URL.revokeObjectURL(url)
      }
    } catch {
      this.primingNative = false
    }
  }

  private releaseCurrentNativeUrl(): void {
    if (this.currentNativeUrl) {
      URL.revokeObjectURL(this.currentNativeUrl)
      this.currentNativeUrl = null
    }
  }

  private buildWav(pcm: Uint8Array): Blob {
    const dataLength = pcm.byteLength
    const buffer = new ArrayBuffer(44 + dataLength)
    const view = new DataView(buffer)
    const writeString = (offset: number, value: string) => {
      for (let i = 0; i < value.length; i += 1) {
        view.setUint8(offset + i, value.charCodeAt(i))
      }
    }
    writeString(0, 'RIFF')
    view.setUint32(4, 36 + dataLength, true)
    writeString(8, 'WAVE')
    writeString(12, 'fmt ')
    view.setUint32(16, 16, true)
    view.setUint16(20, 1, true)
    view.setUint16(22, 1, true)
    view.setUint32(24, TTS_SAMPLE_RATE, true)
    view.setUint32(28, TTS_SAMPLE_RATE * 2, true)
    view.setUint16(32, 2, true)
    view.setUint16(34, 16, true)
    writeString(36, 'data')
    view.setUint32(40, dataLength, true)
    if (dataLength > 0) {
      new Uint8Array(buffer, 44).set(pcm)
    }
    return new Blob([buffer], { type: 'audio/wav' })
  }

  private finalizeCurrentNativeTtsChunk(): void {
    if (this.currentTtsChunks.length === 0) return
    const chunks = this.currentTtsChunks
    this.currentTtsChunks = []
    let total = 0
    for (const chunk of chunks) total += chunk.byteLength
    if (total <= 0) return
    const merged = new Uint8Array(total)
    let offset = 0
    for (const chunk of chunks) {
      merged.set(chunk, offset)
      offset += chunk.byteLength
    }
    const url = URL.createObjectURL(this.buildWav(merged))
    this.nativeQueue.push(url)
    this.clearMicResumeTimer()
    this.playbackActive = true
    this.playNextNative()
  }

  private playNextNative(): void {
    if (this.nativePlaying || this.primingNative || this.nativeQueue.length === 0) return
    const audio = this.ensureNativeAudio()
    const url = this.nativeQueue.shift()
    if (!url) return
    this.nativePlaying = true
    this.currentNativeUrl = url
    audio.src = url
    const playPromise = audio.play()
    if (playPromise) {
      void playPromise.catch(() => {
        this.nativePlaying = false
        this.releaseCurrentNativeUrl()
        if (this.nativeQueue.length > 0) {
          this.playNextNative()
        } else {
          this.schedulePlaybackIdle()
        }
      })
    }
  }

  private schedulePlaybackIdle(): void {
    if (this.sources.size > 0 || this.nativePlaying || this.nativeQueue.length > 0) return
    this.clearMicResumeTimer()
    this.micResumeTimer = window.setTimeout(() => {
      this.micResumeTimer = null
      if (this.sources.size === 0 && !this.nativePlaying && this.nativeQueue.length === 0) {
        this.playbackActive = false
      }
    }, 350)
  }

  /**
   * 麦克风启动后硬件/音频会话采样率可能变化。重新创建播放上下文，
   * 避免旧 AudioContext 采样率与新会话不一致造成变速/变调。
   */
  private async rebuildPlaybackContext(): Promise<void> {
    if (!this.ctx || this.sources.size > 0) return
    const oldCtx = this.ctx
    this.cleanupMediaRelay()
    try {
      await oldCtx.close()
    } catch {
      // ignore
    }
    this.ctx = null
    this.outputNode = null
    this.nextStartTime = 0

    const ctx = new AudioContext()
    this.ctx = ctx
    this.applyAudioSessionType('playback')
    const resumePromise = ctx.state === 'suspended' ? ctx.resume().catch(() => undefined) : Promise.resolve()
    await this.setupMediaRelay(ctx)
    if (!this.outputNode) {
      this.outputNode = ctx.destination
    }
    await resumePromise
  }

  private applyAudioSessionType(type: string): void {
    try {
      const nav = navigator as Navigator & { audioSession?: { type?: string } }
      if (nav.audioSession) {
        nav.audioSession.type = type
      }
    } catch {
      // best effort
    }
  }

  connect(token: string, startPayload: Record<string, unknown>): void {
    this.closed = false
    this.pendingStart = startPayload
    const protocol = window.location.protocol === 'https:' ? 'wss:' : 'ws:'
    const url = `${protocol}//${window.location.host}/ws/ai/voice`
    const ws = new WebSocket(url)
    ws.binaryType = 'arraybuffer'
    this.ws = ws
    this.clearConnectTimer()
    this.connectTimer = window.setTimeout(() => {
      if (this.closed || this.readyForAudio) return
      this.handlers.onEvent({
        type: 'connection_error',
        message: '语音服务连接超时：请确认网关/反向代理已允许 WebSocket 升级（Upgrade/Connection）',
      })
    }, 8000)

    ws.onopen = () => {
      ws.send(JSON.stringify({ type: 'auth', token }))
    }
    ws.onmessage = (event) => {
      if (event.data instanceof ArrayBuffer) {
        if (this.isAndroid) {
          this.currentTtsChunks.push(new Uint8Array(event.data.slice(0)))
          return
        }
        this.playPcmChunk(new Int16Array(event.data))
        return
      }
      if (typeof event.data === 'string') {
        let payload: VoiceServerEvent
        try {
          payload = JSON.parse(event.data) as VoiceServerEvent
        } catch {
          return
        }
        if (payload.type === 'auth_ok' && this.pendingStart) {
          ws.send(JSON.stringify({ type: 'start', ...this.pendingStart }))
          this.pendingStart = null
        }
        if (payload.type === 'ready') {
          this.clearConnectTimer()
          this.readyForAudio = true
          this.flushBufferedFrames()
        }
        if (this.isAndroid) {
          if (payload.type === 'tts_start') {
            this.currentTtsChunks = []
          } else if (payload.type === 'tts_done') {
            this.finalizeCurrentNativeTtsChunk()
          }
        }
        if (payload.type === 'audio_flush') {
          this.flushPlayback()
        }
        this.handlers.onEvent(payload)
      }
    }
    ws.onerror = () => {
      this.clearConnectTimer()
      if (!this.closed) {
        this.handlers.onEvent({ type: 'connection_error', message: '语音服务连接失败，请检查网关 WebSocket 转发' })
      }
    }
    ws.onclose = () => {
      this.clearConnectTimer()
      if (this.ws === ws) this.ws = null
      this.readyForAudio = false
      this.bufferedFrames = []
      if (!this.closed) {
        this.flushPlayback()
        this.handlers.onEvent({ type: 'connection_closed' })
      }
    }
  }

  private clearConnectTimer(): void {
    if (this.connectTimer !== null) {
      window.clearTimeout(this.connectTimer)
      this.connectTimer = null
    }
  }

  private clearMicResumeTimer(): void {
    if (this.micResumeTimer !== null) {
      window.clearTimeout(this.micResumeTimer)
      this.micResumeTimer = null
    }
  }

  isOpen(): boolean {
    return Boolean(this.ws && this.ws.readyState === WebSocket.OPEN)
  }

  sendControl(payload: Record<string, unknown>): boolean {
    if (!this.ws || this.ws.readyState !== WebSocket.OPEN) return false
    this.ws.send(JSON.stringify(payload))
    return true
  }

  async startMic(): Promise<void> {
    if (this.micOn) return
    if (!navigator.mediaDevices?.getUserMedia) {
      throw new Error('当前浏览器不支持麦克风采集（需要 localhost 或 HTTPS）')
    }
    if (!this.isAndroid) {
      this.applyAudioSessionType('play-and-record')
    }
    const audioConstraints = this.isAndroid
      ? {
          echoCancellation: false,
          noiseSuppression: false,
          autoGainControl: false,
          channelCount: 1,
        }
      : {
          echoCancellation: true,
          noiseSuppression: true,
          autoGainControl: true,
          channelCount: 1,
        }
    const stream = await navigator.mediaDevices.getUserMedia({ audio: audioConstraints })

    // 采集使用独立 AudioContext，且只通过零增益节点静音输出，
    // 不把麦克风采集图接到 TTS 播放上下文中，避免浏览器把播放上下文降级成通话音频。
    const micCtx = new AudioContext()
    this.micCtx = micCtx
    if (micCtx.state === 'suspended') {
      await micCtx.resume().catch(() => undefined)
    }
    await micCtx.audioWorklet.addModule('/audio-worklet.js')
    const source = micCtx.createMediaStreamSource(stream)
    const node = new AudioWorkletNode(micCtx, 'pcm-capture')
    this.capture = { ratio: micCtx.sampleRate / TARGET_RATE, carry: new Float32Array(0), pos: 0, out: [] }
    node.port.onmessage = (event: MessageEvent<Float32Array>) => {
      if (this.micOn && this.capture) {
        this.pushCaptured(event.data)
      }
    }
    source.connect(node)
    const silentGain = micCtx.createGain()
    silentGain.gain.value = 0
    node.connect(silentGain)
    silentGain.connect(micCtx.destination)
    this.micStream = stream
    this.micSource = source
    this.workletNode = node
    this.micSilentGain = silentGain
    this.micOn = true

    if (!this.isAndroid) {
      this.applyAudioSessionType('playback')
    }
    if (this.ctx && this.sources.size === 0) {
      await this.rebuildPlaybackContext()
    }
    // 等待采集管线填满首个 100ms 帧，避免刚开始说话时丢失句首。
    await new Promise((resolve) => window.setTimeout(resolve, 100))
  }

  stopMic(sendFinalize = true): void {
    const wasOn = this.micOn
    this.micOn = false
    try {
      this.workletNode?.disconnect()
    } catch {
      // ignore
    }
    try {
      this.micSource?.disconnect()
    } catch {
      // ignore
    }
    try {
      this.micSilentGain?.disconnect()
    } catch {
      // ignore
    }
    this.micStream?.getTracks().forEach((track) => track.stop())
    if (this.micCtx) {
      void this.micCtx.close().catch(() => undefined)
      this.micCtx = null
    }
    this.workletNode = null
    this.micSource = null
    this.micSilentGain = null
    this.micStream = null
    this.capture = null
    this.playbackActive = false
    this.clearMicResumeTimer()
    if (wasOn) {
      this.applyAudioSessionType('playback')
      if (sendFinalize) {
        this.sendControl({ type: 'asr_finalize' })
      }
    }
  }

  private pushCaptured(input: Float32Array): void {
    const cap = this.capture
    if (!cap) return
    if (Math.abs(cap.ratio - 1) < 1e-9) {
      for (let i = 0; i < input.length; i += 1) cap.out.push(input[i])
    } else {
      const merged = new Float32Array(cap.carry.length + input.length)
      merged.set(cap.carry)
      merged.set(input, cap.carry.length)
      let pos = cap.pos
      while (Math.floor(pos) + 1 < merged.length) {
        const i = Math.floor(pos)
        const frac = pos - i
        cap.out.push(merged[i] * (1 - frac) + merged[i + 1] * frac)
        pos += cap.ratio
      }
      const keepFrom = Math.min(Math.floor(pos), merged.length)
      cap.carry = merged.slice(keepFrom)
      cap.pos = pos - keepFrom
    }
    while (cap.out.length >= FRAME_SAMPLES) {
      const chunk = cap.out.splice(0, FRAME_SAMPLES)
      this.sendPcmFrame(chunk)
    }
  }

  private sendPcmFrame(floatChunk: number[]): void {
    if (this.suppressMicDuringPlayback && this.playbackActive) {
      // 安卓无 AEC 时，播放期间不再上交麦克风帧，避免扬声器回声触发自我打断。
      return
    }
    const view = new Int16Array(FRAME_SAMPLES)
    for (let i = 0; i < FRAME_SAMPLES; i += 1) {
      const s = Math.max(-1, Math.min(1, floatChunk[i] ?? 0))
      view[i] = s < 0 ? s * 32768 : s * 32767
    }
    if (!this.ws || this.ws.readyState !== WebSocket.OPEN || !this.readyForAudio) {
      this.bufferedFrames.push(view.buffer)
      if (this.bufferedFrames.length > 50) {
        this.bufferedFrames.shift()
      }
      return
    }
    this.ws.send(view.buffer)
  }

  private flushBufferedFrames(): void {
    if (!this.ws || this.ws.readyState !== WebSocket.OPEN) return
    const pending = this.bufferedFrames
    this.bufferedFrames = []
    for (const frame of pending) {
      try {
        this.ws.send(frame)
      } catch {
        // ignore
      }
    }
  }

  private playPcmChunk(i16: Int16Array): void {
    const ctx = this.ctx
    if (!ctx || !this.outputNode || i16.length === 0) return
    if (ctx.state === 'suspended') {
      void ctx.resume().catch(() => undefined)
    }
    const f32 = new Float32Array(i16.length)
    for (let i = 0; i < i16.length; i += 1) {
      f32[i] = i16[i] / 32768
    }
    const buffer = ctx.createBuffer(1, f32.length, TTS_SAMPLE_RATE)
    buffer.getChannelData(0).set(f32)
    const source = ctx.createBufferSource()
    source.buffer = buffer
    source.playbackRate.value = 1
    source.connect(this.outputNode)
    const startAt = Math.max(ctx.currentTime + 0.03, this.nextStartTime)
    source.start(startAt)
    this.nextStartTime = startAt + buffer.duration
    this.sources.add(source)

    this.clearMicResumeTimer()
    this.playbackActive = true

    source.onended = () => {
      this.sources.delete(source)
      if (this.sources.size === 0 && this.playbackActive) {
        this.clearMicResumeTimer()
        this.micResumeTimer = window.setTimeout(() => {
          this.micResumeTimer = null
          if (this.sources.size === 0) {
            this.playbackActive = false
          }
        }, 350)
      }
    }
  }

  flushPlayback(): void {
    this.nextStartTime = 0
    this.playbackActive = false
    this.clearMicResumeTimer()
    for (const source of this.sources) {
      try {
        source.onended = null
        source.stop()
      } catch {
        // ignore
      }
      try {
        source.disconnect()
      } catch {
        // ignore
      }
    }
    this.sources.clear()

    for (const url of this.nativeQueue) {
      URL.revokeObjectURL(url)
    }
    this.nativeQueue = []
    this.currentTtsChunks = []
    this.releaseCurrentNativeUrl()
    this.nativePlaying = false
    if (this.nativeAudio) {
      try {
        this.nativeAudio.pause()
        this.nativeAudio.removeAttribute('src')
        this.nativeAudio.load()
      } catch {
        // ignore
      }
    }
  }

  private cleanupNativeAudio(): void {
    if (!this.nativeAudio) return
    try {
      this.nativeAudio.pause()
      this.nativeAudio.removeAttribute('src')
      this.nativeAudio.load()
      this.nativeAudio.remove()
    } catch {
      // ignore
    }
    this.nativeAudio = null
  }

  close(): void {
    if (this.closed) return
    this.closed = true
    this.clearConnectTimer()
    this.clearMicResumeTimer()
    this.readyForAudio = false
    this.bufferedFrames = []
    this.stopMic(false)
    this.flushPlayback()
    const ws = this.ws
    this.ws = null
    if (ws) {
      try {
        ws.close()
      } catch {
        // ignore
      }
    }
    this.cleanupMediaRelay()
    this.cleanupNativeAudio()
    this.outputNode = null
    if (this.ctx) {
      void this.ctx.close().catch(() => undefined)
      this.ctx = null
    }
  }
}
