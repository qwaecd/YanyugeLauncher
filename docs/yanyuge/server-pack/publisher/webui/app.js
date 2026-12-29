'use strict'

// 纯内存样例，界面输入只用于当前演示。大小按十进制 kB 计算。
const sections = [
  {
    dir: 'mods', title: '模组', files: [
      { name: 'Railways.jar', size: 14600, change: '新增', platform: 'Modrinth', rule: '必装' },
      { name: 'Create.jar', size: 18400, change: '更新', platform: 'Modrinth', rule: '必装' },
      { name: 'Jade.jar', size: 780, platform: 'CurseForge', rule: '可停用' },
    ],
  },
  {
    dir: 'config', title: '游戏配置', files: [
      { name: 'stations.toml', size: 14, change: '更新', rule: '跟随整合包' },
      { name: 'display.toml', size: 6, rule: '保留玩家修改' },
    ],
  },
  {
    dir: 'kubejs', title: '脚本与素材', files: [
      { name: 'client_scripts/stations.js', size: 48, change: '新增', rule: '跟随整合包' },
      { name: 'client_scripts/map.js', size: 12, rule: '跟随整合包' },
    ],
  },
]
const files = sections.flatMap(group => group.files.map(file => {
  file.path = group.dir + '/' + file.name
  return file
}))
const oldFile = { path: 'config/old-stations.toml', change: '移除' }
const steps = ['打开项目', '检查内容', '本地打包', '发布预演', '正式发布']
const target = 'packs.example.com/workshop/'
const cases = {
  normal: ['顺利发布', '完成上传，确认玩家可以访问更新。'],
  upload: ['上传中断', '连接断开后，保留已传文件并续传。'],
  public: ['公开验证失败', '已写入存储，玩家下载地址暂时无法访问。'],
  conflict: ['其他人已发布', '发现相同序号的不同内容，停止写入。'],
}

function fresh() {
  return {
    step: 1, existing: false, mode: 'normal', result: '', busy: false,
    version: '1.4.2', notes: '新增铁路运输模组，调整车站配置与站点显示。',
    picked: new Set(files), rules: new Map(files.map(f => [f, f.rule])), open: new Set(['mods']),
  }
}
let state = fresh()

function plan() {
  const chosen = files.filter(f => state.picked.has(f))
  const changes = [oldFile]
  for (const file of files) {
    if (!state.picked.has(file)) {
      if (file.change !== '新增') changes.push({ path: file.path, change: '移除' })
    } else if (file.change || state.rules.get(file) !== file.rule) {
      changes.push({ ...file, change: file.change || '更新', ruleChanged: state.rules.get(file) !== file.rule })
    }
  }
  const local = chosen.filter(f => !f.platform)
  const upload = local.filter(f => f.change)
  return { chosen, changes, local, upload, reuse: local.filter(f => !f.change) }
}

function size(list) {
  const kb = list.reduce((sum, f) => sum + f.size, 0)
  return kb < 1000 ? kb + ' kB' : Number((kb / 1000).toFixed(3)) + ' MB'
}

const $ = selector => document.querySelector(selector)
const view = $('#view')
const dialog = $('dialog')
const paths = {
  arrow: 'M3 12h17m-7-7 7 7-7 7',
  back: 'M21 12H4m7-7-7 7 7 7',
  down: 'm6 9 6 6 6-6',
  right: 'm9 6 6 6-6 6',
  reset: 'M4 10a8 8 0 1 1 1 7m-1-7V4m0 6h6',
  sliders: 'M3 7h4m4 0h10M3 17h11m4 0h3M7 5h4v4H7zm7 10h4v4h-4z',
  help: 'M22 12a10 10 0 1 1-20 0 10 10 0 1 1 20 0M9 9a3 3 0 1 1 4 2.8q-1 .4-1 1.7M12 17h.01',
  monitor: 'M3 4h18v13H3zM12 17v4M8 21h8',
  folder: 'M2 19V5h8l2 3h10v11zM3 11h18',
  file: 'M5 3h9l5 5v13H5zM14 3v6h5M9 13h6M9 17h4',
  check: 'M3 12h3v3h3v3h2v-3h3v-3h3V9h3V6h1',
  cross: 'm5 5 14 14m0-14L5 19',
  lock: 'M5 10h14v11H5zM8 10V7a4 4 0 0 1 8 0v3M12 15v2',
  box: 'm3 7 9-5 9 5v10l-9 5-9-5zM3 7l9 5 9-5m-9 5v10M8 4l9 5',
  hint: 'M22 12a10 10 0 1 1-20 0 10 10 0 1 1 20 0M12 11v6M12 7v.1',
}

