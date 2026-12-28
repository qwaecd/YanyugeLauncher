import { useState } from 'react'
import { Button, Check, Icon, Status } from './controls'
import { Actions, Confirm, Disclosure, Heading, Target, Warnings } from './Shared'
import { DiffTable, UploadTable } from './FileList'
import { bytes, differences, fields, uploads } from './files'
import { hasConflict, outcome } from './outcome'
import type { Candidate, Plan, Project, Result, Run, View } from './model'
import s from './app.module.css'

interface Props {
  project: Project
  candidate: Candidate
  view: View
  run: Run
}

const states: Record<string, string> = {
  SYNCED: '与本地一致', DIFFERENT: '与本地不同', MISSING: '没有清单', INVALID: '未通过校验', UNAVAILABLE: '暂时无法访问',
}

function Checks({ view, run }: Pick<Props, 'view' | 'run'>) {
  const [verify, setVerify] = useState(false)
  const status = view.status
  function state(value: string, revision?: string, version?: string) {
    return <Status tone={value === 'SYNCED' ? 'ok' : value === 'INVALID' ? 'fail' : 'wait'}>
      {states[value] ?? value}{revision && ` · ${version}（序号 ${revision}）`}
    </Status>
  }
  return <section className={s.checks}>
    <h2>远端检查</h2>
    <p className={s.sub}>查看状态会读取存储和公开清单。完整复验会下载全部来源，两项检查都不会上传或登记发布。</p>
    <div className={s.tools}>
      <Button kind="link" onClick={() => run('status')}><Icon name="refresh" />{status ? '更新状态' : '查看状态'}</Button>
      <Button kind="link" onClick={() => setVerify(true)}>完整远端复验</Button>
    </div>
    {status && <div role="status">
      <dl className={s.data}>
        <dt>存储清单</dt><dd>{state(status.storageState, status.storageRevision, status.storageVersion)}</dd>
        <dt>公开清单</dt><dd>{state(status.publicState, status.publicRevision, status.publicVersion)}</dd>
        <dt>存储写入</dt><dd>{status.pendingTransaction ? '上次写入中断，请保留原包' : '没有待恢复的写入'}</dd>
      </dl>
      {status.publicError && <p className={s.alert}>{status.publicError.message}</p>}
    </div>}
    {view.verified != null && <Status tone="ok">完整复验通过，已核对 {view.verified} 条下载来源。</Status>}
    {verify && <Confirm title="下载全部来源并复验？" label="开始复验" close={() => setVerify(false)} submit={() => run('verify')}>
      <p>会读取公开清单、签名并逐项下载，核对文件长度与 SHA-256。一个文件有多个来源时会下载多次，可能消耗较多流量。</p>
    </Confirm>}
  </section>
}

function Identity({ candidate }: { candidate: Candidate }) {
  return <span className={s.identity}><span>{candidate.name}</span><span>{candidate.version}</span><span>序号 {candidate.revision}</span></span>
}

function Fingerprint({ candidate }: { candidate: Candidate }) {
  return <Disclosure title="查看清单指纹与更新说明">
    <p>清单 SHA-256</p><code>{candidate.manifestSha256}</code>
    <p className={s.multiline}>{candidate.notes || '此版本没有更新说明。'}</p>
  </Disclosure>
}

function Built({ project, candidate, view, run }: Props) {
  const rows = differences(candidate)
  const local = candidate.files.filter(f => f.providers.includes('http'))
  return <>
    <Heading title="核对打包结果" action={<Status tone="ok">本地验签通过</Status>}><Identity candidate={candidate} /></Heading>
    {candidate.unchanged && <p className={s.notice}>内容没有变化，已保留原清单和签名。</p>}
    <Warnings items={view.warnings || []} />
    <div className={s.columns}>
      <section>
        <h2>文件差异</h2>
        <p className={s.sub}>{candidate.baseline === 'NONE'
          ? '本机没有可对比的成功记录，文件均列为新增。请在预演时核对远端版本。'
          : `对比上次${candidate.baseline === 'SYNCED' ? '同步' : candidate.baseline === 'STORED' ? '存储' : '发布'}的 ${candidate.previousVersion}（序号 ${candidate.previousRevision}）。`}</p>
        <p className={s.counts}>{['新增', '修改', '移除'].map(label =>
          <span key={label}>{label} <b>{rows.filter(r => r.change === label).length}</b></span>)}</p>
        {candidate.removed.length > 0 && <p className={s.sub}>移除表示新版清单不再包含这些文件。请确认没有漏选仍要分发的内容。</p>}
        {!!candidate.metadata.length && <p className={s.sub}>其他变更　{candidate.metadata.map(key => fields[key] || key).join('、')}</p>}
        {candidate.metadata.includes('game.loader.version') && <p className={s.alert}>加载器从 {candidate.previousLoader} 变为 {project.game.loader_version}。请确认玩家已使用支持换版的启动器。</p>}
        <DiffTable candidate={candidate} />
      </section>
      <section>
        <h2>发布目标</h2>
        <Target project={project} />
        <p className={s.description}>共 {candidate.files.length} 个文件，其中 {local.length} 个由团队托管。预演会访问存储并计算实际上传量，不写入远端。</p>
        {local.length < candidate.files.length && <p className={s.description}>另有 {candidate.files.length - local.length} 个文件使用外部平台。正式发布只复验清单、签名和自托管文件，外部链接需另做完整远端复验。</p>}
        <Fingerprint candidate={candidate} />
        <Checks view={view} run={run} />
      </section>
    </div>
    <Actions back={() => run('review')} label="返回打包设置">
      <Button kind={hasConflict(view) ? 'secondary' : 'quiet'} onClick={() => run('candidate')}>重新读取签名包</Button>
      {!hasConflict(view) && <Button onClick={() => run('preview')}>开始预演<Icon name="arrow" /></Button>}
    </Actions>
  </>
}

