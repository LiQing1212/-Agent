<script setup>
import { computed, onUnmounted, ref, watch } from 'vue'

const props = defineProps({
  ticket: { type: Object, required: true },
  missingLabels: { type: Object, required: true },
  queueLabels: { type: Object, required: true },
})

const opened = ref(false)
const busy = ref(false)
const loaded = ref(false)
const error = ref('')
const investigation = ref(null)
const task = ref(null)
const evidenceEnabled = ref(false)
const evidenceReview = ref(null)
const reportedOn = ref('')
const partNumber = ref('')
const warehouseCode = ref('')
let generation = 0
let timer

const statuses = {
  WAITING_FOR_INPUT: '等待补录',
  READY_FOR_INVESTIGATION: '资料齐全，待技术调查',
  IN_PROGRESS: '有步骤待恢复',
  MANUAL_REVIEW: '等待人工复核',
  STANDARD_FLOW: '已转标准处理',
}
const taskStatuses = {
  QUEUED: '任务已排队',
  RUNNING: '后台正在处理',
  FAILED: '后台任务失败，可重新提交',
  SUPERSEDED: '任务已被更新的工单版本替代',
}
const reviewStatuses = { COLLECTING: '正在自动取证', COLLECTED: '已完成取证', NEEDS_EVIDENCE: '仍需补证', FAILED: '自动取证失败' }
const evidenceTools = {
  lookup_order: { label: '订单', path: 'order-evidence' },
  check_warranty: { label: '保修', path: 'warranty-evidence' },
  read_part_inventory: { label: '配件库存', path: 'inventory-evidence' },
  search_device_documents: { label: '设备资料', path: 'document-evidence' },
}
const evidenceStatuses = {
  FOUND: '已找到证据', NOT_FOUND: '查无结果', AMBIGUOUS: '匹配多条', FAILED: '查询失败',
  COVERED: '保修覆盖', NOT_COVERED: '超出保修期', NEEDS_REVIEW: '待人工核保', REJECTED: '工具拒绝',
}
const evidenceGaps = {
  REPORT_DATE_REQUIRED: '补充报修日期',
  PART_AND_WAREHOUSE_REQUIRED: '补充配件编号和仓库编号',
  MCP_TICKET_NOT_GRANTED: '这张工单尚未授予 MCP 工具访问',
  ROUND_LIMIT_REACHED: '达到本次自动调查轮数上限',
  AGENT_RUN_FAILED: '模型运行失败，可查看任务状态',
  lookup_order: '核对订单或设备标识',
  check_warranty: '继续核对保修条款',
  read_part_inventory: '继续核对配件库存',
  search_device_documents: '继续核对适用的设备资料',
}
const taskActive = computed(() => task.value && ['QUEUED', 'RUNNING'].includes(task.value.status))
const currentTask = computed(() => task.value?.ticketRevision === props.ticket.revision)
const hasNewVersion = computed(() => investigation.value && investigation.value.ticketRevision < props.ticket.revision)
const canAdvance = computed(() => {
  if (!loaded.value || (currentTask.value && taskActive.value)) return false
  if (currentTask.value && task.value.status === 'FAILED') return true
  if (investigation.value) return hasNewVersion.value || investigation.value.status === 'IN_PROGRESS'
  return props.ticket.routing.route === 'COMPLEX'
})
const advanceLabel = computed(() => {
  if (currentTask.value && task.value.status === 'FAILED') return '重试后台任务'
  return investigation.value ? '继续原调查' : '启动调查'
})

watch(() => [props.ticket.id, props.ticket.revision], ([id], [previousId]) => {
  clearTimeout(timer)
  generation++
  busy.value = false
  loaded.value = false
  error.value = ''
  investigation.value = null
  task.value = null
  evidenceEnabled.value = false
  evidenceReview.value = null
  if (id !== previousId) {
    opened.value = false
    reportedOn.value = ''
    partNumber.value = ''
    warehouseCode.value = ''
  }
  if (opened.value) load()
}, { flush: 'sync' })

onUnmounted(() => {
  generation++
  clearTimeout(timer)
})

async function request(options) {
  clearTimeout(timer)
  const active = generation
  busy.value = true
  error.value = ''
  try {
    const response = await fetch('/api/tickets/' + props.ticket.id + '/investigation', options)
    const body = await response.json()
    if (!response.ok) throw new Error(body?.message || '调查服务暂不可用。')
    if (active === generation) {
      loaded.value = true
      investigation.value = body?.investigationId ? body : null
      task.value = body?.task ?? null
      evidenceEnabled.value = Boolean(body?.evidenceEnabled)
      evidenceReview.value = body?.evidenceReview ?? null
    }
  } catch (failure) {
    if (active === generation) error.value = failure.message || '调查服务暂不可用。'
  } finally {
    if (active === generation) {
      busy.value = false
      if (opened.value && taskActive.value) timer = setTimeout(load, 2000)
    }
  }
}

