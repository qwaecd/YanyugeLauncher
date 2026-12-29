import { useState } from 'react'
import { Button, Field, Icon, Status, Tabs } from './controls'
import { Actions, Confirm, Heading } from './Shared'
import { Pages, perPage, policies } from './FileList'
import { bytes } from './files'
import { decision, filtered, progress, sections } from './sync'
import type { Choice, Choices } from './sync'
import type { Project, Run, SyncEntry, SyncFile, SyncPlan, SyncStatus } from './model'
import s from './sync.module.css'

const changes = { ADD: '新增', REMOVE: '移除', SAME: '未改动', UPDATE: '修改' }
const labels = { ADD: '新增', REMOVE: '移除', UPDATE: '更新', LOCAL: '保留本地', BOTH: '双方一致', CONFLICT: '需要选择' }

function Undo({ status, run }: { status: SyncStatus; run: Run }) {
  const [confirm, setConfirm] = useState(false)
  if (!status.backup) return null
  const interrupted = status.state === 'RECOVERY'
  const label = interrupted ? '恢复同步前的文件' : '撤销上次同步'
  return <>
    <Button kind={interrupted ? 'primary' : 'link'} onClick={() => setConfirm(true)}>{label}</Button>
    {confirm && <Confirm title={label + '？'} label="恢复本地文件" close={() => setConfirm(false)}
      submit={() => run('restore-sync', { backup: status.backup })}>
      <p>将从备份恢复受影响的文件和选择。团队版本和发布记录保持不变。恢复后请重新检查更新，再继续打包。</p>
      <p>如果你又编辑了这些文件，工具会停止恢复，保留新的修改。</p>
    </Confirm>}
  </>
}

export function needsSync(status?: SyncStatus) {
  return status?.state === 'UPDATE' || status?.state === 'UNTRACKED' || status?.state === 'RECOVERY'
}

export function SyncBar({ status, run }: { status: SyncStatus; run: Run }) {
  const { state, baseVersion, remoteVersion, baseRevision, remoteRevision } = status
  const required = needsSync(status)
  const sameName = state === 'UPDATE' && baseVersion === remoteVersion
  const headline = sameName ? '团队已发布同名更新 ' + remoteVersion + '（序号 ' + remoteRevision + '）'
    : state === 'UPDATE' ? '团队已更新到 ' + remoteVersion
    : state === 'UNTRACKED' ? '首次同步团队版本 ' + remoteVersion
      : state === 'RECOVERY' ? '上次同步中断了'
        : state === 'CURRENT' ? '已基于团队版本 ' + remoteVersion
          : state === 'EMPTY' ? '这个目标还没有发布记录' : '未能检查团队版本'
  const explanation = sameName ? '本机仍基于序号 ' + baseRevision + '。版本名称相同，发布内容可能已经改变。'
    : state === 'UPDATE' ? '本机基于 ' + baseVersion + '。先合入团队更新，再准备下一版。'
    : state === 'UNTRACKED' ? baseVersion ? '已核对安装签名。请确认以这个版本为起点，保留本机修改。' : '尚未确认本地文件对应哪个版本。请先核对两边的文件。'
      : state === 'RECOVERY' ? '先恢复工作文件，再检查团队更新。' : status.message
  return <section aria-label="项目同步" className={s.bar} data-required={required}>
    <div>
      <Status tone={state === 'CURRENT' ? 'ok' : required ? 'active' : 'wait'}>{headline}</Status>
      {explanation && <p>{explanation}</p>}
    </div>
    <div className={s.links}>
      <Undo status={status} run={run} />
      {state !== 'RECOVERY' && <Button kind={required ? 'primary' : 'quiet'} onClick={() => run('sync')}>
        {required ? <>查看变更<Icon name="arrow" /></> : <><Icon name="refresh" />检查更新</>}
      </Button>}
    </div>
  </section>
}

function Description({ file }: { file?: SyncFile }) {
  if (!file) return <small>该版本没有这个文件</small>
  return <small>{bytes(file.size)} · {file.required == null ? policies[file.policy] :
    file.required ? '模组必须启用' : '允许玩家停用'}{file.modIds?.length ? ' · ' + file.modIds.join('、') : ''}</small>
}

function Versions({ item }: { item: SyncEntry }) {
  return <details className={s.details}>
    <summary>核对文件信息</summary>
    {([['共同版本', item.base], ['本地文件', item.local], ['团队文件', item.remote]] as const).map(([name, file]) =>
      file && <div key={name}><strong>{name}</strong>　{file.path}<Description file={file} /><code>SHA-256　{file.sha256}</code></div>)}
  </details>
}

function displayValue(value: string) {
  return value === 'true' ? '是' : value === 'false' ? '否' : value
}

