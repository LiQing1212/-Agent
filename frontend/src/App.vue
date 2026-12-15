<script setup>
import { computed, nextTick, onMounted, onUnmounted, ref, watch } from 'vue'
import OrderEvidencePanel from './OrderEvidencePanel.vue'
import WarrantyEvidencePanel from './WarrantyEvidencePanel.vue'
import InventoryEvidencePanel from './InventoryEvidencePanel.vue'
import DeviceDocumentPanel from './DeviceDocumentPanel.vue'
import InvestigationPanel from './InvestigationPanel.vue'

const statuses = {
  STANDARD: '标准工单',
  COMPLEX: '复杂工单',
}
const queues = {
  SAFETY_REVIEW: '紧急人工',
  WARRANTY_REVIEW: '人工核保',
  DATA_REVIEW: '资料核查',
  INVESTIGATION: '待调查',
  INTAKE: '资料补录',
  STANDARD_CHECK: '标准检查',
}
const missingLabels = {
  ORDER_OR_SERIAL: '订单号或设备序列号', MODEL: '设备型号', SYMPTOM: '故障描述',
  ALARM_CODE: '报警原始码', PRINT_STAGE: '发生阶段', PLATE_TYPE: '打印板',
  MATERIAL: '耗材', INVOICE_NUMBER: '原始发票号', WARRANTY_SERIAL: '设备序列号（核保）',
}
const missingTargets = {
  ORDER_OR_SERIAL: 'orderNumber', MODEL: 'deviceModel', SYMPTOM: 'symptom', ALARM_CODE: 'alarmCode',
  PRINT_STAGE: 'printStage', PLATE_TYPE: 'plateType', MATERIAL: 'material',
  INVOICE_NUMBER: 'invoiceNumber', WARRANTY_SERIAL: 'serialNumber',
  '订单号或设备序列号': 'orderNumber', '设备型号': 'deviceModel', '故障描述': 'symptom',
}
const nextActions = {
  ESCALATE_SAFETY: '转人工处理，暂停常规复测。',
  REVIEW_WARRANTY: '核查原始发票、设备信息及购买渠道。',
  VERIFY_CONFLICT: '复核原始报警、铭牌及工单资料。',
  INVESTIGATE: '交给售后技术人员继续核查。',
  SUPPLEMENT_DETAILS: '补录缺失资料后重新分流。',
  FOLLOW_DEMO_SOP: '查看演示规程并记录检查结果。',
}
const selectFields = [
  { key: 'printStage', label: '发生阶段', options: { UNKNOWN: '待确认', FIRST_LAYER: '首层', CALIBRATION: '校准', PRINTING: '打印中途' } },
  { key: 'plateType', label: '打印板', options: { UNKNOWN: '待确认', TEXTURED: '纹理钢板', SMOOTH_PEI: '光面 PEI', SATIN: '缎面钢板', OTHER: '其他' } },
  { key: 'alarmState', label: '报警状态', options: { UNKNOWN: '待核实', NONE_CONFIRMED: '已确认无报警', REPORTED: '有报警' } },
]

