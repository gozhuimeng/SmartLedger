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
} from '@element-plus/icons-vue'

import { aiApi } from '@/api'
import { VoiceClient, type VoiceServerEvent } from '@/audio/voice-client'
import { useLedgerStore } from '@/stores/ledger'
import type { AiChatResponse, AiProgressEvent, Bill, BillDraft, BillDraftInput } from '@/types'
import { SOURCE_LABEL, formatClock, formatMoney } from '@/utils/format'
import { tokenStorage } from '@/utils/storage'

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
  drafts?: ChatDraft[]
  /** 该轮响应后服务端返回的入账账单/待确认草稿，用于重放草稿卡片状态 */
  savedBillsMeta?: Bill[]
  pendingBillsMeta?: BillDraft[]
}

const route = useRoute()
const router = useRouter()
const ledger = useLedgerStore()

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

const MESSAGE_PAGE_SIZE = 20
const hasMoreHistory = ref(false)
const historyNextBeforeId = ref<number | null>(null)
const loadingOlderMessages = ref(false)
const liveDrafts = ref<ChatDraft[]>([])

const sessionId = ref('')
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
const messageListRef = ref<HTMLElement | null>(null)

function uid(prefix: string): string {
  return `${prefix}-${Date.now()}-${Math.random().toString(36).slice(2, 6)}`
}

function scrollToBottom() {
  return nextTick().then(() => {
    const el = messageListRef.value
    if (el) el.scrollTop = el.scrollHeight
  })
}

async function loadOlderMessages() {
  const el = messageListRef.value
  if (!el || !hasMoreHistory.value || loadingOlderMessages.value) return
  const beforeId = historyNextBeforeId.value
  if (!beforeId) {
    hasMoreHistory.value = false
    return
  }
  loadingOlderMessages.value = true
  const prevHeight = el.scrollHeight
  const prevTop = el.scrollTop
  try {
    const page = await aiApi.historyPage({
      sessionId: sessionId.value,
      limit: MESSAGE_PAGE_SIZE,
      beforeId,
    })
    if (page.sessionId) sessionId.value = page.sessionId
    if (page.messages.length > 0) {
      const older = page.messages.map(historyRowToMessage)
      const known = new Set(messages.value.map((message) => message.id))
      messages.value = [...older.filter((message) => !known.has(message.id)), ...messages.value]
      rebuildDrafts()
    }
    hasMoreHistory.value = page.hasMore
    historyNextBeforeId.value = page.nextBeforeId
    await nextTick()
    const current = messageListRef.value
    if (current) {
      current.scrollTop = Math.max(0, current.scrollHeight - (prevHeight - prevTop))
    }
  } catch (error) {
    ElMessage.error(error instanceof Error ? error.message : '加载更早消息失败')
  } finally {
    loadingOlderMessages.value = false
  }
}

function handleMessageScroll() {
  const el = messageListRef.value
  if (!el || !hasMoreHistory.value || loadingOlderMessages.value) return
  if (el.scrollTop <= 8) {
    void loadOlderMessages()
  }
}

async function loadHistory() {
  historyLoading.value = true
  try {
    const page = await aiApi.historyPage({ limit: MESSAGE_PAGE_SIZE })
    if (page.sessionId) sessionId.value = page.sessionId
    hasMoreHistory.value = page.hasMore
    historyNextBeforeId.value = page.nextBeforeId
    liveDrafts.value = []
    if (page.messages.length > 0) {
      messages.value = page.messages.map(historyRowToMessage)
      rebuildDrafts()
    }
  } catch (error) {
    ElMessage.error(error instanceof Error ? error.message : '加载历史对话失败')
  } finally {
    historyLoading.value = false
  }
  await nextTick()
  await scrollToBottom()
}

function historyRowToMessage(row: {
  id: number
  role: 'user' | 'assistant'
  content: string
  createdAt: string
  pendingBills?: BillDraft[] | null
  savedBills?: Bill[] | null
}): ChatMessage {
  return {
    id: `history-${row.id}`,
    role: row.role,
    content: row.content,
    time: formatHistoryClock(row.createdAt),
    pendingBillsMeta: row.pendingBills ?? [],
    savedBillsMeta: row.savedBills ?? [],
  }
}

function toChatDraft(
  draft: BillDraft,
  id?: string,
  status: ChatDraft['status'] = 'pending',
): ChatDraft {
  return {
    ...draft,
    id: id ?? uid('draft'),
    amount: Number(draft.amount),
    remark: draft.remark ?? '',
    status,
  }
}

function activePendingDrafts(): ChatDraft[] {
  const result: ChatDraft[] = []
  for (const message of messages.value) {
    for (const draft of message.drafts ?? []) {
      if (draft.status === 'pending') result.push(draft)
    }
  }
  for (const draft of liveDrafts.value) {
    if (draft.status === 'pending') result.push(draft)
  }
  return result
}

const pendingDrafts = computed(() => activePendingDrafts())

function toDraftPayload(draft: ChatDraft): BillDraftInput {
  return {
    categoryId: draft.categoryId,
    categoryName: draft.categoryName,
    type: draft.type,
    amount: Number(draft.amount),
    billTime: draft.billTime,
    remark: draft.remark,
    source: draft.source,
  }
}

function draftMatchesBill(draft: ChatDraft, bill: Bill): boolean {
  return (
    draft.categoryId === bill.categoryId &&
    draft.type === bill.type &&
    Number(draft.amount) === Number(bill.amount) &&
    draft.billTime === bill.billTime &&
    (draft.remark ?? '') === (bill.remark ?? '')
  )
}

