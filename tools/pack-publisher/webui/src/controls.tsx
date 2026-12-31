import { useEffect, useId, useLayoutEffect, useRef, useState } from 'react'
import type { ButtonHTMLAttributes, KeyboardEvent, ReactNode } from 'react'
import type { Task } from './model'
import s from './controls.module.css'

const icons = {
  arrow: 'M3 12h17m-7-7 7 7-7 7',
  back: 'M21 12H4m7-7-7 7 7 7',
  folder: 'M2 19V5h8l2 3h10v11zM3 11h18',
  open: 'M3 19V5h8l2 3h8v3M3 19l3-8h16l-3 8z',
  refresh: 'M4 10a8 8 0 1 1 1 7m-1-7V4m0 6h6',
  help: 'M22 12a10 10 0 1 1-20 0 10 10 0 1 1 20 0M9 9a3 3 0 1 1 4 2.8q-1 .4-1 1.7M12 17h.01',
  monitor: 'M3 4h18v13H3zM12 17v4M8 21h8',
  lock: 'M5 10h14v11H5zM8 10V7a4 4 0 0 1 8 0v3M12 15v2',
  exit: 'M12 2v10m-6-7a10 10 0 1 0 12 0',
  eye: 'M2 12Q12-3 22 12 12 27 2 12ZM15 12a3 3 0 1 1-6 0 3 3 0 1 1 6 0',
  hidden: 'M3 3l18 18M9 5Q16 3 22 12l-3 4M5 8l-3 4q6 9 14 6m-7-8q-1 6 5 5',
  down: 'm6 9 6 6 6-6',
  search: 'M17 10a7 7 0 1 1-14 0 7 7 0 1 1 14 0m-2 5 6 6',
}

export function Icon({ name }: { name: keyof typeof icons }) {
  return <svg aria-hidden="true" viewBox="0 0 24 24" className={s.icon}><path d={icons[name]} /></svg>
}

export function Tick() {
  return <svg aria-hidden="true" viewBox="0 0 7 5" width="14" height="10" fill="currentColor" shapeRendering="crispEdges">
    <path d="M5 0h2v2H6v1H5v1H4v1H2V4H1V3H0V2h2v1h1V2h1V1h1Z" />
  </svg>
}

type ButtonProps = ButtonHTMLAttributes<HTMLButtonElement> & { kind?: 'primary' | 'secondary' | 'danger' | 'link' | 'quiet' | 'brand' }

export function Button({ kind = 'primary', children, ...props }: ButtonProps) {
  return <button type="button" {...props} className={s[kind]}>
    {kind === 'brand' ? <><span>{children}</span><i /><i /><i /><i /></> : children}
  </button>
}

export function RevealButton({ path, onClick }: { path: string; onClick: () => void }) {
  return <Button kind="link" aria-label={`打开所在文件夹并选中 ${path}`} onClick={onClick}>
    <Icon name="folder" />打开所在文件夹
  </Button>
}

export function Status({ tone, children }: { tone: 'ok' | 'fail' | 'wait' | 'active'; children: ReactNode }) {
  return <span className={s.status + ' ' + s[tone]}>
    <span aria-hidden="true">{tone === 'ok' && <Tick />}</span>{children}
  </span>
}

interface FieldProps {
  label: string
  value: string
  onChange: (next: string) => void
  error?: string
  hint?: string
  password?: boolean
  multiline?: boolean
  disabled?: boolean
  autoFocus?: boolean
  id?: string
}

export function Field({ label, value, onChange, error, hint, password, multiline, disabled, autoFocus, id }: FieldProps) {
  const unique = useId()
  const key = id || unique
  const input = useRef<HTMLInputElement>(null)
  const [revealed, setRevealed] = useState(false)
  useEffect(() => { if (disabled || error || !value) setRevealed(false) }, [disabled, error, value])
  function reveal() {
    const field = input.current
    const start = field?.selectionStart
    const end = field?.selectionEnd
    setRevealed(!revealed)
    if (start != null && end != null)
      requestAnimationFrame(() => field?.setSelectionRange(start, end))
  }
  const attributes = {
    id: key, value, disabled, autoFocus, placeholder: ' ',
    'aria-invalid': !!error, 'aria-describedby': error || hint ? key + '-hint' : undefined,
  }
  return <div className={s.field} data-error={!!error}>
    {multiline
      ? <textarea {...attributes} rows={4} onChange={e => onChange(e.target.value)} />
      : <input {...attributes} ref={input} type={password && (!revealed || disabled) ? 'password' : 'text'}
          data-password={!!password} autoComplete="off" autoCapitalize="none" autoCorrect="off" spellCheck={false}
          onChange={e => onChange(e.target.value)} />}
    <label htmlFor={key}>{label}</label>
    {password && <button type="button" className={s.eye} aria-label="显示口令" aria-pressed={revealed}
      disabled={disabled} onMouseDown={e => e.preventDefault()} onClick={reveal}>
      <Icon name={revealed ? 'hidden' : 'eye'} />
    </button>}
    {(error || hint) && <small id={key + '-hint'} role={error ? 'alert' : undefined}>{error || hint}</small>}
  </div>
}

