<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, onMounted, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import {
  ChatDotRound,
  CircleCheck,
  Close,
  Headset,
  MagicStick,
  Microphone,
  Promotion,
  Setting,
  VideoPause,
  VideoPlay,
} from '@element-plus/icons-vue'

import { aiApi } from '@/api'
import { useLedgerStore } from '@/stores/ledger'
import { useUserStore } from '@/stores/user'
import type { AiChatResponse, AiProgressEvent, BillDraft, BillDraftInput } from '@/types'
import { SOURCE_LABEL, formatClock, formatMoney } from '@/utils/format'

interface ChatDraft extends BillDraft {
  id: string
  status: 'pending' | 'confirmed' | 'cancelled'
}

interface ChatMessage {
  id: string
  role: 'user' | 'assistant'
  content: string
  time: string
  source?: 'text' | 'voice'
  draft?: ChatDraft
}

const route = useRoute()
const router = useRouter()
const ledger = useLedgerStore()
const userStore = useUserStore()

function createSessionId(): string {
  if (typeof crypto !== 'undefined' && typeof crypto.randomUUID === 'function') {
    return crypto.randomUUID()
  }
  return `session-${Date.now()}-${Math.random().toString(36).slice(2, 10)}`
}

function loadSessionId(): string {
  const key = `smartledger:ai-session:${userStore.profile?.id ?? 'anonymous'}`
  try {
    const existing = localStorage.getItem(key)
    if (existing) return existing
    const created = createSessionId()
    localStorage.setItem(key, created)
    return created
  } catch {
    return createSessionId()
  }
}

function formatHistoryClock(createdAt: string): string {
  const match = /T?(\d{2}:\d{2})/.exec(createdAt ?? '')
  return match ? match[1] : formatClock()
}

const messages = ref<ChatMessage[]>([
  {
    id: 'welcome',
    role: 'assistant',
    content:
      '你好，我是 SmartLedger 记账助手。你可以直接用自然语言记账，例如“昨天午饭 28 元”，也可以问我“本月花了多少”或“分析一下消费结构”。',
    time: formatClock(),
  },
])

const sessionId = ref(loadSessionId())
const historyLoading = ref(false)
const input = ref('')
const sending = ref(false)
const streamingText = ref('')
const assistantStage = ref<'analyzing' | 'tool' | 'finalizing' | string>('analyzing')
const assistantStageText = ref('正在分析你的问题…')
const assistantStageDetail = computed(() => {
  if (assistantStage.value === 'tool') return '正在调用工具处理，请稍候…'
  if (assistantStage.value === 'finalizing') return '已获取结果，正在整理回复内容…'
  return '正在理解你的问题并决定下一步操作…'
})
const recording = ref(false)
const recordingSeconds = ref(0)
const transcribing = ref(false)
const playingId = ref<string | null>(null)
const playbackProgress = ref(0)
const messageListRef = ref<HTMLElement | null>(null)

let recordTimer: number | undefined
let transcribeTimer: number | undefined
let playbackTimer: number | undefined

interface CallTimerEntry {
  fn: () => void
  remaining: number
  runAt: number
  id: number
}

let callTimers: CallTimerEntry[] = []
let callTtsStartedAt = 0
let callPausedAt: number | null = null

const quickPrompts = [
  '我本月花了多少？',
  '帮我记一笔：昨天打车 32 元',
  '分析一下我的消费结构',
  '你好，你能做什么？',
]

function uid(prefix: string): string {
  return `${prefix}-${Date.now()}-${Math.random().toString(36).slice(2, 6)}`
}

function scrollToBottom() {
  return nextTick().then(() => {
    const el = messageListRef.value
    if (el) el.scrollTop = el.scrollHeight
  })
}

function clearCallTimers() {
  callTimers.forEach((entry) => {
    if (entry.id) window.clearTimeout(entry.id)
  })
  callTimers = []
}

function clearTimers() {
  if (recordTimer) window.clearInterval(recordTimer)
  if (transcribeTimer) window.clearTimeout(transcribeTimer)
  if (playbackTimer) window.clearInterval(playbackTimer)
  clearCallTimers()
}

async function loadHistory() {
  historyLoading.value = true
  try {
    const rows = await aiApi.history(sessionId.value)
    if (rows.length > 0) {
      messages.value = rows.map((row) => ({
        id: `history-${row.id}`,
        role: row.role,
        content: row.content,
        time: formatHistoryClock(row.createdAt),
      }))
    }
  } catch (error) {
    ElMessage.error(error instanceof Error ? error.message : '加载历史对话失败')
  } finally {
    historyLoading.value = false
  }
}

function toChatDraft(draft: BillDraft, id?: string): ChatDraft {
  return {
    ...draft,
    id: id ?? uid('draft'),
    amount: Number(draft.amount),
    remark: draft.remark ?? '',
    status: 'pending',
  }
}

function activePendingDraft(): ChatDraft | null {
  for (let index = messages.value.length - 1; index >= 0; index -= 1) {
    const draft = messages.value[index].draft
    if (draft?.status === 'pending') return draft
  }
  return null
}

function toDraftPayload(draft: ChatDraft): BillDraftInput {
  return {
    categoryId: draft.categoryId,
    type: draft.type,
    amount: Number(draft.amount),
    billTime: draft.billTime,
    remark: draft.remark,
    source: draft.source,
  }
}

async function requestChat(
  content: string,
  handlers: {
    onStatus?: (event: AiProgressEvent) => void
    onToken?: (token: string) => void
  } = {},
): Promise<AiChatResponse> {
  const pending = activePendingDraft()
  const response = await aiApi.chatStream(
    {
      sessionId: sessionId.value,
      message: content,
      pendingBill: pending ? toDraftPayload(pending) : null,
    },
    handlers,
  )
  if (response.sessionId) sessionId.value = response.sessionId
  return response
}

function applyDraftResponse(response: AiChatResponse): ChatDraft | undefined {
  if (response.savedBill) {
    const pending = activePendingDraft()
    if (pending) {
      pending.status = 'confirmed'
      pending.categoryId = response.savedBill.categoryId
      pending.type = response.savedBill.type
      pending.amount = Number(response.savedBill.amount)
      pending.billTime = response.savedBill.billTime
      pending.remark = response.savedBill.remark ?? ''
      if (response.savedBill.categoryName) pending.categoryName = response.savedBill.categoryName
    }
    return undefined
  }

  if (response.pendingBill) {
    const pending = activePendingDraft()
    if (pending) {
      Object.assign(pending, toChatDraft(response.pendingBill, pending.id))
      pending.status = 'pending'
      return undefined
    }
    return toChatDraft(response.pendingBill)
  }
  return undefined
}

function appendAssistantMessage(response: AiChatResponse) {
  const draft = applyDraftResponse(response)
  messages.value.push({
    id: uid('assistant'),
    role: 'assistant',
    content: response.reply,
    time: formatClock(),
    draft,
  })
}

async function sendChatTurn(
  content: string,
  source: 'text' | 'voice',
  options: { restoreInput?: boolean; confirmExpected?: boolean } = {},
): Promise<AiChatResponse | null> {
  if (sending.value) return null
  sending.value = true
  streamingText.value = ''
  assistantStage.value = 'analyzing'
  assistantStageText.value = options.confirmExpected ? '正在确认并记录账单…' : '正在分析你的问题…'
  messages.value.push({
    id: uid('user'),
    role: 'user',
    content,
    time: formatClock(),
    source,
  })
  scrollToBottom()

  try {
    const response = await requestChat(content, {
      onStatus: (event) => {
        assistantStage.value = event.stage
        if (event.stage === 'analyzing' && options.confirmExpected) {
          assistantStageText.value = '正在确认并记录账单…'
        } else {
          assistantStageText.value = event.message
        }
      },
      onToken: (token) => {
        streamingText.value += token
        void scrollToBottom()
      },
    })
    appendAssistantMessage(response)
    if (options.confirmExpected) {
      if (response.savedBill) {
        ElMessage.success('已确认，账单成功入账')
      } else {
        ElMessage.warning('助手尚未完成保存，请根据回复确认草稿后重试')
      }
    }
    return response
  } catch (error) {
    ElMessage.error(error instanceof Error ? error.message : 'AI 服务暂时不可用，请稍后重试')
    if (options.restoreInput && source === 'text') input.value = content
    return null
  } finally {
    streamingText.value = ''
    sending.value = false
    scrollToBottom()
  }
}