function routeLabel(routing) {
  const label = statuses[routing.route]
  return routing.intakeStatus === 'NEEDS_INFORMATION' ? label + ' · 待补充' : label
}
const textFields = [
  ['orderNumber', '订单号'], ['serialNumber', '设备序列号'],
  ['deviceModel', '设备型号（如 Prusa MK4S）'], ['alarmCode', '报警原始码'],
  ['material', '耗材'], ['invoiceNumber', '原始发票号'],
]
const flags = [
  ['multipleCauses', '多个可能原因'],
  ['conflictingEvidence', '已有证据矛盾'],
  ['warrantyDispute', '存在保修争议'],
  ['standardCheckRepeated', '完成标准检查后仍复现'],
]
const faultTypes = {
  UNKNOWN: '待确认', FIRST_LAYER_ADHESION: '首层附着差',
  BED_LEVELING: '打印平台调平异常', OTHER: '其他故障',
}
const safetyOptions = {
  UNKNOWN: '待核实', NO_SIGNAL_CONFIRMED: '已核对，未见安全信号',
  RISK_REPORTED: '已报告冒烟、火花或其他安全风险',
}
const fieldLabels = {
  ...Object.fromEntries(textFields), ...Object.fromEntries(flags),
  ...Object.fromEntries(selectFields.map(({ key, label }) => [key, label])),
  symptom: '故障描述', priorChecks: '已尝试操作', faultType: '故障类型', reportedSafety: '安全风险',
}
const optionLabels = {
  ...Object.fromEntries(selectFields.map(({ key, options }) => [key, options])),
  faultType: faultTypes, reportedSafety: safetyOptions,
}
const draft = () => ({
  orderNumber: '', serialNumber: '', deviceModel: '', symptom: '',
  alarmCode: '', priorChecks: '', faultType: 'UNKNOWN',
  multipleCauses: false, conflictingEvidence: false, warrantyDispute: false,
  printStage: 'UNKNOWN', plateType: 'UNKNOWN', alarmState: 'UNKNOWN',
  reportedSafety: 'UNKNOWN', material: '', invoiceNumber: '', standardCheckRepeated: false,
})
const tickets = ref([])
const queueFilter = ref('')
const listCursor = ref(null)
const listBusy = ref(false)
const listError = ref('')
let listRequest = 0
const selected = ref(null)
const form = ref(draft())
const busy = ref(false)
const error = ref('')
const notice = ref('')
const fieldErrors = ref({})
const revealedFields = ref([])
const versionConflict = ref(false)
const latestTicket = ref(null)
const choices = ref({})
const uncertainSave = ref(false)
let pendingSubmission
const history = ref(newHistory())

function newHistory() {
  return { open: false, loading: false, items: [], nextCursor: null, loaded: false, error: '' }
}

async function loadHistory() {
  if (!selected.value || history.value.loading) return
  const view = history.value
  view.open = true
  view.loading = true
  view.error = ''
  try {
    const params = new URLSearchParams({ limit: '10' })
    if (view.nextCursor) params.set('cursor', view.nextCursor)
    const page = await request('/' + selected.value.id + '/revisions?' + params)
    view.items.push(...page.items)
    view.nextCursor = page.nextCursor
    view.loaded = true
  } catch {
    view.error = '暂时无法读取分流历史，请重试。'
  } finally {
    view.loading = false
  }
}

function toggleHistory() {
  if (history.value.open) history.value.open = false
  else if (history.value.loaded || history.value.loading) history.value.open = true
  else loadHistory()
}

const revisionSources = { CREATED: '首次登记', EDITED: '补录或修改', LEGACY_IMPORT: '旧工单导入' }
const snapshotFields = ['orderNumber', 'serialNumber', 'deviceModel', 'symptom', 'faultType', 'printStage',
  'plateType', 'material', 'alarmState', 'alarmCode', 'invoiceNumber', 'reportedSafety', 'warrantyDispute',
  'conflictingEvidence', 'multipleCauses', 'standardCheckRepeated', 'priorChecks']

function detailsOf(ticket) {
  return { ...draft(), ...ticket?.details }
}

function comparable(value) {
  return typeof value === 'string' ? value.trim() : value
}

const hasChanges = computed(() => {
  const original = detailsOf(selected.value)
  return Object.keys(original).some(key => comparable(original[key]) !== comparable(form.value[key]))
})
const hasUnsavedWork = computed(() => hasChanges.value || uncertainSave.value)
const localMissing = computed(() => {
  const fields = []
  if (!form.value.orderNumber.trim() && !form.value.serialNumber.trim()) fields.push('ORDER_OR_SERIAL')
  if (!form.value.deviceModel.trim()) fields.push('MODEL')
  if (!form.value.symptom.trim()) fields.push('SYMPTOM')
  if (form.value.alarmState === 'REPORTED' && !form.value.alarmCode.trim()) fields.push('ALARM_CODE')
  if (form.value.faultType === 'FIRST_LAYER_ADHESION') {
    if (form.value.printStage === 'UNKNOWN') fields.push('PRINT_STAGE')
    if (form.value.plateType === 'UNKNOWN') fields.push('PLATE_TYPE')
    if (!form.value.material.trim()) fields.push('MATERIAL')
  }
  if (form.value.warrantyDispute && !form.value.invoiceNumber.trim()) fields.push('INVOICE_NUMBER')
  if (form.value.warrantyDispute && !form.value.serialNumber.trim()) fields.push('WARRANTY_SERIAL')
  return fields
})