interface CheckProps {
  checked: boolean
  mixed?: boolean
  onChange: (checked: boolean) => void
  children?: ReactNode
  label?: string
  disabled?: boolean
}

export function Check({ checked, mixed, onChange, children, label, disabled }: CheckProps) {
  return <label className={s.check}>
    <input type="checkbox" aria-label={label} checked={checked} disabled={disabled}
      ref={el => { if (el) el.indeterminate = !!mixed }} onChange={e => onChange(e.target.checked)} />
    <span aria-hidden="true"><Tick /></span>{children}
  </label>
}

interface SelectionProps {
  label: string
  options: { value: string; label: string }[]
  value: string
  onChange: (selected: string) => void
}

export function Select({ label, options, value, onChange }: SelectionProps) {
  const id = useId()
  const field = useRef<HTMLDivElement>(null)
  const [open, setOpen] = useState(false)
  const [up, setUp] = useState(false)
  const selected = options.findIndex(o => o.value === value)
  const [active, setActive] = useState(selected)
  const list = useRef<HTMLUListElement>(null)

  useLayoutEffect(() => {
    if (!open) return
    function place() {
      const rect = field.current!.getBoundingClientRect()
      const below = innerHeight - rect.bottom - 16
      const above = rect.top - 16
      const upwards = below < Math.min(288, list.current!.scrollHeight) && above > below
      setUp(upwards)
      list.current!.style.maxHeight = Math.max(56, Math.min(288, upwards ? above : below)) + 'px'
    }
    function outside(e: PointerEvent) {
      if (!field.current?.contains(e.target as Node)) setOpen(false)
    }
    place()
    window.addEventListener('resize', place)
    document.addEventListener('scroll', place, true)
    document.addEventListener('pointerdown', outside)
    return () => {
      window.removeEventListener('resize', place)
      document.removeEventListener('scroll', place, true)
      document.removeEventListener('pointerdown', outside)
    }
  }, [open])
  useLayoutEffect(() => {
    if (open) list.current?.children[active]?.scrollIntoView({ block: 'nearest' })
  }, [open, active, up])

  function choose(index: number) {
    setOpen(false)
    if (index !== selected) onChange(options[index].value)
  }
  function keys(event: KeyboardEvent) {
    switch (event.key) {
      case 'Escape':
        if (!open) return
        setOpen(false)
        event.stopPropagation()
        break
      case 'ArrowDown':
      case 'ArrowUp':
        setActive(open ? (active + (event.key === 'ArrowDown' ? 1 : -1) + options.length) % options.length : selected)
        setOpen(true)
        break
      case 'Home':
      case 'End':
        setOpen(true)
        setActive(event.key === 'Home' ? 0 : options.length - 1)
        break
      case ' ':
      case 'Enter':
        if (!open) return
        choose(active)
        break
      default: return
    }
    event.preventDefault()
  }
  return <div ref={field} className={s.field}>
    <button type="button" role="combobox" className={s.select} aria-labelledby={id + '-title'}
      aria-expanded={open} aria-controls={id} aria-activedescendant={open ? id + active : undefined}
      onKeyDown={keys} onClick={() => { setActive(selected); setOpen(!open) }} onBlur={() => setOpen(false)}>
      <span>{options[selected]?.label}</span>
      <svg aria-hidden="true" width="16" height="9" viewBox="0 0 16 9" fill="currentColor">
        <path d="M0 0h4v3H0zM3 3h4v3H3zM9 3h4v3H9zM12 0h4v3h-4z" /><path fill="var(--accent)" d="M6 6h4v3H6z"/>
      </svg>
    </button>
    <span id={id + '-title'} className={s.label}>{label}</span>
    <ul role="listbox" aria-label={label} ref={list} id={id} data-up={up} hidden={!open}
      className={s.menu} onMouseDown={e => e.preventDefault()}>
      {options.map((o, index) => <li key={o.value} id={id + index} role="option" aria-selected={index === selected}
        data-active={index === active} onClick={() => choose(index)}>{o.label}</li>)}
    </ul>
  </div>
}

interface TabProps {
  label: string
  value: number
  tabs: string[]
  onChange: (index: number) => void
  children: ReactNode
}

