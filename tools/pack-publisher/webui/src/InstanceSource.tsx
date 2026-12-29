import { useState } from 'react'
import { Button, Icon, Select } from './controls'
import { Confirm } from './Shared'
import type { Project, Run, View } from './model'
import s from './app.module.css'

export function InstanceSource({ project, view, run }: { project: Project; view: View; run: Run }) {
  const [selected, select] = useState('')
  const [dismissed, dismiss] = useState('')
  const [unbind, setUnbind] = useState(false)
  const { instance, bound, instanceError } = project
  const choices = view.instances ?? []
  const chosen = choices.find(item => item.id === selected) ?? choices[0]
  const locked = project.history.pending || view.syncStatus?.state === 'RECOVERY'
  const available = view.desktop || view.instanceDirectory
  if (!project.canBind && !bound && !instanceError) return null

  return <>
    <section className={s.source} aria-label="文件来源">
      <div>
        <strong>{instance ? '组包实例 · ' + instance.name : instanceError ? '组包实例不可用' : '项目文件夹'}</strong>
        {instance ? <small>安装版本 {instance.version}　·　同步和打包直接使用此实例，请先退出游戏。</small>
          : !instanceError && <small>{available ? '协作组包时，请先在开发版启动器的测试实例设置中开启组包模式。'
            : '使用组包实例时，可先在终端绑定，再重新打开项目。'}</small>}
      </div>
      <div className={s.inline}>
        {instanceError && <Button kind="link" onClick={() => run('open')}>重新检查</Button>}
        {bound && !locked && <Button kind="link" onClick={() => setUnbind(true)}>解除绑定</Button>}
        {available && project.canBind && !locked && <Button kind="quiet" onClick={() => run('choose-instance')}>
          <Icon name="folder" />{instance ? '切换组包实例' : '选择组包实例'}
        </Button>}
      </div>
    </section>
    {instanceError && <p className={s.alert} role="alert">{instanceError}</p>}
    {chosen && dismissed !== choices[0].id && <Confirm title="绑定组包实例？" label="绑定并检查更新"
      close={() => dismiss(choices[0].id)} submit={() => run('bind-instance', { id: chosen.id })}>
      {choices.length === 1 ? <p><strong>{chosen.name}</strong>　·　安装版本 {chosen.version}</p> :
        <Select label="已验证的测试实例" value={chosen.id} onChange={select}
          options={choices.map(item => ({ value: item.id, label: item.name + ' · ' + item.version }))} />}
      <p>已核对测试目标 <strong>{project.target}</strong> 和安装签名。</p>
      <p>绑定只在本机生效。以后同步会直接修改此实例，打包也从这里读取文件。请退出游戏，移走个人模组。</p>
      {view.scan && <p>本次页面的勾选和版本草稿会重置。</p>}
    </Confirm>}
    {unbind && <Confirm title="解除组包实例绑定？" label="恢复项目原输入" close={() => setUnbind(false)}
      submit={() => run('unbind-instance')}>
      <p>将从项目原目录读取文件，重置当前勾选和版本草稿。实例文件和本地备份都会保留。</p>
      <p>启动器仍会保留组包模式，恢复自动更新需到实例设置中关闭。</p>
    </Confirm>}
  </>
}
