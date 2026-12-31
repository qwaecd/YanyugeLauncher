import type { ModConflict, SyncEntry } from './model'

// 只有确认本地存在重复声明时才建议移动文件。交叉对应可能涉及模组拆分或合并。
export function modConflictAdvice(conflict: ModConflict) {
  if (conflict.overlap) return {
    source: '模组 ID 与文件路径交叉对应',
    advice: '请与发布人核对这些 JAR 是否拆分、合并或换用了同一路径。确认每个 ID 应由哪个文件提供后再调整，先不要移走文件。',
  }
  const local = conflict.local.length > 1
  const remote = conflict.remote.length > 1
  const base = conflict.base.length > 1
  const sources = [local && '本地文件', remote && '团队版本', base && '共同版本'].filter(Boolean)
  const steps = []
  if (remote) steps.push('请发布人核对团队清单，保留正确的一份并发布修正版。')
  if (base) steps.push('上次采用的版本有重复文件。请备份本地改动，与发布人核对后让本地路径与团队版本一致，保留 .publisher 中的同步记录。')
  if (local) steps.push('确认本地要保留的 JAR，把其余副本移到项目和游戏目录之外备份。')
  else if (!base) steps.push('无需移走本地文件。')
  return { source: sources.join('、') + '中有重复声明', advice: steps.join('') }
}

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
