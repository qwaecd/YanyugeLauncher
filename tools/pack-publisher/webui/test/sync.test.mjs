import { test } from 'node:test'
import { deepEqual, equal, match } from 'node:assert/strict'
import { decision, filtered, modConflictAdvice, progress, sections } from '../src/sync.ts'

test('模组冲突只对确认重复的本地文件建议移出，区分团队、共同版本与交叉对应', () => {
  const one = ['mods/a.jar']
  const two = [...one, 'mods/b.jar']
  const local = { local: two, remote: one, base: [] }
  match(modConflictAdvice(local).advice, /移到项目和游戏目录之外备份/)
  const team = modConflictAdvice({ local: one, remote: two, base: two })
  match(team.source, /团队版本、共同版本/)
  match(team.advice, /发布修正版.*本地路径与团队版本一致.*保留 .*publisher/)
  match(modConflictAdvice({ local: one, remote: two, base: one }).advice, /无需移走本地文件/)
  const mixed = modConflictAdvice({ ...local, overlap: true })
  match(mixed.source, /交叉/)
  match(mixed.advice, /先不要移走/)
})

const first = { size: 35, sha256: 'a', policy: 'managed' }
const second = { size: 37, sha256: 'b', policy: 'managed' }
const entries = [
  { index: 1, path: 'config/我的.toml', action: 'LOCAL', local: first },
  { index: 2, path: 'config/team.toml', action: 'ADD', remote: second },
  { index: 3, path: 'mods/test.jar', action: 'CONFLICT', local: first, remote: second },
  { index: 4, path: 'config/deleted.toml', action: 'CONFLICT', local: second },
  { index: 5, path: 'config/only.toml', action: 'CONFLICT', remote: first },
]

test('冲突优先显示，处理顺序或筛选不会改变服务器给出的编号', () => {
  const groups = sections(entries)
  deepEqual(groups.map(group => group.items.map(item => item.index)), [[3, 4, 5], [2], [1]])
  equal(progress(entries, { 4: 'remote' }).pending, 2)
  deepEqual(progress(entries, { 5: 'local', 4: 'remote', 3: 'remote' }),
    { pending: 0, added: 1, replaced: 1, removed: 1, kept: 2, bytes: 74 })
})

test('选项说清楚删改冲突各自的结果，绝不默认决定移除文件', () => {
  match(decision(entries[3], 'remote'), /移除/)
  match(decision(entries[4], 'remote'), /恢复/)
  match(decision(entries[4], 'local'), /移除|删除/)
  equal(progress(entries, {}).removed, 0)
})

test('搜索可定位模组改名前的文件、模组 ID 和设置值，仍沿用完整计划编号', () => {
  const rows = [
    { index: 15, path: 'mods/team.jar', local: { path: 'mods/old.jar', modIds: ['example'] } },
    { index: 18, path: '加载器版本', field: 'loader', localValue: '1.23.4', remoteValue: '1.23.5' },
  ]
  for (const query of ['TEAM', 'old.jar', ' Example ']) equal(filtered(rows, query)[0].index, 15)
  equal(filtered(rows, '1.23.5')[0].index, 18)
  equal(filtered(rows, 'nothing').length, 0)
  match(decision({ ...entries[2], localOmitted: true }, 'local'), /不打包/)
})

test('项目设置也要明确选择，但不算成文件移除。更名的模组只替换一次', () => {
  const loader = { index: 1, field: 'loader', path: '加载器版本', localValue: '1.2', remoteValue: '1.3', action: 'CONFLICT' }
  const mod = { index: 2, action: 'UPDATE', local: { ...first, path: 'mods/a.jar' }, remote: { ...first, path: 'mods/b.jar' } }
  equal(progress([loader], {}).pending, 1)
  deepEqual(progress([loader, mod], { 1: 'remote' }),
    { pending: 0, added: 0, replaced: 1, removed: 0, kept: 0, bytes: 35 })
  match(decision(loader, 'local'), /本地/)
  match(decision(loader, 'remote'), /团队/)
})
