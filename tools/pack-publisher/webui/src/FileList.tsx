import { useLayoutEffect, useMemo, useRef, useState } from 'react'
import { Button, Check, Field, Icon, RevealButton, Select, Status } from './controls'
import type { Candidate, Entry, Scan, SignedFile } from './model'
import { bytes, differences, fields, groups, pagination, toggle } from './files'
import type { Draft } from './files'
import s from './files.module.css'

export const perPage = 12
const reasons: Record<string, string> = {
  MISSING: '未找到文件', PRIVATE: '发布工具的私有路径', EXCLUDED: '项目配置已排除', DISABLED: '已停用的模组',
  CHANGED: '文件已变化', UNSAFE_OR_UNREADABLE: '路径不安全或无法读取', SENSITIVE: '可能包含密钥或交接文件',
  MOD_POLICY_CONFLICT: '安装规则冲突', READ_FAILED: '读取失败', UNKNOWN_JAR: '未识别的模组，将按普通文件处理',
}
export const policies: Record<string, string> = { preserve: '保留玩家修改', once: '仅首次添加', managed: '随整合包更新' }
const names: Record<string, string> = {
  mods: '模组', config: '配置', defaultconfigs: '默认配置', resourcepacks: '资源包', shaderpacks: '光影包',
  kubejs: '脚本', scripts: '脚本', '': '根目录',
}
const providers: Record<string, string> = { http: '自托管', curseforge: 'CurseForge', modrinth: 'Modrinth' }

export function Pages({ count, page, change }: { count: number; page: number; change: (page: number) => void }) {
  const last = Math.ceil(count / perPage)
  const current = useRef<HTMLButtonElement>(null)
  const moveFocus = useRef(false)
  function step(to: number) {
    moveFocus.current = to === 1 || to === last
    change(to)
  }
  useLayoutEffect(() => {
    if (moveFocus.current) current.current?.focus()
    moveFocus.current = false
  }, [page])
  if (last < 2) return null
  return <nav className={s.pages} aria-label={'文件列表分页，共 ' + last + ' 页'} data-compact={last > 9999}>
    <button type="button" aria-label="上一页" disabled={page === 1} onClick={() => step(page - 1)}><Icon name="back" /></button>
    {pagination(page, last).map(i => typeof i === 'number'
      ? <button type="button" key={i} ref={page === i ? current : null} aria-label={'第 ' + i + ' 页'}
          aria-current={page === i ? 'page' : undefined} onClick={() => change(i)}>{i}</button>
      : <span key={i} aria-hidden="true">…</span>)}
    <small aria-hidden="true">/ {last}</small>
    <button type="button" aria-label="下一页" disabled={page === last} onClick={() => step(page + 1)}><Icon name="arrow" /></button>
  </nav>
}

function InstallPolicy({ file, checked, optional, change }: {
  file: Entry; checked: boolean; optional: boolean; change: (value: boolean) => void
}) {
  return file.required != null
    ? <Check label={file.path + ' 允许停用'} checked={optional} disabled={!checked} onChange={change}>允许停用</Check>
    : <small>{file.policy && policies[file.policy]}</small>
}