async function sendMessage(textArg?: string, source: 'text' | 'voice' = 'text') {
  const content = (textArg ?? input.value).trim()
  if (!content || sending.value || recording.value || transcribing.value) return
  input.value = ''
  await sendChatTurn(content, source, { restoreInput: source === 'text' })
}

async function confirmDraft(draft: ChatDraft) {
  if (draft.status !== 'pending' || sending.value || recording.value || transcribing.value) return
  await sendChatTurn('确认记账', 'text', { confirmExpected: true })
}

function cancelDraft(draft: ChatDraft) {
  if (draft.status !== 'pending') return
  draft.status = 'cancelled'
  ElMessage.info('已取消待确认草稿')
}

function draftCategoryName(draft: ChatDraft): string {
  return ledger.getCategory(draft.categoryId)?.name ?? draft.categoryName ?? '未分类'
}

function draftCategoryIcon(draft: ChatDraft): string {
  return ledger.getCategory(draft.categoryId)?.icon ?? '📦'
}

function draftCategoryColor(draft: ChatDraft): string {
  return ledger.getCategory(draft.categoryId)?.color ?? '#94a3b8'
}

function draftStatusLabel(status: ChatDraft['status']): string {
  if (status === 'confirmed') return '已入账'
  if (status === 'cancelled') return '已取消'
  return '待确认'
}

function draftTagType(status: ChatDraft['status']): 'success' | 'info' | 'warning' {
  if (status === 'confirmed') return 'success'
  if (status === 'cancelled') return 'info'
  return 'warning'
}

// ---------- 语音输入（原型模拟） ----------
function formatDuration(seconds: number): string {
  const m = String(Math.floor(seconds / 60)).padStart(2, '0')
  const s = String(seconds % 60).padStart(2, '0')
  return `${m}:${s}`
}

function toggleRecord() {
  if (recording.value) {
    finishRecording()
    return
  }
  if (transcribing.value || sending.value) return

  stopPlayback()
  recording.value = true
  recordingSeconds.value = 0
  recordTimer = window.setInterval(() => {
    recordingSeconds.value += 1
    if (recordingSeconds.value >= 60) finishRecording()
  }, 1000)
}

function finishRecording() {
  if (!recording.value) return
  if (recordTimer) {
    window.clearInterval(recordTimer)
    recordTimer = undefined
  }
  recording.value = false
  transcribing.value = true

  transcribeTimer = window.setTimeout(() => {
    transcribing.value = false
    input.value = '昨天午饭花了 28 元'
    ElMessage.info('已填入模拟语音转写文本（语音识别暂未接入）')
  }, 900)
}

// ---------- TTS 播报（原型模拟） ----------
function stopPlayback() {
  if (playbackTimer) {
    window.clearInterval(playbackTimer)
    playbackTimer = undefined
  }
  playingId.value = null
  playbackProgress.value = 0
}

function togglePlay(message: ChatMessage) {
  if (message.role !== 'assistant') return
  if (playingId.value === message.id) {
    stopPlayback()
    return
  }

  stopPlayback()
  playingId.value = message.id
  const startedAt = Date.now()
  const duration = 2600
  playbackTimer = window.setInterval(() => {
    const progress = Math.min(100, ((Date.now() - startedAt) / duration) * 100)
    playbackProgress.value = progress
    if (progress >= 100) stopPlayback()
  }, 80)
}

// ---------- 仿实时语音对话（原型模拟） ----------
type CallPhase = 'listening' | 'thinking' | 'speaking'
type CallThinkingStage = 'analyzing' | 'tool'

// 每次追加的语音识别增量片段，拼接后形成完整句子
// 开始后会自动承接后续轮次：记账 → 语音确认 → 查询统计
const callScripts = [
  { label: '记账示例', chunks: ['昨天', '午饭', '花了', ' 28 元'] },
  { label: '语音确认', chunks: ['确认', '记账'] },
  { label: '统计示例', chunks: ['这个月', '我', '花了多少？'] },
]

const callActive = ref(false)
const callPhase = ref<CallPhase>('listening')
const callThinkingStage = ref<CallThinkingStage>('analyzing')
const callThinkingText = ref('正在分析你的问题…')
const callTurnIndex = ref(0)
const callPartialText = ref('')
const callAssistantText = ref('')
const callDraft = ref<ChatDraft | null>(null)
const callStreamProgress = ref(0)
const callPaused = ref(false)
const callEngaged = ref(false)
const callAutoPending = ref(false)
const callHistoryStart = ref(0)
const callTranscriptRef = ref<HTMLElement | null>(null)
const devPanelOpen = ref(false)
const devSelectedScript = ref(0)

const callHistory = computed(() => messages.value.slice(callHistoryStart.value))

const canTriggerCall = computed(
  () => !callActive.value || (!callEngaged.value && callPhase.value === 'listening'),
)

const callSessionRunning = computed(() => callActive.value && callEngaged.value)

const callControlLabel = computed(() => {
  if (callPaused.value) return '继续对话'
  if (callSessionRunning.value) return '暂停'
  return '开始讲话'
})

const callControlType = computed<'primary' | 'warning'>(() =>
  callSessionRunning.value && !callPaused.value ? 'warning' : 'primary',
)

const callControlIcon = computed(() => {
  if (callPaused.value) return VideoPlay
  if (callSessionRunning.value) return VideoPause
  return Microphone
})

const devStatusText = computed(() => {
  if (!callActive.value) return '未进入语音对话'
  const phaseText: Record<CallPhase, string> = {
    listening: callAutoPending.value ? '正在聆听（即将继续下一句）' : '正在聆听',
    thinking: callThinkingStage.value === 'analyzing' ? '正在分析' : '正在记录',
    speaking: '正在播报',
  }
  return `${callPaused.value ? '已暂停 · ' : ''}${phaseText[callPhase.value]}`
})

const callTitle = computed(() => {
  if (callPhase.value === 'listening') return '正在聆听'
  if (callPhase.value === 'thinking') return callThinkingStage.value === 'analyzing' ? '正在分析' : '正在记录'
  return '正在播报'
})

const callHint = computed(() => {
  if (callPaused.value) return '已暂停，可查看上方对话内容；点击「继续对话」后恢复'
  if (callPhase.value === 'listening') {
    if (callPartialText.value) return '实时转写中 · 停顿约 1 秒后自动发送给助手'
    if (callAutoPending.value) return '正在继续对话，准备接收你的下一句话…'
    if (callHistory.value.length > 0) return '正在聆听，等待你的下一句话…'
    return '等待开始讲话，点击下方「开始讲话」开始语音对话…'
  }
  if (callPhase.value === 'thinking') {
    return callThinkingStage.value === 'analyzing' ? '模型正在分析你的问题…' : '正在调用工具记录并处理…'
  }
  return '大模型已返回，正在流式合成语音回复…'
})

function scrollCallTranscript() {
  nextTick(() => {
    const el = callTranscriptRef.value
    if (el) el.scrollTop = el.scrollHeight
  })
}

function callDraftStatusLabel(status: ChatDraft['status']): string {
  if (status === 'confirmed') return '已确认入账'
  if (status === 'cancelled') return '已取消'
  return '待确认草稿'
}

function armCallTimer(entry: CallTimerEntry, delay: number) {
  entry.remaining = delay
  entry.runAt = Date.now() + delay
  entry.id = window.setTimeout(() => {
    callTimers = callTimers.filter((item) => item !== entry)
    entry.id = 0
    if (callActive.value && !callPaused.value) entry.fn()
  }, delay)
}

function later(fn: () => void, delay: number) {
  const entry: CallTimerEntry = { fn, remaining: delay, runAt: 0, id: 0 }
  callTimers.push(entry)
  if (!callPaused.value) armCallTimer(entry, delay)
}

