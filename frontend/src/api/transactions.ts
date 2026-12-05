/** Вид операции: трата, доход или перемещение своих денег (перевод себе, вклад). */
export type Kind = 'EXPENSE' | 'INCOME' | 'TRANSFER'

/** Откуда категория: данные банка, запомненный получатель, ручная правка; у сплита — группа. */
export type ClassSource = 'BANK' | 'RULE' | 'MANUAL' | 'GROUP'

export interface Transaction {
  /** У строки-сплита — минус id группы. */
  id: number
  /** null у строки-сплита. */
  bankId: string | null
  accountName: string | null
  dateTime: string
  direction: 'DEBIT' | 'CREDIT'
  /** В валюте счёта. */
  amount: number
  currency: string
  amountRub: number
  merchant: string | null
  merchantKey: string | null
  description: string | null
  mcc: string | null
  bankCategory: string | null
  kind: Kind
  category: string | null
  /** Группа категории верхнего уровня (Еда, Авто, …). */
  categoryGroup: string | null
  classSource: ClassSource
  groupId: number | null
  note: string | null
  /** true — строка-сплит: нетто участников одной строкой. */
  isAggregate: boolean
  memberCount: number | null
  /** Встречная операция перемещения (другая сторона перевода себе, пополнения вклада). */
  pairId: number | null
  /** Перемещение без встречной, хотя банк той стороны загружен за это время. */
  pairMissing: boolean
  /** Своя карта операции (маска 410011******8103). */
  card: string | null
  /** Карта на той стороне перевода — маска или только последние 4 цифры (******8106). */
  counterpartyCard: string | null
  /** Банк своей карты на той стороне; null — карта не своя. */
  counterpartyCardBank: string | null
  /** Тег «входит в план»: запланированная трата, к которой привязана операция (ДР, ЖКХ). */
  planId: number | null
  planName: string | null
  /** Строка-пара перевода себе: эта операция (списание) и встречная (pairId) одной строкой. */
  pairMerged: boolean
  pairBankId: string | null
  pairAccountName: string | null
}

// ─── Лента с keyset-пагинацией ────────────────────────────────

export interface TransactionFilters {
  /** Подстрока в получателе, описании или заметке. */
  searchText?: string
  bankIds?: string[]
  kinds?: Kind[]
  dateFrom?: string
  dateTo?: string
  /** Границы по рублёвой сумме. */
  amountMin?: number
  amountMax?: number
  categories?: string[]
  /** true — только операции без категории. */
  noCategory?: boolean
  /** Точное совпадение с ключом получателя — тем же, по которому сложены плитки. */
  merchant?: string
  /** Только операции, привязанные к этому плану. */
  planId?: number
  /** true — только операции вне планов. */
  noPlan?: boolean
}

export type FeedSortField = 'DATE_TIME' | 'AMOUNT'
export type FeedSortOrder = 'ASC' | 'DESC'

/** Непрозрачный курсор — клиент просто возвращает его серверу как есть. */
export interface FeedCursor {
  dateTime: string | null
  amount: number | null
  id: number
}

export interface TransactionSearchRequest {
  filters?: TransactionFilters
  sortField?: FeedSortField
  sortOrder?: FeedSortOrder
  cursor?: FeedCursor | null
  limit?: number
}

export interface TransactionSearchResponse {
  rows: Transaction[]
  nextCursor: FeedCursor | null
  total: number | null
  /** Трат и доходов без категории под теми же фильтрами. */
  totalUncategorized: number | null
}

export async function searchTransactions(request: TransactionSearchRequest): Promise<TransactionSearchResponse> {
  return send('POST', '/api/transactions/search', request)
}

/** Одна строка ленты — например, встречная операция для карточки. */
export async function fetchTransaction(id: number): Promise<Transaction> {
  return send('GET', `/api/transactions/${id}`)
}

/** Операция ровно в том виде, в каком её отдал банк. */
export interface TransactionRaw {
  id: number
  bankId: string
  externalId: string
  raw: unknown
}

export async function fetchTransactionRaw(id: number): Promise<TransactionRaw> {
  return send('GET', `/api/transactions/${id}/raw`)
}

export interface ClassifyResult {
  /** Сколько операций получили категорию (больше одной — при «для всех операций получателя»). */
  updated: number
  row: Transaction | null
}

/** Категория операции; rememberMerchant — для всех операций этого получателя, сейчас и потом. */
export async function updateTransactionCategory(
  id: number,
  category: string,
  rememberMerchant = false
): Promise<ClassifyResult> {
  return send('PATCH', `/api/transactions/${id}/category`, { category, rememberMerchant })
}

/** Снять ручную правку: категория снова из данных банка. */
export async function resetTransactionCategory(id: number): Promise<ClassifyResult> {
  return send('DELETE', `/api/transactions/${id}/category`)
}

export async function bulkUpdateCategory(ids: number[], category: string): Promise<number> {
  const result = await send<{ updated: number }>('PATCH', '/api/transactions/category/bulk', { ids, category })
  return result.updated
}

/** Пустая строка/`null` снимает заметку. У строки-сплита — заметка группы. */
export async function updateTransactionNote(id: number, note: string | null): Promise<void> {
  await send('PATCH', `/api/transactions/${id}/note`, { note })
}

export async function deleteTransactions(ids: number[]): Promise<number> {
  const result = await send<{ deleted: number }>('DELETE', '/api/transactions', { ids })
  return result.deleted
}

export async function fetchBanks(): Promise<string[]> {
  return send('GET', '/api/accounts/banks')
}

export async function send<T>(method: string, url: string, body?: unknown): Promise<T> {
  const res = await fetch(url, {
    method,
    headers: body === undefined ? undefined : { 'Content-Type': 'application/json' },
    body: body === undefined ? undefined : JSON.stringify(body)
  })
  if (!res.ok) throw new Error(await errorText(res))
  if (res.status === 204) return undefined as T
  return res.json()
}

/** Сообщение сервера (`message` из тела ошибки), иначе статус. */
export async function errorText(res: Response): Promise<string> {
  const text = await res.text()
  try {
    const parsed = JSON.parse(text) as { message?: string }
    if (parsed.message) return parsed.message
  } catch {
    // не JSON — покажем как есть
  }
  return text ? `Ошибка ${res.status}: ${text.slice(0, 300)}` : `Ошибка ${res.status}`
}