function icon(name) {
  return `<svg class="icon" viewBox="0 0 24 24" aria-hidden="true"><path d="${paths[name]}"/></svg>`
}
document.querySelectorAll('[data-icon]').forEach(el => el.outerHTML = icon(el.dataset.icon))

function esc(text) {
  const node = document.createElement('span')
  node.textContent = text
  return node.innerHTML.replaceAll('"', '&quot;')
}

function button(action, label, kind = 'primary', extra = '') {
  return `<button type="button" class="${kind}" data-action="${action}" ${extra}>${label}</button>`
}

function badge(text, ok = true) {
  return `<span class="${ok ? 'ok' : 'error'} status">${icon(ok ? 'check' : 'cross')}${text}</span>`
}

function title(heading, subtitle) {
  return `<h1 tabindex="-1">${heading}</h1><p class="lead">${subtitle}</p>`
}

function start() {
  const existing = state.existing
  return `<div class="welcome">
    <section>
      <h1 tabindex="-1">打开整合包项目</h1>
      <div class="tabs" role="group" aria-label="项目来源">
        ${button('import', '导入交接包', '', 'aria-pressed="' + !existing + '"')}
        ${button('existing', '已有项目', '', 'aria-pressed="' + existing + '"')}
      </div>
      <p>${existing ? '继续维护本机的项目，沿用上次的发布设置。' : '从同事发来的交接包中恢复文件、配置和发布记录。'}</p>
      <div class="package">
        <svg viewBox="0 0 40 40" class="archive" aria-hidden="true">
          ${existing ? '<path d="M3 32V8H16L20 12H37V32ZM3 17H37"/>' :
            '<path d="M7 36V4H25L33 12V36ZM25 4V12H33"/><path class="zip" d="M16 5h4v4h-4zm4 4h4v4h-4zm-4 4h4v4h-4zm4 4h4v4h-4zm-4 5h8v8h-8z"/>'}
        </svg>
        <div><strong>${existing ? '湖畔工坊' : 'project.zip'}</strong>
          <small>${existing ? 'project / publisher.toml' : '工具所在目录 · 32.1 MB'}</small></div>
        ${badge(existing ? '已识别' : '已找到')}
      </div>
      <p class="tip">${icon(existing ? 'box' : 'lock')}${existing ? '上次发布 1.4.1 · 序号 17' : '使用演示口令，无需输入真实口令。'}</p>
      <button class="entry" data-action="open"><span>${existing ? '打开项目' : '导入项目'}${icon('arrow')}</span><i></i><i></i><i></i><i></i></button>
    </section>
    <figure aria-hidden="true">
      <img class="lake" src="../../../../../HMCL/src/main/resources/yanyuge/lake.webp" alt="">
      <img class="fox" src="../../../../../HMCL/src/main/resources/yanyuge/curious-fox.svg" alt="">
      <i></i><i></i><i></i><i></i>
    </figure>
  </div>`
}

function fileGroup(group, index) {
  const mod = group.dir === 'mods'
  const rows = group.files.map(file => {
    const id = files.indexOf(file)
    const options = ['必装', '可停用'].map(r => `<option ${state.rules.get(file) === r ? 'selected' : ''}>${r}</option>`)
    return `<div class="file">
      <label><input type="checkbox" data-file="${id}" ${state.picked.has(file) ? 'checked' : ''}>${file.name}</label>
      ${mod ? `<select data-rule="${id}" aria-label="${file.name} 安装方式">${options.join('')}</select>` : `<small>${file.rule}</small>`}
      <small>${size([file])}</small>
    </div>`
  }).join('')
  return `<div class="group">
    <div class="group-head">
      <input type="checkbox" aria-label="选择整组${group.title}" data-group="${index}">
      <button data-action="expand" data-index="${index}" aria-expanded="${state.open.has(group.dir)}">
        ${icon('folder')}${group.title}<small>${group.dir}</small><span id="count-${index}"></span>${icon('down')}
      </button>
    </div>
    <div id="children-${index}" ${state.open.has(group.dir) ? '' : 'hidden'}>${rows}</div>
  </div>`
}

