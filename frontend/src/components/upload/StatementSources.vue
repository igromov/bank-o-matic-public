<script setup lang="ts">
import { shallowRef } from 'vue'

/**
 * Откуда брать JSON банка: все банки выгружает расширение (`extension/`) — с остатками счетов.
 */
const COLLAPSE_KEY = 'upload.sourcesCollapsed'
const collapsed = shallowRef(readCollapsed())

function readCollapsed(): boolean {
  try {
    return localStorage.getItem(COLLAPSE_KEY) === 'true'
  } catch {
    return false
  }
}

function toggle() {
  collapsed.value = !collapsed.value
  try {
    localStorage.setItem(COLLAPSE_KEY, String(collapsed.value))
  } catch {
    // свёрнутость — удобство, без хранилища просто не запомнится
  }
}

/** Кабинеты банков расширения — открываются в новой вкладке. */
const extensionBanks = [
  { label: 'Т-Банк', href: 'https://www.tbank.ru/mybank/' },
  { label: 'АТБ', href: 'https://my.atb.su/' },
  { label: 'Банк Санкт-Петербург', href: 'https://pwa.bspb.ru/' },
  { label: 'Яндекс Банк', href: 'https://bank.yandex.ru/my' },
  { label: 'Озон Банк', href: 'https://finance.ozon.ru/lk' },
  { label: 'Райффайзен', href: 'https://online.raiffeisen.ru/' },
]
</script>

<template>
  <section class="sources">
    <button class="sources-header" type="button" @click="toggle">
      <i class="pi" :class="collapsed ? 'pi-chevron-right' : 'pi-chevron-down'" />
      <span>1. Где взять файлы</span>
    </button>

    <div v-show="!collapsed" class="sources-grid">
      <div class="source-card">
        <div class="source-bank">
          <template v-for="(b, i) in extensionBanks" :key="b.label">
            <template v-if="i > 0">, </template>
            <a :href="b.href" target="_blank" rel="noopener noreferrer">{{ b.label }}</a>
          </template>
        </div>
        <ol class="source-steps">
          <li>
            В каталоге проекта выполните <code>docker compose run --rm extension</code>.
            В менеджере расширений браузера включите режим разработчика и загрузите папку <code>extension/dist</code>.
          </li>
          <li>
            Откройте кабинет банка, войдите и нажмите на иконку расширения — в боковой панели «Выгрузить», затем
            «Записать». Вместе с операциями запишутся остатки счетов.
          </li>
          <li>Сохранённый расширением JSON можно перетащить и сюда.</li>
          <li>Райффайзен: после загрузки JSON добавьте PDF-выписки по счетам — они дополнят раннюю историю и пропуски ленты.</li>
        </ol>
      </div>
    </div>
  </section>
</template>

<style scoped>
.sources {
  flex-shrink: 0;
  padding: var(--sp-2) var(--sp-5) var(--sp-3);
}

.sources-header {
  display: inline-flex;
  align-items: center;
  gap: 8px;
  padding: 4px 0;
  border: none;
  background: none;
  font: inherit;
  font-size: var(--fs-base);
  font-weight: 600;
  color: var(--text);
  cursor: pointer;
}
.sources-header .pi { font-size: 11px; color: var(--text-muted); }

.sources-grid {
  display: grid;
  gap: var(--sp-3);
  margin-top: var(--sp-2);
}

.source-card {
  display: flex;
  flex-direction: column;
  gap: var(--sp-3);
  padding: var(--sp-4);
  border: 1px solid var(--border);
  border-radius: var(--radius);
  background: var(--bg-subtle);
}

.source-bank { font-weight: 600; font-size: var(--fs-base); }
.source-bank a { color: var(--accent); }

.source-steps {
  margin: 0;
  padding-left: 18px;
  font-size: var(--fs-sm);
  color: var(--text);
  line-height: 1.6;
}
.source-steps li + li { margin-top: 4px; }
.source-steps a { color: var(--accent); }
.source-steps code {
  font-family: ui-monospace, 'Cascadia Mono', Consolas, monospace;
  font-size: var(--fs-xs);
  background: var(--bg-surface);
  border: 1px solid var(--border);
  border-radius: 3px;
  padding: 0 4px;
}
</style>