const differences = computed(() => {
  if (!latestTicket.value) return []
  const original = detailsOf(selected.value)
  const latest = detailsOf(latestTicket.value)
  return Object.keys(original).flatMap(key => {
    const mine = comparable(form.value[key])
    const theirs = comparable(latest[key])
    const before = comparable(original[key])
    if (mine === theirs || (mine === before && theirs === before)) return []
    const locked = key === 'reportedSafety' && theirs === 'RISK_REPORTED'
    const bothChanged = mine !== before && theirs !== before
    return [{ key, mine, theirs, decision: locked || mine === before ? 'latest' : bothChanged ? null : 'mine' }]
  })
})
const canMerge = computed(() => differences.value.every(row => row.decision || choices.value[row.key]))

function displayField(key, value) {
  if (typeof value === 'boolean') return value ? '是' : '否'
  return optionLabels[key]?.[value] ?? (value || '未填写')
}

function showField(key) {
  if (revealedFields.value.includes(key) || fieldErrors.value[key]) return true
  if (key === 'alarmCode') return form.value.alarmState === 'REPORTED' || Boolean(form.value.alarmCode)
  if (key === 'invoiceNumber') return form.value.warrantyDispute || Boolean(form.value.invoiceNumber)
  if (key === 'plateType' || key === 'material') {
    return form.value.faultType === 'FIRST_LAYER_ADHESION' ||
      (key === 'plateType' ? form.value.plateType !== 'UNKNOWN' : Boolean(form.value.material))
  }
  return true
}

async function focusField(key) {
  if (!key) return
  if (!revealedFields.value.includes(key)) revealedFields.value.push(key)
  await nextTick()
  document.getElementById('ticket-' + key)?.focus()
}

function warnBeforeLeaving(event) {
  event.preventDefault()
  event.returnValue = ''
}

watch(hasUnsavedWork, pending => {
  if (pending) window.addEventListener('beforeunload', warnBeforeLeaving)
  else window.removeEventListener('beforeunload', warnBeforeLeaving)
})
onUnmounted(() => window.removeEventListener('beforeunload', warnBeforeLeaving))

async function request(path = '', options = {}) {
  const response = await fetch('/api/tickets' + path, options)
  if (!response.ok) {
    const messages = {
      400: '工单字段有误，请检查后重试。',
      404: '找不到该工单。',
      409: '有人更新了工单。你填写的内容已保留。',
      503: '服务暂时无法保存工单，请重试。',
    }
    const body = await response.json().catch(() => null)
    const error = new Error(body?.message ?? messages[response.status] ?? '工单服务请求失败。')
    error.status = response.status
    error.code = body?.code
    error.fieldErrors = body?.fieldErrors
    throw error
  }
  return response.json()
}

function select(ticket) {
  selected.value = ticket
  form.value = detailsOf(ticket)
  error.value = ''
  notice.value = ''
  fieldErrors.value = {}
  revealedFields.value = []
  versionConflict.value = false
  latestTicket.value = null
  choices.value = {}
  uncertainSave.value = false
  pendingSubmission = null
  history.value = newHistory()
}

function openTicket(ticket) {
  if (ticket && ticket.id === selected.value?.id) return
  if (hasUnsavedWork.value && !window.confirm('当前输入还未确认保存，仍要离开这张工单吗？')) return
  select(ticket)
}

