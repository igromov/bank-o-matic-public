<script setup lang="ts">
import { useRoute } from 'vue-router'
import { RouterView, RouterLink } from 'vue-router'
import TransactionDetailsDialog from './components/transactions/TransactionDetailsDialog.vue'

const route = useRoute()

/** Основное — то, ради чего приложение открывают; служебное — справа, тише. */
const NAV = [
  { to: '/overview', label: 'Обзор' },
  { to: '/transactions', label: 'Операции' },
  { to: '/heatmap', label: 'Карта трат' },
  { to: '/trends', label: 'Темп трат' },
  { to: '/deposits', label: 'Вклады' },
  { to: '/accounts', label: 'Счета' }
]
</script>

<template>
  <div class="app">
    <header class="app-header">
      <!-- «o» посередине — монетка: единственная деталь логотипа в акцентном цвете. -->
      <RouterLink to="/overview" class="app-logo" aria-label="bank-o-matic">
        bank<span class="logo-dash">-</span><span class="logo-coin" aria-hidden="true" /><span class="logo-dash">-</span>matic
      </RouterLink>
      <nav class="app-nav">
        <RouterLink
          v-for="item in NAV"
          :key="item.to"
          :to="item.to"
          class="nav-link"
          :class="{ active: route.path === item.to }"
        >{{ item.label }}</RouterLink>
      </nav>
      <div class="app-tools">
        <RouterLink
          to="/merchants"
          class="tool-link"
          :class="{ active: route.path === '/merchants' }"
          title="Запомненные получатели"
        ><i class="pi pi-bookmark" />Получатели</RouterLink>
        <RouterLink
          to="/upload"
          class="tool-link tool-upload"
          :class="{ active: route.path === '/upload' }"
        ><i class="pi pi-upload" />Загрузить</RouterLink>
      </div>
    </header>
    <main class="app-main">
      <RouterView />
    </main>
    <TransactionDetailsDialog />
  </div>
</template>

<style>
:root {
  --palette-coffee900: #1c1814;
  --palette-coffee700: #4a4239;
  --palette-coffee300: #7a6f63;
  --palette-sand200:   #e8e3d8;
  --palette-sand150:   #ddd8cc;
  --palette-sand100:   #f7f4ee;
  --palette-rust600:   #a84a1c;
  --palette-rust500:   #c05621;
  --palette-peach100:  #fff4ed;
  --palette-green700:  #1a5c38;
  --palette-amber500:  #cf9a35;
  --palette-red500:    #8b2820;
  --palette-red300:    #d99086;
  --palette-red100:    #f5e1dc;
}

:root {
  --bg:           var(--palette-sand100);
  --bg-surface:   #ffffff;
  --bg-subtle:    #fbf9f5;
  --text:         var(--palette-coffee900);
  --text-muted:   var(--palette-coffee300);
  --border:       var(--palette-sand150);
  --border-soft:  var(--palette-sand200);
  --accent:       var(--palette-rust500);
  --accent-light: var(--palette-peach100);
  --header-bg:    var(--palette-coffee900);
  --header-text:  var(--palette-sand100);
  /* Доход/возврат — зелёный. Трата — обычный текст: красным в ленте была каждая вторая строка. */
  --credit:       var(--palette-green700);
  /* Красный — только для сигналов: перерасход, отрицательный итог, сверх лимита. */
  --debit:        var(--palette-red500);
  --warn:         var(--palette-amber500);
}

/*
 * Шкала шрифтов и отступов. Мельче 12px текста нет: 9–11px на Windows читались с трудом.
 * Иконки могут быть мельче — это не текст.
 */
:root {
  --font-ui: 'Inter', 'Segoe UI Variable Text', 'Segoe UI', sans-serif;
  /** Устаревший псевдоним: раньше здесь был Jost. */
  --font-accent: var(--font-ui);

  --fs-xs:   12px;  /* подписи, шапки таблиц, вторичный текст */
  --fs-sm:   13px;  /* плотные таблицы, описания */
  --fs-base: 14px;  /* основной текст */
  --fs-lg:   16px;  /* заголовки карточек, крупные суммы в строках */
  --fs-xl:   20px;  /* заголовок страницы */
  --fs-2xl:  26px;  /* главные числа страницы */

  --sp-1: 4px;
  --sp-2: 8px;
  --sp-3: 12px;
  --sp-4: 16px;
  --sp-5: 20px;
  --sp-6: 24px;
  --sp-8: 32px;

  --radius-sm: 6px;
  --radius:    10px;
  --page-max:  1360px;
  --page-pad:  32px;
}

