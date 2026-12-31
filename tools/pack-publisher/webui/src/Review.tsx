import { useState } from 'react'
import { Button, Check, Field, Icon, Select, Status } from './controls'
import { Actions, Confirm, Disclosure, Heading, Summary, Target, Warnings } from './Shared'
import { FileList } from './FileList'
import { InstanceSource } from './InstanceSource'
import { needsSync, SyncBar } from './SyncProject'
import type { Draft } from './files'
import { buildFields, bytes } from './files'
import type { Project, Run, View } from './model'
import s from './app.module.css'

const modes = [
  { value: 'online', label: '按项目设置查询', hint: '仅向项目启用的平台查询已识别模组，优先复用有效缓存。' },
  { value: 'offline', label: '离线 · 复用缓存', hint: '不联网，可能复用过期记录。未找到下载来源的文件由团队托管。' },
  { value: 'local', label: '全部由团队托管', hint: '跳过平台和缓存。所有文件都需有分发许可，并占用团队存储。' },
  { value: 'refresh', label: '重新查询平台', hint: '联网刷新平台来源记录，仍尊重项目指定的自托管规则。' },
]

function History({ project }: { project: Project }) {
  const last = project.history
  if (last.state === 'SYNCED') return <p className={s.sub}>本机上次同步的团队版本为 {last.version}，序号 {last.revision}。</p>
  return <p className={s.sub}>{last.version
    ? `本机上次${last.state === 'PUBLISHED' ? '公开验证' : '存储验证'}通过的版本为 ${last.version}，序号 ${last.revision}。`
    : '本机还没有成功记录，预演时会检查远端版本。'}</p>
}