async function refresh(append = false) {
  const requestId = ++listRequest
  listBusy.value = true
  listError.value = ''
  const params = new URLSearchParams({ limit: '20' })
  if (queueFilter.value === 'PENDING') params.set('intakeStatus', 'NEEDS_INFORMATION')
  else if (queueFilter.value) params.set('queue', queueFilter.value)
  if (append && listCursor.value) params.set('cursor', listCursor.value)
  try {
    const page = await request('?' + params)
    if (requestId !== listRequest) return
    tickets.value = append
      ? [...tickets.value, ...page.items.filter(row => !tickets.value.some(item => item.id === row.id))]
      : page.items
    listCursor.value = page.nextCursor
  } catch (failure) {
    if (requestId === listRequest) listError.value = failure.status ? failure.message : '无法刷新工单列表，请重试。'
  } finally {
    if (requestId === listRequest) listBusy.value = false
  }
}
watch(queueFilter, () => {
  tickets.value = []
  listCursor.value = null
  refresh()
})

async function readLatest() {
  if (!selected.value || busy.value) return
  busy.value = true
  error.value = ''
  try {
    latestTicket.value = await request('/' + selected.value.id)
    choices.value = {}
  } catch {
    error.value = '暂时无法读取最新版本，你填写的内容已保留。'
  } finally {
    busy.value = false
  }
}

function applyMerge() {
  if (!latestTicket.value || !canMerge.value) return
  const merged = detailsOf(latestTicket.value)
  for (const row of differences.value) {
    if ((row.decision ?? choices.value[row.key]) === 'mine') merged[row.key] = form.value[row.key]
  }
  select(latestTicket.value)
  form.value = merged
  notice.value = hasChanges.value ? '已合并到最新版本，请核对后再保存。' : '已载入最新版本，当前没有待保存的改动。'
}

function validate() {
  const limits = { ...Object.fromEntries(textFields.map(([key]) => [key, 100])), symptom: 4000, priorChecks: 4000 }
  fieldErrors.value = Object.fromEntries(Object.entries(limits).flatMap(([key, limit]) =>
    form.value[key].trim().length > limit ? [[key, '最多填写 ' + limit + ' 个字符。']] : [],
  ))
  return Object.keys(fieldErrors.value)[0]
}

async function save(retry = false) {
  if (busy.value || versionConflict.value || (uncertainSave.value && !retry)) return
  error.value = ''
  notice.value = ''
  if (!retry) {
    const invalidField = validate()
    if (invalidField) {
      await focusField(invalidField)
      return
    }
    const ticket = selected.value
    pendingSubmission = {
      key: crypto.randomUUID(),
      path: ticket ? '/' + ticket.id : '',
      method: ticket ? 'PUT' : 'POST',
      body: JSON.stringify(ticket ? { revision: ticket.revision, details: form.value } : form.value),
    }
  }
  busy.value = true
  let invalidField
  try {
    const saved = await request(pendingSubmission.path, {
      method: pendingSubmission.method,
      headers: { 'Content-Type': 'application/json', 'Idempotency-Key': pendingSubmission.key },
      body: pendingSubmission.body,
    })
    const wasHistoryOpen = history.value.open
    select(saved)
    notice.value = '已保存并完成分流。'
    refresh()
    if (wasHistoryOpen) loadHistory()
  } catch (failure) {
    if (selected.value && failure.status === 409 && failure.code === 'REVISION_CONFLICT') versionConflict.value = true
    if (failure.fieldErrors) {
      fieldErrors.value = failure.fieldErrors
      invalidField = Object.keys(failure.fieldErrors)[0]
    }
    uncertainSave.value = !failure.status || failure.status >= 500
    error.value = uncertainSave.value
      ? '暂时无法确认是否保存成功。可重试同一次保存，系统会识别已经处理过的提交。'
      : failure.message
  } finally {
    busy.value = false
    if (invalidField) await focusField(invalidField)
  }
}

const verificationLabels = {
  FOUND: '已匹配', NOT_FOUND: '查无记录', AMBIGUOUS: '匹配多条',
  UNAVAILABLE: '系统暂不可用', NOT_CHECKED: '未核验',
}

onMounted(refresh)
</script>

