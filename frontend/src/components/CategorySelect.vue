<script setup lang="ts">
import { computed, onMounted, shallowRef, useTemplateRef, nextTick } from 'vue'
import Select from 'primevue/select'
import Checkbox from 'primevue/checkbox'
import type { Kind } from '../api/transactions'
import type { CategoryGroup } from '../api/categories'
import { fetchCategories, KIND_LABELS } from '../api/categories'

/**
 * Выбор категории: группы → категории с поиском. Вид операции следует из категории, поэтому
 * отдельного переключателя «трата/доход/перемещение» нет — группы подписаны видом.
 *
 * С [merchant] в панели появляется галочка «для всех операций получателя» — это и есть замена
 * правил: один раз сказал «Пекарня — фастфуд», и все его операции, прошлые и будущие, туда.
 */
const props = defineProps<{
  modelValue?: string | null
  /** Отображаемый получатель — для подписи галочки «запомнить». Нет получателя — нет галочки. */
  merchant?: string | null
  /** Только эти виды (сплит — только траты). */
  kinds?: Kind[]
  placeholder?: string
  /** Открыть список сразу при появлении (инлайн-правка в таблице). */
  autoOpen?: boolean
  size?: 'small' | 'large'
  disabled?: boolean
}>()

const emit = defineEmits<{
  select: [category: string, rememberMerchant: boolean]
  hide: []
}>()

const groups = shallowRef<CategoryGroup[]>([])
const remember = shallowRef(false)
const selectRef = useTemplateRef<{ show: () => void }>('select')

interface Option { label: string; value: string }
interface OptionGroup { label: string; kind: Kind; items: Option[] }

const options = computed<OptionGroup[]>(() =>
  groups.value
    .filter(g => !props.kinds || props.kinds.includes(g.kind))
    .map(g => ({
      label: g.kind === 'EXPENSE' ? g.name : `${g.name} · ${KIND_LABELS[g.kind].toLowerCase()}`,
      kind: g.kind,
      items: g.categories.map(c => ({ label: c, value: c }))
    }))
)

onMounted(async () => {
  try {
    groups.value = await fetchCategories()
  } catch {
    // без справочника селект просто пустой — ошибку покажет вызывающий при сохранении
  }
  if (props.autoOpen) {
    await nextTick()
    selectRef.value?.show()
  }
})

function onChange(value: string | null) {
  if (value) emit('select', value, remember.value && !!props.merchant)
}
</script>

<template>
  <Select
    ref="select"
    :model-value="props.modelValue ?? null"
    :options="options"
    option-label="label"
    option-value="value"
    option-group-label="label"
    option-group-children="items"
    filter
    filter-placeholder="Найти категорию…"
    :placeholder="props.placeholder ?? 'Категория'"
    :size="props.size"
    :disabled="props.disabled"
    scroll-height="320px"
    :overlay-style="{ minWidth: '280px' }"
    class="category-select"
    @update:model-value="onChange"
    @hide="emit('hide')"
  >
    <template #optiongroup="{ option }">
      <span class="group-label" :class="`kind-${option.kind.toLowerCase()}`">{{ option.label }}</span>
    </template>
    <template v-if="props.merchant" #footer>
      <label class="remember" @click.stop>
        <Checkbox v-model="remember" binary />
        <span>Для всех операций <b>{{ props.merchant }}</b></span>
      </label>
    </template>
  </Select>
</template>

<style scoped>
.category-select { width: 100%; }

.group-label {
  font-family: var(--font-ui);
  font-size: var(--fs-xs);
  font-weight: 700;
  color: var(--text-muted);
}
.group-label.kind-income { color: var(--credit); }
.group-label.kind-transfer { color: var(--accent); }

.remember {
  display: flex;
  align-items: center;
  gap: 8px;
  padding: 8px 12px;
  border-top: 1px solid var(--border);
  font-size: 12px;
  color: var(--text);
  cursor: pointer;
}
.remember b { font-weight: 600; }
</style>