function review() {
  return `${title('检查整合包内容', '湖畔工坊　·　Minecraft 1.21.1　·　NeoForge 21.1.233')}
    <div class="columns">
      <section>
        <h2>打包范围</h2>
        ${sections.map(fileGroup).join('')}
        <p class="hint">勾选的模组都会安装。选择「可停用」后，玩家可以自行关闭。</p>
        <details><summary>自动排除的文件（2）</summary>
          <p class="hint">已跳过一个停用的模组和一份备份。存档、账号等受保护的内容不能打包。</p>
        </details>
      </section>
      <section>
        <h2>更新信息</h2>
        <label for="version">版本名称</label>
        <input id="version" maxlength="64" value="${esc(state.version)}" aria-describedby="lastVersion">
        <small id="lastVersion">上次发布 1.4.1，本次序号自动递增至 18。</small>
        <label for="notes">给玩家的更新说明</label>
        <textarea id="notes" rows="3" maxlength="500">${esc(state.notes)}</textarea>
        <p class="hint">更改仅用于本次打包。打包后还能检查差异。</p>
      </section>
    </div>
    <div class="actions">
      ${button('back', icon('back') + '上一步', 'quiet')}
      <span id="selection" role="status"></span>
      ${button('build', '打包到本地' + icon('arrow'))}
    </div>`
}

function syncSelection() {
  sections.forEach(({files}, i) => {
    const count = files.filter(f => state.picked.has(f)).length
    const input = $('[data-group="' + i + '"]')
    input.checked = count === files.length
    input.indeterminate = count > 0 && count < files.length
    $('#count-' + i).textContent = count + ' / ' + files.length
  })
  files.forEach((f, i) => {
    const input = $('[data-file="' + i + '"]')
    input.checked = state.picked.has(f)
    const rule = $('[data-rule="' + i + '"]')
    if (rule) rule.disabled = !input.checked
  })
  const { chosen } = plan()
  const error = !state.version.trim() ? '请填写版本名称' : !chosen.length ? '请至少选择一个文件' : ''
  $('#selection').textContent = error || `已选 ${chosen.length} 个文件 · ${size(chosen)}`
  $('#selection').classList.toggle('error', !!error)
  $('[data-action="build"]').disabled = !!error
}

function list(items) {
  return `<dl>${items.map(([k,v]) => `<div><dt>${k}</dt><dd>${v}</dd></div>`).join('')}</dl>`
}

function summary() {
  return list([
    ['整合包', '湖畔工坊'],
    ['版本', esc(state.version) + ' · 序号 18'],
    ['发布目标', '正式服 · 腾讯云 COS'],
    ['玩家下载地址', target],
  ])
}

function diff(changes) {
  const rows = ['新增', '更新', '移除'].flatMap(action => changes.filter(f => f.change === action))
  return `<h2>相比 1.4.1 的变化</h2>
    <table><thead><tr><th>变动</th><th>文件</th><th>来源</th></tr></thead>
      <tbody>${rows.map(f => `<tr><td class="${f.change === '移除' ? 'error' : f.change === '新增' ? 'ok' : ''}">${f.change}</td>
        <td>${f.path}${f.ruleChanged ? '（安装方式已改）' : ''}</td>
        <td>${f.change === '移除' ? '—' : f.platform || '自托管'}</td></tr>`).join('')}</tbody>
    </table>`
}

function built() {
  const { changes, chosen } = plan()
  return `${title('本地打包完成', '整合包已签名并通过本地验证。还没有上传文件，玩家仍在使用上一版。')}
    <div class="columns">
      <section>${diff(changes)}<p class="hint">移除仅表示新版清单不再包含该文件。请核对更新说明和实际改动。</p></section>
      <section>
        <h2>本次打包</h2>
        ${list([['版本', esc(state.version) + ' · 序号 18'], ['文件', chosen.length + ' 个 · ' + size(chosen)],
          ['保存位置', 'dist/production/'], ['签名', badge('验证通过')]])}
        <h3>给玩家的更新说明</h3><p class="notes">${esc(state.notes) || '未填写'}</p>
      </section>
    </div>
    <div class="actions">
      ${button('back', icon('back') + '返回修改', 'quiet')}
      <small>预演只读取目标，估算上传量。</small>
      ${button('preview', '开始发布预演' + icon('arrow'))}
    </div>`
}

