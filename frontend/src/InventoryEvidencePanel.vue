<script setup>
import { ref, watch } from 'vue'

const props = defineProps({ ticket: { type: Object, required: true } })
const opened = ref(false)
const busy = ref(false)
const error = ref('')
const attempts = ref([])
const proof = ref(null)
const partNumber = ref('')
const warehouseCode = ref('DEMO-SH-01')
let generation = 0

const warehouses = [
  { code: 'DEMO-SH-01', label: '上海演示仓' },
  { code: 'DEMO-SZ-01', label: '深圳演示仓' },
  { code: 'DEMO-HZ-01', label: '杭州演示仓（模拟超时）' },
]
const results = { FOUND: '已取得库存证据', NOT_FOUND: '查无匹配记录', FAILED: '查询失败' }
const formatTime = value => new Date(value).toLocaleString()

watch(() => [props.ticket.id, props.ticket.revision], () => {
  generation++
  opened.value = false
  busy.value = false
  error.value = ''
  attempts.value = []
  proof.value = null
  partNumber.value = ''
  warehouseCode.value = warehouses[0].code
}, { flush: 'sync' })

async function run(path, apply, options) {
  const active = generation
  busy.value = true
  error.value = ''
  try {
    const response = await fetch('/api/tickets/' + props.ticket.id + path, options)
    const body = await response.json().catch(() => null)
    if (!response.ok || !body) throw new Error(body?.message || '库存查询服务暂不可用。')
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
    run('/inventory-queries', history => { attempts.value = history })
  }
}

function lookup() {
  proof.value = null
  const body = { revision: props.ticket.revision, partNumber: partNumber.value.trim(), warehouseCode: warehouseCode.value }
  run('/inventory-queries', result => {
    attempts.value = [result, ...attempts.value].slice(0, 30)
    proof.value = result.stock ? result : null
  }, { method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify(body) })
}

function reopen(evidenceId) {
  proof.value = null
  run('/inventory-evidence/' + evidenceId, result => { proof.value = result })
}
</script>

<template>
  <section class="inventory-evidence" aria-labelledby="inventory-title">
    <div class="heading">
      <h2 id="inventory-title">配件库存</h2>
      <button type="button" :aria-expanded="opened" aria-controls="inventory-content" @click="toggle">
        {{ opened ? '收起配件库存' : '查看配件库存' }}
      </button>
    </div>
    <div v-if="opened" id="inventory-content">
      <p>已保存机型 {{ ticket.details.deviceModel || '未填写' }} · 工单第 {{ ticket.revision }} 版 · 演示库存</p>
      <form @submit.prevent="lookup">
        <label>配件编号<input v-model="partNumber" placeholder="DEMO-PRUSA-LOADCELL" maxlength="64" required :disabled="busy"></label>
        <label>仓库<select v-model="warehouseCode" :disabled="busy">
          <option v-for="warehouse in warehouses" :key="warehouse.code" :value="warehouse.code">{{ warehouse.label }}</option>
        </select></label>
        <button type="submit" :disabled="busy || !partNumber.trim() || !ticket.details.deviceModel">查询库存</button>
      </form>
      <p v-if="busy" role="status">正在读取库存证据…</p>
      <p v-if="error" role="alert" class="error">{{ error }}</p>
      <div v-if="proof" class="proof" aria-live="polite">
        <strong>{{ proof.stock.partName }} · 可用 {{ proof.stock.available }} 件</strong>
        <p>在库 {{ proof.stock.onHand }} 件 · 已预留 {{ proof.stock.reserved }} 件 · {{ proof.stock.deviceModel }}</p>
        <p>来源 {{ proof.sourceSystem }} · 源记录 {{ proof.stock.sourceRecordRef }}</p>
        <p>库存快照 {{ formatTime(proof.stock.observedAt) }} · 查询于 {{ formatTime(proof.queriedAt) }}</p>
        <p>证据编号 {{ proof.evidenceId }} · 工单第 {{ proof.ticketRevision }} 版</p>
      </div>
      <ol v-if="attempts.length" aria-label="库存查询历史">
        <li v-for="row in attempts" :key="row.queryId">
          <strong>{{ results[row.status] }}<template v-if="row.stock"> · 可用 {{ row.stock.available }} 件</template></strong>
          <p>{{ row.partNumber }} · {{ row.warehouseCode }} · {{ row.sourceSystem }} · {{ formatTime(row.queriedAt) }}</p>
          <p>工单第 {{ row.ticketRevision }} 版<template v-if="row.ticketRevision !== ticket.revision"> · 历史版本</template></p>
          <p v-if="row.status === 'NOT_FOUND'">请核对配件编号和工单机型。</p>
          <p v-if="row.retryable">库存系统超时，可重新查询。</p>
          <button v-if="row.evidenceId" type="button" :disabled="busy" @click="reopen(row.evidenceId)">查看库存证据</button>
        </li>
      </ol>
    </div>
  </section>
</template>

<style scoped>
.inventory-evidence { margin-top: 12px; padding: 12px; }
.heading { display: flex; justify-content: space-between; gap: 8px; margin-bottom: 4px; }
button { color: #18302d; background: white; border-color: #c2d4cf; }
li, .proof { margin: 8px 0; overflow-wrap: anywhere; }
.proof { padding: 10px; border: 1px solid #c2d4cf; border-radius: 8px; }
</style>
