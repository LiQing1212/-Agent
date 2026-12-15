<script setup>
import { ref, watch } from 'vue'

const props = defineProps({ ticket: { type: Object, required: true } })
const opened = ref(false)
const busy = ref(false)
const error = ref('')
const searchText = ref('')
const attempts = ref([])
const evidence = ref(null)
let generation = 0

const results = { FOUND: '已找到适用资料', NOT_FOUND: '查无匹配资料', FAILED: '资料检索失败' }
const methods = { ALARM_CODE: '报警码匹配', BGE_M3_PGVECTOR: 'BGE-M3 语义检索', CATALOG_KEYWORD: '关键词匹配' }

watch(() => [props.ticket.id, props.ticket.revision], () => {
  generation++
  opened.value = false
  busy.value = false
  error.value = ''
  searchText.value = ''
  attempts.value = []
  evidence.value = null
}, { flush: 'sync' })

async function run(path, apply, options) {
  const active = generation
  busy.value = true
  error.value = ''
  try {
    const response = await fetch('/api/tickets/' + props.ticket.id + path, options)
    const body = await response.json().catch(() => null)
    if (!response.ok || !body) throw new Error(body?.message || '设备资料服务暂不可用。')
    if (active === generation) apply(body)
  } catch (failure) {
    if (active === generation) error.value = failure.message
  } finally {
    if (active === generation) busy.value = false
  }
}

function toggle() {
  opened.value = !opened.value
  if (opened.value && !busy.value) {
    run('/document-queries', history => { attempts.value = history })
  }
}

function search() {
  evidence.value = null
  const body = { revision: props.ticket.revision, searchText: searchText.value.trim() }
  run('/document-queries', result => {
    attempts.value = [result, ...attempts.value].slice(0, 30)
    evidence.value = result.evidenceId ? result : null
  }, { method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify(body) })
}

function reopen(evidenceId) {
  evidence.value = null
  run('/document-evidence/' + evidenceId, result => { evidence.value = result })
}
</script>

<template>
  <section class="device-documents" aria-labelledby="documents-title">
    <div class="heading">
      <h2 id="documents-title">设备资料</h2>
      <button type="button" :aria-expanded="opened" aria-controls="documents-content" @click="toggle">
        {{ opened ? '收起设备资料' : '查看设备资料' }}
      </button>
    </div>
    <div v-if="opened" id="documents-content">
      <p>已保存机型 {{ ticket.details.deviceModel || '未填写' }} · 工单第 {{ ticket.revision }} 版</p>
      <form @submit.prevent="search">
        <label>报警码或故障关键词
          <input v-model="searchText" placeholder="例如 26528 或负载传感器" maxlength="200" required :disabled="busy">
        </label>
        <button type="submit" :disabled="busy || !searchText.trim() || !ticket.details.deviceModel">检索资料</button>
      </form>
      <p v-if="busy" role="status">正在检索设备资料…</p>
      <p v-if="error" role="alert" class="error">{{ error }}</p>
      <div v-if="evidence" class="citations" aria-live="polite">
        <p>证据编号 {{ evidence.evidenceId }} · 工单第 {{ evidence.ticketRevision }} 版</p>
        <ul aria-label="资料引用">
          <li v-for="citation in evidence.citations" :key="citation.documentId">
            <strong>{{ citation.title }}</strong>
            <p>适用机型 {{ citation.applicableModel }} · 目录版本 {{ citation.version }}</p>
            <p>章节 {{ citation.section }} · 文档编号 {{ citation.documentId }}</p>
            <p>{{ citation.summary }}</p>
            <a :href="citation.sourceUrl" target="_blank" rel="noopener noreferrer">打开原文</a>
          </li>
        </ul>
      </div>
      <ol v-if="attempts.length" aria-label="资料查询历史">
        <li v-for="row in attempts" :key="row.queryId">
          <strong>{{ results[row.status] }}<template v-if="row.evidenceId"> · {{ row.citations.length }} 条</template></strong>
          <p>{{ row.searchText }} · {{ methods[row.retrievalMethod] }} · {{ new Date(row.queriedAt).toLocaleString() }}</p>
          <p>工单第 {{ row.ticketRevision }} 版<template v-if="row.ticketRevision !== ticket.revision"> · 历史版本</template></p>
          <p v-if="row.status === 'FAILED'">资料源暂不可用，可以重新检索。</p>
          <button v-if="row.evidenceId" type="button" :disabled="busy" @click="reopen(row.evidenceId)">回看资料引用</button>
        </li>
      </ol>
    </div>
  </section>
</template>

<style scoped>
.device-documents { margin-top: 12px; padding: 12px; }
.heading { display: flex; justify-content: space-between; gap: 8px; margin-bottom: 4px; }
button { color: #18302d; background: white; border-color: #c2d4cf; }
li, .citations { margin: 8px 0; overflow-wrap: anywhere; }
.citations { padding: 10px; border: 1px solid #c2d4cf; border-radius: 8px; }
</style>