export function Tabs({ label, value, tabs, onChange, children }: TabProps) {
  const id = useId()
  const row = useRef<HTMLDivElement>(null)
  const bar = useRef<HTMLElement>(null)
  useLayoutEffect(() => {
    const active = row.current!.children[value] as HTMLButtonElement
    function align() {
      bar.current!.style.left = active.offsetLeft + active.offsetWidth / 2 - 12 + 'px'
    }
    align()
    const observer = new ResizeObserver(align)
    observer.observe(row.current!)
    observer.observe(active)
    return () => observer.disconnect()
  }, [value])
  function keys(e: KeyboardEvent) {
    const next = { ArrowLeft: (value + tabs.length - 1) % tabs.length, ArrowRight: (value + 1) % tabs.length,
      Home: 0, End: tabs.length - 1 }[e.key]
    if (next === undefined) return
    e.preventDefault()
    onChange(next)
    ;(row.current!.children[next] as HTMLElement).focus()
  }
  return <>
    <div role="tablist" ref={row} className={s.tabs} aria-label={label} onKeyDown={keys}>
      {tabs.map((tab, i) => <button key={tab} type="button" role="tab" aria-controls={id} aria-selected={value === i}
        tabIndex={i === value ? 0 : -1} id={id + i} onClick={() => onChange(i)}>{tab}</button>)}
      <i ref={bar} aria-hidden="true" />
    </div>
    <div role="tabpanel" id={id} aria-labelledby={id + value}>{children}</div>
  </>
}

export function Modal({ title, close, children, wide = false }: {
  title: string; close?: () => void; children: ReactNode; wide?: boolean
}) {
  const id = useId()
  const ref = useRef<HTMLDialogElement>(null)
  useLayoutEffect(() => {
    const dialog = ref.current!
    const trigger = document.activeElement
    dialog.showModal()
    return () => {
      dialog.close()
      if (trigger instanceof HTMLElement && trigger.isConnected) trigger.focus({ preventScroll: true })
    }
  }, [])
  return <dialog ref={ref} aria-labelledby={id} className={s.dialog} data-wide={wide}
    onCancel={event => { event.preventDefault(); close?.() }}>
    <h2 id={id}>{title}</h2>{children}
  </dialog>
}

export function Buttons({ children }: { children: ReactNode }) {
  return <div className={s.buttons}>{children}</div>
}

const stages: Record<string, string> = {
  sync: '核对团队版本与本地文件', 'sync-detail': '核对配置差异', 'apply-sync': '校验并同步项目',
  'restore-sync': '恢复工作文件', 'cancel-sync': '返回项目',
  'reveal-mod': '在文件管理器中定位本地文件',
  'reveal-file': '在文件管理器中定位本地文件',
  'choose-project': '请在本机窗口选择项目配置', 'choose-archive': '请在本机窗口选择交接包',
  'choose-instance': '选择并核验组包实例', 'bind-instance': '绑定实例并检查团队版本', 'unbind-instance': '恢复项目原输入',
  import: '解密并校验交接包', open: '读取配置和发布记录', home: '返回项目选择', scan: '检查游戏文件',
  review: '返回打包设置', built: '返回文件差异', 'choose-output': '请在本机窗口选择存放项目的文件夹',
  build: '准备打包', recheck: '复查所选文件', sources: '确定文件来源', signing: '生成并验证签名包',
  candidate: '核验本地签名包', preview: '读取目标并计算上传量', publish: '核对发布计划',
  upload: '上传并核验文件', storage: '提交清单并核验存储', public: '验证玩家下载地址',
  status: '读取存储和公开地址', verify: '逐一验证公开下载来源', folder: '打开游戏文件夹', stop: '停止本机服务',
}

export function Busy({ task, cancelPicker }: { task: Task; cancelPicker: () => Promise<void> }) {
  const [cancelling, setCancelling] = useState(false)
  const [failed, setFailed] = useState(false)
  async function cancel() {
    if (cancelling) return
    setCancelling(true)
    setFailed(false)
    try {
      await cancelPicker()
    } catch {
      setFailed(true)
    } finally {
      setCancelling(false)
    }
  }
  if (task.canCancel) return <Modal title={stages[task.phase]} close={cancel}>
    <p>请在弹出的系统窗口中选择。若窗口未出现在前台，可从任务栏切换到该窗口。取消后会保留原来的文件和位置。</p>
    {failed && <p role="alert">取消未完成。请关闭系统文件窗口或重试。</p>}
    <Buttons><Button kind="secondary" autoFocus disabled={cancelling} onClick={cancel}>取消选择</Button></Buttons>
  </Modal>
  const percent = task.total ? Math.floor(100 * task.completed / task.total) : undefined
  return <Modal title={stages[task.phase] || '正在处理'}>
    <div className={s.progressLabel} aria-live="polite">
      <span>{task.total > 0 && `${task.completed} / ${task.total} 个文件`}
        {task.detail && (task.total ? ' · ' : '') + task.detail}
        {!task.detail && !task.total && '处理中'}</span>
      {percent != null && <strong>{percent}%</strong>}
    </div>
    <div className={s.track} role="progressbar" aria-label={stages[task.phase]} aria-valuenow={percent}>
      <i data-known={!!task.total} style={{ width: percent == null ? undefined : percent + '%' }} />
    </div>
  </Modal>
}