function runCallTurn() {
  clearCallTimers()
  callPaused.value = false
  callPausedAt = null
  callAutoPending.value = false
  if (!callActive.value) return

  const script = callScripts[callTurnIndex.value]
  if (!script) {
    callEngaged.value = false
    callPhase.value = 'listening'
    callPartialText.value = ''
    return
  }

  callEngaged.value = true
  callPhase.value = 'listening'
  callPartialText.value = ''
  callAssistantText.value = ''
  callDraft.value = null
  callStreamProgress.value = 0
  scrollCallTranscript()

  let index = 0
  const emitNextChunk = () => {
    callPartialText.value = script.chunks.slice(0, index + 1).join('')
    index += 1
    scrollCallTranscript()

    if (index < script.chunks.length) {
      later(emitNextChunk, 420)
    } else {
      // 简单停顿检测（VAD 模拟）：约 1.1 秒无新增语音即判定说话结束
      later(() => {
        callPartialText.value = script.chunks.join('')
        handleCallUtterance(script.chunks.join(''))
      }, 1100)
    }
  }

  later(emitNextChunk, 350)
}

async function requestCallTurn(text: string) {
  try {
    const response = await requestChat(text, {
      onStatus: (event) => {
        if (!callActive.value) return
        callThinkingStage.value = event.stage === 'tool' ? 'tool' : 'analyzing'
        callThinkingText.value = event.message
        scrollCallTranscript()
      },
    })
    if (!callActive.value) {
      appendAssistantMessage(response)
      scrollToBottom()
      return
    }
    const newDraft = applyDraftResponse(response)
    callDraft.value = response.savedBill ? null : newDraft ?? activePendingDraft()
    const full = response.reply
    callAssistantText.value = ''
    callPhase.value = 'speaking'

    const duration = Math.max(2400, Math.min(5600, full.length * 45))
    callTtsStartedAt = Date.now()

    const tick = () => {
      const ratio = Math.min(1, (Date.now() - callTtsStartedAt) / duration)
      callStreamProgress.value = ratio * 100
      callAssistantText.value = full.slice(0, Math.max(1, Math.ceil(full.length * ratio)))
      scrollCallTranscript()

      if (ratio < 1) {
        later(tick, 60)
        return
      }

      callStreamProgress.value = 100
      callAssistantText.value = full
      messages.value.push({
        id: uid('assistant'),
        role: 'assistant',
        content: full,
        time: formatClock(),
        draft: newDraft,
      })
      scrollToBottom()
      callAssistantText.value = ''
      callDraft.value = null
      callStreamProgress.value = 0

      // 自动承接下一轮对话（继续聆听下一句）；最后一句后停留在聆听状态
      callTurnIndex.value += 1
      callPhase.value = 'listening'
      callPartialText.value = ''
      if (callTurnIndex.value < callScripts.length) {
        callAutoPending.value = true
        scrollCallTranscript()
        later(() => {
          runCallTurn()
        }, 1000)
      } else {
        callTurnIndex.value = 0
        callAutoPending.value = false
        callEngaged.value = false
        scrollCallTranscript()
      }
    }

    tick()
  } catch (error) {
    ElMessage.error(error instanceof Error ? error.message : 'AI 服务暂时不可用，请稍后重试')
    if (!callActive.value) return
    callPhase.value = 'speaking'
    callAssistantText.value = '抱歉，AI 服务暂时不可用，请稍后重试。'
    callDraft.value = null
    later(() => {
      callAssistantText.value = ''
      callPhase.value = 'listening'
      callEngaged.value = false
      callAutoPending.value = false
    }, 1800)
  }
}

function handleCallUtterance(text: string) {
  callPartialText.value = ''
  callPhase.value = 'thinking'
  callThinkingStage.value = 'analyzing'
  callThinkingText.value = '正在分析你的问题…'
  messages.value.push({
    id: uid('user'),
    role: 'user',
    content: text,
    time: formatClock(),
    source: 'voice',
  })
  scrollToBottom()
  scrollCallTranscript()

  // 第一阶段：模型分析意图
  later(() => {
    // 第二阶段：调用工具处理（记账/查询）
    callThinkingStage.value = 'tool'
    scrollCallTranscript()

    later(() => {
      void requestCallTurn(text)
    }, 800)
  }, 800)
}

function resetCallDisplay() {
  callPartialText.value = ''
  callAssistantText.value = ''
  callDraft.value = null
  callStreamProgress.value = 0
  callThinkingStage.value = 'analyzing'
  callEngaged.value = false
  callAutoPending.value = false
}

function startCall() {
  if (sending.value || recording.value || transcribing.value) return
  stopPlayback()
  clearCallTimers()
  callActive.value = true
  callPaused.value = false
  callPausedAt = null
  callPhase.value = 'listening'
  callTurnIndex.value = 0
  callHistoryStart.value = messages.value.length
  resetCallDisplay()
  // 进入语音对话后不自动开始，等待用户点击「开始讲话」
}

function handleCallControl() {
  if (callPaused.value || callSessionRunning.value) {
    toggleCallPause()
    return
  }
  runCallTurn()
}

function triggerDevDemo() {
  if (callPaused.value || !canTriggerCall.value) return
  if (!callActive.value) {
    stopPlayback()
    clearCallTimers()
    callActive.value = true
    callPaused.value = false
    callPausedAt = null
    callPhase.value = 'listening'
    callHistoryStart.value = messages.value.length
    resetCallDisplay()
  }
  callTurnIndex.value = devSelectedScript.value
  runCallTurn()
}

function toggleCallPause() {
  if (!callActive.value) return
  if (callPaused.value) {
    const now = Date.now()
    if (callPausedAt !== null && callPhase.value === 'speaking') {
      callTtsStartedAt += now - callPausedAt
    }
    callPausedAt = null
    callPaused.value = false
    for (const entry of callTimers) {
      if (!entry.id) armCallTimer(entry, entry.remaining)
    }
    return
  }

  callPaused.value = true
  callPausedAt = Date.now()
  for (const entry of callTimers) {
    if (!entry.id) continue
    entry.remaining = Math.max(0, entry.runAt - Date.now())
    window.clearTimeout(entry.id)
    entry.id = 0
  }
}

function endCall() {
  clearCallTimers()
  callActive.value = false
  callPaused.value = false
  callPausedAt = null
  callPhase.value = 'listening'
  resetCallDisplay()
  scrollToBottom()
}

onMounted(async () => {
  try {
    await ledger.fetchCategories(true)
  } catch {
    // 分类加载失败不阻塞对话，草稿卡片使用后端返回的分类名兜底
  }
  await loadHistory()
  const q = route.query.q
  if (typeof q === 'string' && q.trim()) {
    await router.replace({ path: '/assistant' })
    void sendMessage(q, 'text')
  }
})

onBeforeUnmount(() => {
  clearTimers()
})
</script>

