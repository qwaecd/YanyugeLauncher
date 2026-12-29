import { useEffect, useRef, useState } from 'react'
import { createRoot } from 'react-dom/client'
import { Busy, Button, Buttons, Icon, Modal, Tick } from './controls'
import { Confirm, ErrorMessage } from './Shared'
import { Pair, Welcome } from './Welcome'
import { Review } from './Review'
import { Sync } from './SyncProject'
import { Release } from './Release'
import { createDraft } from './files'
import { useSession } from './session'
import type { Page, Project, Run, View } from './model'
import './tokens.css'
import s from './app.module.css'

const stages: [Page, string][] = [
  ['home', '打开项目'], ['review', '选择文件'], ['built', '核对打包'], ['preview', '预演发布'], ['result', '发布结果'],
]

function Steps({ page, done }: { page: Page; done: boolean }) {
  const current = stages.findIndex(([step]) => step === (page === 'sync' ? 'review' : page))
  return <ol aria-label="发布进度" className={s.steps}>
    {stages.map(([id, name], index) => {
      const passed = index < current || index === current && done
      return <li key={id} aria-current={index === current ? 'step' : undefined} data-passed={passed}>
        <span className={s.number}>{passed ? <Tick /> : index + 1}</span>
        <span>{page === 'sync' && id === 'review' ? '同步项目' : name}</span>
      </li>
    })}
  </ol>
}

function Help({ close }: { close: () => void }) {
  return <Modal title="第一次发布" close={close} wide>
    <ol className={s.help}>
      <li><strong>接手项目。</strong> 向交接人核对外层压缩包的 SHA-256，再解压并打开其中的 project.zip。已导入的项目直接选择 publisher.toml。</li>
      <li><strong>团队组包。</strong> 先在开发版启动器的测试实例设置里开启组包模式。关闭游戏，在这里切换到测试目标，选择组包实例并确认绑定。日常游玩测试无需绑定。</li>
      <li><strong>检查更新。</strong> 先查看团队的变更。两边改了同一文件时，选择要保留的一份。确认同步会自动备份，想撤销时请先回到项目页。</li>
      <li><strong>准备文件。</strong> 在游戏文件夹放入新文件并重新扫描。仅勾选需要分发的内容，确认没有个人数据。可选模组会随包安装，玩家可以在启动器内停用。</li>
      <li><strong>打包并核对。</strong> 填写玩家看到的版本与说明。打包后核对增删、来源和目标。文件移除、加载器换版需要特别留意。</li>
      <li><strong>预演并发布。</strong> 预演只读取目标。核对上传量与订阅地址，确认授权和分发许可，再单独确认发布。</li>
      <li><strong>中断后恢复。</strong> 重新打开项目并读取原签名包，查看状态。排除连接问题后用同一份包再次预演并确认发布。冲突时保留文件和记录，请团队核对。</li>
    </ol>
    <p>请保留启动工具的终端，不要转发配对码。关闭网页不会停止服务，完成后请点「退出工具」。</p>
    <Buttons><Button kind="secondary" onClick={close}>关闭</Button></Buttons>
  </Modal>
}

function Workspace({ project, view, run }: { project: Project; view: View; run: Run }) {
  const [draft, setDraft] = useState(() => createDraft(project, view.scan))
  if (view.page === 'sync' && view.sync) return <Sync key={view.sync.plan ?? view.sync.state}
    plan={view.sync} project={project} run={run} />
  if (view.page === 'review') return <Review view={view} project={project} run={run} draft={draft}
    update={patch => setDraft(previous => ({ ...previous, ...patch }))} />
  if (view.candidate) return <Release view={view} project={project} run={run} candidate={view.candidate} />
  return <Button onClick={() => run('open')}>重新读取项目</Button>
}