<template>
  <main>
    <header class="heading">
      <div>
        <h1>售后工单工作台</h1>
        <p>登记设备故障，补充工单信息并查看规则分流结果。</p>
      </div>
      <button type="button" :disabled="busy" @click="openTicket(null)">新建工单</button>
    </header>
    <div class="workspace">
      <aside aria-labelledby="list-title">
        <div class="section-heading">
          <h2 id="list-title">工单列表</h2>
          <button class="secondary" type="button" :disabled="busy || listBusy" @click="refresh()">刷新</button>
        </div>
        <label>队列筛选
          <select v-model="queueFilter">
            <option value="">全部队列</option>
            <option value="PENDING">所有待补充工单</option>
            <option v-for="(label, key) in queues" :key="key" :value="key">{{ label }}</option>
          </select>
        </label>
        <p v-if="listError" role="alert" class="error">{{ listError }}</p>
        <p v-if="listBusy" role="status">正在读取工单…</p>
        <p v-if="!tickets.length && !listBusy && !listError">暂无匹配工单</p>
        <ul v-if="tickets.length">
          <li v-for="ticket in tickets" :key="ticket.id">
            <button type="button" class="ticket" :disabled="busy" :aria-pressed="selected?.id === ticket.id"
                    @click="openTicket(ticket)">
              <strong>{{ ticket.details.deviceModel || '未填写设备型号' }}</strong>
              <span>{{ queues[ticket.routing.queue] }} · {{ routeLabel(ticket.routing) }} · {{ ticket.id.slice(0, 8) }}</span>
              <span class="preview">{{ ticket.details.symptom || '未填写故障描述' }}</span>
            </button>
          </li>
        </ul>
        <button v-if="listCursor" type="button" class="secondary" :disabled="listBusy" @click="refresh(true)">加载更多工单</button>
      </aside>
      <section aria-labelledby="form-title">
        <h2 id="form-title">{{ selected ? '工单详情' : '新建工单' }}</h2>
        <div v-if="selected" class="routing" :data-route="selected.routing.route">
          <strong>{{ routeLabel(selected.routing) }}</strong>
          <p v-if="selected.routing.queue">处理队列 · {{ queues[selected.routing.queue] }}</p>
          <p>{{ selected.routing.reason }}</p>
          <p v-if="selected.routing.nextAction">下一步 · {{ nextActions[selected.routing.nextAction] }}</p>
          <div v-if="selected.verification" class="verification">
            <p>订单核验 · {{ verificationLabels[selected.verification.order] }}</p>
            <p>设备序列号核验 · {{ verificationLabels[selected.verification.serial] }}</p>
            <p v-if="selected.verification.identifiersConflict" class="error">订单与设备序列号的归属不一致。</p>
            <p v-if="selected.verification.checkedAt" class="hint">{{ selected.verification.source === 'DEMO_DIRECTORY' ? '演示目录' : '核验来源' }} · {{ new Date(selected.verification.checkedAt).toLocaleString() }}</p>
          </div>
          <div v-if="selected.routing.missingFields.length" class="missing">
            <strong>上次保存时的待补信息</strong>
            <ul class="field-links">
              <li v-for="field in selected.routing.missingFields" :key="field">
                <button v-if="missingTargets[field]" type="button" class="secondary field-link"
                        :disabled="busy || Boolean(latestTicket)" @click="focusField(missingTargets[field])">
                  {{ missingLabels[field] ?? field }}
                </button>
                <span v-else>{{ missingLabels[field] ?? field }}</span>
              </li>
            </ul>
          </div>
          <small>规则 {{ selected.routing.ruleId }} · 版本 {{ selected.routing.ruleVersion }}</small>
          <p v-for="reference in selected.routing.references" :key="reference.id">
            {{ reference.type === 'DEMO_SOP' ? '演示规程' : '厂商资料' }} ·
            <a :href="reference.url" target="_blank" rel="noopener noreferrer">{{ reference.id }}</a>
          </p>
        </div>
        <OrderEvidencePanel v-if="selected" :ticket="selected" />
        <WarrantyEvidencePanel v-if="selected" :ticket="selected" />
        <InventoryEvidencePanel v-if="selected" :ticket="selected" />
        <DeviceDocumentPanel v-if="selected" :ticket="selected" />
        <InvestigationPanel v-if="selected" :ticket="selected" :missing-labels="missingLabels" :queue-labels="queues" />
        <section v-if="selected" class="history" aria-labelledby="history-title">
          <div class="section-heading">
            <h2 id="history-title">分流历史</h2>
            <button type="button" class="secondary" :aria-expanded="history.open"
                    aria-controls="history-content" @click="toggleHistory">
              {{ history.open ? '收起历史' : '查看历史' }}
            </button>
          </div>
          <div v-show="history.open" id="history-content">
            <p v-if="history.loading" role="status">正在读取分流历史…</p>
            <p v-if="history.error" role="alert" class="error">{{ history.error }}</p>
            <p v-if="history.loaded && !history.items.length" class="hint">暂无分流记录。</p>
            <ol class="history-list">
              <li v-for="entry in history.items" :key="entry.ticket.revision">
                <details>
                  <summary>
                    第 {{ entry.ticket.revision }} 版 · {{ revisionSources[entry.source] }} ·
                    {{ queues[entry.ticket.routing.queue] }} · {{ routeLabel(entry.ticket.routing) }}
                  </summary>
                  <p class="hint">{{ new Date(entry.recordedAt).toLocaleString() }}</p>
                  <p v-if="entry.source === 'LEGACY_IMPORT'" class="hint">保留旧版已有的判定。时间沿用原记录；更早的版本没有历史数据。</p>
                  <p>{{ entry.ticket.routing.reason }}</p>
                  <p>规则 {{ entry.ticket.routing.ruleId }} · 版本 {{ entry.ticket.routing.ruleVersion }}</p>
                  <p v-if="entry.ticket.verification?.checkedAt">
                    当时核验 · 订单{{ verificationLabels[entry.ticket.verification.order] }} · 序列号{{ verificationLabels[entry.ticket.verification.serial] }}
                  </p>
                  <p v-if="entry.ticket.routing.missingFields.length">
                    待补信息 · {{ entry.ticket.routing.missingFields.map(field => missingLabels[field] ?? field).join('、') }}
                  </p>
                  <dl>
                    <template v-for="key in snapshotFields" :key="key">
                      <dt>{{ fieldLabels[key] }}</dt>
                      <dd>{{ displayField(key, entry.ticket.details[key]) }}</dd>
                    </template>
                  </dl>
                </details>
              </li>
            </ol>
            <button v-if="history.error || history.nextCursor" type="button" class="secondary"
                    :disabled="history.loading" @click="loadHistory">{{ history.error ? '重试' : '加载更早版本' }}</button>
          </div>
        </section>
        <div v-if="versionConflict" class="compare" aria-label="版本对照">
          <strong>工单版本冲突</strong>
          <p v-if="!latestTicket">你的输入仍在表单中。读取最新版本后可逐项对照。</p>
          <button type="button" class="secondary" :disabled="busy" @click="readLatest">
            {{ latestTicket ? '重新读取最新版本' : '查看最新版本' }}
          </button>
          <template v-if="latestTicket">
            <p>你开始编辑的是第 {{ selected.revision }} 版，服务器当前是第 {{ latestTicket.revision }} 版。</p>
            <p v-if="!differences.length">两份内容一致。</p>
            <fieldset v-for="row in differences" :key="row.key" class="compare-row">
              <legend>{{ fieldLabels[row.key] }}</legend>
              <div class="fields">
                <div><small>你的输入</small><p class="compare-value">{{ displayField(row.key, row.mine) }}</p></div>
                <div><small>最新版本</small><p class="compare-value">{{ displayField(row.key, row.theirs) }}</p></div>
              </div>
              <p v-if="row.decision">{{ row.decision === 'mine' ? '保留你的修改' : '沿用最新版本' }}</p>
              <div v-else class="choices">
                <label><input v-model="choices[row.key]" type="radio" :name="'merge-' + row.key" value="mine"> 用我的输入</label>
                <label><input v-model="choices[row.key]" type="radio" :name="'merge-' + row.key" value="latest"> 用最新版本</label>
              </div>
            </fieldset>
            <button type="button" class="primary" :disabled="busy || !canMerge" @click="applyMerge">确认合并，继续编辑</button>
          </template>
        </div>
        <form novalidate @submit.prevent="save()">
          <fieldset :disabled="busy || uncertainSave || Boolean(latestTicket)">
            <legend>设备与故障信息</legend>
            <label>故障类型
              <select id="ticket-faultType" v-model="form.faultType">
                <option v-for="(label, key) in faultTypes" :key="key" :value="key">{{ label }}</option>
              </select>
            </label>
            <div class="fields">
              <template v-for="[key, label] in textFields" :key="key">
                <label v-if="showField(key)">
                  {{ label }}
                  <input :id="'ticket-' + key" v-model="form[key]" maxlength="100"
                         :aria-invalid="fieldErrors[key] ? 'true' : undefined"
                         :aria-describedby="fieldErrors[key] ? 'error-' + key : undefined"
                         @input="delete fieldErrors[key]">
                  <small v-if="fieldErrors[key]" :id="'error-' + key" class="error">{{ fieldErrors[key] }}</small>
                </label>
              </template>
              <template v-for="field in selectFields" :key="field.key">
                <label v-if="showField(field.key)">
                  {{ field.label }}
                  <select :id="'ticket-' + field.key" v-model="form[field.key]">
                    <option v-for="(label, key) in field.options" :key="key" :value="key">{{ label }}</option>
                  </select>
                </label>
              </template>
            </div>
            <p class="hint">订单号与设备序列号至少填写一项，可先保存后补录。</p>
            <label v-for="[key, rows] in [['symptom', 3], ['priorChecks', 2]]" :key="key">
              {{ fieldLabels[key] }}
              <textarea :id="'ticket-' + key" v-model="form[key]" :rows="rows" maxlength="4000"
                        :aria-invalid="fieldErrors[key] ? 'true' : undefined"
                        :aria-describedby="fieldErrors[key] ? 'error-' + key : undefined"
                        @input="delete fieldErrors[key]"></textarea>
              <small v-if="fieldErrors[key]" :id="'error-' + key" class="error">{{ fieldErrors[key] }}</small>
            </label>
          </fieldset>
          <fieldset class="flags" :disabled="busy || uncertainSave || Boolean(latestTicket)">
            <legend>需要进一步调查的情况</legend>
            <label class="safety-status">安全风险
              <select id="ticket-reportedSafety" v-model="form.reportedSafety" :disabled="selected?.details.reportedSafety === 'RISK_REPORTED'">
                <option v-for="(label, key) in safetyOptions" :key="key" :value="key">{{ label }}</option>
              </select>
            </label>
            <p v-if="selected?.details.reportedSafety === 'RISK_REPORTED'" class="hint">安全队列需由授权人员核查后解除。</p>
            <label v-for="[key, label] in flags" :key="key">
              <input v-model="form[key]" type="checkbox"> {{ label }}
            </label>
          </fieldset>
          <div v-if="localMissing.length" class="missing">
            <strong>当前还可补录</strong>
            <ul class="field-links">
              <li v-for="field in localMissing" :key="field">
                <button type="button" class="secondary field-link" :disabled="busy || Boolean(latestTicket)"
                        @click="focusField(missingTargets[field])">{{ missingLabels[field] }}</button>
              </li>
            </ul>
          </div>
          <button type="submit" :disabled="busy || versionConflict || uncertainSave">保存并分流</button>
          <p v-if="error" role="alert" class="error">{{ error }}</p>
          <p v-if="notice" role="status">{{ notice }}</p>
          <div v-if="uncertainSave" class="choices">
            <button type="button" class="secondary" :disabled="busy" @click="save(true)">重试同一次保存</button>
          </div>
        </form>
      </section>
    </div>
  </main>
