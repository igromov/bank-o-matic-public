<script setup lang="ts">
import { computed, shallowRef, watch } from 'vue'
import Dialog from 'primevue/dialog'
import Button from 'primevue/button'
import InputText from 'primevue/inputtext'
import InputNumber from 'primevue/inputnumber'
import Select from 'primevue/select'
import SelectButton from 'primevue/selectbutton'
import AutoComplete from 'primevue/autocomplete'
import DatePicker from 'primevue/datepicker'
import Message from 'primevue/message'
import { PLAN_KIND_LABELS, type AheadItem, type PlanKind, type PlanRequest } from '../../api/plans'
import { searchTransactions } from '../../api/transactions'
import { isoDate, parseIsoDate } from '../../utils/dates'
import { errorMessage } from '../../utils/errors'

/**
 * Создание и правка плана. Вид выбирается при создании и потом не меняется. Сумма — «начальная»:
 * её можно править в любой момент, остаток считается от неё.
 */
const props = defineProps<{
  /** null — создание. */
  plan: AheadItem | null
  /** Месяц `YYYY-MM`, предложенный новому плану. */
  defaultMonth: string
  saving?: boolean
}>()

const visible = defineModel<boolean>('visible', { required: true })
const emit = defineEmits<{ save: [request: PlanRequest] }>()

interface Merchant { name: string; key: string }

const kind = shallowRef<PlanKind>('ONCE')
const name = shallowRef('')
const amount = shallowRef<number | null>(null)
const month = shallowRef(props.defaultMonth)
const merchant = shallowRef<Merchant | string | null>(null)
const coveredUntil = shallowRef<Date | null>(null)
const error = shallowRef<string | null>(null)

const KIND_OPTIONS = (Object.keys(PLAN_KIND_LABELS) as PlanKind[]).map(k => ({ label: PLAN_KIND_LABELS[k], value: k }))

watch(visible, (open) => {
  if (!open) return
  error.value = null
  const p = props.plan
  kind.value = p?.kind ?? 'ONCE'
  name.value = p?.name ?? ''
  amount.value = p?.amount ?? null
  month.value = p?.kind === 'ONCE' ? p.month : props.defaultMonth
  merchant.value = p?.merchantKey ? { name: p.merchantKey, key: p.merchantKey } : null
  coveredUntil.value = p?.coveredManual && p.coveredUntil ? parseIsoDate(p.coveredUntil) : null
})

// ─── Месяц разовой траты: от прошлого до +14 ──────────────────────

function shift(ym: string, delta: number): string {
  const [y, m] = ym.split('-').map(Number)
  const d = new Date(y, m - 1 + delta, 1)
  return `${d.getFullYear()}-${String(d.getMonth() + 1).padStart(2, '0')}`
}

function monthTitle(ym: string): string {
  const [y, m] = ym.split('-').map(Number)
  const t = new Date(y, m - 1, 1).toLocaleString('ru', { month: 'long', year: 'numeric' }).replace(' г.', '')
  return t[0].toUpperCase() + t.slice(1)
}

const monthOptions = computed(() => {
  const now = new Date()
  const current = `${now.getFullYear()}-${String(now.getMonth() + 1).padStart(2, '0')}`
  const list = Array.from({ length: 16 }, (_, i) => shift(current, i - 1))
  if (!list.includes(month.value)) list.unshift(month.value)
  return list.map(m => ({ label: monthTitle(m), value: m }))
})

// ─── Получатель: поиск по операциям ──────────────────────────────

const suggestions = shallowRef<Merchant[]>([])

async function searchMerchants(event: { query: string }) {
  try {
    const response = await searchTransactions({ filters: { searchText: event.query }, limit: 60 })
    const seen = new Map<string, Merchant>()
    for (const row of response.rows) {
      if (row.merchantKey && row.merchant && !seen.has(row.merchantKey)) {
        seen.set(row.merchantKey, { name: row.merchant, key: row.merchantKey })
      }
    }
    suggestions.value = [...seen.values()]
  } catch {
    suggestions.value = []
  }
}

const merchantKey = computed(() => (merchant.value && typeof merchant.value !== 'string' ? merchant.value.key : null))

const needsMerchant = computed(() => kind.value === 'PREPAID')
const valid = computed(() =>
  name.value.trim().length > 0 && !!amount.value && amount.value > 0 && (!needsMerchant.value || !!merchantKey.value)
)

const amountLabel = computed(() => ({
  ONCE: 'Сумма (оценка)',
  MONTHLY: 'Сумма платежа',
  PREPAID: 'Цена в месяц'
}[kind.value]))

