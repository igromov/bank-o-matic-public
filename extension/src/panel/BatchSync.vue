<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import type { PanelMessage } from '../types'

const props = defineProps<{
  banks: { id: string; label: string; detail: string; from: string; to: string; known: boolean }[]
  active: boolean
  finished: boolean
  busy: boolean
  writing: boolean
}>()
const emit = defineEmits<{ command: [message: PanelMessage] }>()
const savedSelection = ref<string[] | null>(null)
const ready = ref(false)
onMounted(async () => {
  const { selectedBanks } = await chrome.storage.local.get('selectedBanks')
  if (Array.isArray(selectedBanks)) savedSelection.value = selectedBanks
  ready.value = true
})
const selected = computed({
  get: () => savedSelection.value ?? props.banks.filter((b) => b.known).map((b) => b.id),
  set: (value: string[]) => {
    savedSelection.value = value
    void chrome.storage.local.set({ selectedBanks: value })
  },
})
const allSelected = computed(() => props.banks.every((bank) => selected.value.includes(bank.id)))
function toggleAll() {
  selected.value = allSelected.value ? [] : props.banks.map((bank) => bank.id)
}
function start() {
  emit('command', { type: 'start-batch', items: props.banks.filter((b) => selected.value.includes(b.id))
    .map((b) => ({ bankId: b.id, period: { from: b.from, to: b.to } })) })
}
</script>

<template>
  <section class="card">
    <div class="bank">Обновить банки</div>
    <template v-if="!active">
      <div v-if="finished" class="muted" role="status">Обновление завершено</div>
      <button class="link" :disabled="busy || !ready" @click="toggleAll">{{ allSelected ? 'Снять выбор' : 'Выбрать все' }}</button>
      <label v-for="bank in banks" :key="bank.id" class="bank-choice">
        <input v-model="selected" type="checkbox" :value="bank.id" :disabled="busy || !ready" />
        <span>{{ bank.label }}<small class="muted">{{ bank.detail }}</small></span>
      </label>
      <button class="primary" :disabled="busy || !ready || !selected.length" @click="start">Обновить выбранные банки</button>
    </template>
    <template v-else>
      <div class="muted">Войдите в банки, где нужен вход. Запись каждого банка доступна после предпросмотра.</div>
      <button class="link" :disabled="writing" @click="emit('command', { type: 'reset' })">Остановить обновление</button>
    </template>
  </section>
</template>

<style scoped>
.bank-choice { display: flex; align-items: flex-start; gap: 8px; }
.bank-choice small { display: block; }
</style>
