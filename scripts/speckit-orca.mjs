#!/usr/bin/env node
// Spec Kit defines work; Orca owns execution. This client never dispatches or checks off work.
import fs from 'node:fs'
import path from 'node:path'
import { fileURLToPath } from 'node:url'
import { createHash } from 'node:crypto'
import { spawnSync } from 'node:child_process'

const ROOT = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..')
const fail = (message) => { throw new Error(message) }
const hash = (value) => createHash('sha256').update(JSON.stringify(value)).digest('hex')
const states = new Set(['pending', 'ready', 'dispatched', 'completed', 'failed', 'blocked'])
const text = (value) => typeof value === 'string' && value.trim().length > 0

export function parseTasks(markdown) {
  const tasks = []
  const seen = new Set()
  let phase = 'Tasks', fence = null
  for (const line of markdown.replace(/<!--[\s\S]*?-->/g, '').split(/\r?\n/)) {
    const mark = line.match(/^\s{0,3}(`{3,}|~{3,})(.*)$/)
    if (mark) {
      if (!fence) fence = mark[1]
      else if (mark[1][0] === fence[0] && mark[1].length >= fence.length && !mark[2].trim()) fence = null
      continue
    }
    if (fence) continue
    const heading = line.match(/^##\s+(.+?)\s*$/)
    if (heading) phase = heading[1]
    const match = line.match(/^\s*- \[([ xX])\]\s+(T\d{3,})\s+(\S.*?)\s*$/)
    if (!match) {
      if (/^\s*-\s+\[[^\]]*\]/.test(line)) fail(`Malformed task: ${line.trim()}`)
      continue
    }
    const [, check, id, description] = match
    if (seen.has(id)) fail(`Duplicate checklist ID: ${id}`)
    seen.add(id)
    tasks.push({ id, description, phase, done: check.toLowerCase() === 'x' })
  }
  if (!tasks.length) fail('No checklist tasks found')
  return tasks
}

export function propose(tasks) {
  const groups = []
  for (const task of tasks.filter(item => !item.done)) {
    let group = groups.at(-1)
    if (!group || group.title !== task.phase) {
      group = { id: `B${String(groups.length + 1).padStart(3, '0')}`, title: task.phase,
        tasks: [], deps: groups.length ? [groups.at(-1).id] : [], lane: 'features', paths: [], acceptance: '' }
      groups.push(group)
    }
    group.tasks.push(task.id)
  }
  return { version: 1, reviewed: false, batches: groups }
}

export function validatePlan(plan, tasks) {
  if (plan?.version !== 1 || plan.reviewed !== true || !Array.isArray(plan.batches) || !plan.batches.length) {
    fail('orca-plan.json needs version 1, reviewed: true, and at least one batch')
  }
  const items = new Map(tasks.map(item => [item.id, item]))
  const batches = new Map(), membership = new Set()
  for (const batch of plan.batches) {
    if (!/^B\d{3,}$/.test(batch.id ?? '') || batches.has(batch.id)) fail('Invalid or duplicate batch ID')
    if (!text(batch.title) || !/^[a-z][a-z0-9-]*$/.test(batch.lane ?? '') || !text(batch.acceptance)) {
      fail(`${batch.id}: provide title, lane and acceptance evidence`)
    }
    if (!Array.isArray(batch.tasks) || !batch.tasks.length || !Array.isArray(batch.deps)) fail(`${batch.id}: tasks/deps must be arrays`)
    if (!Array.isArray(batch.paths) || !batch.paths.length || batch.paths.some(item =>
      !text(item) || item !== item.trim() || item.startsWith('/') || /[\\:*?\x00-\x1f]/.test(item) ||
      item.replace(/\/$/, '').split('/').some(part => !part || part === '.' || part === '..'))) {
      fail(`${batch.id}: paths must be explicit repo-relative files or directories`)
    }
    for (const id of batch.tasks) {
      if (!items.has(id) || membership.has(id)) fail(`${batch.id}: unknown or repeated checklist ID ${id}`)
      membership.add(id)
    }
    if (new Set(batch.deps).size !== batch.deps.length) fail(`${batch.id}: duplicate dependency`)
    batches.set(batch.id, batch)
  }
  for (const item of tasks) if (!item.done && !membership.has(item.id)) fail(`Uncovered checklist ID ${item.id}`)
  const ordered = [], visiting = new Set(), visited = new Set()
  function visit(id) {
    if (!batches.has(id)) fail(`Unknown dependency ${id}`)
    if (visiting.has(id)) fail(`Dependency cycle at ${id}`)
    if (visited.has(id)) return
    visiting.add(id)
    for (const dependency of batches.get(id).deps) visit(dependency)
    visiting.delete(id); visited.add(id); ordered.push(batches.get(id))
  }
  for (const id of batches.keys()) visit(id)
  // Normalize object keys so harmless JSON formatting/key order never changes identities.
  return ordered.map(batch => ({ id: batch.id, title: batch.title, tasks: batch.tasks,
    deps: batch.deps, lane: batch.lane, paths: batch.paths, acceptance: batch.acceptance }))
}

export function loadFeature(feature, root = ROOT, withPlan = true) {
  const directory = fs.realpathSync(path.resolve(root, feature))
  const relative = path.relative(fs.realpathSync(root), directory).split(path.sep).join('/')
  if (!/^specs\/[a-zA-Z0-9][a-zA-Z0-9-]*$/.test(relative)) fail('Feature must be one directory directly under this repository\'s specs/')
  for (const name of ['spec.md', 'plan.md', 'tasks.md']) {
    if (!fs.statSync(path.join(directory, name)).isFile()) fail(`Missing ${name}`)
  }
  const tasks = parseTasks(fs.readFileSync(path.join(directory, 'tasks.md'), 'utf8'))
  const batches = withPlan ? validatePlan(JSON.parse(fs.readFileSync(path.join(directory, 'orca-plan.json'), 'utf8')), tasks) : []
  return { feature: relative, tasks, batches }
}

function marker(feature, batch, role) { return `[speckit-orca:${feature}:${batch}:${role}]` }

export function definitions(context) {
  return context.batches.flatMap(batch => {
    const members = batch.tasks.map(id => ({ id, description: context.tasks.find(item => item.id === id).description }))
    const digest = hash({ batch, members })
    return ['build', 'verify'].map(role => {
      const key = `${batch.id}:${role}`
      const intro = `${marker(context.feature, batch.id, role)}\nDefinition: ${digest}\n`
      const common = `\nSpec: ${context.feature}/spec.md\nPlan: ${context.feature}/plan.md\nChecklist: ${context.feature}/tasks.md\nBatch: ${batch.title}\nLane: ${batch.lane}\nAllowed paths:\n${batch.paths.map(item => `- ${item}`).join('\n')}\n\nChecklist items:\n${members.map(item => `- ${item.id} ${item.description}`).join('\n')}\n\nAcceptance evidence: ${batch.acceptance}\n`
      const instructions = role === 'build'
        ? '\nRead AGENTS.md, docs/rules.md, the constitution and the linked feature artifacts. Deliver only this batch: tests first for logic and security rules, then the code. Report changed paths, checks run with results, device checks you could not run, and blockers. Do not edit spec.md, plan.md, tasks.md, orca-plan.json or verification.md; the coordinator owns them. Do not launch other agents.\n\n## Project rules\n- Never commit, push or merge to `main`; never tag or release.\n- Stay inside the allowed paths. spec.md, plan.md, tasks.md, orca-plan.json and verification.md belong to the coordinator.\n- Hold the invariants in docs/rules.md "Invariants"; `scripts/check-rules.sh` must pass.\n- A contract change (signing, canonical JSON, policy schema, error codes) updates schemas/test-vectors.json and passes in Go and Kotlin.\n- Write tests first for logic and security rules; list device checks you could not run.\n- Do not commit.\n'
        : '\nCoordinator-owned verification. Do not dispatch this task to a worker. Read the full delivered diff against the brief, integrate it into the spec checkout, and run scripts/gates.sh there. Run or schedule the device checks this batch needs. Record commands, results, revision/diff identity and blockers in the feature verification.md. Only then tick the matching tasks.md items and complete this task. A worker report alone is not evidence. If checks fail, leave this task incomplete and send corrections to the build worker.\n'
      return { key, batch: batch.id, role, digest, title: `${batch.id} ${role}: ${batch.title}`,
        spec: intro + common + instructions,
        dependencies: role === 'build' ? batch.deps.map(id => `${id}:verify`) : [`${batch.id}:build`] }
    })
  })
}

export function inspect(context, records) {
  if (!Array.isArray(records)) fail('Orca task list has no tasks array')
  const expected = new Map(definitions(context).map(item => [item.key, item]))
  const found = new Map(), prefix = `[speckit-orca:${context.feature}:`
  const ids = new Set()
  for (const record of records) {
    if (!text(record?.id) || ids.has(record.id) || typeof record.spec !== 'string' || !states.has(record.status)) fail('Invalid or duplicate Orca task record')
    ids.add(record.id)
    if (!record.spec.startsWith(prefix)) continue
    const identity = record.spec.split('\n', 1)[0]
    const definition = [...expected.values()].find(item => marker(context.feature, item.batch, item.role) === identity)
    if (!definition || record.spec !== definition.spec) fail(`Imported definition drift: ${identity}; review it before further imports`)
    if (found.has(definition.key)) fail(`Duplicate imported identity: ${identity}`)
    let deps
    try { deps = typeof record.deps === 'string' ? JSON.parse(record.deps) : record.deps } catch { fail(`Invalid dependencies for ${record.id}`) }
    if (!Array.isArray(deps) || deps.some(id => !text(id)) || new Set(deps).size !== deps.length) fail(`Invalid dependencies for ${record.id}`)
    found.set(definition.key, { ...record, deps })
  }
  for (const [key, record] of found) {
    const required = expected.get(key).dependencies.map(dependency => {
      if (!found.has(dependency)) fail(`Imported dependency is missing: ${dependency}`)
      return found.get(dependency).id
    })
    if (JSON.stringify([...record.deps].sort()) !== JSON.stringify(required.sort())) fail(`Dependency drift for ${record.id}`)
    if (expected.get(key).role === 'verify' && record.status === 'completed' && found.get(`${expected.get(key).batch}:build`).status !== 'completed') {
      fail(`Verification completed without a completed build: ${record.id}`)
    }
  }
  return found
}

export function orcaCall(verb, args, input) {
  const command = process.env.ORCA_CLI_COMMAND || (process.env.ORCA_DEV_REPO_ROOT ? 'orca-dev' : process.platform === 'linux' ? 'orca-ide' : 'orca')
  const result = spawnSync(command, ['orchestration', verb, ...args, '--json', '--full'], {
    cwd: ROOT, input, encoding: 'utf8', timeout: 30_000, maxBuffer: 16 * 1024 * 1024, shell: false,
  })
  let answer
  try { answer = JSON.parse(result.stdout || '') } catch { /* Unknown writes must stop; import reads markers on the next invocation. */ }
  if (result.error || result.status !== 0 || answer?.ok !== true) {
    fail(`Orca ${verb} did not confirm success (${answer?.error?.code || result.error?.code || 'unconfirmed'}). Stop; inspect the Run before retrying. ${answer?.error?.message || ''}`)
  }
  return answer.result
}

export function sync(context, run, { apply = false, call = orcaCall } = {}) {
  if (!/^run_[a-zA-Z0-9_-]+$/.test(run ?? '')) fail('Provide an explicit --run run_... identifier')
  function list() {
    const response = call('task-list', ['--run', run])
    if (response?.runId !== run || response.legacyReadOnly !== false || !Array.isArray(response.tasks) || response.truncated === true ||
        (response.count !== undefined && response.count !== response.tasks.length) || response.tasks.some(item => item.run_id !== run)) {
      fail('Unexpected, legacy, or wrong-Run task response; nothing further will be created')
    }
    return inspect(context, response.tasks)
  }
  let mapping = list(), created = 0
  const wanted = definitions(context)
  if (apply) {
    for (const item of wanted) {
      if (mapping.has(item.key)) continue
      const deps = item.dependencies.map(key => mapping.get(key)?.id ?? fail(`Missing prerequisite ${key}`))
      // No shell interpolation and no retry. Recover by listing stored identity markers on resume.
      call('task-create', ['--run', run, '--task-title', item.title, '--deps', JSON.stringify(deps), '--spec-file', '-'], item.spec)
      mapping = list()
      if (!mapping.has(item.key)) fail(`Create reply confirmed but ${item.key} is missing; inspect the Run before retrying`)
      created++
    }
  }
  return { feature: context.feature, run, created, batches: context.batches.map(batch => ({ id: batch.id, tasks: batch.tasks,
    build: mapping.has(`${batch.id}:build`) ? { id: mapping.get(`${batch.id}:build`).id, status: mapping.get(`${batch.id}:build`).status } : null,
    verify: mapping.has(`${batch.id}:verify`) ? { id: mapping.get(`${batch.id}:verify`).id, status: mapping.get(`${batch.id}:verify`).status } : null,
  })) }
}

function main(argv) {
  const [command, feature, ...flags] = argv
  if (command === 'help' || command === '--help' || !command) return { help: 'node scripts/speckit-orca.mjs preview <specs/feature> | validate <specs/feature> | import <specs/feature> --run <run_id> | status <specs/feature> --run <run_id>\nPreview writes nothing. Review its proposal, fill lane/paths/acceptance, set reviewed:true and save as orca-plan.json. Validate checks that reviewed plan offline, makes no Orca calls or file writes, and accepts no options. Import creates task pairs, never workers. One importing coordinator per spec.' }
  if (command === 'validate') {
    if (!feature || feature.startsWith('-') || flags.length) fail('Usage: validate <specs/feature>; validate accepts no options or extra arguments')
    const context = loadFeature(feature)
    const completed = context.tasks.filter(task => task.done).length
    return { feature: context.feature, tasks: { total: context.tasks.length, completed, unfinished: context.tasks.length - completed },
      batchCount: context.batches.length, batches: context.batches.map(batch => ({ id: batch.id, tasks: batch.tasks })) }
  }
  if (!['preview', 'import', 'status'].includes(command) || !feature) fail('Use help for supported commands')
  if (command === 'preview') {
    if (flags.length) fail('Preview accepts no options')
    const context = loadFeature(feature, ROOT, false)
    return { feature: context.feature, tasks: context.tasks, proposedPlan: propose(context.tasks) }
  }
  if (flags.length !== 2 || flags[0] !== '--run') fail('Import/status require only --run <run_id>')
  return sync(loadFeature(feature), flags[1], { apply: command === 'import' })
}

if (process.argv[1] && path.resolve(process.argv[1]).toLowerCase() === fileURLToPath(import.meta.url).toLowerCase()) {
  try { console.log(JSON.stringify(main(process.argv.slice(2)), null, 2)) }
  catch (error) { console.error(JSON.stringify({ ok: false, error: error.message })); process.exitCode = 1 }
}