</template>

<style>
:root { font: 16px/1.55 system-ui, "Microsoft YaHei", sans-serif; color: #18302d; background: #f2f6f5; }
* { box-sizing: border-box; }
body { margin: 0; }
main { max-width: 1120px; margin: auto; padding: 36px 20px; }
h1, h2 { margin: 0; line-height: 1.25; }
h2 { font-size: 1.2rem; }
p { margin: .5rem 0; }
.heading, .section-heading { display: flex; align-items: center; justify-content: space-between; gap: 16px; }
.heading { margin-bottom: 24px; }
.heading p, .hint { color: #4e625e; }
.workspace { display: grid; grid-template-columns: minmax(230px, 1fr) minmax(0, 2.25fr); gap: 20px; }
aside, section { padding: 22px; border: 1px solid #d7e3df; border-radius: 12px; background: #fff; }
ul { list-style: none; padding: 0; margin: 14px 0 0; display: grid; gap: 8px; }
button, input, select, textarea { font: inherit; }
button { background: #175e4f; color: #fff; border: 1px solid #175e4f; cursor: pointer; border-radius: 7px; padding: 8px 14px; }
button:disabled { opacity: .65; cursor: wait; }
.secondary, .ticket { color: #18302d; background: #fff; border-color: #c2d4cf; }
.ticket { text-align: left; width: 100%; display: grid; gap: 3px; }
.ticket[aria-pressed="true"] { background: #e9f6f0; border-color: #267e67; }
.ticket span, .hint { font-size: .875rem; }
.preview { overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.routing { background: #eef5f9; border: 1px solid #cddce8; border-radius: 8px; padding: 12px; margin-top: 14px; }
.routing[data-route="STANDARD"] { background: #eaf7ee; border-color: #b4ddbe; }
.routing[data-route="COMPLEX"] { background: #fff5e6; border-color: #efcf9c; }
fieldset { margin: 16px 0; padding: 12px; border: 1px solid #d7e3df; border-radius: 8px; min-width: 0; }
legend { font-weight: 600; padding: 0 5px; }
label { display: grid; gap: 4px; margin: 0 0 10px; }
.fields { display: grid; grid-template-columns: 1fr 1fr; gap: 0 12px; }
input:not([type="checkbox"]), select, textarea { width: 100%; padding: 7px 9px; border: 1px solid #9eb8af; border-radius: 6px; background: #fff; color: inherit; }
textarea { resize: vertical; }
.flags label { display: flex; gap: 8px; align-items: center; }
.missing { margin: 10px 0; }
.missing strong { font-size: .9rem; }
.field-links, .choices { display: flex; flex-wrap: wrap; align-items: center; gap: 6px; }
.field-links { margin: 5px 0; }
.field-link { font-size: .85rem; padding: 3px 8px; }
.compare { border: 1px solid #dfcfb0; background: #fffbf2; border-radius: 8px; padding: 12px; margin-top: 14px; }
.compare-row { background: #fff; margin: 10px 0; }
.compare-value { white-space: pre-wrap; overflow-wrap: anywhere; margin-top: 0; }
.choices { margin-top: 6px; }
.choices label { display: inline-flex; gap: 4px; margin: 0; }
.primary { font-weight: 650; }
.history { padding: 12px; margin-top: 12px; }
.history-list { padding-inline-start: 20px; }
.history-list details { padding-block: 5px; }
.history-list summary { cursor: pointer; }
.history-list dl { display: grid; grid-template-columns: max-content 1fr; gap: 4px 12px; }
.history-list dt { color: #4e625e; }
.history-list dd { margin: 0; white-space: pre-wrap; overflow-wrap: anywhere; }
[aria-invalid="true"] { outline: 1px solid #a22728; }
.error { color: #a22728; }
:focus-visible { outline: 2px solid #267e67; outline-offset: 2px; }
@media (max-width: 650px) {
  main { padding: 22px 12px; }
  .workspace, .fields { grid-template-columns: minmax(0, 1fr); }
  .heading { align-items: flex-start; flex-direction: column; }
}
</style>
