/**
 * Раскладка карты плиток (squarified treemap, Bruls/Huizing/van Wijk).
 *
 * Площадь плитки пропорциональна сумме, алгоритм подбирает разбиение так, чтобы
 * прямоугольники были ближе к квадрату — вытянутые «лапшины» глазом не сравниваются.
 *
 * Чистые функции без Vue и DOM: вход — суммы и прямоугольник, выход — координаты.
 */

export interface Rect {
  x: number
  y: number
  w: number
  h: number
}

/** Узел на вход раскладки: важна только величина, всё остальное — полезная нагрузка. */
export interface Sized {
  value: number
}

export interface Placed<T> extends Rect {
  node: T
}

/**
 * Раскладывает узлы в прямоугольник. Узлы должны быть отсортированы по убыванию —
 * алгоритм это предполагает (несортированный хвост просто ухудшит пропорции, не сломает).
 * Нулевые и отрицательные величины отбрасываются: площади у них нет.
 */
export function squarify<T extends Sized>(nodes: T[], rect: Rect): Placed<T>[] {
  const positive = nodes.filter(n => n.value > 0)
  const total = positive.reduce((s, n) => s + n.value, 0)
  if (total <= 0 || rect.w <= 0 || rect.h <= 0) return []

  const result: Placed<T>[] = []
  // масштаб «единица величины → площадь в пикселях» фиксируется один раз: пересчёт от
  // остатка на каждом шаге накапливал бы ошибку округления
  const scale = (rect.w * rect.h) / total

  let free: Rect = { ...rect }
  let row: T[] = []
  let rowValue = 0
  let i = 0

  while (i < positive.length) {
    const node = positive[i]
    const side = Math.min(free.w, free.h)

    // строка растёт, пока это улучшает худшее соотношение сторон в ней
    if (row.length === 0 || worst(row, rowValue + node.value, side, scale) <= worst(row, rowValue, side, scale)) {
      row.push(node)
      rowValue += node.value
      i++
      continue
    }

    free = layoutRow(row, rowValue, free, scale, result)
    row = []
    rowValue = 0
  }

  if (row.length > 0) layoutRow(row, rowValue, free, scale, result)
  return result
}

/**
 * Худшее (максимальное) соотношение сторон в строке, если её суммарная величина — `rowValue`.
 * Пустая строка — «бесконечно плохая», чтобы первый узел всегда принимался.
 */
function worst<T extends Sized>(row: T[], rowValue: number, side: number, scale: number): number {
  if (row.length === 0 || rowValue <= 0) return Infinity
  const area = rowValue * scale
  const thickness = area / side
  let max = 0
  for (const node of row) {
    const length = (node.value * scale) / thickness
    max = Math.max(max, thickness / length, length / thickness)
  }
  return max
}

/** Выкладывает строку вдоль короткой стороны и возвращает оставшийся прямоугольник. */
function layoutRow<T extends Sized>(
  row: T[],
  rowValue: number,
  free: Rect,
  scale: number,
  out: Placed<T>[]
): Rect {
  const horizontal = free.w >= free.h
  const side = horizontal ? free.h : free.w
  const thickness = Math.min((rowValue * scale) / side, horizontal ? free.w : free.h)

  let offset = 0
  row.forEach((node, index) => {
    // Длина — доля узла в строке, а не площадь/толщина: последняя формула верна лишь пока
    // thickness точно равна идеальной, а её подрезает и кламп, и накопленная в `free` ошибка.
    // Тогда строка вылезала за свой прямоугольник — на карте это лишние пиксели под холстом.
    // Последней плитке отдаём весь остаток строки, чтобы не оставалось щели.
    const length = index === row.length - 1
      ? side - offset
      : (node.value / rowValue) * side
    out.push(
      horizontal
        ? { node, x: free.x, y: free.y + offset, w: thickness, h: length }
        : { node, x: free.x + offset, y: free.y, w: length, h: thickness }
    )
    offset += length
  })

  return horizontal
    ? { x: free.x + thickness, y: free.y, w: free.w - thickness, h: free.h }
    : { x: free.x, y: free.y + thickness, w: free.w, h: free.h - thickness }
}

/**
 * Сворачивает хвост мелочи в один узел.
 *
 * Порог задаётся **в пикселях площади, а не в рублях**: на длинном окне сотни плиток
 * по 30 ₽ превратились бы в волосяные линии, а на коротком те же 30 ₽ — нормальная плитка.
 *
 * @param minValue  величина, ниже которой узел не заслуживает отдельной плитки
 * @param fold      как собрать сводный узел из хвоста; вернуть null — просто отбросить хвост
 */
export function foldTail<T extends Sized>(
  nodes: T[],
  minValue: number,
  fold: (tail: T[], value: number) => T | null
): T[] {
  if (minValue <= 0) return nodes
  const head = nodes.filter(n => n.value >= minValue)
  const tail = nodes.filter(n => n.value < minValue)
  if (tail.length <= 1) return nodes

  const folded = fold(tail, tail.reduce((s, n) => s + n.value, 0))
  return folded ? [...head, folded] : head
}