export function Review({ project, view, run, draft, update }: {
  project: Project; view: View; run: Run; draft: Draft; update: (next: Partial<Draft>) => void
}) {
  const { scan, desktop } = view
  const required = needsSync(view.syncStatus)
  const recovering = view.syncStatus?.state === 'RECOVERY'
  const continueTeam = project.canBuild && !project.history.pending && project.history.state === 'SYNCED'
    && view.syncStatus?.state === 'CURRENT'
  const [target, setTarget] = useState('')
  const [rescan, setRescan] = useState(false)
  const [replace, setReplace] = useState(false)
  const [submitted, setSubmitted] = useState(false)
  const mode = modes.find(m => m.value === draft.mode)!
  const size = scan?.files.reduce((sum, file, i) => sum + (draft.selected.has(i) ? file.size || 0 : 0), 0) ?? 0
  function build() {
    if (scan) void run('build', buildFields(scan.files, draft))
  }
  function submit() {
    setSubmitted(true)
    if (!draft.version.trim()) {
      document.getElementById('version')?.focus()
      return
    }
    if (project.hasOutput) setReplace(true)
    else build()
  }

  return <>
    <Heading title={project.name} action={project.targets.length > 1 ?
      <div className={s.target}><Select label="发布目标" value={project.target}
        options={project.targets.map(value => ({ value, label: value }))} onChange={setTarget} /></div> :
      <Status tone="active">目标 · {project.target}</Status>}>
      <Summary project={project} />
    </Heading>
    {view.notice && <div role="status" className={s.notice}>
      <Status tone="ok">{view.notice}</Status>
      {view.fingerprint && <small>签名公钥指纹　<code>{view.fingerprint}</code></small>}
    </div>}
    <InstanceSource project={project} view={view} run={run} />
    {view.syncStatus && <SyncBar status={view.syncStatus} run={run} />}
    {project.history.pending && !recovering && <p className={s.alert}>此订阅有未完成的发布。请保留原项目和签名包，用原目标重新预演，暂时不要重新打包。</p>}
    {!project.history.pending && !project.storageOnly && project.history.state === 'STORED' &&
      <p className={s.notice}>此订阅的最近一次记录只通过了存储验证。若要完成公开验证，请先读取原签名包并查看状态。</p>}
    <Warnings items={[...project.warnings, ...scan?.warnings ?? []]} />
    {recovering || project.instanceError ? <Target project={project} /> : !scan ? <div className={s.columns}>
      <section>
        <h2>{project.hasOutput ? '已有本地签名包' : '准备打包'}</h2>
        <History project={project} />
        <p className={s.description}>{project.hasOutput && continueTeam
          ? '同步会保留原来的签名包。要包含刚同步的文件，请点「准备新版本」重新打包。'
          : project.hasOutput
          ? '继续上次发布时，先读取签名包并核对差异。文件和签名将在本机重新验证。'
          : !project.canBuild ? '该项目仅设置了验签公钥。请联系打包成员提供完整的签名包，再重新打开项目。'
            : project.history.pending ? '未找到原签名包，请向之前的发布人核对项目备份。' : '检查项目配置中的输入目录，扫描通过后即可选择文件。'}</p>
        <div className={s.inline}>
          {project.hasOutput && <Button kind={required || continueTeam ? 'secondary' : 'primary'} onClick={() => run('candidate')}>读取签名包<Icon name="arrow" /></Button>}
          {project.canBuild && !project.history.pending && !(project.instance && required) &&
            <Button kind={required || (project.hasOutput && !continueTeam) ? 'secondary' : 'primary'} onClick={() => run('scan')}>
              {project.hasOutput ? '准备新版本' : '扫描游戏文件'}
            </Button>}
          {!project.hasOutput && (!project.canBuild || project.history.pending) &&
            <Button kind="secondary" onClick={() => run('open')}>重新打开项目</Button>}
        </div>
      </section>
      <section><h2>目标信息</h2><Target project={project} /></section>
    </div> : <>
      <div className={s.columns}>
        <section>
          <div className={s.sectionHead}><h2>打包文件</h2>
            <div className={s.tools}>
              {desktop && <Button kind="quiet" onClick={() => run('folder')}><Icon name="folder" />打开文件夹</Button>}
              <Button kind="link" onClick={() => setRescan(true)}><Icon name="refresh" />重新扫描</Button>
            </div>
          </div>
          {scan.errors.length > 0 && <div role="alert" className={s.alert}>
            <p>请在项目中解决以下问题，再重新扫描。</p>
            <ul className={s.notes}>{scan.errors.map((message, i) => <li key={i}>{message}</li>)}</ul>
          </div>}
          <FileList scan={scan} draft={draft} update={update}
            reveal={desktop ? index => run('reveal-file', { scanId: scan.id, index }) : undefined} />
        </section>
        <section>
          <h2>版本与来源</h2>
          <History project={project} />
          <div className={s.form}>
            <Field id="version" label="版本名称" value={draft.version} onChange={version => update({ version })}
              error={submitted && !draft.version.trim() ? '请填写要展示给玩家的版本名称。' : undefined}
              hint={project.revision === 'auto' ? '发布序号由工具自动确定。' : '项目指定的发布序号为 ' + project.revision + '。'} />
            {project.hasNotes && <Check checked={draft.useNotes} onChange={useNotes => update({ useNotes })}>沿用项目内的更新说明</Check>}
            {!draft.useNotes && <Field label="给玩家的更新说明（可选）" multiline value={draft.notes} onChange={notes => update({ notes })} />}
            <Select label="下载来源" options={modes} value={draft.mode} onChange={mode => update({ mode })} />
            <small>{mode.hint}</small>
          </div>
          <Disclosure title="查看发布位置"><Target project={project} /></Disclosure>
          {project.hasOutput && <Button kind="link" onClick={() => run('candidate')}>沿用已有签名包</Button>}
        </section>
      </div>
      <Actions>
        <span aria-live="polite">{draft.selected.size ? `已选 ${draft.selected.size} 个文件 · ${bytes(size)}` : '请至少选择一个文件'}
          <small>本次选择和版本信息不会改写项目配置。</small></span>
        {required ? <Button kind="secondary" onClick={() => run('sync')}>先核对团队变更<Icon name="arrow" /></Button> :
          <Button onClick={submit} disabled={!draft.selected.size || !!scan.errors.length}>打包并签名<Icon name="arrow" /></Button>}
      </Actions>
    </>}
    {target && <Confirm title="切换发布目标？" label="切换目标" close={() => setTarget('')} submit={() => run('open', { target })}>
      <p>将重新读取 {target} 的配置、文件与历史。本页未打包的修改会丢失。</p>
    </Confirm>}
    {rescan && <Confirm title="重新扫描游戏文件？" label="重新扫描" close={() => setRescan(false)} submit={() => run('scan')}>
      <p>文件选择、安装方式、版本信息与来源设置将恢复为项目默认值。已有签名包会保留。</p>
    </Confirm>}
    {replace && <Confirm title="替换本地签名包？" label="重新打包" close={() => setReplace(false)} submit={build}>
      <p>验证通过后，{project.target} 的本地候选将换成这次的打包结果。远端内容保持不变。如要恢复失败的发布，请取消并沿用已有签名包。</p>
    </Confirm>}
  </>
}