function preview() {
  const { chosen, local, upload, reuse } = plan()
  return `${title('核对发布计划', '预演完成，尚未写入正式服。请核对发布地址、文件来源和上传量。')}
    <div class="columns">
      <section>
        <h2>发布到哪里</h2>${summary()}
        <p class="hint">当前发布的是 1.4.1（序号 17）。确认发布后，玩家下次启动时可以收到更新。</p>
      </section>
      <section>
        <h2>预计上传 ${size(upload)}</h2>
        ${list([['需上传', upload.length + ' 个文件'], ['复用已有文件', reuse.length + ' 个'],
          ['由模组平台提供', chosen.length - local.length + ' 个']])}
        <details><summary>查看文件去向</summary>
          ${list(chosen.map(f => [f.path, f.platform || (upload.includes(f) ? '上传' : '复用')]))}
        </details>
        <p class="hint">仅统计文件内容。还会写入本次的清单和签名。</p>
      </section>
    </div>
    <div class="actions">
      ${button('back', icon('back') + '查看差异', 'quiet')}
      <label><input id="approve" type="checkbox">已核对目标，并确认有权分发这些文件</label>
      ${button('publish', '正式发布', 'primary', 'disabled')}
    </div>`
}

function result() {
  const status = state.result
  const { upload } = plan()
  const [heading, lead, detail, action] = {
    normal: ['发布完成', '玩家下载地址已通过验证。下次启动整合包时，玩家可以收到这次更新。',
      '清单、签名和自托管文件已通过公开验证。外部模组下载链接仍需单独检查。', '查看发布记录'],
    upload: ['上传中断', '连接中断，更新清单尚未切换。玩家仍可使用 1.4.1。',
      '检查网络后继续。工具会重新核对目标，跳过已传好的文件，无需重新打包。', upload.length ? '继续上传' : '继续发布'],
    public: ['已写入，公开验证未通过', '存储中的文件已验证，玩家下载地址暂时返回 403。序号 18 已占用。',
      '请让存储管理员检查公开地址的读取权限。权限恢复后用原包重试发布，沿用序号 18。', '用原包重试发布'],
    conflict: ['发布已停止', '另一位成员已用序号 18 发布了不同的内容。本次没有写入。',
      '请与发布人核对最新版本和发布历史，取回最新项目后再准备更新。保留本地包和记录，不能直接覆盖。', '查看冲突详情'],
  }[status]
  const failed = { normal: 4, upload: 1, public: 3, conflict: 0 }[status]
  const stages = ['核对目标和版本', upload.length ? '上传文件' : '核对已有文件', '写入并验证存储', '验证玩家下载地址']
  return `${title(heading, lead)}
    <div class="columns">
      <section>
        <h2>发布进度</h2>
        ${list(stages.map((name, i) => [name, i < failed ? badge('已完成') : i > failed ?
          '未执行' : badge({ upload: '连接中断', public: '待验证', conflict: '版本冲突' }[status], false)]))}
        <p class="hint">${detail}</p>
      </section>
      <section>
        <h2>本次发布</h2>${summary()}
        <small>${status === 'upload' ? (upload.length ? '剩余 ' + size(upload.slice(-1)) + ' 待上传' : '尚未写入清单和签名') :
          status === 'conflict' ? '本地候选包已保留' : '共上传 ' + size(upload) + ' 文件内容'}</small>
      </section>
    </div>
    <div class="actions">
      ${button('scenes', '切换演示场景', 'quiet')}
      ${button(status === 'normal' || status === 'conflict' ? 'record' : 'retry', action + icon('arrow'))}
    </div>`
}

function syncScenario() {
  const enabled = state.mode !== 'normal'
  $('[data-action="scenes"]').classList.toggle('selected', enabled)
  $('#scene').textContent = enabled ? '· ' + cases[state.mode][0] : ''
}

function render(focus = true) {
  const locked = state.step === 5 || state.busy
  $('#steps').innerHTML = steps.map((name, i) => {
    const done = i + 1 < state.step || (state.result === 'normal' && !state.busy)
    const current = i + 1 === state.step
    const contents = `<span class="number">${done ? icon('check') : i + 1}</span><span>${name}</span>`
    return `<li class="${done ? 'done' : ''}" ${current ? 'aria-current="step"' : ''}>
      ${done && !locked ? button('jump', contents, '', 'data-step="' + (i + 1) + '"') : `<span>${contents}</span>`}
    </li>`
  }).join('')
  view.innerHTML = [start, review, built, preview, result][state.step - 1]()
  if (state.step === 2) syncSelection()
  syncScenario()
  if (focus) {
    view.querySelector('h1').focus({preventScroll: true})
    window.scrollTo(0, 0)
  }
}