*, *::before, *::after {
  box-sizing: border-box;
  margin: 0;
  padding: 0;
}

html, body, #app {
  height: 100%;
  font-family: var(--font-ui);
  font-size: var(--fs-base);
  line-height: 1.45;
  color: var(--text);
  background-color: var(--bg);
  /* Inter: прямая «1» и ровные цифры читаются лучше в суммах. */
  font-feature-settings: 'cv05', 'cv08';
}

@keyframes fadeInUp {
  from {
    opacity: 0;
    transform: translateY(8px);
  }
  to {
    opacity: 1;
    /* Явный сброс: иначе элемент остаётся на композитном слое и текст теряет
       субпиксельное сглаживание (на Windows это читается как «мыло»). */
    transform: none;
  }
}

.page-enter {
  animation: fadeInUp 200ms ease-out both;
}

.p-button-primary,
.p-button:not(.p-button-secondary):not(.p-button-success):not(.p-button-info):not(.p-button-warn):not(.p-button-danger):not(.p-button-contrast):not(.p-button-outlined):not(.p-button-text):not(.p-button-link) {
  background: var(--accent) !important;
  border-color: var(--accent) !important;
  color: #ffffff !important;
}

.p-button-primary:hover,
.p-button:not(.p-button-secondary):not(.p-button-success):not(.p-button-info):not(.p-button-warn):not(.p-button-danger):not(.p-button-contrast):not(.p-button-outlined):not(.p-button-text):not(.p-button-link):hover {
  background: var(--palette-rust600) !important;
  border-color: var(--palette-rust600) !important;
}

/*
 * Переключатели (SelectButton) — спокойные «сегменты»: выбранный — белая плашка на сером
 * треке, а не сплошная оранжевая заливка. Пять оранжевых блоков в ряд спорили друг с другом.
 */
.p-selectbutton {
  background: color-mix(in srgb, var(--border) 55%, var(--bg)) !important;
  border-radius: var(--radius-sm) !important;
  padding: 2px !important;
  gap: 2px;
}

.p-selectbutton .p-togglebutton {
  background: transparent !important;
  border: none !important;
  border-radius: 5px !important;
  color: var(--text-muted) !important;
  font-size: var(--fs-sm) !important;
  font-weight: 500;
  padding: 5px 12px !important;
}

.p-selectbutton .p-togglebutton:not(.p-togglebutton-checked):hover {
  color: var(--text) !important;
}

.p-selectbutton .p-togglebutton::before,
.p-selectbutton .p-togglebutton .p-togglebutton-content {
  background: transparent !important;
  box-shadow: none !important;
  padding: 0 !important;
}

.p-selectbutton .p-togglebutton.p-togglebutton-checked {
  background: var(--bg-surface) !important;
  color: var(--text) !important;
  box-shadow: 0 1px 2px rgba(28, 24, 20, 0.12);
}

.p-selectbutton .p-togglebutton.p-togglebutton-checked .p-togglebutton-label,
.p-selectbutton .p-togglebutton.p-togglebutton-checked span {
  color: var(--text) !important;
}

.p-progressbar .p-progressbar-value {
  background: var(--accent) !important;
}

.p-datatable .p-datatable-thead > tr > th {
  background: var(--bg-surface);
  color: var(--text-muted);
  border-color: var(--border);
  font-family: var(--font-ui);
  font-size: var(--fs-xs);
  font-weight: 500;
}

.p-datatable-table {
  table-layout: fixed;
  width: 100%;
}

.p-datatable .p-datatable-tbody > tr > td {
  border-color: var(--border-soft);
  color: var(--text);
  font-family: var(--font-ui);
}

/*
 * Виртуальный скроллер позиционирует контент через translate3d — элемент уезжает на
 * композитный слой, и Chrome отключает субпиксельное сглаживание, если слой не считается
 * непрозрачным. Явный непрозрачный фон возвращает чёткий текст в таблицах.
 */
