import { useEffect, useState } from 'react'
import type { Run, View } from './model'
import { Button, Buttons, Check, Field, Icon, Modal, Status, Tabs } from './controls'
import { BrandScene, ErrorMessage } from './Shared'
import s from './app.module.css'

function Archive({ zip }: { zip: boolean }) {
  return <svg aria-hidden="true" className={s.archive} viewBox="0 0 40 44">
    <path d="M5 2h21l9 9v31H5zM25 2v10h10" />
    {zip ? <>
      <path d="M14 3v3h3v3h-3v3h3v3h-3v3h3v3h-3" />
      <path fill="var(--accent)" stroke="none" d="M11 21h10v12H11zM14 27v3h4v-3z" fillRule="evenodd" />
    </> : <><path d="M11 19h17M11 25h17M11 31h10"/><path stroke="var(--accent)" d="M11 12h7" /></>}
  </svg>
}

interface WelcomeProps {
  view: View
  run: Run
  message: string
}

function ImportProject({ view, run, message, close }: WelcomeProps & { close: () => void }) {
  const [password, setPassword] = useState('')
  const [fingerprint, setFingerprint] = useState('')
  const [trusted, setTrusted] = useState(false)
  const [submitted, setSubmitted] = useState(false)
  const [sent, setSent] = useState(false)
  const short = !password.trim() || Array.from(password).length < 16
  const invalid = !!fingerprint.trim() && !/^[0-9a-f]{64}$/i.test(fingerprint.trim())
  const problem = sent && (message || view.error?.message)
  const mismatch = view.error?.code === 'HANDOFF_FINGERPRINT_MISMATCH'
  useEffect(() => {
    if (problem) {
      if (mismatch) setTrusted(false)
      document.getElementById(mismatch ? 'fingerprint' : 'password')?.focus()
    }
  }, [problem, mismatch, view.error])

  async function submit() {
    setSubmitted(true)
    if (short || invalid || !trusted) {
      document.getElementById(short ? 'password' : 'fingerprint')?.focus()
      return
    }
    const pending = run('import', { password, ...(fingerprint.trim() && { fingerprint: fingerprint.trim() }) })
    setSubmitted(false)
    setSent(false)
    setPassword('')
    await pending
    setSent(true)
  }
  return <Modal title="解锁交接包" close={close}>
    <p>将 {view.archive} 导入新目录 <code>{view.output}</code>。解密后的项目可能含明文私钥和存储凭据，请保存在仅自己能访问的位置。</p>
    <form className={s.form} onSubmit={e => { e.preventDefault(); void submit() }} autoComplete="off">
      <Field id="password" label="交接口令" password value={password} onChange={v => { setPassword(v); if (!mismatch) setSent(false) }}
        error={submitted && short ? '请输入至少 16 个字符，不能全为空白。' : problem && !mismatch ? problem : undefined} />
      <Field id="fingerprint" label="签名公钥指纹（可选）" value={fingerprint} onChange={v => { setFingerprint(v); if (mismatch) setSent(false) }}
        hint="可向交接人单独索取，用于核对签名身份。"
        error={submitted && invalid ? '请填写 64 位十六进制指纹。' : problem && mismatch ? problem : undefined} />
      <Check checked={trusted} onChange={setTrusted}>我已核对外层交接包的 SHA-256，确认来源可信</Check>
      <Buttons>
        <Button kind="quiet" onClick={close}>取消</Button>
        <Button type="submit" disabled={!trusted}>解密并导入</Button>
      </Buttons>
    </form>
  </Modal>
}

