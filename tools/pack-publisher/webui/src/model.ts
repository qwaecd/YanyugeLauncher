// 仅包含页面所需的视图字段。版本序号始终以十进制文本传递。
interface Instance {
  name: string
  version: string
  revision: string
}

export interface Project {
  id: string
  name: string
  version: string
  revision: string
  hasNotes: boolean
  game: { minecraft: string; loader: string; loader_version: string }
  target: string
  targets: string[]
  storageOnly: boolean
  destination: string
  url: string
  canBuild: boolean
  canBind: boolean
  bound: boolean
  instance?: Instance
  instanceError?: string
  hasOutput: boolean
  history: { revision: string; version?: string; state?: 'PUBLISHED' | 'STORED' | 'SYNCED'; pending: boolean }
  warnings: string[]
}

export interface Entry {
  canReveal?: boolean
  omitted?: boolean
  path: string
  status: 'candidate' | 'excluded' | 'blocked'
  reason: string
  size?: number
  policy?: string
  required?: boolean
  modIds?: string[]
}

export interface Scan {
  id: string
  reveal?: { index: number; message: string }
  files: Entry[]
  warnings: string[]
  errors: string[]
}

export interface SignedFile {
  path: string
  kind: string
  policy: string
  required?: boolean
  providers: string[]
  sha256: string
  size: number
  changed?: string[]
}

export interface Candidate {
  name: string
  version: string
  revision: string
  manifestSha256: string
  notes?: string
  unchanged: boolean
  baseline: 'NONE' | 'STORED' | 'PUBLISHED' | 'SYNCED'
  previousRevision?: string
  previousVersion?: string
  previousLoader?: string
  metadata: string[]
  removed: string[]
  files: SignedFile[]
}

interface Publication {
  target: string
  version: string
  revision: string
  storageRevision?: string
  metadataUnchanged: boolean
  uploadBytes: number
  uploadObjects: number
  skipBytes: number
  skipObjects: number
  recovering: boolean
}

export interface Plan extends Publication {
  state: 'DRY_RUN'
  confirm: string
  uploads: string[]
}

export interface Result extends Publication {
  state: 'STORED' | 'PUBLISHED'
  publicPending?: boolean
  publicError?: { message: string }
}

export interface Status {
  pendingTransaction: boolean
  storageState: string
  storageVersion?: string
  storageRevision?: string
  publicState: string
  publicVersion?: string
  publicRevision?: string
  publicError?: { message: string }
}

export interface SyncStatus {
  state: 'EMPTY' | 'CURRENT' | 'UPDATE' | 'UNTRACKED' | 'UNAVAILABLE' | 'RECOVERY'
  baseVersion?: string
  remoteVersion?: string
  baseRevision?: string
  remoteRevision?: string
  baseLoader?: string
  remoteLoader?: string
  backup?: string
  message?: string
}

export interface SyncFile {
  path: string
  sha256: string
  size: number
  policy: string
  kind: string
  modIds?: string[]
  required?: boolean
}

export interface SyncEntry {
  index: number
  path: string
  field?: 'loader' | 'name' | 'version'
  localValue?: string
  remoteValue?: string
  baseValue?: string
  canCompare?: boolean
  localOmitted?: boolean
  differences?: { key: string; label: string; local: string; remote: string }[]
  action: 'LOCAL' | 'BOTH' | 'ADD' | 'UPDATE' | 'REMOVE' | 'CONFLICT'
  localChange: 'ADD' | 'REMOVE' | 'UPDATE' | 'SAME'
  remoteChange: 'ADD' | 'REMOVE' | 'UPDATE' | 'SAME'
  base?: SyncFile
  local?: SyncFile
  remote?: SyncFile
}

export interface SyncPlan extends SyncStatus {
  plan?: string
  entries?: SyncEntry[]
  conflicts?: number
}

export type Page = 'home' | 'review' | 'sync' | 'built' | 'preview' | 'result'

export interface ModConflict {
  modIds: string[]
  overlap: boolean
  local: string[]
  remote: string[]
  base: string[]
}

interface OperationError {
  code: string
  message: string
  modConflicts?: ModConflict[]
  revealMessage?: string
}

export interface View {
  page: Page
  desktop: boolean
  instanceDirectory: boolean
  instances?: (Instance & { id: string })[]
  proxy: boolean
  config?: string
  archive?: string
  preferArchive?: boolean
  occupied: boolean
  output: string
  project?: Project
  notice?: string
  fingerprint?: string
  scan?: Scan
  sync?: SyncPlan
  syncStatus?: SyncStatus
  warnings?: string[]
  candidate?: Candidate
  plan?: Plan
  status?: Status
  result?: Result
  verified?: number
  error?: OperationError
  releaseError?: OperationError
}

export interface Task {
  phase: string
  canCancel?: boolean
  completed: number
  total: number
  detail: string
}

export type Action = 'choose-project' | 'choose-archive' | 'home' | 'open' | 'import' | 'folder' | 'scan' | 'review' | 'built'
  | 'choose-instance' | 'bind-instance' | 'unbind-instance'
  | 'sync' | 'sync-detail' | 'apply-sync' | 'cancel-sync' | 'restore-sync' | 'reveal-mod' | 'reveal-file'
  | 'choose-output' | 'build' | 'candidate' | 'preview' | 'publish' | 'status' | 'verify' | 'stop'
export type Run = (action: Action, fields?: Record<string, unknown>) => Promise<void>