function go(step) {
  state.step = step
  render()
}

function modal(heading, content, actions = button('close', '关闭', 'secondary'), wide = false) {
  dialog.classList.toggle('roomy', wide)
  dialog.innerHTML = `<h2 id="dialog-title">${heading}</h2>${content}<div class="dialog-buttons">${actions}</div>`
  if (!dialog.open) dialog.showModal()
  dialog.querySelector('button').focus()
}

function confirmAction(heading, content, action, label) {
  modal(heading, content, button('close', '取消', 'quiet') + button(action, label, 'danger'))
}

// 仅按阶段展示进度，演示的等待时间与文件大小无关。
function task(messages, finish) {
  state.busy = true
  let position = 0
  dialog.classList.remove('roomy')
  dialog.innerHTML = `<h2 id="dialog-title">正在处理</h2><p role="status"></p><progress aria-label="演示进度"></progress>`
  if (!dialog.open) dialog.showModal()
  function next() {
    if (position < messages.length) {
      dialog.querySelector('p').textContent = messages[position++]
      setTimeout(next, 420)
      return
    }
    state.busy = false
    dialog.close()
    finish()
  }
  next()
}

function scenes(recovery) {
  const offer = Object.entries(cases).filter(([id]) => !recovery || id !== 'normal')
  const content = offer.map(([id, [name, description]]) => button(recovery ? 'simulate' : 'scenario',
    `<span>${name}<small>${description}</small></span>${icon(!recovery && state.mode === id ? 'check' : 'right')}`,
    'choice', 'data-mode="' + id + '"')).join('')
  modal(recovery ? '体验失败恢复' : '演示场景',
    `<p>${recovery ? '直接跳到示例发布结果。本次编辑会被示例项目替换。' :
      (state.step === 5 ? '选择另一种发布结果，回到预演页重新确认。' : '选择正式发布时的模拟结果。也可以直接跳到失败现场，练习恢复。')}</p>${content}`,
    (recovery ? '' : button('recovery', '直接体验失败恢复', 'link')) + button('close', '关闭', 'quiet'), true)
}

function runPublish(retry) {
  const mode = retry ? 'normal' : state.mode
  const messages = ['核对目标和版本…', '上传缺少的文件…', '写入清单并验证存储…', '验证玩家下载地址…']
  if (retry && state.result === 'public') messages.splice(1, 2, '确认原清单和签名未变…')
  if (!plan().upload.length && mode !== 'conflict') messages[1] = '核对已有文件…'
  task(messages.slice(0, { normal: 4, upload: 2, public: 4, conflict: 1 }[mode]), () => {
    state.result = mode
    go(5)
  })
}

function choose(file, included) {
  if (included) state.picked.add(file)
  else state.picked.delete(file)
}

view.addEventListener('input', event => {
  if (event.target.id === 'version' || event.target.id === 'notes') {
    state[event.target.id] = event.target.value
    syncSelection()
  }
})

view.addEventListener('change', ({target: input}) => {
  const { group, file, rule } = input.dataset
  if (input.id === 'approve') {
    $('[data-action="publish"]').disabled = !input.checked
    return
  }
  if (group != null) sections[group].files.forEach(f => choose(f, input.checked))
  if (file != null) choose(files[file], input.checked)
  if (rule != null) state.rules.set(files[rule], input.value)
  syncSelection()
})

dialog.addEventListener('cancel', event => {
  if (state.busy) event.preventDefault()
})

