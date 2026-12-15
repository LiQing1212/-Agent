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
  if (id !== previousId) opened.value = false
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
  request({
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({ revision: props.ticket.revision }),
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
