<script setup>
import { onMounted, ref } from 'vue'

const statuses = {
  STANDARD: '标准工单',
  COMPLEX: '复杂工单',
}

function routeLabel(routing) {
  const label = statuses[routing.route]
  return routing.intakeStatus === 'NEEDS_INFORMATION' ? label + ' · 待补充' : label
}
const textFields = [
  ['orderNumber', '订单号'], ['serialNumber', '设备序列号'],
  ['deviceModel', '设备型号'], ['alarmCode', '报警码'],
]
const flags = [
  ['multipleCauses', '多个可能原因'],
  ['conflictingEvidence', '已有证据矛盾'],
  ['warrantyDispute', '存在保修争议'],
]
const draft = () => ({
  orderNumber: '', serialNumber: '', deviceModel: '', symptom: '',
  alarmCode: '', priorChecks: '', faultType: 'UNKNOWN',
  multipleCauses: false, conflictingEvidence: false, warrantyDispute: false,
})
const tickets = ref([])
const selected = ref(null)
const form = ref(draft())
const busy = ref(false)
const error = ref('')
const notice = ref('')

async function request(path = '', options = {}) {
  const response = await fetch('/api/tickets' + path, options)
  if (!response.ok) {
    const messages = {
      400: '工单字段有误，请检查后重试。',
      404: '找不到该工单。',
      409: '工单已更新。请刷新列表并重新打开工单。',
      503: '服务暂时无法保存工单，请重试。',
    }
    throw new Error(messages[response.status] ?? '工单服务请求失败。')
  }
  return response.json()
}

function select(ticket) {
  selected.value = ticket
  form.value = ticket ? { ...ticket.details } : draft()
  error.value = ''
  notice.value = ''
}

async function refresh() {
  busy.value = true
  error.value = ''
  try {
    tickets.value = await request()
  } catch (failure) {
    error.value = failure.message
  } finally {
    busy.value = false
  }
}

async function save() {
  busy.value = true
  error.value = ''
  notice.value = ''
  const ticket = selected.value
  try {
    const saved = await request(ticket ? '/' + ticket.id : '', {
      method: ticket ? 'PUT' : 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify(ticket ? { revision: ticket.revision, details: form.value } : form.value),
    })
    tickets.value = [saved, ...tickets.value.filter(item => item.id !== saved.id)]
    select(saved)
    notice.value = '已保存并完成分流。'
  } catch (failure) {
    error.value = failure.message
  } finally {
    busy.value = false
  }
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
      <button type="button" :disabled="busy" @click="select(null)">新建工单</button>
    </header>
    <div class="workspace">
      <aside aria-labelledby="list-title">
        <div class="section-heading">
          <h2 id="list-title">工单列表</h2>
          <button class="secondary" type="button" :disabled="busy" @click="refresh">刷新</button>
        </div>
        <p v-if="!tickets.length">暂无工单</p>
        <ul v-else>
          <li v-for="ticket in tickets" :key="ticket.id">
            <button type="button" class="ticket" :disabled="busy" :aria-pressed="selected?.id === ticket.id"
                    @click="select(ticket)">
              <strong>{{ ticket.details.deviceModel || '未填写设备型号' }}</strong>
              <span>{{ routeLabel(ticket.routing) }} · {{ ticket.id.slice(0, 8) }}</span>
              <span class="preview">{{ ticket.details.symptom || '未填写故障描述' }}</span>
            </button>
          </li>
        </ul>
      </aside>
      <section aria-labelledby="form-title">
        <h2 id="form-title">{{ selected ? '工单详情' : '新建工单' }}</h2>
        <div v-if="selected" class="routing" :data-route="selected.routing.route">
          <strong>{{ routeLabel(selected.routing) }}</strong>
          <p>{{ selected.routing.reason }}</p>
          <p v-if="selected.routing.missingFields.length">
            待补信息 · {{ selected.routing.missingFields.join('、') }}
          </p>
          <small>规则 {{ selected.routing.ruleId }} · 版本 {{ selected.routing.ruleVersion }}</small>
        </div>
        <form @submit.prevent="save">
          <fieldset :disabled="busy">
            <legend>设备与故障信息</legend>
            <div class="fields">
              <label v-for="[key, label] in textFields" :key="key">
                {{ label }}
                <input v-model="form[key]" maxlength="100">
              </label>
            </div>
            <p class="hint">订单号与设备序列号至少填写一项，可先保存后补录。</p>
            <label>故障描述<textarea v-model="form.symptom" rows="3" maxlength="4000"></textarea></label>
            <label>已尝试操作<textarea v-model="form.priorChecks" rows="2" maxlength="4000"></textarea></label>
            <label>故障类型
              <select v-model="form.faultType">
                <option value="UNKNOWN">待确认</option>
                <option value="BED_LEVELING">打印平台调平异常</option>
                <option value="OTHER">其他故障</option>
              </select>
            </label>
          </fieldset>
          <fieldset class="flags" :disabled="busy">
            <legend>需要进一步调查的情况</legend>
            <label v-for="[key, label] in flags" :key="key">
              <input v-model="form[key]" type="checkbox"> {{ label }}
            </label>
          </fieldset>
          <button type="submit" :disabled="busy">保存并分流</button>
          <p v-if="error" role="alert" class="error">{{ error }}</p>
          <p v-if="notice" role="status">{{ notice }}</p>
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
.error { color: #a22728; }
:focus-visible { outline: 2px solid #267e67; outline-offset: 2px; }
@media (max-width: 650px) {
  main { padding: 22px 12px; }
  .workspace, .fields { grid-template-columns: minmax(0, 1fr); }
  .heading { align-items: flex-start; flex-direction: column; }
}
</style>
