import { test } from 'node:test'
import { deepEqual, equal } from 'node:assert/strict'
import { buildFields, bytes, createDraft, differences, groups, pagination, toggle, uploads } from '../src/files.ts'

const files = [
  { path: 'config/test.toml', status: 'candidate', size: 512 },
  { path: 'mods/off.jar.disabled', status: 'excluded' },
  { path: 'mods/Main.jar', status: 'candidate', required: true, modIds: ['main'] },
  { path: 'mods/Side.jar', status: 'candidate', required: false, modIds: ['side_addon'] },
  { path: '<protected>', status: 'blocked' },
  { path: 'options.txt', status: 'candidate', policy: 'once' },
]

test('上次未勾选的文件保留在列表里，只有再次勾选才会打包', () => {
  const scan = { files: files.map((file, index) => ({ ...file, omitted: index === 0 })) }
  const draft = createDraft({ version: '1.0.1' }, scan)
  equal(draft.selected.has(0), false)
  draft.selected = toggle(draft.selected, [0], true)
  equal(buildFields(scan.files, draft).files[0].index, 0)
})

test('文件分组与搜索保留原始索引，受保护文件始终隔离', () => {
  deepEqual([...groups(files, '', true)], [['config', [0]], ['mods', [2, 3]], ['', [5]]])
  deepEqual([...groups(files, ' mAIN ', true)], [['mods', [2]]])
  deepEqual([...groups(files, 'ADDON', true)], [['mods', [3]]])
  deepEqual([...groups(files, '', false)], [['mods', [1]], ['', [4]]])
})

test('批量选择与安装方式独立，已排除或阻止的索引不会提交', () => {
  const draft = createDraft({ version: ' 2.1 ', hasNotes: true }, { files })
  const original = draft.selected
  draft.selected = toggle(draft.selected, [0, 5], false)
  draft.selected = toggle(draft.selected, [0, 1, 4], true)
  draft.optional = toggle(draft.optional, [0, 2], true)
  deepEqual([...original], [0, 2, 3, 5])
  deepEqual(buildFields(files, draft), {
    files: [{ index: 0 }, { index: 2, required: false }, { index: 3, required: false }],
    version: '2.1', mode: 'online',
  })
  draft.useNotes = false
  draft.mode = 'offline'
  equal(buildFields(files, draft).notes, '')
  draft.notes = '更新内容'
  equal(buildFields(files, draft).notes, '更新内容')
})

test('差异区分新增、修改、未变化与移除，上传按内容去重', () => {
  const candidate = {
    files: [
      { path: 'one', sha256: 'a', changed: [], providers: ['http'] },
      { path: 'two', sha256: 'a', changed: ['sha256'], providers: ['http'] },
      { path: 'three', sha256: 'b', providers: ['modrinth'] },
    ],
    removed: ['old'],
  }
  deepEqual(differences(candidate).map(row => row.change), ['新增', '修改', '未变化', '移除'])
  deepEqual(uploads({ uploads: ['a'] }, candidate), [candidate.files[0]])
  deepEqual(uploads({ uploads: [] }, candidate), [])
  const mixed = { files: [{ providers: ['modrinth'], sha256: 'a' }, ...candidate.files] }
  deepEqual(uploads({ uploads: ['a'] }, mixed), [candidate.files[0]])
})

test('分页边界和体积以真实值显示', () => {
  deepEqual(pagination(1, 1), [1])
  deepEqual(pagination(3, 7), [1, 2, 3, 4, 5, 6, 7])
  deepEqual(pagination(1, 40), [1, 2, 3, 4, 5, 'after', 40])
  deepEqual(pagination(6, 40), [1, 'before', 5, 6, 7, 'after', 40])
  deepEqual(pagination(9, 9), [1, 'before', 5, 6, 7, 8, 9])
  deepEqual(pagination(311, 10000), [311])
  equal(bytes(0), '0 B')
  equal(bytes(1536), '1.5 KB')
  equal(bytes(2 ** 30), '1 GB')
})