export function Welcome({ view, run, message }: WelcomeProps) {
  const [tab, setTab] = useState((view.error?.code.startsWith('HANDOFF_') || (view.preferArchive ?? !view.config)) ? 0 : 1)
  const [dismissed, setDismissed] = useState<View['error']>()
  const [decrypt, setDecrypt] = useState(false)
  const importing = tab === 0
  const file = importing ? view.archive : view.config
  const choose = () => run(importing ? 'choose-archive' : 'choose-project')
  const chooseTitle = importing ? '选择交接包' : '选择项目配置'
  return <div className={s.welcome}>
    <div>
      <h1>打开整合包项目</h1>
      <Tabs tabs={['导入交接包', '已有项目']} label="打开方式" value={tab} onChange={index => {
        if (tab !== index) setDismissed(view.error)
        setTab(index)
      }}>
        {!decrypt && view.error !== dismissed && <ErrorMessage view={view} run={run} />}
        <p className={s.description}>{importing
          ? '首次接手时，选择交接人发来的加密文件 project.zip，并准备好单独收到的口令。'
          : '选择项目里的 publisher.toml，继续打包或恢复上次未完成的发布。'}</p>
        {file ? <>
          <div className={s.file}>
            <Archive zip={importing} />
            <div>
              <strong>{file.split('/').at(-1)}</strong>
              <small>{importing ? '项目交接包' : file.includes('/') ? '所在目录 · ' + file.split('/')[0] : '发布项目配置'}</small>
            </div>
            <Status tone="ok">已找到</Status>
          </div>
          {importing && <div className={s.destination}>
            <small>{view.occupied ? `目录 ${view.output} 已存在，不会覆盖。${view.config ? '可切换到「已有项目」。' : ''}`
              : `导入到新目录 ${view.output}，原文件保留。`}</small>
            {view.desktop && <Button kind="link" onClick={() => run('choose-output')}>更改位置</Button>}
            {!view.desktop && view.occupied && <small>可用 <code>web --output 新目录</code> 重新启动。</small>}
          </div>}
          <div className={s.start}>
            <Button kind="brand" disabled={importing && view.occupied}
              onClick={() => importing ? setDecrypt(true) : run('open')}>
              {importing ? '导入交接包' : '打开项目'}<Icon name="arrow" />
            </Button>
            {view.desktop && <Button kind="link" onClick={choose}>选择其他文件</Button>}
          </div>
        </> : view.desktop ? <div className={s.start}>
          <Button kind="brand" onClick={choose}><Icon name="open" />{chooseTitle}</Button>
        </div> : <div className={s.noPicker}>
          <Status tone="wait">当前目录未找到{importing ? '交接包' : '项目配置'}</Status>
          <p>本机没有可用的文件窗口。请在文件所在目录重启，或用 <code>{importing ? 'web --input 交接包路径' : 'web --config 配置路径'}</code> 指定。</p>
          <Button kind="link" onClick={() => run('home')}><Icon name="refresh" />重新查找</Button>
        </div>}
      </Tabs>
      {decrypt && <ImportProject view={view} run={run} message={message} close={() => setDecrypt(false)} />}
    </div>
    <BrandScene />
  </div>
}

export function Pair({ message, connect }: { message: string; connect: (value: string) => void }) {
  const [key, setKey] = useState('')
  const [invalid, setInvalid] = useState(false)
  return <div className={s.welcome}>
    <div>
      <h1>连接本机发布工具</h1>
      <p className={s.sub}>从启动工具的终端复制本机配对码。配对码仅供你本人使用，请勿转发或截图。</p>
      <form className={s.form} autoComplete="off" onSubmit={e => {
        e.preventDefault()
        if (!/^[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}$/i.test(key.trim())) {
          setInvalid(true)
          document.getElementById('pairing')?.focus()
          return
        }
        connect(key)
        setKey('')
      }}>
        <Field id="pairing" label="本机配对码" password value={key} autoFocus={!!message} onChange={value => { setKey(value); setInvalid(false) }}
          error={invalid ? '请复制终端中完整的配对码。' : !key && message || undefined} />
        <div className={s.start}><Button kind="brand" type="submit">连接工具<Icon name="arrow" /></Button></div>
      </form>
    </div>
    <BrandScene />
  </div>
}