function ConfigValues({ item, compare }: { item: SyncEntry; compare: (index: number) => void }) {
  if (!item.canCompare) return null
  if (!item.differences) return <Button kind="link" onClick={() => compare(item.index)}>对比配置差异</Button>
  return <div className={s.values} role="status">
    {item.differences.length ? <>
      <table aria-label={item.path + ' 的配置差异'}>
        <thead><tr><th>设置</th><th>本地</th><th>团队</th></tr></thead>
        <tbody>{item.differences.map(row => <tr key={row.key}>
          <th scope="row">{row.label}<small>{row.key}</small></th>
          <td>{displayValue(row.local)}</td><td>{displayValue(row.remote)}</td>
        </tr>)}</tbody>
      </table>
      <small>这里只列出部分开关和数值。下方选择会应用整份文件。</small>
    </> : <small>没有可展示的开关或数值差异。文件其他内容不同，请向修改人核实后再选择。</small>}
  </div>
}

function Conflict({ item, value, choose, compare }: {
  item: SyncEntry; value?: Choice; choose: (choice: Choice) => void; compare: (index: number) => void
}) {
  const renamed = item.local && item.remote && item.local.path !== item.remote.path
  const note = item.field ? item.baseValue ? '共同版本使用的是 ' + item.baseValue + '。' : '本地和团队设置不同，请选择同步后要使用的值。'
    : item.localOmitted ? '你之前没有勾选这个文件，团队版本现在包含它。'
    : renamed ? '这是同一个模组的两个版本。只保留你选择的那一份。'
    : !item.base ? item.remote ? '两边都有这个文件，内容或安装方式不同。' : '只有本地有这个文件，请确认是否继续保留。'
    : !item.local ? '你移除了文件，团队修改了它。' : !item.remote ? '你修改了文件，团队移除了它。'
      : item.remote.sha256 === item.local.sha256 ? '文件内容相同，安装方式不同。' : '你和团队都修改了这个文件。'
  return <li className={s.conflict} id={'sync-row-' + item.index}>
    <fieldset>
      <legend>{renamed ? '模组 · ' + item.local?.modIds?.join('、') : item.path}</legend>
      <p>{note}</p>
      <ConfigValues item={item} compare={compare} />
      <div className={s.options}>
        {(['local', 'remote'] as const).map(side => <label key={side}>
          <input type="radio" name={'file-' + item.index} checked={value === side} onChange={() => choose(side)} />
          <span>{decision(item, side)}
            {item.field ? <strong>{side === 'local' ? item.localValue : item.remoteValue}</strong> : <>
              {renamed && <strong>{item[side]?.path}</strong>}
              <Description file={item[side]} />
            </>}
          </span>
        </label>)}
      </div>
    </fieldset>
    {!item.field && <Versions item={item} />}
  </li>
}

function Automatic({ item }: { item: SyncEntry }) {
  const local = item.action === 'LOCAL'
  const file = local ? item.local : item.remote
  return <li className={s.row}>
    <span data-remove={item.action === 'REMOVE'}>{labels[item.action]}</span>
    <div><strong>{item.path}</strong>
      {item.field ? <small>{local ? item.localValue : item.localValue + ' → ' + item.remoteValue}</small> : <>
        {local && <small>{item.localOmitted ? '保留在本机，继续不打包' : '本地' + changes[item.localChange] + '，团队没有修改'}</small>}
        {item.local && item.remote && item.local.path !== item.remote.path &&
          <small>{local ? '保留 ' + item.local.path : '将替换 ' + item.local.path}</small>}
        {!local && (file ? <Description file={file} /> : <small>原文件将移至本地备份</small>)}
        {item.action === 'UPDATE' && <Versions item={item} />}
      </>}
    </div>
  </li>
}

function Comparison({ entries, choices, choose, compare }: {
  entries: SyncEntry[]; choices: Choices; choose: (index: number, side: Choice) => void
  compare: (index: number) => void
}) {
  const groups = sections(entries)
  const [tab, setTab] = useState(0)
  const [page, setPage] = useState(1)
  const [query, setQuery] = useState('')
  if (!groups.length) return <p className={s.empty}>文件内容和安装方式一致。</p>
  const items = filtered(groups[tab].items, query)
  function go(next: number) {
    setPage(next)
    document.getElementById('sync-files')?.scrollIntoView({ block: 'start' })
  }
  function nextConflict() {
    const index = groups[0].items.findIndex(item => !choices[item.index])
    if (index < 0) return
    setTab(0)
    setQuery('')
    setPage(Math.floor(index / perPage) + 1)
    requestAnimationFrame(() => document.querySelector<HTMLInputElement>('#sync-row-' + groups[0].items[index].index + ' input')?.focus())
  }
  const hasNext = groups[0].items.some(item => item.action === 'CONFLICT' && !choices[item.index])
  return <section id="sync-files" className={s.list}>
    <Tabs label="项目变更" tabs={groups.map(group => group.title + ' ' + group.items.length)} value={tab}
      onChange={next => { setTab(next); setQuery(''); setPage(1) }}>
      {groups[tab].items.length > perPage && <div className={s.search}>
        <Field label="在此页签搜索文件、模组 ID 或设置" value={query} onChange={value => { setQuery(value); setPage(1) }} />
        {query && <Button kind="link" onClick={() => { setQuery(''); setPage(1) }}>清除搜索</Button>}
      </div>}
      {query && <p role="status" className={s.count}>{items.length ? '找到 ' + items.length + ' 项' : '没有匹配项，试试文件名或模组 ID。'}</p>}
      <ul>
        {items.slice((page - 1) * perPage, page * perPage).map(item => item.action === 'CONFLICT'
          ? <Conflict key={item.index} item={item} value={choices[item.index]} compare={compare} choose={side => choose(item.index, side)} />
          : <Automatic key={item.index} item={item} />)}
      </ul>
      <Pages count={items.length} page={page} change={go} />
    </Tabs>
    {hasNext && <Button kind="link" onClick={nextConflict}>定位未处理的分歧<Icon name="arrow" /></Button>}
  </section>
}

