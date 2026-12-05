<script setup lang="ts">
import { shallowRef, useTemplateRef } from 'vue'
import Button from 'primevue/button'
import Popover from 'primevue/popover'
import InputText from 'primevue/inputtext'
import InputNumber from 'primevue/inputnumber'
import {
  createPlan, fetchPlanOptions, linkTransactions, PLAN_KIND_LABELS,
  type PlanLinkResult, type PlanOption
} from '../../api/plans'
import { errorMessage } from '../../utils/errors'

/**
 * Кнопка «В план…»: выбор запланированной траты, к которой привяжутся операции, снятие тега и
 * быстрое создание разовой траты (месяц — по операциям). Используется в плавающей панели выбора
 * ленты и в панели операций карты трат — там, где пользователь «увидел плитку и вспомнил про ДР».
 */
const props = defineProps<{
  /** Операции для привязки (строки-сплиты сервер пропустит). */
  ids: number[]
  /** Месяц `YYYY-MM` для нового плана — месяц выбранных операций. */
  suggestMonth?: string
  /** Есть ли среди выбранных операции с тегом плана — тогда показываем «Убрать из плана». */
  hasPlanned?: boolean
  size?: 'small' | 'large'
}>()

const emit = defineEmits<{
  done: [planId: number | null, result: PlanLinkResult]
  error: [message: string]
}>()

const popover = useTemplateRef<InstanceType<typeof Popover>>('popover')
const options = shallowRef<PlanOption[]>([])
const loading = shallowRef(false)
const creating = shallowRef(false)
const newName = shallowRef('')
const newAmount = shallowRef<number | null>(null)

async function toggle(event: Event) {
  popover.value?.toggle(event)
  creating.value = false
  loading.value = true
  try {
    options.value = await fetchPlanOptions()
  } catch (e) {
    emit('error', errorMessage(e))
  } finally {
    loading.value = false
  }
}

async function link(planId: number | null) {
  try {
    const result = await linkTransactions(planId, props.ids)
    popover.value?.hide()
    emit('done', planId, result)
  } catch (e) {
    emit('error', errorMessage(e))
  }
}

async function createAndLink() {
  const name = newName.value.trim()
  if (!name || !newAmount.value || newAmount.value <= 0) return
  try {
    const created = await createPlan({ kind: 'ONCE', name, month: props.suggestMonth ?? null, amount: newAmount.value })
    newName.value = ''
    newAmount.value = null
    await link(created.id)
  } catch (e) {
    emit('error', errorMessage(e))
  }
}

function monthLabel(ym: string | null): string {
  if (!ym) return ''
  const [y, m] = ym.split('-').map(Number)
  return new Date(y, m - 1, 1).toLocaleString('ru', { month: 'short', year: '2-digit' }).replace(' г.', '')
}
</script>

<template>
  <Button
    icon="pi pi-flag"
    label="В план…"
    severity="secondary"
    text
    :size="props.size ?? 'small'"
    title="Привязать к запланированной трате (ДР, ЖКХ…)"
    @click="toggle"
  />
  <Popover ref="popover">
    <div class="plm">
      <p v-if="loading" class="plm-hint">Загрузка…</p>
      <template v-else>
        <p v-if="options.length === 0" class="plm-hint">Планов пока нет — создайте первый ниже.</p>
        <button v-for="o in options" :key="o.id" type="button" class="plm-row" @click="link(o.id)">
          <span class="tag tag--plan"><i class="pi pi-flag" /><span class="tag-text">{{ o.name }}</span></span>
          <span class="plm-meta">{{ o.kind === 'ONCE' ? monthLabel(o.month) : PLAN_KIND_LABELS[o.kind].toLowerCase() }}</span>
        </button>
        <button v-if="props.hasPlanned" type="button" class="plm-row plm-clear" @click="link(null)">
          <i class="pi pi-times" /> Убрать из плана
        </button>

        <div class="plm-sep" />
        <button v-if="!creating" type="button" class="plm-row plm-new" @click="creating = true">
          <i class="pi pi-plus" /> Новая разовая трата
        </button>
        <form v-else class="plm-form" @submit.prevent="createAndLink">
          <InputText v-model="newName" placeholder="Название: ДР Юли" size="small" maxlength="100" autofocus />
          <InputNumber v-model="newAmount" placeholder="Оценка, ₽" size="small" :min="1" :use-grouping="true" />
          <Button type="submit" label="Создать и привязать" size="small" :disabled="!newName.trim() || !newAmount" />
        </form>
      </template>
    </div>
  </Popover>
</template>

<style scoped>
.plm { display: flex; flex-direction: column; gap: 2px; min-width: 260px; max-width: 340px; }
.plm-hint { margin: 4px 8px; font-size: var(--fs-sm); color: var(--text-muted); }
.plm-row {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: var(--sp-3);
  padding: 6px 8px;
  border: none;
  border-radius: var(--radius-sm);
  background: none;
  font: inherit;
  font-size: var(--fs-sm);
  color: var(--text);
  text-align: left;
  cursor: pointer;
}
.plm-row:hover { background: var(--bg-subtle); }
.plm-meta { font-size: var(--fs-xs); color: var(--text-muted); white-space: nowrap; }
.plm-clear, .plm-new { justify-content: flex-start; gap: 6px; color: var(--text-muted); }
.plm-sep { height: 1px; margin: 4px 0; background: var(--border-soft); }
.plm-form { display: flex; flex-direction: column; gap: 6px; padding: 4px 8px 6px; }
</style>
