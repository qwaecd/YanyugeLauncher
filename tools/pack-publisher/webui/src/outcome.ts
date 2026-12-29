import type { Candidate, View } from './model'

const conflicts = new Set(['SYNC_REQUIRED', 'SYNC_RECOVERY', 'REVISION_CONFLICT', 'IDENTITY_CONFLICT', 'REMOTE_CHANGED', 'REMOTE_METADATA_LOST', 'TRANSACTION_PENDING'])

export function hasConflict(view: View) {
  return conflicts.has(view.releaseError?.code ?? '')
}

interface Outcome {
  title: string
  advice: string
  action: 'complete' | 'review' | 'reread' | 'retry'
}

// 查询状态与独立复验不登记发布成功，不能据此把待公开验证的任务改成已完成。
export function outcome(view: View, candidate: Candidate): Outcome {
  const code = view.releaseError?.code
  if (code === 'SYNC_REQUIRED' || code === 'REVISION_CONFLICT') return {
    title: '团队版本已变化', action: 'review',
    advice: '发布已停止，签名包仍保留在本机。请检查项目更新，合入团队的改动后重新打包和预演。',
  }
  if (hasConflict(view)) return {
    title: '发布已停止，请核对冲突', action: 'review',
    advice: '请先查看状态，向上次发布人核对目标、版本与发布记录。保留原包和项目目录，确认冲突原因后重新打开正确的项目。',
  }
  if (code === 'PROJECT_CHANGED' || code === 'CONFIG_INVALID') return {
    title: '请重新核对项目', action: 'review',
    advice: '项目配置发生变化或不完整。请检查目标和订阅地址，重新打开项目并核对签名包。',
  }
  if (code === 'CANDIDATE_CHANGED' || code === 'VERIFICATION_FAILED') return {
    title: '请重新核对签名包', action: 'reread',
    advice: '请保留原包并检查清单、签名和文件完整性。重新读取签名包、核对差异后才能继续。',
  }
  if (code === 'PLAN_CHANGED') return {
    title: '发布计划发生变化', action: 'retry',
    advice: '本次在写入前已停止。请查看目标状态，再用原包预演，核对新计划中的上传量和远端版本。',
  }
  if (view.result?.state === 'PUBLISHED') return {
    title: '发布成功', action: 'complete',
    advice: '目标存储已通过校验，公开地址的清单、签名和自托管文件已验证。'
      + (candidate.files.some(f => !f.providers.includes('http'))
        ? '发布中未下载外部平台文件，建议在通知玩家前做一次完整远端复验。' : '可以通知玩家在启动器中检查更新。'),
  }
  if (view.result?.publicPending) return {
    title: '已存储，公开验证待完成', action: 'retry',
    advice: view.verified != null || view.status?.publicState === 'SYNCED' && view.status.storageState === 'SYNCED'
      ? '当前检查已通过，仍需登记发布结果。请用原包重新预演并确认发布，无需重打包或提高序号。'
      : '存储已经验证通过，公开地址还没有通过校验。请检查网络或等待缓存刷新，然后用原包重新预演并确认发布。无需重打包或提高序号。',
  }
  if (view.result?.state === 'STORED') return {
    title: '存储验证通过', action: 'complete',
    advice: '此目标只验证存储。向玩家通知更新前，请另行核对公开下载地址。',
  }
  return {
    title: '发布尚未完成', action: 'retry',
    advice: '先查看状态。网络或权限恢复后，用原项目、原目标和原签名包重新预演。若发现远端异常，请保留现场并联系上次发布人核对。',
  }
}