export function Sync({ project, plan, run }: { project: Project; plan: SyncPlan; run: Run }) {
  const [choices, setChoices] = useState<Choices>({})
  const [confirm, setConfirm] = useState(false)
  const entries = plan.entries ?? []
  const { pending, added, replaced, removed, kept, bytes: size } = progress(entries, choices)
  const ready = plan.state === 'UPDATE' || plan.state === 'UNTRACKED'
  const back = () => run('cancel-sync')
  const untracked = plan.state === 'UNTRACKED'
  const settings = entries.filter(item => item.field)
  return <>
    <Heading title="同步项目" action={plan.plan && <Button kind="quiet" onClick={() => run('sync')}><Icon name="refresh" />重新检查</Button>}>
      {project.name}　·　{project.target}　·　{project.destination}
      {project.instance && <>　·　组包实例 {project.instance.name}</>}
    </Heading>
    {!plan.plan ? <>
      <SyncBar status={plan} run={run} />
      <Actions><Button onClick={back}>返回项目<Icon name="arrow" /></Button></Actions>
    </> : <>
      <div className={s.layout}>
        <div>
          <h2>{plan.conflicts ? '选择要保留的版本' : ready ? '核对将要同步的更改' : '已基于最新团队版本'}</h2>
          <p className={s.explain}>{untracked && plan.baseVersion ? '安装签名已核对。确认同步后，发布工具会以这个版本为起点，保留本地修改。' :
            untracked ? '本机缺少可核对的共同版本。请逐项确认不一致的文件和设置。' :
            plan.conflicts ? '只需处理双方都改过的内容。其余更改会自动合并。' :
              ready ? '本地单独修改的文件会保留。同步仅更新这台电脑上的项目。' : '可以返回项目，继续编辑本地文件。'}</p>
          <Comparison entries={entries} choices={choices} choose={(index, value) => setChoices(prev => ({ ...prev, [index]: value }))}
            compare={index => run('sync-detail', { plan: plan.plan, index: String(index) })} />
        </div>
        <aside>
          <h2>本次同步</h2>
          <dl>
            <dt>本地基于</dt><dd>{!plan.baseVersion ? '尚未确认' : <>{plan.baseVersion} <small>序号 {plan.baseRevision}</small></>}</dd>
            <dt>团队版本</dt><dd>{plan.remoteVersion} <small>序号 {plan.remoteRevision}</small></dd>
            {settings.map(item => <div key={item.field} className={s.setting}>
              <dt>{item.path}</dt>
              <dd>{item.action === 'CONFLICT' && !choices[item.index] ? '待选择' :
                item.action === 'LOCAL' || choices[item.index] === 'local' ? item.localValue : item.remoteValue}</dd>
            </div>)}
          </dl>
          <dl>
            <dt>新增</dt><dd>{added} 个文件</dd>
            <dt>更新</dt><dd>{replaced} 个文件</dd>
            <dt>移除</dt><dd data-remove={removed > 0}>{removed} 个文件</dd>
            <dt>保留本地</dt><dd>{kept} 个文件</dd>
            <dt>需要下载</dt><dd>{bytes(size)}</dd>
          </dl>
          {ready && <p>替换和移除的文件会先备份。同步后可以在项目页撤销，团队发布的版本不受影响。</p>}
          <Undo status={plan} run={run} />
        </aside>
      </div>
      {ready ? <Actions back={back} label="返回项目">
        <span role="status">{pending ? '还有 ' + pending + ' 项需要选择' : '可以同步到 ' + plan.remoteVersion}
          <small>{project.canBuild ? '同步后需要重新打包，才能发布下一版。' : '此项目只有验签公钥，可以同步文件。'}</small></span>
        <Button disabled={pending > 0} onClick={() => setConfirm(true)}>备份并同步<Icon name="arrow" /></Button>
      </Actions> : <Actions><Button onClick={back}>返回项目<Icon name="arrow" /></Button></Actions>}
      {confirm && <Confirm title={'同步到 ' + plan.remoteVersion + '？'} label="确认同步" close={() => setConfirm(false)}
        submit={() => run('apply-sync', { plan: plan.plan, choices })}>
        <p>将备份本地文件，新增 {added} 个、更新 {replaced} 个、移除 {removed} 个。同步后会重新扫描，当前页面还没打包的勾选和版本信息会重置。</p>
        {project.instance && <p>将直接更新组包实例「{project.instance.name}」。请先退出游戏。</p>}
        <p>请先保存正在编辑的文件。本次操作不会向团队发布新版本。</p>
      </Confirm>}
    </>}
  </>
}
