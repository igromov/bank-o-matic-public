/**
 * Цветовые шкалы тепловых карт (сетка «категория × период» и календарь).
 *
 * У каждой палитры две ветви — расходная (тёплая) и доходная (холодная), обе идут
 * от почти-белого к насыщенному. В режимах «Расходы»/«Доходы» берётся одна ветвь как
 * обычная последовательная шкала; в режиме «Всё» ветвь выбирается по знаку нетто, и
 * склейка двух ветвей через общий светлый конец даёт дивергентную шкалу с нулём в центре.
 */

export type RGB = readonly [number, number, number]

export type PaletteKey = 'warm' | 'brewer' | 'perceptual' | 'mono'

export interface HeatPalette {
  key: PaletteKey
  label: string
  /** Подсказка в выпадающем списке — чем эта гамма отличается. */
  hint: string
  /** Расход / отрицательное нетто: светлое → насыщенное. */
  debit: RGB[]
  /** Доход / положительное нетто: светлое → насыщенное. */
  credit: RGB[]
}

export const PALETTES: HeatPalette[] = [
  {
    key: 'warm',
    label: 'Тёплая',
    hint: 'песок → терракота → бордо, под тему приложения',
    debit: [
      [250, 240, 228], [244, 214, 180], [232, 179, 133],
      [216, 141, 100], [193, 102, 82], [160, 68, 66], [120, 44, 48]
    ],
    credit: [
      [236, 244, 240], [206, 228, 220], [166, 205, 196],
      [120, 176, 172], [82, 141, 150], [52, 104, 124], [34, 70, 92]
    ]
  },
  {
    key: 'brewer',
    label: 'ColorBrewer',
    hint: 'YlOrRd / GnBu — классические картографические шкалы',
    debit: [
      [255, 255, 204], [255, 237, 160], [254, 217, 118],
      [254, 178, 76], [253, 141, 60], [227, 26, 28], [189, 0, 38]
    ],
    credit: [
      [247, 252, 240], [204, 235, 197], [168, 221, 181],
      [123, 204, 196], [78, 179, 211], [43, 140, 190], [8, 104, 172]
    ]
  },
  {
    key: 'perceptual',
    label: 'Магма / Мако',
    hint: 'перцептуально равномерные, безопасны для дальтонизма',
    debit: [
      [252, 253, 191], [254, 202, 141], [253, 150, 104],
      [241, 96, 93], [205, 64, 113], [158, 47, 127], [114, 31, 129]
    ],
    credit: [
      [222, 245, 229], [176, 223, 229], [99, 192, 179],
      [60, 147, 162], [54, 109, 160], [64, 58, 117], [35, 21, 38]
    ]
  },
  {
    key: 'mono',
    label: 'Монохром',
    hint: 'приглушённые оттенки темы, минимум цвета',
    debit: [
      [247, 244, 238], [240, 225, 213], [227, 196, 174],
      [208, 158, 124], [184, 116, 74], [152, 79, 42], [110, 52, 26]
    ],
    credit: [
      [245, 246, 243], [222, 228, 221], [191, 202, 191],
      [152, 168, 154], [111, 132, 116], [74, 95, 79], [42, 58, 47]
    ]
  }
]

const PALETTE_BY_KEY = new Map(PALETTES.map(p => [p.key, p]))

export const DEFAULT_PALETTE: PaletteKey = 'warm'

const STORAGE_KEY = 'heatmap.palette'

export function loadPalette(): PaletteKey {
  const stored = localStorage.getItem(STORAGE_KEY)
  return stored && PALETTE_BY_KEY.has(stored as PaletteKey) ? (stored as PaletteKey) : DEFAULT_PALETTE
}

export function savePalette(key: PaletteKey): void {
  localStorage.setItem(STORAGE_KEY, key)
}

export function palette(key: PaletteKey): HeatPalette {
  return PALETTE_BY_KEY.get(key) ?? PALETTES[0]
}

/** Направление карты: одна ветвь шкалы либо дивергентное нетто. */
export type HeatDirection = 'DEBIT' | 'CREDIT' | 'ALL'

export interface HeatColor {
  bg: string
  /** Цвет текста поверх фона — по яркости, чтобы подписи не пропадали на тёмных ячейках. */
  color: string
}

function interpolate(stops: RGB[], t: number): RGB {
  const clamped = Math.max(0, Math.min(1, t))
  const scaled = clamped * (stops.length - 1)
  const i = Math.min(Math.floor(scaled), stops.length - 2)
  const f = scaled - i
  const a = stops[i]
  const b = stops[i + 1]
  return [0, 1, 2].map(k => Math.round(a[k] + (b[k] - a[k]) * f)) as unknown as RGB
}