document.addEventListener('click', event => {
  const control = event.target.closest('[data-action]')
  if (!control || state.busy) return
  const { action, index, mode, step } = control.dataset
  switch (action) {
    case 'import':
    case 'existing':
      state.existing = action === 'existing'
      render(false)
      $('[data-action="' + action + '"]').focus()
      break
    case 'open':
      if (state.existing) go(2)
      else modal('导入交接包', `<p>实际交接时，请在运行随包工具前，通过独立渠道核对外层 team.zip 的 SHA-256。这里导入的是内层 project.zip。</p>
        <p>导入后，签名密钥和存储凭据会保存在项目目录，请妥善保管。</p>
        ${list([['交接包', 'project.zip'], ['新目录', 'project/'], ['交接口令', '使用演示口令']])}
        <small>演示不会解压或写入任何文件。</small>`,
        button('close', '取消', 'quiet') + button('unpack', '确认导入'))
      break
    case 'unpack':
      task(['校验并解开示例交接包…', '检查文件和版本记录…'], () => {
        state.existing = true
        go(2)
      })
      break
    case 'expand': {
      const dir = sections[index].dir
      const panel = $('#children-' + index)
      panel.hidden = !panel.hidden
      control.setAttribute('aria-expanded', String(!panel.hidden))
      if (panel.hidden) state.open.delete(dir)
      else state.open.add(dir)
      break
    }
    case 'back': go(state.step - 1); break
    case 'jump': go(Number(step)); break
    case 'build':
      state.version = state.version.trim()
      task(['检查文件范围和来源…', '生成本地整合包…', '签名并验证文件…'], () => go(3))
      break
    case 'preview':
      task(['只读核对目标版本…', '计算需要上传的文件…'], () => go(4))
      break
    case 'publish':
      if (!$('#approve').checked) return
      confirmAction('发布到正式服？',
        `<p>将发布湖畔工坊 ${esc(state.version)}（序号 18），向正式服写入清单和签名。玩家将收到这次更新。</p>
          <p class="hint">${target}</p><small>演示场景 · ${cases[state.mode][0]}，不会实际上传。</small>`,
        'confirm', '确认发布')
      break
    case 'confirm': runPublish(false); break
    case 'retry':
      if (state.result === 'public') confirmAction('用原包重试发布？',
        '<p>请先确认公开读取权限已经恢复。工具会核对序号 18 的原包，必要时补传缺失文件，再验证玩家下载地址。</p><small>演示将模拟权限已恢复。</small>',
        'resume', '重试发布')
      else confirmAction('用原包继续上传？',
        `<p>已恢复连接。确认使用原包和序号 18 继续发布到正式服，跳过已验证的文件。</p><small>${plan().upload.length ? '本次模拟还需上传 ' + size(plan().upload.slice(-1)) + '。' : '无需补传文件，仅提交清单和签名。'}</small>`,
        'resume', '继续发布')
      break
    case 'resume': runPublish(true); break
    case 'record':
      if (state.result === 'normal') modal('发布记录', summary() +
        list([['公开验证', badge('已通过')], ['本次上传', size(plan().upload)]]) + diff(plan().changes), undefined, true)
      else modal('序号 18 已被使用', `<p>本机和正式服的清单内容不同，无法判断哪一份应当发布。已保留本机的候选包。</p>
        ${list([['本机', esc(state.version) + ' · 序号 18'], ['正式服', '1.4.1-hotfix · 序号 18']])}
        <p>请联系另一位发布人同步项目和发布记录。核对完成后再用更高序号打包。</p>`)
      break
    case 'help':
      modal('使用帮助', `<h3>第一次接手</h3><p>选择「导入交接包」。演示已备好示例文件和口令。日常更新可以直接选择「已有项目」。</p>
        <h3>准备更新</h3><p>展开文件夹，勾选要分发的文件。改好版本和说明后打包到本地，再核对这次增加、更新和移除的文件。</p>
        <h3>发布给玩家</h3><p>预演只检查发布目标。确认内容和授权后再正式发布，最后检查玩家下载地址是否通过验证。</p>
        <small>这是交互原型。刷新会重置所有演示数据。</small>`, undefined, true)
      break
    case 'scenes': scenes(false); break
    case 'recovery': scenes(true); break
    case 'scenario':
      dialog.close()
      state.mode = mode
      if (state.step === 5) {
        state.result = ''
        go(4)
      } else {
        syncScenario()
      }
      break
    case 'simulate':
      dialog.close()
      state = fresh()
      state.mode = state.result = mode
      go(5)
      break
    case 'reset':
      confirmAction('重新开始演示？', '<p>本次选择和编辑将被清除，回到示例项目的初始状态。</p>', 'restart', '重新开始')
      break
    case 'restart':
      dialog.close()
      state = fresh()
      go(1)
      break
    case 'close': dialog.close(); break
  }
})

render(false)