.p-virtualscroller-content {
  background: var(--bg-surface);
}

.p-datatable .p-datatable-tbody > tr:not(.p-datatable-row-selected):hover > td {
  background: var(--accent-light) !important;
}

.p-inputtext {
  border-color: var(--border) !important;
  background: var(--bg-surface) !important;
  color: var(--text) !important;
  font-family: var(--font-ui) !important;
}

.p-inputtext:focus {
  border-color: var(--accent) !important;
  box-shadow: 0 0 0 2px color-mix(in srgb, var(--accent) 15%, transparent) !important;
  outline: none !important;
}

.p-select-overlay,
.p-multiselect-overlay,
.p-datepicker {
  border-color: var(--border) !important;
  background: var(--bg-surface) !important;
}

.p-select-option.p-focus,
.p-multiselect-option.p-focus {
  background: var(--accent-light) !important;
  color: var(--text) !important;
}

.p-select-option.p-selected,
.p-multiselect-option.p-selected {
  background: var(--accent) !important;
  color: #ffffff !important;
}

.p-checkbox-checked .p-checkbox-box {
  background: var(--accent) !important;
  border-color: var(--accent) !important;
}
</style>

<style scoped>
.app {
  display: flex;
  flex-direction: column;
  height: 100%;
}

.app-header {
  height: 52px;
  background: var(--header-bg);
  display: flex;
  align-items: center;
  padding: 0 var(--sp-6);
  gap: var(--sp-8);
  flex-shrink: 0;
}

.app-logo {
  display: inline-flex;
  align-items: baseline;
  font-family: 'Fraunces', Georgia, serif;
  font-style: italic;
  font-weight: 600;
  font-size: 19px;
  color: var(--header-text);
  letter-spacing: -0.2px;
  font-optical-sizing: auto;
  line-height: 1;
  flex-shrink: 0;
  text-decoration: none;
  white-space: nowrap;
}

.logo-dash {
  margin: 0 1px;
  color: color-mix(in srgb, var(--header-text) 40%, transparent);
}

/* Монетка вместо «o»: кольцо с точкой-гуртом, по высоте строчной буквы. */
.logo-coin {
  position: relative;
  display: inline-block;
  width: 0.56em;
  height: 0.56em;
  border: 2px solid var(--accent);
  border-radius: 50%;
  transform: translateY(0.02em);
  transition: transform 300ms ease;
}
.logo-coin::after {
  content: '';
  position: absolute;
  inset: 0;
  margin: auto;
  width: 3px;
  height: 3px;
  border-radius: 50%;
  background: var(--accent);
}
.app-logo:hover .logo-coin { transform: translateY(0.02em) rotateY(180deg); }

.app-nav {
  display: flex;
  gap: var(--sp-1);
  height: 100%;
  align-items: center;
}

.nav-link,
.tool-link {
  display: inline-flex;
  align-items: center;
  gap: 7px;
  height: 34px;
  padding: 0 var(--sp-3);
  border-radius: var(--radius-sm);
  font-size: var(--fs-base);
  font-weight: 500;
  color: color-mix(in srgb, var(--header-text) 62%, transparent);
  text-decoration: none;
  transition: color 150ms ease, background 150ms ease;
  white-space: nowrap;
}

.nav-link:hover,
.tool-link:hover {
  color: var(--header-text);
  background: color-mix(in srgb, var(--header-text) 8%, transparent);
}

.nav-link.active {
  color: var(--header-text);
  background: color-mix(in srgb, var(--header-text) 13%, transparent);
}

.app-tools {
  margin-left: auto;
  display: flex;
  align-items: center;
  gap: var(--sp-2);
}

.tool-link { font-size: var(--fs-sm); }
.tool-link .pi { font-size: 13px; }
.tool-link.active { color: var(--header-text); }

.tool-upload {
  color: var(--header-text);
  border: 1px solid color-mix(in srgb, var(--header-text) 25%, transparent);
}
.tool-upload.active { background: color-mix(in srgb, var(--header-text) 13%, transparent); }

.app-main {
  flex: 1;
  min-height: 0;
  display: flex;
  flex-direction: column;
}
</style>