<template>
  <div class="assistant-page">
    <section class="panel-card chat-card">
      <header class="chat-header">
        <div class="assistant-identity">
          <div class="bot-avatar">
            <el-icon :size="21"><ChatDotRound /></el-icon>
          </div>
          <div>
            <strong>SmartLedger 记账助手</strong>
            <span><i class="online-dot"></i>在线 · 后端 AI 服务</span>
          </div>
        </div>
        <el-button
          v-if="!callActive"
          class="voice-call-entry"
          round
          :icon="Headset"
          :disabled="sending || recording || transcribing"
          @click="startCall"
        >
          语音对话
        </el-button>
      </header>

      <template v-if="!callActive">
      <div ref="messageListRef" v-loading="historyLoading" class="message-list">
        <div class="day-divider"><span>今天</span></div>

        <div v-for="msg in messages" :key="msg.id" class="message-row" :class="msg.role">
          <div class="msg-avatar" :class="msg.role">
            <el-icon v-if="msg.role === 'assistant'"><MagicStick /></el-icon>
            <span v-else>我</span>
          </div>

          <div class="msg-content">
            <div class="msg-bubble">
              <p class="msg-text">{{ msg.content }}</p>
              <div v-if="msg.role === 'assistant'" class="msg-tools">
                <button
                  type="button"
                  class="tts-btn"
                  :class="{ active: playingId === msg.id }"
                  @click="togglePlay(msg)"
                >
                  <el-icon>
                    <VideoPause v-if="playingId === msg.id" />
                    <VideoPlay v-else />
                  </el-icon>
                  {{ playingId === msg.id ? '停止播报' : '语音播报' }}
                </button>
                <span class="msg-time">{{ msg.time }}</span>
              </div>
              <div v-if="playingId === msg.id" class="playback-bar">
                <span :style="{ width: `${playbackProgress}%` }"></span>
              </div>
            </div>

            <div v-if="msg.draft" class="draft-card" :class="msg.draft.status">
              <div class="draft-head">
                <div class="draft-title">
                  <el-icon><MagicStick /></el-icon>
                  <strong>待确认账单</strong>
                </div>
                <el-tag :type="draftTagType(msg.draft.status)" effect="light" round size="small">
                  {{ draftStatusLabel(msg.draft.status) }}
                </el-tag>
              </div>

              <div class="draft-body">
                <div class="draft-category">
                  <span
                    class="draft-icon"
                    :style="{ background: `${draftCategoryColor(msg.draft)}1f` }"
                  >
                    {{ draftCategoryIcon(msg.draft) }}
                  </span>
                  <div>
                    <strong>{{ draftCategoryName(msg.draft) }}</strong>
                    <small>{{ msg.draft.type === 1 ? '支出' : '收入' }} · {{ SOURCE_LABEL[msg.draft.source] }}</small>
                  </div>
                </div>
                <strong class="draft-amount" :class="msg.draft.type === 2 ? 'money-income' : 'money-expense'">
                  {{ msg.draft.type === 2 ? '+' : '-' }}¥{{ formatMoney(msg.draft.amount) }}
                </strong>
              </div>

              <div class="draft-meta">
                <span>{{ msg.draft.billTime }}</span>
                <span class="draft-remark">{{ msg.draft.remark }}</span>
              </div>

              <div v-if="msg.draft.status === 'pending'" class="draft-actions">
                <el-button
                  type="primary"
                  :icon="CircleCheck"
                  :disabled="sending"
                  @click="confirmDraft(msg.draft)"
                >
                  确认记账
                </el-button>
                <el-button :icon="Close" @click="cancelDraft(msg.draft)">取消</el-button>
              </div>
            </div>
          </div>
        </div>

        <div v-if="sending" class="message-row assistant">
          <div class="msg-avatar assistant">
            <el-icon><MagicStick /></el-icon>
          </div>
          <div class="msg-content">
            <div v-if="streamingText" class="msg-bubble streaming-bubble" role="status" aria-live="polite">
              <p class="msg-text">{{ streamingText }}<i class="typing-caret"></i></p>
              <div class="streaming-meta">
                <span class="streaming-dots"><i></i><i></i><i></i></span>
                <span>{{ assistantStage === 'finalizing' ? '回答生成完成，正在整理并保存…' : '正在逐字生成回复…' }}</span>
              </div>
            </div>
            <div v-else class="msg-bubble stage-bubble" :class="assistantStage" role="status" aria-live="polite">
              <span class="stage-dots"><i></i><i></i><i></i></span>
              <div class="stage-copy">
                <strong>{{ assistantStageText }}</strong>
                <small>{{ assistantStageDetail }}</small>
              </div>
            </div>
          </div>
        </div>
      </div>

      <div class="mobile-prompts">
        <button
          v-for="prompt in quickPrompts.slice(0, 3)"
          :key="prompt"
          type="button"
          :disabled="sending"
          @click="sendMessage(prompt)"
        >
          {{ prompt }}
        </button>
      </div>

      <div class="composer">
        <div v-if="recording || transcribing" class="record-status">
          <template v-if="recording">
            <span class="record-dot active"></span>
            <span>正在录音 {{ formatDuration(recordingSeconds) }}</span>
            <span class="record-wave">
              <i v-for="n in 14" :key="n" :style="{ animationDelay: `${n * 0.07}s` }"></i>
            </span>
            <small>再次点击麦克风结束</small>
          </template>
          <template v-else>
            <span class="record-dot processing"></span>
            <span>正在转写语音，请稍候…</span>
          </template>
        </div>

        <div class="composer-row">
          <el-tooltip :content="recording ? '点击结束录音' : '语音输入（原型模拟）'" placement="top">
            <el-button
              circle
              class="mic-btn"
              :class="{ recording }"
              :icon="Microphone"
              :disabled="transcribing || sending"
              @click="toggleRecord"
            />
          </el-tooltip>

          <el-input
            v-model="input"
            class="composer-input"
            type="textarea"
            :autosize="{ minRows: 1, maxRows: 4 }"
            resize="none"
            placeholder="描述一笔收支，或向助手提问…"
            :disabled="recording || transcribing"
            @keydown.enter.exact.prevent="sendMessage()"
          />

          <el-button
            type="primary"
            class="send-btn"
            :icon="Promotion"
            :loading="sending"
            :disabled="!input.trim() || recording || transcribing"
            @click="sendMessage()"
          >
            发送
          </el-button>
        </div>

        <div class="composer-hint">
          <span>Enter 发送 · Shift + Enter 换行</span>
          <span>阶段进度与回复 token 实时更新 · 语音与播报暂为模拟</span>
        </div>
      </div>
      </template>

      <div v-else class="voice-call" :class="[`phase-${callPhase}`, { paused: callPaused }]">
        <div class="call-stage">
          <div class="call-orb">
            <span class="orb-ring"></span>
            <span class="orb-ring ring-2"></span>
            <el-icon :size="34"><Headset /></el-icon>
          </div>
          <h2>{{ callTitle }}</h2>
          <p>{{ callHint }}</p>
        </div>

        <div ref="callTranscriptRef" class="call-transcript">
          <template v-for="msg in callHistory" :key="msg.id">
            <div class="call-line" :class="msg.role">
              <span class="call-role">{{ msg.role === 'user' ? '你' : '助手' }}</span>
              <div :class="{ 'call-reply': msg.role === 'assistant' }">
                <p>{{ msg.content }}</p>
                <div v-if="msg.draft" class="call-draft-chip" :class="msg.draft.status">
                  <span>
                    {{ callDraftStatusLabel(msg.draft.status) }} · {{ draftCategoryIcon(msg.draft) }}
                    {{ draftCategoryName(msg.draft) }} · {{ msg.draft.billTime }}
                  </span>
                  <strong :class="msg.draft.type === 2 ? 'money-income' : 'money-expense'">
                    {{ msg.draft.type === 2 ? '+' : '-' }}¥{{ formatMoney(msg.draft.amount) }}
                  </strong>
                </div>
              </div>
            </div>
          </template>

          <div v-if="callPartialText" class="call-line user">
            <span class="call-role">你</span>
            <p>{{ callPartialText }}<i class="typing-caret"></i></p>
          </div>

          <div v-else-if="callPhase === 'listening'" class="call-line user call-listening-line">
            <span class="call-role">你</span>
            <p class="call-placeholder">
              <template v-if="callPaused">已暂停，可查看上方对话内容</template>
              <template v-else-if="callAutoPending">正在继续对话，即将接收下一句话…</template>
              <template v-else-if="callHistory.length">正在聆听，等待你的下一句话…</template>
              <template v-else>点击「开始讲话」，开始语音对话…</template>
            </p>
          </div>

          <div v-if="callPhase === 'thinking'" class="call-thinking" :class="callThinkingStage">
            <span class="thinking-dots"><i></i><i></i><i></i></span>
            {{ callThinkingText }}
          </div>

          <div v-if="callAssistantText" class="call-line assistant">
            <span class="call-role">助手</span>
            <div class="call-reply">
              <p>
                {{ callAssistantText }}<i v-if="callPhase === 'speaking'" class="typing-caret"></i>
              </p>
              <div v-if="callDraft" class="call-draft-chip">
                <span>
                  待确认草稿 · {{ draftCategoryIcon(callDraft) }}
                  {{ draftCategoryName(callDraft) }} · {{ callDraft.billTime }}
                </span>
                <strong :class="callDraft.type === 2 ? 'money-income' : 'money-expense'">
                  {{ callDraft.type === 2 ? '+' : '-' }}¥{{ formatMoney(callDraft.amount) }}
                </strong>
              </div>
            </div>
          </div>
        </div>

        <div class="call-wave" :class="{ active: callPhase === 'listening' || callPhase === 'speaking' }">
          <i
            v-for="n in 32"
            :key="n"
            :style="{ animationDelay: `${(n % 8) * 0.07}s`, animationDuration: `${0.7 + (n % 5) * 0.08}s` }"
          ></i>
        </div>

        <div v-if="callPhase === 'speaking'" class="call-tts-progress">
          <span :style="{ width: `${callStreamProgress}%` }"></span>
        </div>

        <div class="call-controls">
          <el-button
            :type="callControlType"
            round
            :icon="callControlIcon"
            @click="handleCallControl"
          >
            {{ callControlLabel }}
          </el-button>
          <el-button type="danger" round size="large" :icon="Close" @click="endCall">
            结束对话
          </el-button>
        </div>

        <p class="call-footnote">
          仿实时通话交互：流式转写与播报为界面模拟，对话、工具调用与草稿确认已接入后端 AI 服务
        </p>
      </div>
    </section>

    <aside class="assistant-side">
      <section class="panel-card side-card profile-card">
        <div class="profile-head">
          <div class="profile-icon">
            <el-icon :size="22"><ChatDotRound /></el-icon>
          </div>
          <div>
            <strong>记账智能体</strong>
            <p>自然语言优先的个人财务助手</p>
          </div>
        </div>

        <div class="capability-list">
          <div class="capability-item">
            <span class="cap-tag llm">LLM</span>
            <div>
              <strong>对话与工具调用</strong>
              <small>生成账单草稿、查询统计</small>
            </div>
          </div>
          <div class="capability-item">
            <span class="cap-tag asr">ASR</span>
            <div>
              <strong>语音转文字</strong>
              <small>录音后自动填入输入框</small>
            </div>
          </div>
          <div class="capability-item">
            <span class="cap-tag tts">TTS</span>
            <div>
              <strong>回复语音播报</strong>
              <small>每条回复都可点击播报</small>
            </div>
          </div>
        </div>
      </section>

      <section class="panel-card side-card">
        <div class="side-title">快捷指令</div>
        <div class="side-prompts">
          <button
            v-for="prompt in quickPrompts"
            :key="prompt"
            type="button"
            :disabled="sending"
            @click="sendMessage(prompt)"
          >
            <span>{{ prompt }}</span>
          </button>
        </div>
      </section>

      <section class="prototype-note">
        <strong>接入说明</strong>
        <p>
          对话、工具调用、草稿确认与会话历史已接入后端，分析/工具阶段进度与回复 token 均实时推送；语音识别与播报暂为界面模拟。
        </p>
      </section>
    </aside>

    <div class="dev-dock">
      <transition name="dev-pop">
        <div v-if="devPanelOpen" class="dev-panel">
          <div class="dev-panel-head">
            <div>
              <strong>原型调试面板</strong>
              <small>语音对话演示控制</small>
            </div>
            <button type="button" class="dev-close" aria-label="关闭调试面板" @click="devPanelOpen = false">
              <el-icon><Close /></el-icon>
            </button>
          </div>

          <div class="dev-status">
            <span
              class="dev-status-dot"
              :class="{ live: callActive && !callPaused, paused: callActive && callPaused }"
            ></span>
            <span>{{ devStatusText }}</span>
          </div>

          <div class="dev-label">演示内容</div>
          <div class="dev-script-list">
            <button
              v-for="(script, index) in callScripts"
              :key="index"
              type="button"
              class="dev-script"
              :class="{ active: devSelectedScript === index }"
              @click="devSelectedScript = index"
            >
              <strong>{{ script.label }}</strong>
              <small>{{ script.chunks.join('') }}</small>
            </button>
          </div>

          <div class="dev-actions">
            <el-button
              type="primary"
              size="small"
              :icon="VideoPlay"
              :disabled="!canTriggerCall || callPaused"
              @click="triggerDevDemo"
            >
              {{ callActive ? '触发选中演示' : '进入并触发演示' }}
            </el-button>
            <el-button
              size="small"
              :icon="callPaused ? VideoPlay : VideoPause"
              :disabled="!callActive"
              @click="toggleCallPause"
            >
              {{ callPaused ? '继续演示' : '暂停演示' }}
            </el-button>
          </div>
          <div class="dev-actions">
            <el-button size="small" :icon="Close" :disabled="!callActive" @click="endCall">
              结束对话
            </el-button>
          </div>

          <p class="dev-note">
            开发调试用：触发后会按「记账 → 语音确认 → 统计」自动承接多轮；可随时暂停，暂停会冻结转写、分析与播报进度。
          </p>
        </div>
      </transition>

      <button
        type="button"
        class="dev-fab"
        :class="{ active: devPanelOpen, paused: callActive && callPaused }"
        @click="devPanelOpen = !devPanelOpen"
      >
        <el-icon><Setting /></el-icon>
        <span>演示控制</span>
      </button>
    </div>
  </div>
