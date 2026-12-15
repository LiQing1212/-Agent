<script setup>
import { ref, watch } from 'vue'

const props = defineProps({ ticket: { type: Object, required: true } })
const opened = ref(false)
const busy = ref(false)
const error = ref('')
const orders = ref([])
const checks = ref([])
const orderEvidenceId = ref('')
const reportedOn = ref('')
let generation = 0

const decisions = { COVERED: '保修覆盖', NOT_COVERED: '超出保修期', NEEDS_REVIEW: '待人工核实' }
const reasons = {
  WITHIN_TERM: '报修日期在演示保修期内。', OUTSIDE_TERM: '报修日期已到或超过保修截止日。',
  ORDER_EVIDENCE_REQUIRED: '请先为当前工单版本查询并选定一条订单证据。',
  INVOICE_REQUIRED: '请补录并保存原始发票号，再重新查询订单证据。',
  INVOICE_MISMATCH: '发票号与演示订单不匹配。',
  WARRANTY_DISPUTE: '工单存在保修争议，需要人工核保。',
  NO_APPLICABLE_POLICY: '该订单未匹配本次演示保修条款。',
  REPORT_PRECEDES_DELIVERY: '报修日期早于交付日期，请核对日期。',
}

watch(() => [props.ticket.id, props.ticket.revision], () => {
  generation++
  opened.value = false
  busy.value = false
  error.value = ''
  orders.value = []
  checks.value = []
  orderEvidenceId.value = ''
  reportedOn.value = ''
})

async function fetchData(ticketId, path, options) {
  const response = await fetch('/api/tickets/' + ticketId + path, options)
  const body = await response.json().catch(() => null)
  if (!response.ok || !body) throw new Error(body?.message || '保修校验服务暂不可用。')
  return body
}

async function run(task, apply) {
  const request = generation
  const ticketId = props.ticket.id
  busy.value = true
  error.value = ''
  try {
    const value = await task(ticketId)
    if (request === generation) apply(value)
  } catch (failure) {
    if (request === generation) error.value = failure.message
  } finally {
    if (request === generation) busy.value = false
  }
}

function refresh() {
  run(id => Promise.all([fetchData(id, '/order-queries'), fetchData(id, '/warranty-checks')]),
    ([attempts, history]) => {
      orders.value = attempts.filter(row => row.ticketRevision === props.ticket.revision && row.evidence)
      checks.value = history
      if (!orders.value.some(row => row.evidence.evidenceId === orderEvidenceId.value)) {
        orderEvidenceId.value = orders.value[0]?.evidence.evidenceId ?? ''
      }
    })
}

function toggle() {
  opened.value = !opened.value
  if (opened.value && !busy.value) refresh()
}

function check() {
  if (!reportedOn.value) {
    error.value = '请先选择报修日期。'
    return
  }
  const body = { revision: props.ticket.revision, reportedOn: reportedOn.value }
  if (orderEvidenceId.value) body.orderEvidenceId = orderEvidenceId.value
  run(id => fetchData(id, '/warranty-checks', {
    method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify(body),
  }), result => { checks.value = [result, ...checks.value].slice(0, 30) })
}
</script>

<template>
  <section class="warranty-evidence" aria-labelledby="warranty-title">
    <div class="heading">
      <h2 id="warranty-title">保修校验</h2>
      <button type="button" :aria-expanded="opened" aria-controls="warranty-content" @click="toggle">
        {{ opened ? '收起保修校验' : '查看保修校验' }}
      </button>
    </div>
    <div v-if="opened" id="warranty-content">
      <p>按当前版本的订单证据、已保存发票号和报修日期校验。当前使用演示规则。</p>
      <label>当前版本订单证据
        <select v-model="orderEvidenceId" :disabled="busy">
          <option value="">未选择订单证据</option>
          <option v-for="row in orders" :key="row.evidence.evidenceId" :value="row.evidence.evidenceId">
            {{ row.evidence.sourceRecordRef }} · {{ new Date(row.queriedAt).toLocaleString() }}
          </option>
        </select>
      </label>
      <label>报修日期<input v-model="reportedOn" type="date" :disabled="busy"></label>
      <p>已保存发票号 · {{ ticket.details.invoiceNumber || '未填写' }}</p>
      <button type="button" :disabled="busy" @click="check">校验并保存结果</button>
      <button type="button" class="reload" :disabled="busy" @click="refresh">刷新订单证据</button>
      <p v-if="busy" role="status">正在处理保修信息…</p>
      <p v-if="error" role="alert" class="error">{{ error }}</p>
      <ol v-if="checks.length">
        <li v-for="row in checks" :key="row.checkId">
          <details :open="row.checkId === checks[0]?.checkId">
            <summary>{{ decisions[row.decision] }} · 工单第 {{ row.ticketRevision }} 版 · {{ row.reportedOn }}</summary>
            <p>{{ reasons[row.reasonCode] }}</p>
            <p>来源 · {{ row.sourceSystem }} · {{ new Date(row.checkedAt).toLocaleString() }}</p>
            <p v-if="row.evidenceId">证据编号 · {{ row.evidenceId }}</p>
            <p v-if="row.terms">权益记录 · {{ row.terms.entitlementRef }}</p>
            <p v-if="row.terms">政策 · {{ row.terms.policyCode }} v{{ row.terms.policyVersion }}</p>
            <p v-if="row.terms">保修期 · {{ row.terms.startsOn }} 至 {{ row.terms.expiresOnExclusive }}（截止日当天已过保）</p>
          </details>
        </li>
      </ol>
    </div>
  </section>
</template>

<style scoped>
.warranty-evidence { margin-top: 12px; padding: 12px; }
.heading { display: flex; justify-content: space-between; gap: 8px; margin-bottom: 4px; }
button { color: #18302d; background: white; border-color: #c2d4cf; }
.reload { margin-left: 6px; }
li { margin: 8px 0; overflow-wrap: anywhere; }
summary { cursor: pointer; }
</style>
