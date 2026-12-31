import { Fragment, useState } from 'react'
import type { ReactNode } from 'react'
import { Button, Buttons, Icon, Modal, RevealButton, Status } from './controls'
import type { ModConflict, Project, Run, View } from './model'
import { modConflictAdvice } from './sync'
import s from './app.module.css'

export function BrandScene() {
  return <figure className={s.scene} aria-hidden="true">
    <img className={s.lake} src="/lake.webp" alt="" />
    <img className={s.fox} src="/curious-fox.svg" alt="" />
    <i /><i /><i /><i />
  </figure>
}

export function Disclosure({ title, children, initial = false }: {
  title: string; children: ReactNode; initial?: boolean
}) {
  const [shown, setShown] = useState(initial)
  return <section className={s.details}>
    <button type="button" aria-expanded={shown} onClick={() => setShown(!shown)}>{title}<i /></button>
    {shown && <div>{children}</div>}
  </section>
}

export function Warnings({ items }: { items: string[] }) {
  if (!items.length) return null
  return <Disclosure title={`有 ${items.length} 条提醒，请在继续前核对`}>
    <ul className={s.notes}>{items.map((text, index) => <li key={index}>{text}</li>)}</ul>
  </Disclosure>
}

function ModConflictDetails({ conflict, group, run }: { conflict: ModConflict; group: number; run?: Run }) {
  const { source, advice } = modConflictAdvice(conflict)
  return <div className={s.modConflict}>
    <strong>Mod ID <bdi>{conflict.modIds.join('、')}</bdi></strong>
    <span>{source}</span>
    <dl className={s.data}>
      {(['local', 'remote', 'base'] as const).map(side => conflict[side].length > 0 &&
        <Fragment key={side}>
          <dt>{{ local: '本地文件', remote: '团队版本', base: '共同版本' }[side]}</dt>
          <dd>{conflict[side].map((path, index) => <div key={path} className={s.conflictFile}>
            <code dir="auto">{path}</code>
            {side === 'local' && run && <RevealButton path={path}
              onClick={() => run('reveal-mod', { id: `${group}:${index}` })} />}
          </div>)}</dd>
        </Fragment>)}
    </dl>
    <p>{advice}</p>
  </div>
}

export function ErrorMessage({ view, run }: { view: View; run: Run }) {
  const error = view.error ?? (view.page !== 'sync' && view.releaseError)
  if (!error) return null
  return <section role="alert" tabIndex={-1} className={s.error}>
    <Status tone="fail">{error.modConflicts ? '模组同步冲突' : view.error ? '操作未完成' : '上次发布检查未通过'}</Status> <code>{error.code}</code>
    <p>{error.message}</p>
    {error.modConflicts?.map((conflict, index) => <ModConflictDetails key={index} group={index}
      conflict={conflict} run={view.desktop ? run : undefined} />)}
    {error.revealMessage && <p>{error.revealMessage}</p>}
    {view.project && ['SYNC_REQUIRED', 'REVISION_CONFLICT', 'SYNC_CHANGED', 'SYNC_RECOVERY', 'SYNC_MOD_CONFLICT'].includes(error.code) &&
      <Button kind="link" onClick={() => run('sync')}>检查项目更新</Button>}
    {view.page !== 'result' && ['PROJECT_CHANGED', 'OUTPUT_CHANGED'].includes(error.code) &&
      <Button kind="link" onClick={() => run('open')}>重新打开项目</Button>}
    {error.code === 'CANDIDATE_CHANGED' && view.page === 'review' &&
      <Button kind="link" onClick={() => run('candidate')}>重新读取签名包</Button>}
    {error.code === 'INPUT_CHANGED' && <Button kind="link" onClick={() => run('scan')}>重新扫描并重置选择</Button>}
  </section>
}

export function Heading({ title, children, action }: { title: string; children: ReactNode; action?: ReactNode }) {
  return <div className={s.heading}>
    <div><h1>{title}</h1><div className={s.sub}>{children}</div></div>
    {action}
  </div>
}

export function Summary({ project }: { project: Project }) {
  const game = project.game
  return <span>{project.id}　·　Minecraft {game.minecraft}　·　{game.loader} {game.loader_version}</span>
}

export function Target({ project }: { project: Project }) {
  return <dl className={s.data}>
    <dt>发布目标</dt><dd>{project.target} · {project.storageOnly ? '仅验证存储' : '验证公开下载'}</dd>
    <dt>存储位置</dt><dd>{project.destination}</dd>
    <dt>订阅地址</dt><dd><code>{project.url}</code></dd>
    {project.instance && <><dt>组包实例</dt><dd>{project.instance.name}</dd></>}
  </dl>
}

export function Actions({ back, label, children }: { back?: () => void; label?: string; children: ReactNode }) {
  return <div className={s.actions}>
    {back && <Button kind="quiet" onClick={back}><Icon name="back" />{label || '返回'}</Button>}
    <div>{children}</div>
  </div>
}

export function Confirm({ title, label, close, submit, children, danger = false }: {
  title: string; label: string; close: () => void; submit: () => void; children: ReactNode; danger?: boolean
}) {
  return <Modal title={title} close={close}>
    {children}
    <Buttons>
      <Button kind="quiet" onClick={close}>取消</Button>
      <Button kind={danger ? 'danger' : 'primary'} onClick={() => { close(); submit() }}>{label}</Button>
    </Buttons>
  </Modal>
}