</template>

<style scoped>
.assistant-page {
  display: grid;
  grid-template-columns: minmax(0, 1fr) 300px;
  gap: 16px;
  height: calc(100vh - 132px);
  min-height: 560px;
}

.chat-card {
  display: flex;
  flex-direction: column;
  overflow: hidden;
  min-width: 0;
}

.chat-header {
  flex-shrink: 0;
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  padding: 14px 20px;
  border-bottom: 1px solid #eef2f7;
  background: #fff;
}

.assistant-identity {
  display: flex;
  align-items: center;
  gap: 11px;
}

.bot-avatar {
  width: 40px;
  height: 40px;
  border-radius: 12px;
  display: grid;
  place-items: center;
  color: #fff;
  background: linear-gradient(135deg, #3b6ef6, #38bdf8);
  box-shadow: 0 8px 18px rgba(59, 110, 246, 0.25);
}

.assistant-identity strong {
  display: block;
  font-size: 14px;
  color: #1a2a44;
}

.assistant-identity span {
  display: flex;
  align-items: center;
  gap: 5px;
  margin-top: 3px;
  font-size: 11px;
  color: #8a98ab;
}

.online-dot {
  width: 6px;
  height: 6px;
  border-radius: 50%;
  background: #22c55e;
}

.message-list {
  flex: 1;
  overflow-y: auto;
  padding: 18px 20px;
  background:
    radial-gradient(circle at 100% 0%, rgba(59, 110, 246, 0.045), transparent 28%),
    #fafbfd;
}

.day-divider {
  display: flex;
  align-items: center;
  justify-content: center;
  margin-bottom: 18px;
  font-size: 11px;
  color: #a0acbc;
}

.day-divider span {
  padding: 3px 10px;
  border-radius: 99px;
  background: #eef2f7;
}

.message-row {
  display: flex;
  align-items: flex-start;
  gap: 10px;
  margin-bottom: 18px;
}

.message-row.user {
  flex-direction: row-reverse;
}

.msg-avatar {
  width: 34px;
  height: 34px;
  flex-shrink: 0;
  border-radius: 10px;
  display: grid;
  place-items: center;
  font-size: 13px;
  font-weight: 700;
}

.msg-avatar.assistant {
  color: #3b6ef6;
  background: #eaf1ff;
}

.msg-avatar.user {
  color: #fff;
  background: linear-gradient(135deg, #4f7cff, #38bdf8);
}

.msg-content {
  max-width: min(78%, 640px);
  min-width: 0;
}

.message-row.user .msg-content {
  display: flex;
  flex-direction: column;
  align-items: flex-end;
}

.msg-bubble {
  padding: 11px 14px;
  border-radius: 4px 14px 14px 14px;
  background: #fff;
  border: 1px solid #e7edf6;
  box-shadow: 0 4px 12px rgba(23, 35, 59, 0.035);
}

.message-row.user .msg-bubble {
  border: none;
  border-radius: 14px 4px 14px 14px;
  background: linear-gradient(135deg, #3b6ef6, #5888ff);
  color: #fff;
  box-shadow: 0 6px 16px rgba(59, 110, 246, 0.22);
}

.msg-text {
  margin: 0;
  font-size: 13px;
  line-height: 1.75;
  white-space: pre-line;
  word-break: break-word;
  color: #2b3a53;
}

.message-row.user .msg-text {
  color: #fff;
}

.msg-tools {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 16px;
  margin-top: 8px;
  padding-top: 7px;
  border-top: 1px dashed #edf1f7;
}

.tts-btn {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  border: none;
  background: transparent;
  padding: 0;
  font-size: 11px;
  color: #6e82a2;
  cursor: pointer;
}

.tts-btn:hover,
.tts-btn.active {
  color: #3b6ef6;
}

.msg-time {
  font-size: 10px;
  color: #acb6c4;
}

.playback-bar {
  height: 3px;
  margin-top: 7px;
  border-radius: 99px;
  background: #edf1f7;
  overflow: hidden;
}

.playback-bar span {
  display: block;
  height: 100%;
  background: linear-gradient(90deg, #3b6ef6, #38bdf8);
  border-radius: 99px;
  transition: width 0.08s linear;
}

.draft-card {
  margin-top: 9px;
  padding: 13px 14px;
  border-radius: 12px;
  background: #fff;
  border: 1px solid #dbe6ff;
  box-shadow: 0 6px 18px rgba(59, 110, 246, 0.07);
  min-width: min(340px, 100%);
}

.draft-card.confirmed {
  border-color: #c9eed8;
  box-shadow: none;
}

.draft-card.cancelled {
  opacity: 0.65;
  box-shadow: none;
}

.draft-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
  margin-bottom: 11px;
}

.draft-title {
  display: flex;
  align-items: center;
  gap: 5px;
  font-size: 12px;
  color: #365b9e;
}

.draft-title strong {
  font-size: 12px;
}

.draft-body {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
}

.draft-category {
  display: flex;
  align-items: center;
  gap: 9px;
  min-width: 0;
}

.draft-icon {
  width: 36px;
  height: 36px;
  flex-shrink: 0;
  border-radius: 10px;
  display: grid;
  place-items: center;
  font-size: 18px;
}

.draft-category strong {
  display: block;
  font-size: 13px;
  color: #22324b;
}

.draft-category small {
  display: block;
  margin-top: 2px;
  font-size: 11px;
  color: #909daf;
}

.draft-amount {
  font-size: 17px;
  font-weight: 750;
  white-space: nowrap;
}

.draft-meta {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
  margin-top: 11px;
  padding-top: 9px;
  border-top: 1px dashed #edf1f7;
  font-size: 11px;
  color: #8a98ab;
}

.draft-remark {
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  max-width: 210px;
}

.draft-actions {
  display: flex;
  gap: 8px;
  margin-top: 12px;
}

.draft-actions .el-button {
  flex: 1;
  margin-left: 0;
}

.stage-bubble {
  display: flex;
  align-items: center;
  gap: 12px;
  min-width: min(280px, 100%);
  padding: 13px 15px;
  border-color: #dbe6ff;
  background: linear-gradient(135deg, #ffffff 0%, #f4f8ff 100%);
}

.stage-bubble.tool {
  border-color: #cfe0ff;
  background: linear-gradient(135deg, #ffffff 0%, #eef4ff 100%);
}

.stage-bubble.finalizing {
  border-color: #d4f0df;
  background: linear-gradient(135deg, #ffffff 0%, #f1fbf5 100%);
}

.stage-dots {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  flex-shrink: 0;
  padding: 8px 10px;
  border-radius: 99px;
  background: #eaf1ff;
}

.stage-dots i {
  width: 6px;
  height: 6px;
  border-radius: 50%;
  background: #3b6ef6;
  animation: typing 1.2s infinite ease-in-out;
}

.stage-dots i:nth-child(2) {
  animation-delay: 0.15s;
}

.stage-dots i:nth-child(3) {
  animation-delay: 0.3s;
}

.stage-bubble.finalizing .stage-dots {
  background: #e6f8ee;
}

.stage-bubble.finalizing .stage-dots i {
  background: #16a34a;
}

.stage-copy {
  display: flex;
  flex-direction: column;
  gap: 3px;
  min-width: 0;
}

.stage-copy strong {
  font-size: 13px;
  font-weight: 600;
  color: #263c63;
  line-height: 1.4;
}

.stage-copy small {
  font-size: 11px;
  line-height: 1.5;
  color: #8292ab;
}

.streaming-bubble {
  padding: 12px 15px 10px;
  border-color: #dbe6ff;
  background: #fff;
  min-width: min(280px, 100%);
}

.streaming-bubble .msg-text {
  margin: 0;
  min-height: 22px;
}

.streaming-meta {
  display: flex;
  align-items: center;
  gap: 7px;
  margin-top: 9px;
  padding-top: 7px;
  border-top: 1px dashed #edf1f7;
  font-size: 11px;
  color: #8292ab;
}

.streaming-dots {
  display: inline-flex;
  align-items: center;
  gap: 3px;
}

.streaming-dots i {
  width: 5px;
  height: 5px;
  border-radius: 50%;
  background: #3b6ef6;
  animation: typing 1.2s infinite ease-in-out;
}

.streaming-dots i:nth-child(2) {
  animation-delay: 0.15s;
}

.streaming-dots i:nth-child(3) {
  animation-delay: 0.3s;
}

@keyframes typing {
  0%,
  60%,
  100% {
    opacity: 0.35;
    transform: translateY(0);
  }
  30% {
    opacity: 1;
    transform: translateY(-3px);
  }
}

.mobile-prompts {
  display: none;
}

.composer {
  flex-shrink: 0;
  padding: 12px 16px 13px;
  border-top: 1px solid #eef2f7;
  background: #fff;
}

.record-status {
  display: flex;
  align-items: center;
  gap: 8px;
  margin-bottom: 9px;
  padding: 7px 11px;
  border-radius: 9px;
  background: #fff5f5;
  border: 1px solid #ffe1e1;
  font-size: 12px;
  color: #c24a4a;
  flex-wrap: wrap;
}

.record-status small {
  margin-left: auto;
  color: #d18a8a;
  font-size: 11px;
}

.record-dot {
  width: 7px;
  height: 7px;
  border-radius: 50%;
  flex-shrink: 0;
}

.record-dot.active {
  background: #ef4444;
  animation: pulse 1.1s infinite;
}

.record-dot.processing {
  background: #3b6ef6;
  animation: pulse 1s infinite;
}

@keyframes pulse {
  0%,
  100% {
    opacity: 1;
    box-shadow: 0 0 0 0 rgba(239, 68, 68, 0.35);
  }
  50% {
    opacity: 0.55;
    box-shadow: 0 0 0 4px rgba(239, 68, 68, 0);
  }
}

.record-wave {
  display: inline-flex;
  align-items: center;
  gap: 2px;
  height: 16px;
}

.record-wave i {
  width: 2.5px;
  height: 5px;
  border-radius: 99px;
  background: #ef4444;
  animation: wave 0.8s infinite ease-in-out;
}

@keyframes wave {
  0%,
  100% {
    height: 4px;
  }
  50% {
    height: 14px;
  }
}

.composer-row {
  display: flex;
  align-items: flex-end;
  gap: 9px;
}

.mic-btn {
  flex-shrink: 0;
  width: 40px;
  height: 40px;
  border-color: #dce5f4;
  color: #4f6482;
}

.mic-btn:hover {
  color: #3b6ef6;
  border-color: #a9c0ff;
  background: #f2f6ff;
}

.mic-btn.recording {
  color: #fff;
  border-color: #ef4444;
  background: #ef4444;
  box-shadow: 0 0 0 4px rgba(239, 68, 68, 0.12);
}

.composer-input {
  flex: 1;
  min-width: 0;
}

.composer-input :deep(.el-textarea__inner) {
  min-height: 40px !important;
  padding: 9px 12px;
  line-height: 1.5;
  box-shadow: 0 0 0 1px #dfe7f2 inset;
  background: #fafbfd;
  font-size: 13px;
}

.composer-input :deep(.el-textarea__inner:focus) {
  box-shadow: 0 0 0 1px #3b6ef6 inset;
  background: #fff;
}

.send-btn {
  flex-shrink: 0;
  height: 40px;
  padding: 0 16px;
}

.composer-hint {
  display: flex;
  justify-content: space-between;
  gap: 10px;
  margin-top: 7px;
  font-size: 10px;
  color: #a5b0c0;
}

.voice-call-entry {
  border-color: #d8e4ff;
  color: #315fd6;
  background: #f5f8ff;
  font-weight: 600;
}

.voice-call-entry:hover:not(:disabled) {
  border-color: #a9c0ff;
  color: #2452c7;
  background: #edf3ff;
}

/* ---------- 仿实时语音对话 ---------- */
.voice-call {
  flex: 1;
  min-height: 0;
  overflow-y: auto;
  display: flex;
  flex-direction: column;
  align-items: center;
  padding: 24px 24px 16px;
  background:
    radial-gradient(circle at 50% 8%, rgba(59, 110, 246, 0.08), transparent 32%),
    linear-gradient(180deg, #f8fbff 0%, #f5f8fd 100%);
}

.call-stage {
  max-width: 560px;
  text-align: center;
}

.call-orb {
  position: relative;
  width: 88px;
  height: 88px;
  margin: 4px auto 0;
  border-radius: 50%;
  display: grid;
  place-items: center;
  color: #fff;
  background: linear-gradient(135deg, #3b6ef6, #38bdf8);
  box-shadow: 0 14px 34px rgba(59, 110, 246, 0.32);
  transition:
    background 0.3s,
    box-shadow 0.3s;
}

.orb-ring {
  position: absolute;
  inset: -10px;
  border-radius: 50%;
  border: 1.5px solid rgba(59, 110, 246, 0.28);
  animation: orbPulse 2.4s ease-out infinite;
}

.ring-2 {
  animation-delay: 1.2s;
}

.phase-thinking .call-orb {
  background: linear-gradient(135deg, #6366f1, #818cf8);
  box-shadow: 0 14px 34px rgba(99, 102, 241, 0.3);
}

.phase-thinking .orb-ring {
  animation-duration: 1.3s;
  border-color: rgba(99, 102, 241, 0.3);
}

.phase-speaking .call-orb {
  background: linear-gradient(135deg, #0ea58f, #22c55e);
  box-shadow: 0 14px 34px rgba(22, 163, 74, 0.28);
}

.phase-speaking .orb-ring {
  border-color: rgba(22, 163, 74, 0.28);
}

@keyframes orbPulse {
  0% {
    transform: scale(0.92);
    opacity: 0.85;
  }
  100% {
    transform: scale(1.38);
    opacity: 0;
  }
}

.call-stage h2 {
  margin: 18px 0 6px;
  font-size: 20px;
  font-weight: 750;
  color: #182740;
}

.call-stage p {
  margin: 0;
  min-height: 20px;
  font-size: 13px;
  color: #7c8ca3;
}

.call-transcript {
  width: min(680px, 100%);
  min-height: 92px;
  max-height: 280px;
  overflow-y: auto;
  margin-top: 18px;
  padding: 14px 16px;
  display: flex;
  flex-direction: column;
  gap: 13px;
  border-radius: 14px;
  border: 1px solid #e4ebf6;
  background: rgba(255, 255, 255, 0.9);
  box-shadow: 0 6px 18px rgba(23, 35, 59, 0.04);
  scrollbar-width: thin;
}

.call-line {
  display: flex;
  align-items: flex-start;
  gap: 10px;
}

.call-role {
  flex-shrink: 0;
  width: 34px;
  height: 26px;
  border-radius: 8px;
  display: grid;
  place-items: center;
  background: #eaf1ff;
  color: #3b6ef6;
  font-size: 11px;
  font-weight: 700;
}

.call-line.assistant .call-role {
  color: #16a34a;
  background: #e8f8ef;
}

.call-line p {
  margin: 1px 0 0;
  font-size: 14px;
  line-height: 1.75;
  color: #23324a;
  white-space: pre-line;
  word-break: break-word;
}

.call-line p:has(.call-placeholder) {
  margin-top: 0;
  color: #a3afbf;
}

.call-placeholder {
  font-size: 13px;
  color: #a3afbf;
}

.call-reply {
  flex: 1;
  min-width: 0;
}

.call-thinking {
  display: flex;
  align-items: center;
  gap: 8px;
  padding-left: 44px;
  font-size: 12px;
  color: #7d8ea6;
}

.thinking-dots {
  display: inline-flex;
  gap: 3px;
}

.thinking-dots i {
  width: 5px;
  height: 5px;
  border-radius: 50%;
  background: #818cf8;
  animation: typing 1.2s infinite ease-in-out;
}

.thinking-dots i:nth-child(2) {
  animation-delay: 0.15s;
}

.thinking-dots i:nth-child(3) {
  animation-delay: 0.3s;
}

.typing-caret {
  display: inline-block;
  width: 2px;
  height: 15px;
  margin-left: 2px;
  vertical-align: -2px;
  background: #3b6ef6;
  animation: caretBlink 0.85s steps(1) infinite;
}

@keyframes caretBlink {
  0%,
  50% {
    opacity: 1;
  }
  50.01%,
  100% {
    opacity: 0;
  }
}

.call-draft-chip {
  display: flex;
  align-items: center;
  justify-content: space-between;
  flex-wrap: wrap;
  gap: 8px;
  margin-top: 8px;
  padding: 8px 10px;
  border: 1px solid #dbe6ff;
  border-radius: 9px;
  background: #f5f8ff;
  font-size: 12px;
  color: #556c96;
}

.call-draft-chip strong {
  font-size: 13px;
  white-space: nowrap;
}

.call-draft-chip.confirmed {
  border-color: #bfe8cf;
  background: #f0fbf4;
  color: #287a49;
}

.call-draft-chip.cancelled {
  opacity: 0.65;
}

.call-wave {
  display: flex;
  align-items: center;
  justify-content: center;
  gap: 3px;
  height: 40px;
  margin-top: 14px;
}

.call-wave i {
  width: 3px;
  height: 5px;
  border-radius: 99px;
  background: #c7d5f3;
}

.call-wave.active i {
  background: #3b6ef6;
  animation: callWave 0.8s ease-in-out infinite;
}

.phase-speaking .call-wave.active i {
  background: #16a34a;
}

@keyframes callWave {
  0%,
  100% {
    height: 5px;
    opacity: 0.55;
  }
  50% {
    height: 28px;
    opacity: 1;
  }
}

.call-tts-progress {
  width: min(420px, 76%);
  height: 4px;
  margin-top: 8px;
  border-radius: 99px;
  background: #e5edf9;
  overflow: hidden;
}

.call-tts-progress span {
  display: block;
  height: 100%;
  border-radius: 99px;
  background: linear-gradient(90deg, #16a34a, #34d399);
  transition: width 0.08s linear;
}

.call-controls {
  display: flex;
  align-items: center;
  justify-content: center;
  flex-wrap: wrap;
  gap: 10px;
  margin-top: 16px;
}

.call-footnote {
  margin: 12px 0 0;
  text-align: center;
  font-size: 10px;
  line-height: 1.65;
  color: #a0adbf;
}

.voice-call.paused .orb-ring,
.voice-call.paused .call-wave i,
.voice-call.paused .typing-caret,
.voice-call.paused .thinking-dots i {
  animation-play-state: paused;
}

/* ---------- 原型调试面板 ---------- */
.dev-dock {
  position: fixed;
  right: 20px;
  bottom: 18px;
  z-index: 1200;
  display: flex;
  flex-direction: column;
  align-items: flex-end;
  gap: 9px;
}

.dev-fab {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  height: 36px;
  padding: 0 13px;
  border-radius: 99px;
  border: 1px solid #d5e2fb;
  background: #fff;
  color: #2f559e;
  font-size: 12px;
  font-weight: 700;
  cursor: pointer;
  box-shadow: 0 8px 22px rgba(23, 35, 59, 0.15);
  transition: all 0.2s;
}

.dev-fab:hover {
  border-color: #9db7ff;
  color: #2853d4;
}

.dev-fab.active {
  background: #17243b;
  border-color: #17243b;
  color: #fff;
}

.dev-fab.paused {
  background: #b45309;
  border-color: #b45309;
  color: #fff;
}

.dev-panel {
  width: 292px;
  padding: 14px;
  border-radius: 16px;
  border: 1px solid #dbe5f7;
  background: #fff;
  box-shadow: 0 18px 46px rgba(23, 35, 59, 0.2);
}

.dev-panel-head {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 10px;
  margin-bottom: 10px;
}

.dev-panel-head strong {
  display: block;
  font-size: 13px;
  color: #1a2b45;
}

.dev-panel-head small {
  display: block;
  margin-top: 2px;
  font-size: 10px;
  color: #93a0b2;
}

.dev-close {
  width: 24px;
  height: 24px;
  display: grid;
  place-items: center;
  border: none;
  border-radius: 7px;
  background: #f2f5fa;
  color: #73849c;
  cursor: pointer;
}

.dev-close:hover {
  background: #e8eef8;
  color: #354a68;
}

.dev-status {
  display: flex;
  align-items: center;
  gap: 6px;
  padding: 7px 9px;
  border-radius: 9px;
  background: #f5f8fd;
  font-size: 11px;
  color: #556987;
}

.dev-status-dot {
  width: 7px;
  height: 7px;
  flex-shrink: 0;
  border-radius: 50%;
  background: #a6b3c5;
}

.dev-status-dot.live {
  background: #22c55e;
  box-shadow: 0 0 0 3px rgba(34, 197, 94, 0.15);
}

.dev-status-dot.paused {
  background: #f59e0b;
  box-shadow: 0 0 0 3px rgba(245, 158, 11, 0.16);
}

.dev-label {
  margin: 11px 0 6px;
  font-size: 10px;
  font-weight: 700;
  color: #93a0b2;
  letter-spacing: 0.4px;
}

.dev-script-list {
  display: flex;
  flex-direction: column;
  gap: 6px;
}

.dev-script {
  display: flex;
  flex-direction: column;
  gap: 2px;
  padding: 8px 10px;
  border: 1px solid #e4ebf6;
  border-radius: 9px;
  background: #fafbfd;
  text-align: left;
  cursor: pointer;
  transition: all 0.15s;
}

.dev-script:hover {
  border-color: #b8cbff;
  background: #f6f9ff;
}

.dev-script.active {
  border-color: #7da0ff;
  background: #eef4ff;
  box-shadow: 0 0 0 2px rgba(59, 110, 246, 0.08);
}

.dev-script strong {
  font-size: 12px;
  color: #2d3e58;
}

.dev-script small {
  font-size: 10px;
  color: #8f9db2;
  line-height: 1.5;
}

.dev-actions {
  display: flex;
  gap: 6px;
  margin-top: 8px;
}

.dev-actions .el-button {
  flex: 1;
  margin-left: 0;
}

.dev-note {
  margin: 10px 0 0;
  font-size: 10px;
  line-height: 1.6;
  color: #98a5b7;
}

.dev-pop-enter-active,
.dev-pop-leave-active {
  transition:
    opacity 0.16s ease,
    transform 0.16s ease;
  transform-origin: bottom right;
}

.dev-pop-enter-from,
.dev-pop-leave-to {
  opacity: 0;
  transform: translateY(6px) scale(0.98);
}

.assistant-side {
  display: flex;
  flex-direction: column;
  gap: 14px;
  overflow-y: auto;
  padding-right: 2px;
}

.side-card {
  padding: 16px;
  border: 1px solid var(--sl-border);
  border-radius: var(--sl-card-radius);
  background: #fff;
  box-shadow: 0 8px 24px rgba(23, 35, 59, 0.04);
}

.profile-head {
  display: flex;
  align-items: center;
  gap: 10px;
  margin-bottom: 16px;
}

.profile-icon {
  width: 40px;
  height: 40px;
  border-radius: 11px;
  display: grid;
  place-items: center;
  color: #fff;
  background: linear-gradient(135deg, #3b6ef6, #38bdf8);
}

.profile-head strong {
  display: block;
  font-size: 14px;
  color: #1b2b45;
}

.profile-head p {
  margin: 3px 0 0;
  font-size: 11px;
  color: #8e9bad;
}

.capability-list {
  display: flex;
  flex-direction: column;
  gap: 13px;
}

.capability-item {
  display: flex;
  align-items: center;
  gap: 9px;
}

.cap-tag {
  width: 38px;
  height: 24px;
  flex-shrink: 0;
  border-radius: 7px;
  display: grid;
  place-items: center;
  font-size: 10px;
  font-weight: 800;
  letter-spacing: 0.4px;
}

.cap-tag.llm {
  color: #3b6ef6;
  background: #eaf1ff;
}

.cap-tag.asr {
  color: #0f9f8f;
  background: #e4f8f5;
}

.cap-tag.tts {
  color: #c07a10;
  background: #fff2db;
}

.capability-item strong {
  display: block;
  font-size: 12px;
  color: #33435c;
}

.capability-item small {
  display: block;
  margin-top: 2px;
  font-size: 10px;
  color: #98a4b5;
}

.side-title {
  margin-bottom: 11px;
  font-size: 13px;
  font-weight: 700;
  color: #23334c;
}

.side-prompts {
  display: flex;
  flex-direction: column;
  gap: 7px;
}

.side-prompts button {
  padding: 9px 11px;
  border: 1px solid #e7edf6;
  border-radius: 9px;
  background: #fafbfd;
  color: #536580;
  font-size: 12px;
  text-align: left;
  cursor: pointer;
  transition: all 0.18s;
}

.side-prompts button:hover:not(:disabled) {
  border-color: #b5c8ff;
  background: #f2f6ff;
  color: #2f61e8;
}

.side-prompts button:disabled {
  opacity: 0.55;
  cursor: not-allowed;
}

.prototype-note {
  padding: 13px 14px;
  border-radius: 14px;
  background: #f0f5ff;
  border: 1px solid #dce7ff;
}

.prototype-note strong {
  display: block;
  margin-bottom: 5px;
  font-size: 12px;
  color: #3b5c9f;
}

.prototype-note p {
  margin: 0;
  font-size: 11px;
  line-height: 1.7;
  color: #7084a4;
}

@media (max-width: 1100px) {
  .assistant-page {
    grid-template-columns: 1fr;
  }

  .assistant-side {
    display: none;
  }
}

@media (max-width: 700px) {
  .assistant-page {
    height: calc(100dvh - 122px);
    min-height: 480px;
    gap: 0;
  }

  .chat-card {
    border-radius: 14px;
  }

  .chat-header {
    padding: 10px 13px;
  }

  .voice-call-entry {
    height: 30px;
    padding: 0 10px;
    font-size: 12px;
  }

  .voice-call {
    padding: 14px 12px 10px;
  }

  .call-orb {
    width: 72px;
    height: 72px;
  }

  .call-orb .el-icon {
    font-size: 28px;
  }

  .call-stage h2 {
    margin-top: 14px;
    font-size: 18px;
  }

  .call-stage p {
    font-size: 12px;
  }

  .call-transcript {
    margin-top: 12px;
    padding: 12px;
    gap: 11px;
  }

  .call-line {
    gap: 8px;
  }

  .call-role {
    width: 30px;
  }

  .call-line p {
    font-size: 13px;
  }

  .call-thinking {
    padding-left: 38px;
    font-size: 11px;
  }

  .call-wave {
    height: 32px;
    margin-top: 8px;
  }

  .call-wave i:nth-child(n + 25) {
    display: none;
  }

  .call-controls {
    margin-top: 12px;
  }

  .call-footnote {
    margin-top: 8px;
  }

  .dev-dock {
    right: 12px;
    bottom: 84px;
  }

  .dev-panel {
    width: min(288px, calc(100vw - 24px));
    padding: 12px;
  }

  .dev-fab {
    height: 32px;
    padding: 0 10px;
    font-size: 11px;
  }

  .message-list {
    padding: 14px 12px;
  }

  .msg-avatar {
    width: 30px;
    height: 30px;
  }

  .msg-content {
    max-width: calc(100% - 40px);
  }

  .draft-card {
    min-width: 0;
    width: 100%;
  }

  .msg-tools {
    gap: 8px;
  }

  .mobile-prompts {
    display: flex;
    gap: 7px;
    overflow-x: auto;
    padding: 8px 12px;
    border-top: 1px solid #eef2f7;
    background: #fff;
    scrollbar-width: none;
  }

  .mobile-prompts::-webkit-scrollbar {
    display: none;
  }

  .mobile-prompts button {
    flex-shrink: 0;
    padding: 6px 10px;
    border: 1px solid #dce7ff;
    border-radius: 99px;
    background: #f5f8ff;
    color: #4564a1;
    font-size: 11px;
    cursor: pointer;
  }

  .composer {
    padding: 10px 12px 11px;
  }

  .record-status small {
    margin-left: 0;
    width: 100%;
  }

  .composer-row {
    gap: 7px;
  }

  .send-btn {
    width: 40px;
    padding: 0;
    font-size: 0;
  }

  .send-btn :deep(.el-icon) {
    margin: 0;
    font-size: 16px;
  }

  .composer-hint span:first-child {
    display: none;
  }

  .composer-hint {
    justify-content: center;
  }
}
</style>
