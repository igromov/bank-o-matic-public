<script setup lang="ts">
import { computed } from 'vue'
import { useRoute } from 'vue-router'
import SpendingPace from '../components/trends/SpendingPace.vue'
import { validMonth } from '../utils/spendingPace'

const route = useRoute()
const month = computed(() => validMonth(route.query.month))
</script>

<template>
  <div class="page page-enter">
    <div class="page-inner trends-inner">
      <header class="page-head">
        <h1 class="page-title">Темп трат</h1>
        <span class="page-sub">Когда расходуется доход и что съедает запас</span>
      </header>
      <SpendingPace :month="month" />
    </div>
  </div>
</template>

<style scoped>
.trends-inner { max-width: 1600px; }
</style>
