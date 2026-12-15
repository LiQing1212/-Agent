<script setup>
import { ref, watch } from 'vue'

const props = defineProps({ ticket: { type: Object, required: true } })
const opened = ref(false)
const busy = ref(false)
const error = ref('')
const attempts = ref([])
const detail = ref(null)
let generation = 0
const labels = { FOUND: '已取得证据', NOT_FOUND: '查无记录', AMBIGUOUS: '匹配多条', FAILED: '查询失败' }
const channels = { DEMO_DIRECT: '演示官网直营', DEMO_RESELLER: '演示授权经销' }

watch(() => [props.ticket.id, props.ticket.revision], () => {
  generation++
  opened.value = false
  busy.value = false
  error.value = ''
  attempts.value = []
  detail.value = null
})

async function request(path, options, apply) {
  if (busy.value) return
  const current = generation
  busy.value = true
  error.value = ''
  try {
    const response = await fetch('/api/tickets/' + props.ticket.id + path, options)
    const body = await response.json().catch(() => null)
    if (!response.ok || !body) {
      throw new Error(response.status === 409 ? '工单版本已更新，请重新打开工单后再查询。'
        : body?.message || '订单证据服务暂不可用。')
    }
    if (current === generation) apply(body)
  } catch (failure) {
    if (current === generation) error.value = failure.message
  } finally {
    if (current === generation) busy.value = false
  }
}

function toggle() {
  opened.value = !opened.value
  if (opened.value) request('/order-queries', {}, results => { attempts.value = results })
}

function lookup() {
  request('/order-queries', {
    method: 'POST', headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({ revision: props.ticket.revision }),
  }, query => {
    attempts.value = [query, ...attempts.value.filter(item => item.queryId !== query.queryId)].slice(0, 30)
    detail.value = null
  })
}

function openEvidence(evidenceId) {
  detail.value = null
  request('/order-evidence/' + evidenceId, {}, query => { detail.value = query })
}
</script>

<template>
  <section class="order-evidence" aria-labelledby="order-evidence-title">
    <div class="heading">
      <h2 id="order-evidence-title">订单证据</h2>
      <button type="button" :aria-expanded="opened" aria-controls="order-evidence-content" @click="toggle">
        {{ opened ? '收起订单证据' : '查看订单证据' }}
      </button>
    </div>
    <div v-if="opened" id="order-evidence-content">
      <p>使用已保存的订单号或设备序列号查询。当前来源为演示目录。</p>
      <button type="button" :disabled="busy" @click="lookup">查询订单并留证</button>
      <p v-if="error" role="alert" class="error">{{ error }}</p>
      <p v-if="busy" role="status">正在查询…</p>
      <p v-if="!error && !busy && !attempts.length">这张工单暂无订单查询记录。</p>
      <ol v-if="attempts.length">
        <li v-for="entry in attempts" :key="entry.queryId">
          <strong>{{ labels[entry.status] }}</strong> · 工单第 {{ entry.ticketRevision }} 版 ·
          {{ new Date(entry.queriedAt).toLocaleString() }}
          <span v-if="entry.ticketRevision !== ticket.revision">（历史版本）</span>
          <p v-if="entry.status === 'AMBIGUOUS'">匹配 {{ entry.matchedCount }} 条，请核对订单号后重查。</p>
          <p v-if="entry.status === 'FAILED'">演示数据源超时，请稍后重试。</p>
          <button v-if="entry.evidence" type="button" :disabled="busy"
                  @click="openEvidence(entry.evidence.evidenceId)">打开证据</button>
        </li>
      </ol>
      <div v-if="detail?.evidence" class="snapshot" aria-label="订单证据详情">
        <h3>当时的订单记录</h3>
        <dl>
          <dt>证据编号</dt><dd>{{ detail.evidence.evidenceId }}</dd>
          <dt>来源系统</dt><dd>{{ detail.sourceSystem }}</dd>
          <dt>来源记录标识</dt><dd>{{ detail.evidence.sourceRecordRef }}</dd>
          <dt>查询时间</dt><dd>{{ new Date(detail.queriedAt).toLocaleString() }}</dd>
          <dt>工单版本</dt><dd>{{ detail.ticketRevision }}</dd>
          <dt>订单号</dt><dd>{{ detail.evidence.snapshot.orderNumber }}</dd>
          <dt>设备序列号</dt><dd>{{ detail.evidence.snapshot.serialNumber }}</dd>
          <dt>设备型号</dt><dd>{{ detail.evidence.snapshot.model }}</dd>
          <dt>购买渠道</dt><dd>{{ channels[detail.evidence.snapshot.channel] }}</dd>
          <dt>交付日期</dt><dd>{{ detail.evidence.snapshot.deliveredOn }}</dd>
        </dl>
      </div>
    </div>
  </section>
</template>

<style scoped>
.order-evidence { margin-top: 12px; padding: 12px; }
.heading { display: flex; justify-content: space-between; gap: 8px; margin-bottom: 4px; }
button { color: #18302d; background: white; border-color: #c2d4cf; }
li { margin: 8px 0; }
li button { display: block; margin-top: 4px; }
.snapshot { background: #eef5f9; padding: 10px; border-radius: 8px; }
h3 { margin: 0; }
dl { display: grid; grid-template-columns: max-content minmax(0, 1fr); gap: 4px 12px; margin: 6px 0; }
dd { margin: 0; overflow-wrap: anywhere; }
</style>
