<script setup lang="ts">
import { computed, shallowRef, watch } from 'vue'
import Dialog from 'primevue/dialog'
import Button from 'primevue/button'
import DatePicker from 'primevue/datepicker'
import InputNumber from 'primevue/inputnumber'
import InputText from 'primevue/inputtext'
import Message from 'primevue/message'
import SelectButton from 'primevue/selectbutton'
import { updateDepositTerms, type Deposit, type DepositsResponse } from '../../api/deposits'
import { isoDate, parseIsoDate } from '../../utils/dates'
import { formatDate } from '../../utils/format'
import { errorMessage } from '../../utils/errors'

/**
 * Поправки к условиям вклада: окончание, ставка, начало срока, капитализация, заметка. Пустое поле —
 * как говорит банк, а без него — как видно по операциям. У накопительного — только ставка и заметка.
 */
const props = defineProps<{ deposit: Deposit | null }>()
const emit = defineEmits<{ close: []; saved: [DepositsResponse] }>()

const rate = shallowRef<number | null>(null)
const openedOn = shallowRef<Date | null>(null)
const endsOn = shallowRef<Date | null>(null)
const capitalization = shallowRef<'auto' | 'yes' | 'no'>('auto')
const note = shallowRef('')
const saving = shallowRef(false)
const error = shallowRef<string | null>(null)

const CAP_OPTIONS = [
  { label: 'Авто', value: 'auto' },
  { label: 'Да', value: 'yes' },
  { label: 'Нет', value: 'no' }
]

watch(() => props.deposit, d => {
  if (!d) return
  rate.value = d.manual.rate
  openedOn.value = d.manual.openedOn ? parseIsoDate(d.manual.openedOn) : null
  endsOn.value = d.manual.endsOn ? parseIsoDate(d.manual.endsOn) : null
  capitalization.value = d.manual.capitalization == null ? 'auto' : d.manual.capitalization ? 'yes' : 'no'
  note.value = d.manual.note ?? ''
  error.value = null
}, { immediate: true })

const visible = computed({
  get: () => props.deposit != null,
  set: v => { if (!v) emit('close') }
})

const isSaving = computed(() => props.deposit?.type === 'SAVING')
const bank = computed(() => props.deposit?.bank ?? null)

function pct(rate: number): string {
  return `${String(rate).replace('.', ',')} %`
}

/** Что будет, если поле оставить пустым: банк, иначе операции. */
const ratePlaceholder = computed(() => {
  const r = bank.value?.rate ?? props.deposit?.rateAuto
  return r != null ? String(r).replace('.', ',') : 'не видно'
})

const capAutoLabel = computed(() => {
  const auto = props.deposit?.capitalizationAuto
  return auto == null ? 'начислений не видно' : auto ? 'проценты приходят на вклад' : 'проценты уходят на другой счёт'
})

async function save() {
  const d = props.deposit
  if (!d) return
  saving.value = true
  error.value = null
  try {
    const response = await updateDepositTerms(d.accountId, {
      rate: rate.value,
      openedOn: openedOn.value ? isoDate(openedOn.value) : null,
      endsOn: endsOn.value ? isoDate(endsOn.value) : null,
      capitalization: capitalization.value === 'auto' ? null : capitalization.value === 'yes',
      note: note.value.trim() || null
    })
    emit('saved', response)
  } catch (e) {
    error.value = errorMessage(e)
  } finally {
    saving.value = false
  }
}
</script>

<template>
  <Dialog v-model:visible="visible" :header="deposit?.name" modal :style="{ width: '480px', maxWidth: '95vw' }">
    <div v-if="deposit" class="dt-body">
      <Message v-if="error" severity="error">{{ error }}</Message>

      <label v-if="!isSaving" class="dt-field">
        <span class="dt-label">Окончание срока</span>
        <DatePicker
          v-model="endsOn"
          date-format="dd.mm.yy"
          show-button-bar
          :placeholder="bank?.endsOn ? formatDate(bank.endsOn) : 'не указано'"
        />
        <span v-if="bank?.endsOn" class="dt-hint">От банка — {{ formatDate(bank.endsOn) }}. Пусто — как у банка.</span>
      </label>

      <label class="dt-field">
        <span class="dt-label">Ставка, % годовых</span>
        <InputNumber
          v-model="rate"
          :min-fraction-digits="0"
          :max-fraction-digits="3"
          :min="0"
          :max="100"
          locale="ru-RU"
          :placeholder="ratePlaceholder"
        />
        <span class="dt-hint">
          <template v-if="bank?.rate != null">От банка — {{ pct(bank.rate) }}.</template>
          <template v-if="deposit.rateAuto != null">По начислениям — {{ pct(deposit.rateAuto) }}.</template>
          <template v-else-if="bank?.rate == null && !isSaving">По операциям не видно: начислений на счёте нет.</template>
          Пусто — {{ bank?.rate != null ? 'как у банка' : isSaving ? 'ставка не задана' : 'как по начислениям' }}.
        </span>
      </label>

      <label v-if="!isSaving" class="dt-field">
        <span class="dt-label">Начало текущего срока</span>
        <DatePicker
          v-model="openedOn"
          date-format="dd.mm.yy"
          show-button-bar
          :placeholder="formatDate(bank?.openedOn ?? deposit.termStartAuto)"
        />
        <span class="dt-hint">
          <template v-if="bank?.openedOn">От банка — {{ formatDate(bank.openedOn) }}.</template>
          По операциям — {{ formatDate(deposit.termStartAuto) }} (открытие или смена ставки).
        </span>
      </label>

      <div v-if="!isSaving" class="dt-field">
        <span class="dt-label">Капитализация</span>
        <SelectButton v-model="capitalization" :options="CAP_OPTIONS" option-label="label" option-value="value" :allow-empty="false" />
        <span class="dt-hint">
          <template v-if="bank?.capitalization != null">От банка — {{ bank.capitalization ? 'да' : 'нет' }}.</template>
          По операциям — {{ capAutoLabel }}.
        </span>
      </div>

      <label class="dt-field">
        <span class="dt-label">Заметка</span>
        <InputText v-model="note" placeholder="например, «Смарт-вклад, пролонгация»" />
      </label>
    </div>

    <template #footer>
      <Button label="Отмена" text severity="secondary" @click="emit('close')" />
      <Button label="Сохранить" :loading="saving" @click="save" />
    </template>
  </Dialog>
</template>

<style scoped>
.dt-body { display: flex; flex-direction: column; gap: 14px; }
.dt-field { display: flex; flex-direction: column; gap: 5px; }
.dt-label {
  font-family: var(--font-ui);
  font-size: var(--fs-xs);
  font-weight: 600;
  color: var(--text-muted);
}
.dt-hint { font-size: 12px; color: var(--text-muted); }
</style>
