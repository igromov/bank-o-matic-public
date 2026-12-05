<script setup lang="ts">
import { computed, onMounted, shallowRef } from 'vue'
import Button from 'primevue/button'
import InputText from 'primevue/inputtext'
import Message from 'primevue/message'
import ProgressSpinner from 'primevue/progressspinner'
import { fetchMerchantRules, forgetMerchant, updateMerchantRule, KIND_LABELS, type MerchantRule } from '../api/categories'
import CategorySelect from '../components/CategorySelect.vue'
import HelpHint from '../components/HelpHint.vue'
import IconField from 'primevue/iconfield'
import InputIcon from 'primevue/inputicon'
import { formatAmountShort, formatDate } from '../utils/format'
import { errorMessage } from '../utils/errors'

/**
 * Запомненные получатели — замена правил v1: «Пекарня — всегда фастфуд». Создаются галочкой
 * «Для всех операций …» при смене категории; здесь их видно целиком, можно сменить категорию
 * или забыть (операции вернутся к категории банка).
 */
const rules = shallowRef<MerchantRule[]>([])
const loading = shallowRef(false)
const busy = shallowRef<string | null>(null)
const error = shallowRef<string | null>(null)
const search = shallowRef('')

async function load() {
  loading.value = true
  try {
    rules.value = await fetchMerchantRules()
  } catch (e) {
    error.value = errorMessage(e)
  } finally {
    loading.value = false
  }
}

onMounted(load)

const filtered = computed(() => {
  const q = search.value.trim().toLowerCase()
  if (!q) return rules.value
  return rules.value.filter(r => r.name.toLowerCase().includes(q) || (r.category ?? '').toLowerCase().includes(q))
})

async function changeCategory(rule: MerchantRule, category: string) {
  if (category === rule.category) return
  busy.value = rule.merchantKey
  error.value = null
  try {
    await updateMerchantRule(rule.merchantKey, category)
    await load()
  } catch (e) {
    error.value = errorMessage(e)
  } finally {
    busy.value = null
  }
}

async function forget(rule: MerchantRule) {
  busy.value = rule.merchantKey
  error.value = null
  try {
    await forgetMerchant(rule.merchantKey)
    rules.value = rules.value.filter(r => r.merchantKey !== rule.merchantKey)
  } catch (e) {
    error.value = errorMessage(e)
  } finally {
    busy.value = null
  }
}
</script>

<template>
  <div class="page page-enter">
   <div class="page-inner rules">
    <header class="page-head">
      <h1 class="page-title">Запомненные получатели</h1>
      <HelpHint>
        <p>Категория для всех операций получателя — сейчас и при следующих импортах.</p>
        <p>Запоминается галочкой «Для всех операций …» при смене категории в ленте или карточке.</p>
        <p>«Забыть» вернёт операциям категорию банка; правленные вручную операции не трогаются ни там, ни там.</p>
      </HelpHint>
      <div class="page-actions">
        <IconField class="rules-search">
          <InputIcon class="pi pi-search" />
          <InputText v-model="search" placeholder="Получатель или категория" fluid />
        </IconField>
      </div>
    </header>

    <Message v-if="error" severity="error" closable @close="error = null">{{ error }}</Message>

    <div v-if="loading && rules.length === 0" class="rules-center"><ProgressSpinner style="width: 32px; height: 32px" /></div>
    <p v-else-if="rules.length === 0" class="rules-empty">
      Пока ничего не запомнено. Откройте операцию, смените категорию и отметьте «Для всех операций …».
    </p>

    <div v-else class="rules-table">
      <div class="rules-row rules-row--head">
        <span>Получатель</span>
        <span>Категория</span>
        <span class="num">Операций</span>
        <span class="num">Сумма</span>
        <span class="num">Последняя</span>
        <span />
      </div>
      <div v-for="rule in filtered" :key="rule.merchantKey" class="rules-row" :class="{ busy: busy === rule.merchantKey }">
        <span class="rules-name" :title="rule.name">{{ rule.name }}</span>
        <span class="rules-cat">
          <CategorySelect
            :model-value="rule.category"
            size="small"
            :disabled="busy !== null"
            @select="(c: string) => changeCategory(rule, c)"
          />
          <span class="rules-kind">{{ KIND_LABELS[rule.kind] }}</span>
        </span>
        <span class="num">{{ rule.count }}</span>
        <span class="num mono">{{ formatAmountShort(rule.amount) }} ₽</span>
        <span class="num muted">{{ rule.lastDate ? formatDate(rule.lastDate) : '—' }}</span>
        <Button
          label="Забыть"
          text
          size="small"
          severity="secondary"
          :disabled="busy !== null"
          title="Операции вернутся к категории банка"
          @click="forget(rule)"
        />
      </div>
    </div>
   </div>
  </div>
</template>

<style scoped>
.rules { max-width: 1100px; }
.rules-search { width: 300px; }
.rules-center { display: flex; justify-content: center; padding: 40px 0; }
.rules-empty { font-size: var(--fs-base); color: var(--text-muted); padding: 24px 0; }

.rules-table {
  border: 1px solid var(--border);
  border-radius: var(--radius);
  background: var(--bg-surface);
}

.rules-row {
  display: grid;
  grid-template-columns: minmax(0, 1.2fr) minmax(0, 1.4fr) 80px 110px 100px 90px;
  align-items: center;
  gap: var(--sp-3);
  min-height: 48px;
  padding: 6px var(--sp-4);
  border-bottom: 1px solid var(--border-soft);
  font-size: var(--fs-sm);
}
.rules-row:last-child { border-bottom: none; }
.rules-row.busy { opacity: 0.5; }

.rules-row--head {
  min-height: 36px;
  font-size: var(--fs-xs);
  font-weight: 500;
  color: var(--text-muted);
  border-bottom-color: var(--border);
}

.rules-name { overflow: hidden; text-overflow: ellipsis; white-space: nowrap; font-weight: 500; font-size: var(--fs-base); }
.rules-cat { display: flex; align-items: center; gap: 8px; min-width: 0; }
.rules-kind { font-size: var(--fs-xs); color: var(--text-muted); white-space: nowrap; }
.num { text-align: right; font-variant-numeric: tabular-nums; }
.mono { font-variant-numeric: tabular-nums; }
.muted { color: var(--text-muted); }
</style>
