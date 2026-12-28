import { useEffect, useRef, useState } from 'react'
import type { Action, Run, Task, View } from './model'

interface Snapshot {
  revision: number
  task?: Task
  view?: View
}

const storageKey = 'publisher.session'
const fragment = location.hash.slice(1)
if (location.hash) history.replaceState(null, '', location.pathname)

// 仅保存当前标签页的配对凭证。交接口令、配置和操作结果都不写入浏览器存储。
function paired(): string {
  try {
    return sessionStorage.getItem(storageKey) ?? ''
  } catch {
    return ''
  }
}

function remember(key: string) {
  try {
    if (key) sessionStorage.setItem(storageKey, key)
    else sessionStorage.removeItem(storageKey)
  } catch {
    // 禁用会话存储仍可以在当页操作，刷新后重新配对。
  }
}

const nextPoll = () => new Promise<void>(resolve => window.setTimeout(resolve, 400))

export function useSession() {
  const key = useRef(fragment || paired())
  const running = useRef(false)
  const [revision, setRevision] = useState(-1)
  const [view, setView] = useState<View>()
  const [task, setTask] = useState<Task>()
  const [connection, setConnection] = useState<'pair' | 'ready' | 'stopped' | 'lost' | 'loading'>('loading')
  const [message, setMessage] = useState('')

  function unpair() {
    key.current = ''
    remember('')
    setMessage('配对码无效或服务已经重启，请使用当前终端中的配对码。')
    setConnection('pair')
  }

  async function read() {
    for (;;) {
      const response = await fetch('/api/state', {
        cache: 'no-store', credentials: 'omit', redirect: 'error',
        headers: { 'X-Publisher-Session': key.current },
      })
      if (response.status === 403) {
        unpair()
        return
      }
      if (!response.ok) throw new Error()
      const current: Snapshot = await response.json()
      setRevision(current.revision)
      remember(key.current)
      setConnection('ready')
      if (current.view) {
        setView(current.view)
        return
      }
      if (!current.task) throw new Error()
      setTask(current.task)
      await nextPoll()
    }
  }

  // 连接中断时只允许重新取状态。任何写请求都不得由重试逻辑自动重发。
  async function connect(value?: string) {
    if (running.current) return
    if (value !== undefined) key.current = value.trim()
    if (!key.current) {
      setConnection('pair')
      return
    }
    running.current = true
    setMessage('')
    setConnection('loading')
    try {
      await read()
    } catch {
      setConnection('lost')
    } finally {
      setTask(undefined)
      running.current = false
    }
  }

  useEffect(() => { void connect() }, [])

  function post(action: Action | 'cancel-picker', fields: Record<string, unknown>) {
    return fetch('/api/' + action, {
      method: 'POST', credentials: 'omit', redirect: 'error',
      headers: { 'Content-Type': 'application/json', 'X-Publisher-Session': key.current },
      body: JSON.stringify({ ...fields, revision }),
    })
  }

  // 选择器由原请求继续轮询。窗口已返回时，过期取消只会得到 409，不会影响下一次任务。
  async function cancelPicker() {
    if (!task?.canCancel) return
    const response = await post('cancel-picker', {})
    if (!response.ok && response.status !== 409) throw new Error()
  }

  const run: Run = async (action: Action, fields = {}) => {
    if (running.current || connection !== 'ready') return
    running.current = true
    setMessage('')
    setTask({ phase: action, completed: 0, total: 0, detail: '' })
    try {
      const pending = post(action, fields)
      if (action === 'import') delete fields.password
      const response = await pending
      if (response.status === 403) {
        unpair()
        return
      }
      if (response.status === 409) {
        setMessage('其他页面已操作该项目。已读取最新进度，请重新核对。')
      } else if (!response.ok) {
        setMessage(response.status === 413 ? '提交内容超出限制，请缩短更新说明或减少文件数量。' : '提交的选项无效，请核对后再试。')
        return
      } else if (action === 'stop') {
        remember('')
        key.current = ''
        setView(undefined)
        setConnection('stopped')
        return
      }
      await read()
    } catch {
      setConnection('lost')
    } finally {
      setTask(undefined)
      running.current = false
    }
  }
  return { view, task, run, connection, message, connect, cancelPicker }
}