/**
 * 从每条助手消息的 savedBillsMeta / pendingBillsMeta 重放草稿卡片状态：
 * savedBills 将已有待确认草稿标记为已入账，pendingBills 更新/补充待确认草稿。
 */
function rebuildDrafts() {
  const allDrafts: ChatDraft[] = []
  for (const message of messages.value) {
    message.drafts = []
    if (message.role !== 'assistant') continue
    const saved = message.savedBillsMeta ?? []
    const pending = message.pendingBillsMeta ?? []
    if (saved.length === 0 && pending.length === 0) continue

    for (const bill of saved) {
      let target = allDrafts.find((draft) => draft.status === 'pending' && draftMatchesBill(draft, bill))
      if (!target) {
        const activePending = allDrafts.filter((draft) => draft.status === 'pending')
        if (activePending.length === 1) target = activePending[0]
      }
      if (target) {
        target.status = 'confirmed'
        target.categoryId = bill.categoryId
        target.categoryName = bill.categoryName
        target.type = bill.type
        target.amount = Number(bill.amount)
        target.billTime = bill.billTime
        target.remark = bill.remark ?? ''
        target.source = bill.source
      } else {
        const confirmed = toChatDraft(
          {
            categoryId: bill.categoryId,
            categoryName: bill.categoryName,
            type: bill.type,
            amount: Number(bill.amount),
            billTime: bill.billTime,
            remark: bill.remark ?? '',
            source: bill.source,
          },
          uid('draft'),
          'confirmed',
        )
        message.drafts.push(confirmed)
        allDrafts.push(confirmed)
      }
    }

    const active = allDrafts.filter((draft) => draft.status === 'pending')
    for (let index = 0; index < pending.length; index += 1) {
      const pendingBill = pending[index]
      if (active[index]) {
        Object.assign(active[index], toChatDraft(pendingBill, active[index].id))
        active[index].status = 'pending'
      } else {
        const created = toChatDraft(pendingBill)
        message.drafts.push(created)
        allDrafts.push(created)
      }
    }
    for (let index = pending.length; index < active.length; index += 1) {
      active[index].status = 'cancelled'
    }
  }
}

async function requestChat(
  content: string,
  handlers: {
    onStatus?: (event: AiProgressEvent) => void
    onToken?: (token: string) => void
    onDraftUpdate?: (update: { pendingBills: BillDraft[]; savedBills: Bill[] }) => void
  } = {},
): Promise<AiChatResponse> {
  const pending = activePendingDrafts()
  const response = await aiApi.chatStream(
    {
      sessionId: sessionId.value,
      message: content,
      pendingBills: pending.map(toDraftPayload),
    },
    handlers,
  )
  if (response.sessionId) sessionId.value = response.sessionId
  return response
}

function appendAssistantMessage(response: AiChatResponse) {
  messages.value.push({
    id: uid('assistant'),
    role: 'assistant',
    content: response.reply,
    time: formatClock(),
    savedBillsMeta: response.savedBills ?? [],
    pendingBillsMeta: response.pendingBills ?? [],
  })
  rebuildDrafts()
  liveDrafts.value = []
}

async function sendChatTurn(
  content: string,
  source: 'text' | 'voice',
  options: { restoreInput?: boolean; confirmExpected?: boolean } = {},
): Promise<AiChatResponse | null> {
  if (sending.value) return null
  sending.value = true
  streamingText.value = ''
  liveDrafts.value = []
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
      onDraftUpdate: (update) => {
        applyLiveDraftUpdate(update.savedBills ?? [], update.pendingBills ?? [])
      },
    })
    appendAssistantMessage(response)
    if (options.confirmExpected) {
      if ((response.savedBills ?? []).length > 0) {
        ElMessage.success('已确认，账单成功入账')
      } else {
        ElMessage.warning('助手尚未完成保存，请根据回复确认草稿后重试')
      }
    }
    return response
  } catch (error) {
    liveDrafts.value = []
    ElMessage.error(error instanceof Error ? error.message : 'AI 服务暂时不可用，请稍后重试')
    if (options.restoreInput && source === 'text') input.value = content
    return null
  } finally {
    streamingText.value = ''
    sending.value = false
    scrollToBottom()
  }
}

async function sendMessage(textArg?: string) {
  const content = (textArg ?? input.value).trim()
  if (!content || sending.value || dictating.value) return
  input.value = ''
  await sendChatTurn(content, 'text', { restoreInput: true })
}

async function confirmDraft(draft: ChatDraft) {
  if (draft.status !== 'pending' || sending.value || dictating.value) return
  const target =
    activePendingDrafts().length > 1
      ? `确认记账：${draftCategoryName(draft)} ${Number(draft.amount).toFixed(2)} 元`
      : '确认记账'
  await sendChatTurn(target, 'text', { confirmExpected: true })
}

function cancelDraft(draft: ChatDraft) {
  if (draft.status !== 'pending') return
  draft.status = 'cancelled'
  ElMessage.info('已取消待确认草稿')
}

function confirmVoiceDraft(draft: ChatDraft) {
  if (draft.status !== 'pending' || callPhase.value !== 'listening' || !voiceClient) return
  const target =
    activePendingDrafts().length > 1
      ? `确认记账：${draftCategoryName(draft)} ${Number(draft.amount).toFixed(2)} 元`
      : '确认记账'
  messages.value.push({
    id: uid('user'),
    role: 'user',
    content: target,
    time: formatClock(),
    source: 'voice',
  })
  callPhase.value = 'thinking'
  callThinkingStage.value = 'analyzing'
  callThinkingText.value = '正在确认并保存账单…'
  callAssistantText.value = ''
  callDraftSavedBills = []
  callDraftPendingBills = []
  voiceClient.sendControl({ type: 'text_turn', text: target })
  scrollToBottom()
  scrollCallTranscript()
}