export function FileList({ scan, draft, update, reveal }: {
  scan: Scan; draft: Draft; update: (next: Partial<Draft>) => void; reveal?: (index: number) => void
}) {
  const [query, setQuery] = useState('')
  const [included, setIncluded] = useState(true)
  const [page, setPage] = useState(1)
  const [closed, setClosed] = useState(new Set<string>())
  const { files } = scan
  const buckets = useMemo(() => groups(files, query, included), [files, query, included])
  const count = useMemo(() => files.filter(file => file.status === 'candidate').length, [files])
  const matches = Array.from(buckets.values()).flat()
  const visible = Array.from(buckets).flatMap(([key, indices]) => closed.has(key) ? [] : indices)
  const currentPage = Math.max(1, Math.min(page, Math.ceil(visible.length / perPage)))
  const shown = new Set(visible.slice((currentPage - 1) * perPage, currentPage * perPage))

  function batch(indices: number[], label: string) {
    const chosen = indices.filter(i => draft.selected.has(i)).length
    return <Check checked={chosen > 0 && chosen === indices.length} mixed={!!chosen && chosen !== indices.length}
      onChange={on => update({ selected: toggle(draft.selected, indices, on) })}>
      <span>{label} <small>{chosen} / {indices.length}</small></span>
    </Check>
  }
  function reset() {
    setPage(1)
    setClosed(new Set())
  }
  function collapse(key: string) {
    const next = new Set(closed)
    if (next.has(key)) next.delete(key)
    else next.add(key)
    setClosed(next)
    setPage(1)
  }

  return <div className={s.tree}>
    <div className={s.filter}>
      <Field label="搜索文件路径或模组 ID" value={query} onChange={v => { setQuery(v); reset() }} />
      <Select label="文件范围" value={included ? 'in' : 'out'} options={[
        { label: `可打包（${count}）`, value: 'in' }, { label: `已排除或阻止（${files.length - count}）`, value: 'out' },
      ]} onChange={v => { setIncluded(v === 'in'); reset() }} />
    </div>
    {matches.length === 0 ? <Empty filtered={!!query} clear={() => setQuery('')}
      message={included ? '没有可以打包的文件，请检查输入目录。' : '没有排除或阻止的文件。'} /> :
      <>
        {included && <div className={s.selectAll}>
          {batch(matches, query ? '全选匹配项' : '全选')}
          <small>允许停用的模组仍会打包</small>
        </div>}
        {Array.from(buckets, ([key, indices]) => {
          const rows = indices.filter(i => shown.has(i))
          const title = Object.hasOwn(names, key) ? names[key] + (key ? ' · ' + key : '') : key
          if (!rows.length && !closed.has(key)) return null
          return <section key={key}>
            <div className={s.group}>
              <button type="button" aria-label={title} aria-expanded={!closed.has(key)} onClick={() => collapse(key)}>
                <Icon name="down" />
              </button>
              {included ? batch(indices, title) : <span>{title} · {indices.length}</span>}
            </div>
            {rows.map(index => {
              const file = files[index]
              const checked = draft.selected.has(index)
              const name = <span className={s.path}>{file.path === '<protected>' ? '受保护路径' : file.path.slice(key ? key.length + 1 : 0)}
                <small>{[file.size != null ? bytes(file.size) : '', file.modIds?.join(', '), reasons[file.reason]].filter(Boolean).join(' · ')}</small>
              </span>
              return <div className={s.row} key={index}>
                {included ? <>
                  <Check label={'打包 ' + file.path} checked={checked}
                    onChange={on => update({ selected: toggle(draft.selected, [index], on) })}>{name}</Check>
                  <InstallPolicy file={file} checked={checked} optional={draft.optional.has(index)}
                    change={on => update({ optional: toggle(draft.optional, [index], on) })} />
                </> : <>{name}<Status tone={file.status === 'blocked' ? 'fail' : 'wait'}>
                  {file.status === 'blocked' ? '阻止打包' : '已排除'}</Status></>}
                {reveal && file.canReveal && <RevealButton path={file.path} onClick={() => reveal(index)} />}
                {scan.reveal?.index === index && <small className={s.feedback} role="status">{scan.reveal.message}</small>}
              </div>
            })}
          </section>
        })}
        <Pages count={visible.length} page={currentPage} change={setPage} />
      </>}
  </div>
}

function Empty({ filtered, clear, message }: { filtered: boolean; clear: () => void; message: string }) {
  return <div className={s.empty}>
    {filtered ? <><p>没有找到匹配文件</p><Button kind="link" onClick={clear}>清除搜索</Button></> : message}
  </div>
}

export function DiffTable({ candidate }: { candidate: Candidate }) {
  const rows = useMemo(() => differences(candidate), [candidate])
  const [filter, setFilter] = useState('全部')
  const [query, setQuery] = useState('')
  const [page, setPage] = useState(1)
  const matches = rows.filter(row => (filter === '全部' || row.change === filter) &&
    row.path.toLowerCase().includes(query.trim().toLowerCase()))
  return <>
    <div className={s.filter}>
      <Field label="搜索文件路径" value={query} onChange={value => { setQuery(value); setPage(1) }} />
      <Select label="变更类型" options={['全部', '新增', '修改', '移除', '未变化'].map(value => ({
        label: `${value}（${value === '全部' ? rows.length : rows.filter(r => r.change === value).length}）`, value,
      }))} value={filter} onChange={value => { setFilter(value); setPage(1) }} />
    </div>
    {!matches.length ? <Empty filtered={!!query} clear={() => setQuery('')} message="此类变更下没有文件。" /> :
      <table className={s.changes} aria-label="文件差异">
        <thead><tr><th>文件路径</th><th>变更</th><th>来源与安装方式</th><th>大小</th></tr></thead>
        <tbody>{matches.slice((page - 1) * perPage, page * perPage).map(({ file, path, change }) =>
          <tr key={path}>
            <th scope="row">{path}<small>{file?.changed?.map(f => fields[f] ?? f).join('、')}</small></th>
            <td data-change={change}>{change}</td>
            <td>{file ? <>{file.providers.map(p => providers[p] ?? p).join('、')}
              <small>{file.required == null ? policies[file.policy] : file.required ? '必需模组' : '允许停用'}</small></> : '—'}</td>
            <td>{file ? bytes(file.size) : '—'}</td>
          </tr>)}</tbody>
      </table>}
    <Pages count={matches.length} page={page} change={setPage} />
  </>
}

export function UploadTable({ files }: { files: SignedFile[] }) {
  const [page, setPage] = useState(1)
  return <>
    <p>相同内容只上传一份，以下每项显示一条对应的文件路径。</p>
    <table className={s.uploads} aria-label="待上传文件">
      <thead><tr><th>文件路径</th><th>大小</th></tr></thead>
      <tbody>{files.slice((page - 1) * perPage, page * perPage).map(file =>
        <tr key={file.sha256}><th scope="row">{file.path}</th><td>{bytes(file.size)}</td></tr>)}</tbody>
    </table>
    <Pages count={files.length} page={page} change={setPage} />
  </>
}
