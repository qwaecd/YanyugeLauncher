import type { Candidate, Entry, Plan, Project, Scan, SignedFile } from './model'

export function bytes(size: number) {
  const unit = size < 1024 ? 0 : Math.min(4, Math.floor(Math.log2(size) / 10))
  const amount = size / 1024 ** unit
  return Number(amount.toFixed(unit && amount < 100 ? 1 : 0)) + ' ' + ['B', 'KB', 'MB', 'GB', 'TB'][unit]
}

export interface Draft {
  selected: Set<number>
  optional: Set<number>
  version: string
  useNotes: boolean
  notes: string
  mode: string
}

export function createDraft(project: Project, scan?: Scan): Draft {
  const selected = new Set<number>()
  const optional = new Set<number>()
  scan?.files.forEach((file, i) => {
    if (file.status !== 'candidate') return
    if (!file.omitted) selected.add(i)
    if (file.required === false) optional.add(i)
  })
  return { selected, optional, version: project.version, useNotes: project.hasNotes, notes: '', mode: 'online' }
}

export function toggle(indices: Set<number>, group: number[], checked: boolean): Set<number> {
  const result = new Set(indices)
  for (const index of group) {
    if (checked) result.add(index)
    else result.delete(index)
  }
  return result
}

// 索引指向整份有序扫描结果，过滤、分页和分组不能重新编号。安装方式只适用于已识别模组。
export function buildFields(entries: Entry[], draft: Draft) {
  const files = entries.flatMap((file, index) => {
    if (file.status !== 'candidate' || !draft.selected.has(index)) return []
    return [{ index, ...(file.required == null ? {} : { required: !draft.optional.has(index) }) }]
  })
  return { files, version: draft.version.trim(), mode: draft.mode, ...(draft.useNotes ? {} : { notes: draft.notes }) }
}

export function groups(files: Entry[], query: string, included: boolean) {
  const keyword = query.toLowerCase().trim()
  const result = new Map<string, number[]>()
  files.forEach(({ path, status, modIds }, index) => {
    if (included !== (status === 'candidate')) return
    if (!path.toLowerCase().includes(keyword) && !modIds?.some(id => id.toLowerCase().includes(keyword))) return
    const key = path.includes('/') ? path.slice(0, path.indexOf('/')) : ''
    if (!result.has(key)) result.set(key, [])
    result.get(key)!.push(index)
  })
  return result
}

export const fields: Record<string, string> = {
  name: '整合包名称', version: '版本名称', changelog: '更新说明', 'game.loader.version': '加载器版本',
  size: '大小', sha256: '内容', kind: '类型', policy: '更新策略', required: '安装方式', modIds: '模组 ID', sources: '下载来源',
}

export interface Difference {
  path: string
  file?: SignedFile
  change: '新增' | '修改' | '移除' | '未变化'
}

export function differences(candidate: Candidate): Difference[] {
  const rows: Difference[] = candidate.files.map(file => ({
    path: file.path, file, change: !file.changed ? '未变化' : file.changed.length ? '修改' : '新增',
  }))
  return [...rows, ...candidate.removed.map(path => ({ path, change: '移除' as const }))]
}

// 清单可让多条路径复用一个对象。预演计数与发布器保持一致，每个哈希只展示一行。
export function uploads(plan: Plan, candidate: Candidate) {
  const needed = new Set(plan.uploads)
  return candidate.files.filter(file => file.providers.includes('http') && needed.delete(file.sha256))
}

export function pagination(page: number, count: number): (number | 'before' | 'after')[] {
  if (count > 9999) return [page]
  if (count <= 7) return Array.from({ length: count }, (_, i) => i + 1)
  if (page <= 4) return [1, 2, 3, 4, 5, 'after', count]
  if (page >= count - 3) return [1, 'before', count - 4, count - 3, count - 2, count - 1, count]
  return [1, 'before', page - 1, page, page + 1, 'after', count]
}