function cancelVoiceDraft(draft: ChatDraft) {
  if (draft.status !== 'pending') return
  draft.status = 'cancelled'
  const remaining = activePendingDrafts().map(toDraftPayload)
  voiceClient?.sendControl({ type: 'set_pending_bills', pendingBills: remaining })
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

// ---------- 实时语音对话（本地 ASR + 流式 LLM + 流式 TTS） ----------
type CallPhase = 'listening' | 'thinking' | 'speaking'
type CallThinkingStage = 'analyzing' | 'tool'

const dictating = ref(false)
const dictationReady = ref(false)
const dictationMicOn = ref(false)
const dictationStopping = ref(false)
const dictationPartial = ref('')
let dictationClient: VoiceClient | null = null

const callActive = ref(false)
const callReady = ref(false)
const callMicOn = ref(false)
const callMicStarting = ref(false)
const pttHolding = ref(false)
const callPhase = ref<CallPhase>('listening')
const callThinkingStage = ref<CallThinkingStage>('analyzing')
const callThinkingText = ref('正在分析你的问题…')
const callPartialText = ref('')
const callAssistantText = ref('')
const callHistoryStart = ref(0)
const callTranscriptRef = ref<HTMLElement | null>(null)
let callDraftSavedBills: Bill[] = []
let callDraftPendingBills: BillDraft[] = []
let voiceClient: VoiceClient | null = null
let lastVoiceErrorAt = 0

const callHistory = computed(() => messages.value.slice(callHistoryStart.value))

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

function eventPendingBills(event: VoiceServerEvent): BillDraft[] {
  if (Array.isArray(event.pendingBills)) return event.pendingBills as BillDraft[]
  const legacy = event.pendingBill as BillDraft | null | undefined
  return legacy ? [legacy] : []
}

function eventSavedBills(event: VoiceServerEvent): Bill[] {
  if (Array.isArray(event.savedBills)) return event.savedBills as Bill[]
  const legacy = event.savedBill as Bill | null | undefined
  return legacy ? [legacy] : []
}

/**
 * 工具执行过程中收到实时草稿快照：立刻把已有草稿转换为已入账/更新，
 * 并把新建草稿放入临时草稿区，无需等 LLM 文本或 TTS 播报结束。
 */
function applyLiveDraftUpdate(savedBills: Bill[], pendingBills: BillDraft[]) {
  for (const bill of savedBills) {
    const pendingDrafts = activePendingDrafts()
    let target = pendingDrafts.find((draft) => draftMatchesBill(draft, bill))
    if (!target && pendingDrafts.length === 1) target = pendingDrafts[0]
    if (target) {
      target.status = 'confirmed'
      target.categoryId = bill.categoryId
      target.categoryName = bill.categoryName
      target.type = bill.type
      target.amount = Number(bill.amount)
      target.billTime = bill.billTime
      target.remark = bill.remark ?? ''
      target.source = bill.source
    }
  }
  for (let index = 0; index < pendingBills.length; index += 1) {
    const active = activePendingDrafts()
    if (active[index]) {
      Object.assign(active[index], toChatDraft(pendingBills[index], active[index].id))
      active[index].status = 'pending'
    } else {
      liveDrafts.value.push(toChatDraft(pendingBills[index]))
    }
  }
  const remainingActive = activePendingDrafts()
  for (let index = pendingBills.length; index < remainingActive.length; index += 1) {
    remainingActive[index].status = 'cancelled'
  }
}

function resetCallDisplay() {
  callPartialText.value = ''
  callAssistantText.value = ''
  liveDrafts.value = []
  callDraftSavedBills = []
  callDraftPendingBills = []
  callThinkingStage.value = 'analyzing'
  callThinkingText.value = '正在分析你的问题…'
}

function handleVoiceEvent(event: VoiceServerEvent) {
  const text = typeof event.text === 'string' ? event.text : ''
  const message = typeof event.message === 'string' ? event.message : ''

  switch (event.type) {
    case 'ready':
      callReady.value = true
      callPhase.value = 'listening'
      scrollCallTranscript()
      break
    case 'user_start':
      callPartialText.value = ''
      callPhase.value = 'listening'
      callAssistantText.value = ''
      scrollCallTranscript()
      break
    case 'barge_in':
      callPhase.value = 'listening'
      callAssistantText.value = ''
      scrollCallTranscript()
      break
    case 'asr_partial':
      callPartialText.value = text
      callPhase.value = 'listening'
      callAssistantText.value = ''
      scrollCallTranscript()
      break
    case 'asr_final': {
      callPartialText.value = ''
      const finalText = text.trim()
      if (!finalText) {
        callPhase.value = 'listening'
        return
      }
      messages.value.push({
        id: uid('user'),
        role: 'user',
        content: finalText,
        time: formatClock(),
        source: 'voice',
      })
      callPhase.value = 'thinking'
      callThinkingStage.value = 'analyzing'
      callThinkingText.value = '正在分析你的问题…'
      callAssistantText.value = ''
      scrollToBottom()
      scrollCallTranscript()
      break
    }
    case 'assistant_start':
      callPhase.value = 'thinking'
      callThinkingStage.value = 'analyzing'
      callThinkingText.value = '正在分析你的问题…'
      callAssistantText.value = ''
      scrollCallTranscript()
      break
    case 'assistant_status': {
      const stage = typeof event.stage === 'string' ? event.stage : 'analyzing'
      callThinkingStage.value = stage === 'tool' ? 'tool' : 'analyzing'
      callThinkingText.value = message || (stage === 'tool' ? '正在调用工具处理…' : '正在分析你的问题…')
      scrollCallTranscript()
      break
    }
    case 'assistant_delta': {
      const delta = typeof event.delta === 'string' ? event.delta : ''
      callPhase.value = 'speaking'
      callAssistantText.value += delta
      scrollCallTranscript()
      break
    }
    case 'draft_update': {
      const savedBills = eventSavedBills(event)
      const pendingBills = eventPendingBills(event)
      callDraftSavedBills = savedBills
      callDraftPendingBills = pendingBills
      applyLiveDraftUpdate(savedBills, pendingBills)
      scrollCallTranscript()
      break
    }
    case 'assistant_audio_start':
      callPhase.value = 'speaking'
      scrollCallTranscript()
      break
    case 'assistant_done': {
      const savedBills = event.savedBills !== undefined || event.savedBill !== undefined
        ? eventSavedBills(event)
        : callDraftSavedBills
      const pendingBills = event.pendingBills !== undefined || event.pendingBill !== undefined
        ? eventPendingBills(event)
        : callDraftPendingBills
      const reply = typeof event.reply === 'string' ? event.reply : ''
      if (reply) {
        messages.value.push({
          id: uid('assistant'),
          role: 'assistant',
          content: reply,
          time: formatClock(),
          source: 'voice',
          savedBillsMeta: savedBills,
          pendingBillsMeta: pendingBills,
        })
        rebuildDrafts()
      }
      liveDrafts.value = []
      callAssistantText.value = ''
      callPartialText.value = ''
      callDraftSavedBills = []
      callDraftPendingBills = []
      callPhase.value = 'listening'
      callThinkingStage.value = 'analyzing'
      scrollToBottom()
      scrollCallTranscript()
      break
    }
    case 'error': {
      const now = Date.now()
      if (now - lastVoiceErrorAt > 2000) {
        lastVoiceErrorAt = now
        ElMessage.error(message || '语音服务异常')
      }
      break
    }
    case 'connection_error': {
      if (!callActive.value) return
      ElMessage.error(message || '语音服务连接失败，请检查网关 WebSocket 转发')
      endCall()
      break
    }
    case 'connection_closed':
      if (!callActive.value) return
      ElMessage.error('语音服务连接已断开')
      endCall()
      break
    default:
      break
  }
}

function closeDictation() {
  if (dictationClient) {
    dictationClient.close()
    dictationClient = null
  }
  dictating.value = false
  dictationReady.value = false
  dictationMicOn.value = false
  dictationStopping.value = false
  dictationPartial.value = ''
}

function handleDictationEvent(event: VoiceServerEvent) {
  if (!dictating.value) return
  const text = typeof event.text === 'string' ? event.text : ''
  const message = typeof event.message === 'string' ? event.message : ''
  switch (event.type) {
    case 'ready':
      dictationReady.value = true
      break
    case 'asr_partial':
      dictationPartial.value = text
      break
    case 'asr_final': {
      const finalText = text.trim()
      if (finalText) {
        input.value = finalText
      } else if (!dictationStopping.value) {
        ElMessage.info('未识别到有效语音')
      }
      closeDictation()
      break
    }
    case 'error':
      if (message) ElMessage.error(message)
      closeDictation()
      break
    case 'connection_error':
      if (message) ElMessage.error(message)
      closeDictation()
      break
    case 'connection_closed':
      ElMessage.error('语音输入服务已断开')
      closeDictation()
      break
    default:
      break
  }
}

async function startDictation() {
  if (dictating.value || sending.value || callActive.value) return
  dictating.value = true
  dictationReady.value = false
  dictationMicOn.value = false
  dictationStopping.value = false
  dictationPartial.value = ''
  const client = new VoiceClient({ onEvent: handleDictationEvent })
  dictationClient = client
  try {
    await client.prepareAudio(false)
    const token = tokenStorage.get()
    if (!token) {
      ElMessage.error('登录已过期，请重新登录')
      closeDictation()
      return
    }
    client.connect(token, {
      sessionId: sessionId.value,
      pendingBills: [],
      dictation: true,
    })
    // 立即开启麦克风并缓冲音频帧，WebSocket ready 后自动补发，避免句首语音丢失。
    await client.startMic()
    if (dictationClient !== client) return
    dictationMicOn.value = true
  } catch (error) {
    if (dictationClient === client) {
      ElMessage.error(error instanceof Error ? error.message : '初始化语音输入失败')
      closeDictation()
    }
  }
}

function stopDictation() {
  if (!dictating.value) return
  const client = dictationClient
  if (!client || !dictationReady.value || !dictationMicOn.value) {
    closeDictation()
    return
  }
  dictationStopping.value = true
  client.stopMic(true)
}

function toggleDictation() {
  if (dictating.value) {
    stopDictation()
  } else {
    void startDictation()
  }
}

async function startCall() {
  if (sending.value || callActive.value || dictating.value) return
  callActive.value = true
  callReady.value = false
  callMicOn.value = false
  callPhase.value = 'listening'
  callHistoryStart.value = messages.value.length
  resetCallDisplay()
  const pending = activePendingDrafts()
  const client = new VoiceClient({ onEvent: handleVoiceEvent })
  voiceClient = client
  try {
    await client.prepareAudio()
    const token = tokenStorage.get()
    if (!token) {
      ElMessage.error('登录已过期，请重新登录')
      endCall()
      return
    }
    client.connect(token, {
      sessionId: sessionId.value,
      pendingBills: pending.map(toDraftPayload),
      pushToTalk: true,
    })
  } catch (error) {
    ElMessage.error(error instanceof Error ? error.message : '初始化语音服务失败')
    endCall()
  }
}

function onPttDown(event: PointerEvent) {
  if (!callActive.value || !voiceClient || !callReady.value) return
  if (pttHolding.value || callMicStarting.value) return
  event.preventDefault()
  try {
    ;(event.currentTarget as HTMLElement).setPointerCapture(event.pointerId)
  } catch {
    // ignore
  }
  pttHolding.value = true
  const client = voiceClient
  if (callPhase.value === 'thinking' || callPhase.value === 'speaking') {
    client.sendControl({ type: 'interrupt' })
    client.flushPlayback()
    callPhase.value = 'listening'
    callAssistantText.value = ''
  }
  callMicStarting.value = true
  void client
    .startMic()
    .then(() => {
      if (voiceClient !== client) return
      if (!pttHolding.value) {
        client.stopMic(true)
        callMicOn.value = false
        return
      }
      callMicOn.value = true
      callPhase.value = 'listening'
    })
    .catch((error) => {
      if (voiceClient === client) {
        ElMessage.error(error instanceof Error ? error.message : '无法开启麦克风')
      }
      pttHolding.value = false
      callMicOn.value = false
    })
    .finally(() => {
      if (voiceClient === client) {
        callMicStarting.value = false
      }
    })
}

function releasePtt() {
  if (!pttHolding.value && !callMicOn.value) return
  pttHolding.value = false
  if (!callMicOn.value) return
  voiceClient?.stopMic(true)
  callMicOn.value = false
}

function endCall() {
  if (voiceClient) {
    voiceClient.close()
    voiceClient = null
  }
  callActive.value = false
  callReady.value = false
  callMicOn.value = false
  callMicStarting.value = false
  pttHolding.value = false
  callPhase.value = 'listening'
  callHistoryStart.value = messages.value.length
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
    void sendMessage(q)
  }
})