function load() {
  return request()
}

function toggle() {
  opened.value = !opened.value
  if (!opened.value) clearTimeout(timer)
  if (opened.value && !busy.value) load()
}

function advance() {
  if (Boolean(partNumber.value.trim()) !== Boolean(warehouseCode.value.trim())) {
    error.value = '请同时填写配件编号和仓库编号。'
    return
  }
  const input = { revision: props.ticket.revision }
  if (evidenceEnabled.value) {
    input.reportedOn = reportedOn.value || null
    input.partNumber = partNumber.value.trim() || null
    input.warehouseCode = warehouseCode.value.trim() || null
  }
  request({
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify(input),
  })
}
</script>

<template>
  <section class="investigation" aria-labelledby="investigation-title">
    <div class="heading">
      <h2 id="investigation-title">调查进度</h2>
      <button type="button" :aria-expanded="opened" aria-controls="investigation-content" @click="toggle">
        {{ opened ? '收起调查' : '查看调查' }}
      </button>
    </div>
    <div v-if="opened" id="investigation-content">
      <p v-if="busy" role="status">正在读取调查进度…</p>
      <p v-if="error" role="alert" class="error">{{ error }}</p>
      <p v-if="task && taskStatuses[task.status]" aria-live="polite" class="task-progress">
        {{ taskStatuses[task.status] }} · 工单第 {{ task.ticketRevision }} 版
        <template v-if="task.status === 'QUEUED' && task.failureCount"> · 等待后台重试</template>
      </p>
      <div v-if="investigation" class="investigation-state" aria-live="polite">
        <strong>{{ statuses[investigation.status] }}</strong>
        <p>调查编号 {{ investigation.investigationId }}</p>
        <p>调查依据工单第 {{ investigation.ticketRevision }} 版 · {{ queueLabels[investigation.queue] }}</p>
        <p v-if="hasNewVersion">当前工单已保存到第 {{ ticket.revision }} 版，可以继续原调查。</p>
        <template v-else-if="investigation.missingFields.length">
          <p>待补资料</p>
          <ul>
            <li v-for="field in investigation.missingFields" :key="field">{{ missingLabels[field] ?? field }}</li>
          </ul>
          <p v-if="investigation.status === 'WAITING_FOR_INPUT'">在下方工单表单补录并保存后，再继续调查。</p>
        </template>
      </div>
      <p v-else-if="loaded && !task">{{ ticket.routing.route === 'STANDARD' ? '这张工单按标准流程处理。' : '尚未启动调查。' }}</p>
      <div v-if="evidenceReview" class="agent-evidence" aria-live="polite">
        <h3>自动取证</h3>
        <p>{{ reviewStatuses[evidenceReview.status] }} · 工单第 {{ evidenceReview.ticketRevision }} 版</p>
        <p v-if="evidenceReview.ticketRevision !== ticket.revision">历史版本的取证记录，请以当前工单重新核查。</p>
        <ul v-if="evidenceReview.calls.length">
          <li v-for="(call, index) in evidenceReview.calls" :key="index">
            {{ evidenceTools[call.tool]?.label }} · {{ evidenceStatuses[call.status] ?? call.status }}
            <template v-if="call.available != null"> · 可用 {{ call.available }} 件</template>
            <a v-if="call.evidenceId && evidenceTools[call.tool]"
              :href="'/api/tickets/' + ticket.id + '/' + evidenceTools[call.tool].path + '/' + call.evidenceId"
              target="_blank" rel="noopener noreferrer">打开证据</a>
          </li>
        </ul>
        <p v-if="evidenceReview.gaps?.length">待核实 · {{ evidenceReview.gaps.map(gap => evidenceGaps[gap] ?? gap).join('、') }}</p>
        <p v-if="evidenceReview.notes">模型调查备注 · {{ evidenceReview.notes }}</p>
      </div>
      <fieldset v-if="canAdvance && evidenceEnabled && task?.status !== 'FAILED'">
        <legend>自动取证补充信息</legend>
        <label>报修日期<input v-model="reportedOn" type="date" :disabled="busy"></label>
        <label>配件编号<input v-model="partNumber" maxlength="64" :disabled="busy"></label>
        <label>仓库编号<input v-model="warehouseCode" maxlength="64" :disabled="busy"></label>
      </fieldset>
      <button v-if="canAdvance" type="button" :disabled="busy" @click="advance">
        {{ advanceLabel }}
      </button>
      <button type="button" :disabled="busy" @click="load">刷新进度</button>
    </div>
  </section>
</template>

<style scoped>
.investigation { margin-top: 12px; padding: 12px; }
.heading { display: flex; justify-content: space-between; gap: 8px; margin-bottom: 4px; }
.investigation-state { overflow-wrap: anywhere; }
button { color: #18302d; background: white; border-color: #c2d4cf; margin-right: 6px; }
</style>
