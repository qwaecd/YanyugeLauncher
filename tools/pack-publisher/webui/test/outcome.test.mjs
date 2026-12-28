import { test } from 'node:test'
import { equal, match } from 'node:assert/strict'
import { outcome } from '../src/outcome.ts'

const candidate = { files: [{ providers: ['http'] }, { providers: ['modrinth'] }] }

test('已同步或完整复验通过都不代替独立发布登记', () => {
  const status = { storageState: 'SYNCED', publicState: 'SYNCED' }
  const stored = { state: 'STORED' }
  const current = { status, result: { ...stored, publicPending: true }, verified: 2 }
  equal(outcome(current, candidate).action, 'retry')
  match(outcome({ result: current.result }, candidate).advice, /检查网络/)
  match(outcome({ status, result: current.result }, candidate).advice, /仍需登记/)
  match(outcome({ verified: 2, result: current.result }, candidate).advice, /仍需登记/)
  equal(outcome({ result: stored }, candidate).title, '存储验证通过')
  equal(outcome({ status }, candidate).action, 'retry')
  const published = outcome({ result: { state: 'PUBLISHED' } }, candidate)
  equal(published.action, 'complete')
  match(published.advice, /外部平台/)
})

test('冲突提示停止，候选变化提示重读，网络与计划变化允许重新预演', () => {
  const action = code => outcome({ releaseError: { code } }, candidate).action
  for (const code of ['REVISION_CONFLICT', 'IDENTITY_CONFLICT', 'REMOTE_METADATA_LOST', 'TRANSACTION_PENDING', 'REMOTE_CHANGED', 'PROJECT_CHANGED'])
    equal(action(code), 'review')
  equal(action('CANDIDATE_CHANGED'), 'reread')
  equal(action('VERIFICATION_FAILED'), 'reread')
  equal(action('PLAN_CHANGED'), 'retry')
  equal(action('STORAGE_IO'), 'retry')
})