onBeforeUnmount(() => {
  closeDictation()
  voiceClient?.close()
  voiceClient = null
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
          :disabled="sending || dictating"
          @click="startCall"
        >
          实时语音
        </el-button>
        <el-button
          v-else
          class="voice-call-exit"
          circle
          aria-label="结束对话"
          title="结束对话"
          :icon="Close"
          @click="endCall"
        />
      </header>

      <template v-if="!callActive">
      <div
        ref="messageListRef"
        v-loading="historyLoading"
        class="message-list"
        @scroll.passive="handleMessageScroll"
      >
        <div v-if="hasMoreHistory" class="history-more">
          <button type="button" :disabled="loadingOlderMessages" @click="loadOlderMessages">
            {{ loadingOlderMessages ? '正在加载更早消息…' : '上拉或点击加载更早消息' }}
          </button>
        </div>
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
                <span class="msg-time">{{ msg.time }}</span>
              </div>
            </div>

            <template v-for="draft in msg.drafts" :key="draft.id">
              <div v-if="draft.status !== 'pending'" class="draft-receipt" :class="draft.status">
                <span class="draft-receipt-icon" :style="{ background: `${draftCategoryColor(draft)}1f` }">
                  {{ draftCategoryIcon(draft) }}
                </span>
                <div class="draft-receipt-main">
                  <div class="draft-receipt-line">
                    <strong>{{ draftCategoryName(draft) }}</strong>
                    <span :class="draft.type === 2 ? 'money-income' : 'money-expense'">
                      {{ draft.type === 2 ? '+' : '-' }}¥{{ formatMoney(draft.amount) }}
                    </span>
                  </div>
                  <small>
                    {{ draft.billTime }} · {{ SOURCE_LABEL[draft.source] }}<template v-if="draft.remark"> · {{ draft.remark }}</template>
                  </small>
                </div>
                <span class="draft-receipt-status">{{ draftStatusLabel(draft.status) }}</span>
              </div>
            </template>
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

      <div v-if="pendingDrafts.length" class="draft-dock" aria-label="待确认草稿">
        <div class="draft-dock-head">
          <span><el-icon><MagicStick /></el-icon> 待确认草稿 <em>{{ pendingDrafts.length }}</em></span>
          <small>确认后才会入账</small>
        </div>
        <div class="draft-dock-list">
          <div v-for="draft in pendingDrafts" :key="draft.id" class="draft-dock-item">
            <span class="draft-dock-icon" :style="{ background: `${draftCategoryColor(draft)}1f` }">
              {{ draftCategoryIcon(draft) }}
            </span>
            <div class="draft-dock-main">
              <div class="draft-dock-line">
                <strong>{{ draftCategoryName(draft) }}</strong>
                <span :class="draft.type === 2 ? 'money-income' : 'money-expense'">
                  {{ draft.type === 2 ? '+' : '-' }}¥{{ formatMoney(draft.amount) }}
                </span>
              </div>
              <small>{{ draft.billTime }} · {{ SOURCE_LABEL[draft.source] }}<template v-if="draft.remark"> · {{ draft.remark }}</template></small>
            </div>
            <div class="draft-dock-actions">
              <el-button
                type="primary"
                size="small"
                round
                :icon="CircleCheck"
                :disabled="sending"
                @click="confirmDraft(draft)"
              >
                确认
              </el-button>
              <el-button
                size="small"
                circle
                :icon="Close"
                :disabled="sending"
                title="取消草稿"
                aria-label="取消草稿"
                @click="cancelDraft(draft)"
              />
            </div>
          </div>
        </div>
      </div>

      <div class="composer">
        <div v-if="dictating" class="record-status">
          <span
            class="record-dot"
            :class="{ active: dictationMicOn && !dictationStopping, processing: !dictationMicOn || dictationStopping }"
          ></span>
          <span v-if="!dictationReady && dictationMicOn">正在连接语音输入服务并缓冲语音…</span>
          <span v-else-if="!dictationReady">正在连接语音输入服务…</span>
          <span v-else-if="!dictationMicOn">正在开启麦克风，请稍候再说话…</span>
          <span v-else-if="dictationStopping">正在完成语音识别…</span>
          <span v-else-if="dictationPartial">正在识别：{{ dictationPartial }}</span>
          <span v-else>正在聆听语音输入…</span>
          <small v-if="dictationMicOn && !dictationStopping">再次点击麦克风结束</small>
        </div>

        <div class="composer-row">
          <el-tooltip :content="dictating ? '点击结束语音输入' : '语音输入'" placement="top">
            <el-button
              circle
              class="mic-btn"
              :class="{ recording: dictating }"
              :icon="Microphone"
              :disabled="sending"
              @click="toggleDictation"
            />
          </el-tooltip>

          <el-input
            v-model="input"
            class="composer-input"
            type="textarea"
            :autosize="{ minRows: 1, maxRows: 4 }"
            resize="none"
            placeholder="描述一笔收支，或向助手提问…"
            :disabled="dictating"
            @keydown.enter.exact.prevent="sendMessage()"
          />

          <el-button
            type="primary"
            class="send-btn"
            :icon="Promotion"
            :loading="sending"
            :disabled="!input.trim() || dictating"
            @click="sendMessage()"
          >
            发送
          </el-button>
        </div>

        <div class="composer-hint">
          <span>Enter 发送 · Shift + Enter 换行</span>
          <span>左下角麦克风为语音输入，右上角「实时语音」进入连续对话</span>
        </div>
      </div>
      </template>

      <div v-else class="voice-call" :class="`phase-${callPhase}`">
        <div ref="callTranscriptRef" class="call-transcript">
          <template v-for="msg in callHistory" :key="msg.id">
            <div class="call-line" :class="msg.role">
              <span class="call-role">{{ msg.role === 'user' ? '你' : '助手' }}</span>
              <div :class="{ 'call-reply': msg.role === 'assistant' }">
                <p>{{ msg.content }}</p>
                <template v-for="draft in msg.drafts" :key="draft.id">
                  <div v-if="draft.status !== 'pending'" class="call-draft-chip" :class="draft.status">
                    <span>
                      {{ callDraftStatusLabel(draft.status) }} · {{ draftCategoryIcon(draft) }}
                      {{ draftCategoryName(draft) }} · {{ draft.billTime }}
                    </span>
                    <strong :class="draft.type === 2 ? 'money-income' : 'money-expense'">
                      {{ draft.type === 2 ? '+' : '-' }}¥{{ formatMoney(draft.amount) }}
                    </strong>
                  </div>
                </template>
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
              <template v-if="!callReady">正在连接实时语音服务…</template>
              <template v-else-if="pttHolding">正在聆听，松开按钮结束并发送…</template>
              <template v-else-if="callHistory.length">按住下方麦克风继续说话，松开自动发送…</template>
              <template v-else>按住下方麦克风按钮开始说话…</template>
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
            </div>
          </div>
        </div>

        <div v-if="pendingDrafts.length" class="draft-dock in-call" aria-label="待确认草稿">
          <div class="draft-dock-head">
            <span><el-icon><MagicStick /></el-icon> 待确认草稿 <em>{{ pendingDrafts.length }}</em></span>
            <small>确认后才会入账</small>
          </div>
          <div class="draft-dock-list">
            <div v-for="draft in pendingDrafts" :key="draft.id" class="draft-dock-item">
              <span class="draft-dock-icon" :style="{ background: `${draftCategoryColor(draft)}1f` }">
                {{ draftCategoryIcon(draft) }}
              </span>
              <div class="draft-dock-main">
                <div class="draft-dock-line">
                  <strong>{{ draftCategoryName(draft) }}</strong>
                  <span :class="draft.type === 2 ? 'money-income' : 'money-expense'">
                    {{ draft.type === 2 ? '+' : '-' }}¥{{ formatMoney(draft.amount) }}
                  </span>
                </div>
                <small>{{ draft.billTime }} · {{ SOURCE_LABEL[draft.source] }}<template v-if="draft.remark"> · {{ draft.remark }}</template></small>
              </div>
              <div class="draft-dock-actions">
                <el-button
                  type="primary"
                  size="small"
                  round
                  :icon="CircleCheck"
                  :disabled="callPhase !== 'listening'"
                  @click="confirmVoiceDraft(draft)"
                >
                  确认
                </el-button>
                <el-button
                  size="small"
                  circle
                  :icon="Close"
                  :disabled="callPhase !== 'listening'"
                  title="取消草稿"
                  aria-label="取消草稿"
                  @click="cancelVoiceDraft(draft)"
                />
              </div>
            </div>
          </div>
        </div>

        <div class="ptt-area">
          <button
            type="button"
            class="ptt-button"
            :class="{ holding: pttHolding, preparing: callMicStarting }"
            :disabled="!callReady || callMicStarting"
            aria-label="按住说话"
            @pointerdown="onPttDown"
            @pointerup="releasePtt"
            @pointercancel="releasePtt"
            @contextmenu.prevent
          >
            <span
              class="ptt-spectrum"
              :class="{ active: callPhase === 'listening' || callPhase === 'speaking' }"
              aria-hidden="true"
            >
              <i
                v-for="n in 9"
                :key="n"
                :style="{
                  animationDelay: `${(n - 1) * 0.07}s`,
                  animationDuration: `${0.7 + (n % 4) * 0.08}s`,
                }"
              ></i>
            </span>
            <el-icon class="ptt-icon" :size="24"><Microphone /></el-icon>
          </button>
          <span class="ptt-label">
            {{
              !callReady
                ? '正在连接语音服务…'
                : callMicStarting
                  ? '正在开启麦克风…'
                  : pttHolding
                    ? '松开结束'
                    : callPhase === 'thinking' || callPhase === 'speaking'
                      ? '按住打断并说话'
                      : '按住说话'
            }}
          </span>
        </div>

      </div>
    </section>

  </div>
</template>

<style scoped>
.assistant-page {
  display: grid;
  grid-template-columns: minmax(0, 1fr);
  width: 100%;
  max-width: 840px;
  margin: 0 auto;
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

.history-more {
  display: flex;
  justify-content: center;
  margin-bottom: 14px;
}

.history-more button {
  border: 1px solid #dbe6ff;
  border-radius: 99px;
  padding: 5px 12px;
  background: #f5f8ff;
  color: #5576b8;
  font-size: 11px;
  cursor: pointer;
}

.history-more button:hover {
  background: #eaf1ff;
  color: #3b6ef6;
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

.draft-receipt {
  display: flex;
  align-items: center;
  gap: 8px;
  max-width: 100%;
  margin-top: 7px;
  padding: 7px 9px;
  border: 1px solid #d8e5ff;
  border-radius: 10px;
  background: #fff;
  box-shadow: 0 3px 10px rgba(59, 110, 246, 0.05);
}

.draft-receipt.confirmed {
  border-color: #c9eed8;
  background: #f8fdf9;
  box-shadow: none;
}

.draft-receipt.cancelled {
  opacity: 0.7;
  box-shadow: none;
}

.draft-receipt-icon {
  width: 28px;
  height: 28px;
  flex-shrink: 0;
  border-radius: 8px;
  display: grid;
  place-items: center;
  font-size: 15px;
}

.draft-receipt-main {
  flex: 1;
  min-width: 0;
}

.draft-receipt-line {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  font-size: 12px;
  color: #22324b;
}

.draft-receipt-line strong {
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.draft-receipt-line span {
  font-weight: 750;
  white-space: nowrap;
}

.draft-receipt-main small {
  display: block;
  margin-top: 1px;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  font-size: 10px;
  color: #8a98ab;
}

.draft-receipt-status {
  flex-shrink: 0;
  padding: 2px 6px;
  border-radius: 99px;
  background: #e8f8ef;
  color: #287a49;
  font-size: 10px;
}

.draft-receipt.cancelled .draft-receipt-status {
  background: #eef2f7;
  color: #7d8ea6;
}

.draft-dock {
  flex-shrink: 0;
  width: 100%;
  padding: 7px 14px 8px;
  border-top: 1px solid #e5eefb;
  background: linear-gradient(180deg, #f9fbff 0%, #f3f8ff 100%);
}

.draft-dock.in-call {
  width: min(680px, 100%);
  margin-top: 10px;
  border: 1px solid #e1eaf8;
  border-radius: 12px;
  box-shadow: 0 5px 16px rgba(23, 35, 59, 0.04);
}

.draft-dock-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  margin-bottom: 5px;
  font-size: 11px;
  color: #365b9e;
}

.draft-dock-head span {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  font-weight: 650;
}

.draft-dock-head em {
  font-style: normal;
  padding: 0 5px;
  border-radius: 99px;
  background: #e7f0ff;
  color: #3b6ef6;
  font-size: 10px;
}

.draft-dock-head small {
  font-size: 10px;
  color: #93a1b5;
}

.draft-dock-list {
  display: flex;
  flex-direction: column;
  gap: 5px;
  max-height: min(140px, 21dvh);
  overflow-y: auto;
  padding-right: 2px;
  scrollbar-width: thin;
}

.draft-dock-item {
  display: flex;
  align-items: center;
  gap: 8px;
  padding: 5px 7px;
  border: 1px solid #e1eaf8;
  border-radius: 9px;
  background: #fff;
}

.draft-dock-icon {
  width: 28px;
  height: 28px;
  flex-shrink: 0;
  border-radius: 8px;
  display: grid;
  place-items: center;
  font-size: 15px;
}

.draft-dock-main {
  flex: 1;
  min-width: 0;
}

.draft-dock-line {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  font-size: 12px;
  color: #22324b;
}

.draft-dock-line strong {
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  font-weight: 650;
}

.draft-dock-line span {
  font-weight: 750;
  white-space: nowrap;
}

.draft-dock-main small {
  display: block;
  margin-top: 1px;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  font-size: 10px;
  color: #8a98ab;
}

.draft-dock-actions {
  flex-shrink: 0;
  display: flex;
  align-items: center;
  gap: 5px;
}

.draft-dock-actions .el-button {
  height: 26px;
  margin-left: 0;
  padding: 0 9px;
  font-size: 11px;
}

.draft-dock-actions .el-button.is-circle {
  width: 26px;
  padding: 0;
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

.voice-call-exit {
  border-color: #f1d5d5;
  color: #d9534f;
  background: #fff5f5;
}

.voice-call-exit:hover:not(:disabled) {
  border-color: #eab3b3;
  color: #c0392b;
  background: #ffecec;
}

.ptt-area {
  flex-shrink: 0;
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: 5px;
  margin-top: 8px;
}

.ptt-button {
  position: relative;
  width: 70px;
  height: 70px;
  overflow: hidden;
  border: none;
  border-radius: 50%;
  display: flex;
  align-items: center;
  justify-content: center;
  color: #fff;
  background: linear-gradient(135deg, #3b6ef6, #38bdf8);
  box-shadow: 0 12px 26px rgba(59, 110, 246, 0.32);
  cursor: pointer;
  touch-action: none;
  user-select: none;
  -webkit-user-select: none;
  transition:
    transform 0.12s ease,
    box-shadow 0.12s ease,
    background 0.12s ease;
}

.ptt-button:hover:not(:disabled) {
  box-shadow: 0 14px 30px rgba(59, 110, 246, 0.4);
}

.ptt-button.holding,
.ptt-button:active:not(:disabled) {
  transform: scale(0.93);
  background: linear-gradient(135deg, #f59e0b, #f97316);
  box-shadow: 0 10px 24px rgba(245, 158, 11, 0.36);
}

.ptt-button.preparing {
  background: linear-gradient(135deg, #94a3b8, #cbd5e1);
  box-shadow: 0 10px 22px rgba(148, 163, 184, 0.3);
}

.phase-thinking .ptt-button:not(.holding):not(.preparing) {
  background: linear-gradient(135deg, #6366f1, #818cf8);
  box-shadow: 0 12px 26px rgba(99, 102, 241, 0.3);
}

.phase-speaking .ptt-button:not(.holding):not(.preparing) {
  background: linear-gradient(135deg, #0ea58f, #22c55e);
  box-shadow: 0 12px 26px rgba(22, 163, 74, 0.28);
}

.ptt-button:disabled {
  opacity: 0.68;
  cursor: not-allowed;
}

.ptt-icon {
  position: relative;
  z-index: 1;
  transform: translateY(-5px);
  filter: drop-shadow(0 2px 4px rgba(15, 23, 42, 0.18));
}

.ptt-spectrum {
  position: absolute;
  left: 50%;
  bottom: 9px;
  z-index: 0;
  display: flex;
  align-items: flex-end;
  justify-content: center;
  gap: 2px;
  height: 13px;
  transform: translateX(-50%);
  pointer-events: none;
}

.ptt-spectrum i {
  width: 2px;
  height: 3px;
  border-radius: 99px;
  background: rgba(255, 255, 255, 0.55);
}

.ptt-spectrum.active i {
  background: rgba(255, 255, 255, 0.92);
  animation: pttWave 0.75s ease-in-out infinite;
}

@keyframes pttWave {
  0%,
  100% {
    height: 3px;
    opacity: 0.55;
  }
  50% {
    height: 12px;
    opacity: 1;
  }
}

.ptt-label {
  font-size: 11px;
  color: #6e82a2;
}

/* ---------- 仿实时语音对话 ---------- */
.voice-call {
  flex: 1;
  min-height: 0;
  overflow-y: auto;
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  justify-content: safe center;
  padding: 14px 18px 10px;
  background:
    radial-gradient(circle at 50% 8%, rgba(59, 110, 246, 0.08), transparent 32%),
    linear-gradient(180deg, #f8fbff 0%, #f5f8fd 100%);
}

.call-transcript {
  flex: 1 1 120px;
  width: min(680px, 100%);
  min-height: 88px;
  max-height: min(420px, 52dvh);
  overflow-y: auto;
  margin-top: 0;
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

.call-draft-actions {
  flex-basis: 100%;
  display: flex;
  justify-content: flex-end;
  gap: 8px;
}

.call-draft-actions .el-button {
  margin-left: 0;
}

.call-draft-chip.confirmed {
  border-color: #bfe8cf;
  background: #f0fbf4;
  color: #287a49;
}

.call-draft-chip.cancelled {
  opacity: 0.65;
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

.voice-call.paused .ptt-spectrum i,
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

@media (min-width: 701px) {
  .voice-call {
    justify-content: center;
    justify-content: safe center;
    padding: 20px 28px 16px;
  }

  .call-transcript {
    flex: 0 0 auto;
    width: min(760px, 100%);
    height: clamp(220px, 34vh, 400px);
    min-height: 0;
    max-height: none;
  }

  .draft-dock.in-call {
    width: min(760px, 100%);
  }

  .ptt-area {
    margin-top: 12px;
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
    padding: 10px 10px 8px;
  }

  .call-transcript {
    margin-top: 0;
    padding: 10px;
    gap: 10px;
    max-height: min(420px, 55dvh);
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

  .ptt-area {
    margin-top: 6px;
    gap: 4px;
  }

  .ptt-button {
    width: 64px;
    height: 64px;
  }

  .ptt-icon {
    transform: translateY(-5px);
  }

  .ptt-spectrum {
    bottom: 8px;
  }

  .ptt-label {
    font-size: 10px;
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

  .draft-dock {
    padding: 6px 10px 7px;
  }

  .draft-dock.in-call {
    margin-top: 8px;
  }

  .draft-dock-head small {
    display: none;
  }

  .draft-dock-list {
    max-height: min(112px, 19dvh);
  }

  .draft-dock-item {
    padding: 4px 6px;
    gap: 6px;
  }

  .draft-dock-icon {
    width: 26px;
    height: 26px;
    font-size: 14px;
  }

  .draft-dock-actions .el-button {
    height: 24px;
    padding: 0 8px;
    font-size: 10px;
  }

  .draft-dock-actions .el-button.is-circle {
    width: 24px;
    padding: 0;
  }

  .msg-tools {
    gap: 8px;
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