function toColor(rgb: RGB): HeatColor {
  const lum = 0.299 * rgb[0] + 0.587 * rgb[1] + 0.114 * rgb[2]
  return { bg: `rgb(${rgb[0]}, ${rgb[1]}, ${rgb[2]})`, color: lum < 150 ? '#fff' : 'var(--text)' }
}

/**
 * Цвет ячейки по нормированной интенсивности.
 *
 * @param t   интенсивность в [0, 1] для DEBIT/CREDIT; в режиме ALL — знаковая величина
 *            в [-1, 1], где знак выбирает ветвь шкалы, а модуль — насыщенность.
 */
export function heatColor(paletteKey: PaletteKey, direction: HeatDirection, t: number): HeatColor {
  const p = palette(paletteKey)
  if (direction === 'ALL') {
    // расход (минус) — тёплая ветвь, доход (плюс) — холодная; ноль сходится в общий светлый конец
    const stops = t < 0 ? p.debit : p.credit
    return toColor(interpolate(stops, Math.abs(t)))
  }
  return toColor(interpolate(direction === 'CREDIT' ? p.credit : p.debit, t))
}

// ─── Категориальные цвета плиток ─────────────────────────────
//
// У карты плиток другая задача, чем у тепловой: цвет там не интенсивность, а принадлежность
// к категории — как тип файла в WinDirStat. Поэтому шкалы выше не годятся и выбор гаммы
// на этот вид не влияет: набор фиксированный, зато плитка одной категории всегда одного тона.

/**
 * Колесо из 14 тонов с равным шагом по цвету и одинаковой светлотой: приглушённые (под тему),
 * но разнесённые настолько, насколько это возможно при таком количестве. Равная светлота нужна,
 * чтобы ни один блок карты не выглядел «важнее» соседа только из-за яркости.
 */
const CATEGORY_HUES: RGB[] = [
  [186, 92, 78], [186, 124, 72], [178, 150, 66], [146, 166, 70],
  [96, 166, 88], [74, 166, 116], [66, 160, 156], [70, 142, 176],
  [82, 120, 180], [110, 106, 184], [140, 98, 178], [170, 92, 164],
  [186, 88, 136], [190, 88, 108]
]

/**
 * Шаг поиска свободного тона при коллизии. Взаимно прост с длиной колеса (обходит его целиком)
 * и достаточно велик, чтобы вытесненная категория ушла в другую часть спектра, а не к соседу.
 */
const HUE_STRIDE = 5

/** Категорий у нас под сотню, поэтому тон не назначается вручную, а выводится из имени. */
function hueIndex(category: string | null): number {
  if (category === null) return -1
  let hash = 0
  for (let i = 0; i < category.length; i++) hash = (hash * 31 + category.charCodeAt(i)) | 0
  return Math.abs(hash) % CATEGORY_HUES.length
}

/** Операции без категории — нейтральный серый, чтобы «дыра в данных» читалась как дыра. */
export const NO_CATEGORY_HUE: RGB = [148, 148, 148]

/**
 * Раздаёт тона списку категорий, упорядоченному по убыванию суммы.
 *
 * Тон выводится из имени (это делает раскраску устойчивой при смене периода), но занятый
 * тон второй раз не выдаётся: два соседних блока одного цвета на карте сливаются в один.
 * Крупные категории берут своё первым — им важнее сохранить цвет между периодами.
 */
export function assignCategoryHues(categories: (string | null)[]): Map<string | null, RGB> {
  const map = new Map<string | null, RGB>()
  const used = new Set<number>()
  for (const category of categories) {
    if (map.has(category)) continue
    if (category === null) {
      map.set(null, NO_CATEGORY_HUE)
      continue
    }
    let index = hueIndex(category)
    for (let step = 0; step < CATEGORY_HUES.length && used.has(index); step++) {
      index = (index + HUE_STRIDE) % CATEGORY_HUES.length
    }
    used.add(index)
    map.set(category, CATEGORY_HUES[index])
  }
  return map
}

/**
 * Цвет плитки внутри категории: тон общий, светлота растёт к мелким плиткам.
 *
 * @param shade 0 — крупнейший получатель категории (насыщенный тон), 1 — самый мелкий.
 */
export function shadeColor(hue: RGB, shade: number): HeatColor {
  const t = Math.max(0, Math.min(1, shade)) * 0.55
  return toColor([0, 1, 2].map(k => Math.round(hue[k] + (255 - hue[k]) * t)) as unknown as RGB)
}

/** Образцы для легенды: 6 ступеней последовательной шкалы либо 11 ступеней дивергентной. */
export function legendStops(paletteKey: PaletteKey, direction: HeatDirection): string[] {
  const ts =
    direction === 'ALL'
      ? [-1, -0.75, -0.5, -0.25, -0.08, 0, 0.08, 0.25, 0.5, 0.75, 1]
      : [0, 0.2, 0.4, 0.6, 0.8, 1]
  return ts.map(t => heatColor(paletteKey, direction, t).bg)
}