function submit() {
  if (!valid.value) {
    error.value = needsMerchant.value && !merchantKey.value
      ? 'Выберите получателя из списка — по нему узнаются пополнения'
      : 'Нужны название и сумма'
    return
  }
  try {
    emit('save', {
      kind: kind.value,
      name: name.value.trim(),
      month: kind.value === 'ONCE' ? month.value : null,
      amount: amount.value!,
      merchantKey: kind.value === 'ONCE' ? null : merchantKey.value,
      coveredUntil: kind.value === 'PREPAID' && coveredUntil.value ? isoDate(coveredUntil.value) : null
    })
  } catch (e) {
    error.value = errorMessage(e)
  }
}
</script>

<template>
  <Dialog
    v-model:visible="visible"
    modal
    :header="props.plan ? 'Изменить' : 'Новая запись «Впереди»'"
    :style="{ width: '460px' }"
    @keydown.enter.prevent="submit"
  >
    <div class="pe">
      <SelectButton
        v-if="!props.plan"
        v-model="kind"
        :options="KIND_OPTIONS"
        option-label="label"
        option-value="value"
        :allow-empty="false"
        size="small"
      />
      <p class="pe-hint">
        <template v-if="kind === 'ONCE'">Разовая трата месяца: ДР, путешествие, налог. Закрывается вручную, остаток уменьшают привязанные операции.</template>
        <template v-else-if="kind === 'MONTHLY'">Платёж каждый месяц: ЖКХ, связь. Месяц закрывается вручную, пока не отметите — висит неоплаченным.</template>
        <template v-else>Сервис, который оплачивается авансом раз в несколько месяцев. Знаем цену в месяц — считаем, на сколько хватит пополнений.</template>
      </p>

      <label class="pe-field">
        <span>Название</span>
        <InputText v-model="name" maxlength="100" :placeholder="kind === 'MONTHLY' ? 'ЖКХ' : kind === 'PREPAID' ? 'HIP-HOSTING' : 'ДР Юли'" autofocus />
      </label>

      <label class="pe-field">
        <span>{{ amountLabel }}</span>
        <InputNumber v-model="amount" :min="0.01" :min-fraction-digits="0" :max-fraction-digits="2" suffix=" ₽" locale="ru-RU" />
      </label>

      <label v-if="kind === 'ONCE'" class="pe-field">
        <span>Месяц</span>
        <Select v-model="month" :options="monthOptions" option-label="label" option-value="value" />
      </label>

      <label v-if="kind !== 'ONCE'" class="pe-field">
        <span>Получатель{{ kind === 'MONTHLY' ? ' (необязательно)' : '' }}</span>
        <AutoComplete
          v-model="merchant"
          :suggestions="suggestions"
          option-label="name"
          force-selection
          dropdown-mode="blank"
          placeholder="Начните вводить — найдём среди операций"
          @complete="searchMerchants"
        />
        <small class="pe-sub">
          {{ kind === 'PREPAID' ? 'Операции этого получателя считаются пополнениями.' : 'По нему покажем, сколько в месяце уже прошло.' }}
        </small>
      </label>

      <label v-if="kind === 'PREPAID'" class="pe-field">
        <span>Покрыто до (необязательно)</span>
        <DatePicker v-model="coveredUntil" show-button-bar date-format="dd.mm.yy" show-icon />
        <small class="pe-sub">Если задать, пополнения считаются только после сегодняшнего дня. Пусто — считаем по всей истории.</small>
      </label>

      <Message v-if="error" severity="error" :closable="false">{{ error }}</Message>
    </div>

    <template #footer>
      <Button label="Отмена" severity="secondary" text @click="visible = false" />
      <Button :label="props.plan ? 'Сохранить' : 'Добавить'" :loading="props.saving" @click="submit" />
    </template>
  </Dialog>
</template>

<style scoped>
.pe { display: flex; flex-direction: column; gap: var(--sp-3); }
.pe-hint { margin: 0; font-size: var(--fs-sm); color: var(--text-muted); }
.pe-field { display: flex; flex-direction: column; gap: 4px; font-size: var(--fs-sm); }
.pe-field > span { font-weight: 600; }
.pe-sub { color: var(--text-muted); font-size: var(--fs-xs); }
:deep(.p-autocomplete), :deep(.p-datepicker), :deep(.p-inputnumber), :deep(.p-select) { width: 100%; }
:deep(.p-autocomplete-input) { width: 100%; }
</style>