function App() {
  const { view, run, connect, task, connection, message, cancelPicker } = useSession()
  const [modal, setModal] = useState<'help' | 'stop' | 'home'>()
  const close = () => setModal(undefined)
  const main = useRef<HTMLElement>(null)
  const ready = connection === 'ready'
  const page = ready ? view?.page : undefined
  const home = page === 'home'
  const finished = !!view?.result && !view.result.publicPending && !view.error
  const lastPage = useRef<Page>(undefined)
  useEffect(() => {
    if (task || !ready) return
    const moved = page !== lastPage.current
    lastPage.current = page
    if (main.current?.querySelector('dialog[open]')) return
    if (view?.error || message) {
      const alert = main.current?.querySelector<HTMLElement>('[role="alert"]')
      alert?.focus({ preventScroll: true })
      alert?.scrollIntoView({ block: 'nearest' })
    } else if (moved) {
      main.current?.focus({ preventScroll: true })
      window.scrollTo({ top: 0 })
    }
  }, [page, task, ready, view?.error, message])

  return <div className={s.shell}>
    <header className={s.header}>
      <div className={s.brand}>
        <picture><source media="(max-width: 760px)" srcSet="/yanyuge-mark.svg" />
          <img alt="烟雨阁" width="158" src="/yanyuge-horizontal.svg" /></picture>
        <span>整合包发布工具</span>
      </div>
      <nav aria-label="工具">
        {page && !home && <Button kind="quiet" onClick={() => setModal('home')} aria-label="切换项目">
          <Icon name="open" /><span>切换项目</span>
        </Button>}
        <Button kind="quiet" onClick={() => setModal('help')} aria-label="使用帮助">
          <Icon name="help" /><span>使用帮助</span>
        </Button>
        {page && <Button kind="quiet" onClick={() => setModal('stop')} aria-label="退出工具">
          <Icon name="exit" /><span>退出工具</span>
        </Button>}
      </nav>
    </header>
    {page && <Steps page={page} done={finished} />}
    <main ref={main} tabIndex={-1} className={s.main}>
      {ready && view && <>
        {message && <div role="alert" className={s.alert} tabIndex={-1}>{message}</div>}
        {!home && <ErrorMessage view={view} run={run} />}
        {home ? <Welcome key={[view.config, view.archive, view.preferArchive, view.output, view.occupied].join('|')}
          view={view} run={run} message={message} /> :
          view.project && <Workspace key={view.scan?.id ?? view.project.target} project={view.project} view={view} run={run} />}
      </>}
      {connection === 'pair' && <Pair message={message} connect={connect} />}
      {connection === 'loading' && <p role="status">正在连接本机服务…</p>}
      {connection === 'lost' && <div className={s.end}>
        <h1>与本机服务的连接中断</h1>
        <p>操作可能仍在进行。请保留原项目，确认终端仍在运行后重新连接。重新连接只会读取进度。</p>
        <Button onClick={() => connect()}>重新连接</Button>
      </div>}
      {connection === 'stopped' && <div className={s.end}>
        <h1>发布工具已退出</h1><p>可以关闭此页面。下次启动时选择已有项目即可继续。</p>
      </div>}
    </main>
    <footer className={s.footer}>
      <span><Icon name="monitor" />{connection === 'stopped' ? '本机服务已停止' : '仅在本机运行'}</span>
      {ready && view?.proxy && <span>本次使用代理</span>}
      {page && <span>操作期间请保留启动工具的终端</span>}
    </footer>
    {modal === 'help' && <Help close={close} />}
    {modal === 'home' && <Confirm title="切换项目？" label="切换项目" close={close} submit={() => run('home')}>
      <p>文件选择、未打包的修改和本次预演将清除。磁盘上的文件、签名包和发布记录会保留。</p>
    </Confirm>}
    {modal === 'stop' && <Confirm title="退出本机发布工具？" label="退出工具" close={close} submit={() => run('stop')}>
      <p>将停止本机服务。未打包的修改和本次预演将清除，已生成的签名包和发布记录会保留。</p>
    </Confirm>}
    {task && <Busy task={task} cancelPicker={cancelPicker} />}
  </div>
}

createRoot(document.getElementById('root')!).render(<App />)
