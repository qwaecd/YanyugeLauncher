import type { SyncEntry } from './model'

export type Choice = 'local' | 'remote'
export type Choices = Partial<Record<number, Choice>>

// 索引来自后端完整计划，排序、翻页和未处理提醒只使用该编号。
export function sections(entries: SyncEntry[]) {
  return [
    { title: '需要选择', items: entries.filter(row => row.action === 'CONFLICT') },
    { title: '团队更新', items: entries.filter(row => !['CONFLICT', 'LOCAL', 'BOTH'].includes(row.action)) },
    { title: '本地修改', items: entries.filter(row => row.action === 'LOCAL' || row.action === 'BOTH') },
  ].filter(group => group.items.length)
}

export function filtered(entries: SyncEntry[], query: string) {
  const key = query.trim().toLowerCase()
  if (!key) return entries
  return entries.filter(item => [item.path, item.localValue, item.remoteValue, item.baseValue,
    ...[item.local, item.remote, item.base].flatMap(file => [file?.path, ...file?.modIds ?? []])]
    .some(text => text?.toLowerCase().includes(key)))
}

export function decision(entry: SyncEntry, side: Choice) {
  if (entry.field) return side === 'local' ? '保留本地设置' : '采用团队设置'
  if (entry.localOmitted) return side === 'local' ? '保留本地文件，不打包' : '采用团队文件，加入打包'
  if (side === 'local') return entry.local ? '保留我的文件' : '保留我的删除操作'
  if (!entry.remote) return '按团队版本移除此文件'
  return entry.local ? '采用团队文件' : '恢复团队文件'
}

// 汇总最终会落盘的操作。仍未选择的冲突不计入下载或删除。
export function progress(entries: SyncEntry[], choices: Choices) {
  const total = { pending: 0, added: 0, replaced: 0, removed: 0, kept: 0, bytes: 0 }
  for (const entry of entries) {
    const conflict = entry.action === 'CONFLICT'
    if (conflict && !choices[entry.index]) {
      total.pending++
    } else if (entry.field) {
      continue
    } else if (entry.action === 'LOCAL' || entry.action === 'BOTH' || conflict && choices[entry.index] === 'local') {
      total.kept++
    } else if (!entry.remote) {
      total.removed++
    } else {
      if (entry.local) total.replaced++
      else total.added++
      if (entry.remote.sha256 !== entry.local?.sha256 || entry.remote.path !== entry.local?.path) total.bytes += entry.remote.size
    }
  }
  return total
}