function Amounts({ plan }: { plan: Plan | Result }) {
  return <dl className={s.data}>
    <dt>{plan.state === 'DRY_RUN' ? '需要上传' : '本次上传'}</dt>
    <dd><strong>{plan.uploadObjects} 个文件 · {bytes(plan.uploadBytes)}</strong></dd>
    <dt>可直接复用</dt><dd>{plan.skipObjects} 个文件 · {bytes(plan.skipBytes)}</dd>
    <dt>清单与签名</dt><dd>{plan.metadataUnchanged ? '保持不变' : plan.recovering ? '继续未完成的切换' : '提交并复验'}</dd>
  </dl>
}

function Preview({ project, candidate, plan, run }: Props & { plan: Plan }) {
  const [allowed, setAllowed] = useState(false)
  const [confirm, setConfirm] = useState(false)
  const files = uploads(plan, candidate)
  return <>
    <Heading title={plan.recovering ? '核对恢复计划' : '核对发布计划'} action={<Status tone="ok">已预演，未写入远端</Status>}>
      <Identity candidate={candidate} />
    </Heading>
    <div className={s.columns}>
      <section>
        <h2>上传内容</h2>
        <Amounts plan={plan} />
        <p className={s.sub}>只统计团队托管的文件，相同内容只计算一次。清单与签名单独处理。</p>
        {plan.recovering && <p className={s.notice}>发现与本次签名包匹配的未完成发布。工具会复查已有文件，并从中断处继续。</p>}
        {files.length > 0 && <Disclosure title={`查看 ${files.length} 个待上传文件`} initial={files.length < 5}>
          <UploadTable files={files} />
        </Disclosure>}
        <Fingerprint candidate={candidate} />
      </section>
      <section>
        <h2>发布到 {project.target}</h2>
        <Target project={project} />
        <p className={s.sub}>{plan.storageRevision ? `当前存储序号为 ${plan.storageRevision}。`
          : plan.recovering ? '存储正在切换版本。' : '目标存储没有现有清单。'}</p>
        <p className={s.description}>{plan.metadataUnchanged && plan.uploadObjects === 0
          ? '无需重复上传，确认后将复查存储。' : '确认后将写入并复查目标存储。'}
          {project.storageOnly ? '此目标仅验证存储，仍需单独确认玩家能否下载。'
            : '随后从玩家使用的公开地址验证下载。'}</p>
        <Check checked={allowed} onChange={setAllowed}>我已核对目标和版本，确认有权分发这些文件，并且只有我在发布</Check>
      </section>
    </div>
    <Actions back={() => run('built')} label="返回文件差异">
      <Button kind="quiet" onClick={() => run('preview')}><Icon name="refresh" />重新预演</Button>
      <Button disabled={!allowed} onClick={() => setConfirm(true)}>{plan.recovering ? '继续发布' : '正式发布'}<Icon name="arrow" /></Button>
    </Actions>
    {confirm && <Confirm title={`确认发布到 ${project.target}？`} label="确认发布" danger close={() => setConfirm(false)}
      submit={() => run('publish', { confirm: plan.confirm })}>
      <p><Identity candidate={candidate} /></p>
      <p>{project.destination}</p>
      <p><code>{project.url}</code></p>
      <p>本次需上传 {plan.uploadObjects} 个文件，共 {bytes(plan.uploadBytes)}。{plan.metadataUnchanged
        ? '将复查现有清单并更新发布记录。' : '将提交清单与签名，可能影响正在更新的玩家。'}</p>
    </Confirm>}
  </>
}

function Outcome({ project, candidate, view, run }: Props) {
  const { result } = view
  const { title, advice, action } = outcome(view, candidate)
  const done = action === 'complete'
  return <>
    <Heading title={title} action={<Status tone={done ? 'ok' : action === 'retry' ? 'wait' : 'fail'}>
      {done ? '已记入发布历史' : '保留原签名包'}
    </Status>}>
      <Identity candidate={candidate} />
    </Heading>
    <div className={s.columns}>
      <section>
        <h2>{done ? '本次发布' : '下一步怎么做'}</h2>
        <p className={s.description}>{advice}</p>
        {result?.publicError && <p className={s.alert}>上次发布时的错误　{result.publicError.message}</p>}
        {result && <Amounts plan={result} />}
        <Fingerprint candidate={candidate} />
      </section>
      <section><h2>发布目标</h2><Target project={project} /><Checks view={view} run={run} /></section>
    </div>
    <Actions>
      {action === 'retry' && <>
        <Button kind="quiet" onClick={() => run('candidate')}>返回文件差异</Button>
        <Button onClick={() => run('preview')}>用原包重新预演<Icon name="arrow" /></Button>
      </>}
      {action === 'reread' && <Button onClick={() => run('candidate')}>重新读取签名包</Button>}
      {(done || action === 'review') && <Button onClick={() => run('open')}>返回项目<Icon name="arrow" /></Button>}
    </Actions>
  </>
}

export function Release(props: Props) {
  if (props.view.page === 'preview' && props.view.plan)
    return <Preview key={props.view.plan.confirm} {...props} plan={props.view.plan} />
  if (props.view.page === 'result') return <Outcome {...props} />
  return <Built {...props} />
}
