import assert from 'node:assert/strict'
import { test } from 'node:test'
import fs from 'node:fs'
import os from 'node:os'
import path from 'node:path'
import { spawnSync } from 'node:child_process'
import { parseTasks, propose, validatePlan, loadFeature, definitions, sync } from './speckit-orca.mjs'

const markdown = '## Setup\n- [ ] T001 Create shared parser\n- [ ] T002 [P] Add parser tests\n## Delivery\n- [ ] T003 Document delivery\n'
function fixture() {
  const tasks = parseTasks(markdown)
  const plan = propose(tasks)
  plan.reviewed = true
  for (const batch of plan.batches) { batch.paths = ['scripts/']; batch.acceptance = 'Relevant tests pass' }
  return { feature: 'specs/057-example', tasks, batches: validatePlan(plan, tasks) }
}
function runtime() {
  const records = [], calls = []
  let loseReply = false
  function call(verb, args, input) {
    calls.push({ verb, args, input })
    const run = args[args.indexOf('--run') + 1]
    if (verb === 'task-list') return { runId: run, legacyReadOnly: false, tasks: structuredClone(records) }
    assert.equal(verb, 'task-create')
    records.push({ id: `task_${records.length + 1}`, run_id: run, spec: input, status: 'pending', deps: args[args.indexOf('--deps') + 1] })
    if (loseReply) { loseReply = false; throw new Error('Lost reply after accepted create') }
    return { task: records.at(-1) }
  }
  return { records, calls, call, loseNextReply: () => { loseReply = true } }
}
const creates = server => server.calls.filter(call => call.verb === 'task-create').length

function cliFixture(t) {
  const root = fs.mkdtempSync(path.join(os.tmpdir(), 'speckit-orca-cli-'))
  t.after(() => fs.rmSync(root, { recursive: true, force: true }))
  const feature = 'specs/057-example', directory = path.join(root, feature)
  fs.mkdirSync(directory, { recursive: true })
  fs.mkdirSync(path.join(root, 'scripts'))
  const script = path.join(root, 'scripts', 'speckit-orca.mjs')
  fs.copyFileSync(new URL('./speckit-orca.mjs', import.meta.url), script)
  for (const name of ['spec.md', 'plan.md']) fs.writeFileSync(path.join(directory, name), '# Artifact\n')
  fs.writeFileSync(path.join(directory, 'tasks.md'), markdown)
  const plan = { version: 1, reviewed: true, batches: fixture().batches }
  const writePlan = () => fs.writeFileSync(path.join(directory, 'orca-plan.json'), JSON.stringify(plan))
  writePlan()
  const trap = path.join(root, 'trap.cjs')
  fs.writeFileSync(trap, `
    const fs = require('node:fs')
    require('node:child_process').spawnSync = () => {
      fs.writeFileSync(require('node:path').join(__dirname, 'orca-called'), 'unexpected subprocess')
      throw new Error('Validate must not call Orca')
    }
    require('node:module').syncBuiltinESMExports()
  `)
  function snapshot(directory = root) {
    return fs.readdirSync(directory, { withFileTypes: true }).sort((a, b) => a.name.localeCompare(b.name)).map(entry => {
      const filename = path.join(directory, entry.name)
      return [entry.name, entry.isDirectory() ? snapshot(filename) : fs.readFileSync(filename)]
    })
  }
  function invoke(...args) {
    const before = snapshot()
    const result = spawnSync(process.execPath, [script, ...args], {
      cwd: root, encoding: 'utf8', timeout: 10_000,
      env: { ...process.env, ORCA_CLI_COMMAND: path.join(root, 'unavailable-orca'), NODE_OPTIONS: `--require "${trap.split(path.sep).join('/')}"` },
    })
    assert.ifError(result.error)
    assert.deepEqual(snapshot(), before, 'CLI must leave every fixture path and file byte unchanged')
    assert.equal(fs.existsSync(path.join(root, 'orca-called')), false, 'CLI must never attempt an Orca call')
    return result
  }
  return { feature, directory, plan, writePlan, invoke }
}

function assertCliError(result, message) {
  assert.equal(result.status, 1)
  assert.equal(result.stdout, '')
  const error = JSON.parse(result.stderr)
  assert.equal(error.ok, false)
  assert.match(error.error, message)
}

test('validate CLI returns concise normalized counts and ordered batch membership offline without writes', t => {
  const cli = cliFixture(t)
  cli.plan.batches.reverse(); cli.writePlan()
  const result = cli.invoke('validate', `./${cli.feature}/`)
  assert.equal(result.status, 0)
  assert.equal(result.stderr, '')
  assert.deepEqual(JSON.parse(result.stdout), {
    feature: cli.feature, tasks: { total: 3, completed: 0, unfinished: 3 }, batchCount: 2,
    batches: [{ id: 'B001', tasks: ['T001', 'T002'] }, { id: 'B002', tasks: ['T003'] }],
  })
})

test('validate CLI counts checked history whether retained in or omitted from reviewed batches', t => {
  const cli = cliFixture(t)
  fs.writeFileSync(path.join(cli.directory, 'tasks.md'), markdown.replace('[ ] T001', '[X] T001'))
  for (const retainHistory of [true, false]) {
    if (!retainHistory) { cli.plan.batches[0].tasks.shift(); cli.writePlan() }
    const result = cli.invoke('validate', cli.feature)
    assert.equal(result.status, 0)
    assert.equal(result.stderr, '')
    const summary = JSON.parse(result.stdout)
    assert.deepEqual(summary.tasks, { total: 3, completed: 1, unfinished: 2 })
    assert.deepEqual(summary.batches[0].tasks, retainHistory ? ['T001', 'T002'] : ['T002'])
  }
  fs.writeFileSync(path.join(cli.directory, 'tasks.md'), markdown.replaceAll('[ ]', '[x]'))
  const result = cli.invoke('validate', cli.feature)
  assert.equal(result.status, 0)
  assert.deepEqual(JSON.parse(result.stdout).tasks, { total: 3, completed: 3, unfinished: 0 })
})

for (const name of ['spec.md', 'plan.md', 'tasks.md', 'orca-plan.json']) {
  test(`validate CLI rejects missing ${name} without runtime calls or writes`, t => {
    const cli = cliFixture(t)
    fs.unlinkSync(path.join(cli.directory, name))
    assertCliError(cli.invoke('validate', cli.feature), new RegExp(name.replace('.', '\\.')))
  })
}

for (const [name, contents, error] of [
  ['tasks.md', '- [-] T001 Invalid checkmark', /Malformed task/],
  ['tasks.md', '- [ ] T001 First\n- [ ] T001 Duplicate', /Duplicate checklist ID/],
  ['tasks.md', '# Empty checklist', /No checklist tasks/],
  ['orca-plan.json', '{ invalid json', /JSON|property name/i],
]) {
  test(`validate CLI rejects invalid ${name}: ${contents}`, t => {
    const cli = cliFixture(t)
    fs.writeFileSync(path.join(cli.directory, name), contents)
    assertCliError(cli.invoke('validate', cli.feature), error)
  })
}

for (const [label, change, error] of [
  ['unreviewed plan', plan => { plan.reviewed = false }, /reviewed: true/],
  ['unsupported version', plan => { plan.version = 2 }, /version 1/],
  ['uncovered task', plan => { plan.batches[0].tasks.pop() }, /Uncovered checklist ID T002/],
  ['repeated membership', plan => { plan.batches[1].tasks.push('T001') }, /repeated checklist ID T001/],
  ['unknown task', plan => { plan.batches[0].tasks.push('T999') }, /unknown or repeated checklist ID T999/],
  ['unknown dependency', plan => { plan.batches[1].deps = ['B999'] }, /Unknown dependency B999/],
  ['dependency cycle', plan => { plan.batches[0].deps = ['B002'] }, /Dependency cycle/],
  ['unsafe batch path', plan => { plan.batches[0].paths = ['../outside'] }, /repo-relative/],
  ['missing evidence', plan => { plan.batches[0].acceptance = '' }, /acceptance evidence/],
]) {
  test(`validate CLI reuses reviewed-plan rules for ${label}`, t => {
    const cli = cliFixture(t)
    change(cli.plan); cli.writePlan()
    assertCliError(cli.invoke('validate', cli.feature), error)
  })
}

test('validate CLI rejects unsafe, nested and missing feature paths without writes', t => {
  const cli = cliFixture(t)
  fs.mkdirSync(path.join(cli.directory, 'nested'))
  for (const feature of ['..', 'scripts', 'specs/057-example/nested', 'specs/057-example/../../scripts']) {
    assertCliError(cli.invoke('validate', feature), /Feature must be one directory directly under/)
  }
  assertCliError(cli.invoke('validate', 'specs/does-not-exist'), /ENOENT|does-not-exist/)
})

test('validate CLI rejects missing feature, all options and extra positional arguments', t => {
  const cli = cliFixture(t)
  for (const args of [[], ['--run', 'run_unused'], ['--help'], [cli.feature, '--run', 'run_unused'],
    [cli.feature, '--help'], [cli.feature, '--unknown'], [cli.feature, 'extra'], [cli.feature, '--']]) {
    assertCliError(cli.invoke('validate', ...args), /Usage: validate <specs\/feature>.*no options or extra arguments/)
  }
})

test('CLI help advertises zero-option offline validation of a reviewed plan', t => {
  const cli = cliFixture(t)
  for (const args of [[], ['help'], ['--help']]) {
    const result = cli.invoke(...args)
    assert.equal(result.status, 0)
    assert.equal(result.stderr, '')
    const { help } = JSON.parse(result.stdout)
    assert.match(help, /validate <specs\/feature>/)
    assert.match(help, /reviewed plan offline.*no Orca calls or file writes.*no options/)
  }
})

test('only real checklist items enter planning; checked history stays checked', () => {
  const tasks = parseTasks('<!--\n- [ ] T999 Comment\n- [ ] Missing ID\n-->\n```md\n- [ ] T998 Example\n- [ ] TXXX Placeholder\n```\n~~~md\n- [ ] T997 Example\n- [ ] T996\n~~~\n## Real\n- [X] T001 Done\n- [ ] T002 ???\n')
  assert.deepEqual(tasks.map(task => [task.id, task.done]), [['T001', true], ['T002', false]])
  const plan = propose(tasks)
  assert.deepEqual(plan.batches[0].tasks, ['T002'])
  assert.equal(plan.reviewed, false)
  assert.throws(() => validatePlan(plan, tasks), /reviewed/)
})

test('duplicate and malformed task checkmarks fail instead of dropping work', () => {
  assert.throws(() => parseTasks('- [ ] T001 One\n- [ ] T001 Two'), /Duplicate/)
  assert.throws(() => parseTasks('- [-] T001 Wrong'), /Malformed/)
  assert.throws(() => parseTasks('No tasks'), /No checklist/)
})

test('missing task IDs, placeholders and descriptions fail preparation before task creation', () => {
  for (const line of ['- [ ] Add regression coverage', '- [ ] TXXX Add regression coverage', '- [ ] T004', '- [x] T004   ', '- [ ]']) {
    const context = fixture(), server = runtime()
    assert.throws(() => propose(parseTasks(markdown + line)), /Malformed task/)
    assert.throws(() => {
      context.tasks = parseTasks(markdown + line)
      context.batches = validatePlan({ version: 1, reviewed: true, batches: context.batches }, context.tasks)
      sync(context, 'run_test', { apply: true, call: server.call })
    }, /Malformed task/)
    assert.equal(creates(server), 0)
    assert.equal(server.calls.length, 0)
  }
})

test('default phase ordering remains sequential despite parallel markers', () => {
  const context = fixture()
  assert.deepEqual(context.batches.map(batch => batch.tasks), [['T001', 'T002'], ['T003']])
  assert.deepEqual(context.batches[1].deps, ['B001'])
})

test('plans reject missing coverage, repeated membership, unknown deps and cycles', () => {
  const original = { version: 1, reviewed: true, batches: fixture().batches }
  const cases = [
    plan => { plan.batches[0].tasks.pop() },
    plan => { plan.batches[1].tasks.push('T001') },
    plan => { plan.batches[1].deps = ['B999'] },
    plan => { plan.batches[0].deps = ['B002'] },
  ]
  for (const change of cases) {
    const plan = structuredClone(original); change(plan)
    assert.throws(() => validatePlan(plan, parseTasks(markdown)))
  }
})

test('plans reject unsafe path scopes and missing evidence', () => {
  for (const scope of ['../other', '/absolute', 'C:/drive', 'scripts/../../other', 'scripts\\other', 'scripts/*', 'scripts//other']) {
    const context = fixture(); context.batches[0].paths = [scope]
    assert.throws(() => validatePlan({ version: 1, reviewed: true, batches: context.batches }, context.tasks), /paths/)
  }
  const context = fixture(); context.batches[0].acceptance = ''
  assert.throws(() => validatePlan({ version: 1, reviewed: true, batches: context.batches }, context.tasks), /evidence/)
})

test('dependencies are topologically ordered even if JSON lists successors first', () => {
  const context = fixture()
  const result = validatePlan({ version: 1, reviewed: true, batches: [...context.batches].reverse() }, context.tasks)
  assert.deepEqual(result.map(batch => batch.id), ['B001', 'B002'])
})

test('second import creates zero records and recovers original task IDs', () => {
  const context = fixture(), server = runtime()
  const first = sync(context, 'run_test', { apply: true, call: server.call })
  const second = sync(context, 'run_test', { apply: true, call: server.call })
  assert.equal(first.created, 4); assert.equal(second.created, 0); assert.equal(creates(server), 4)
  assert.deepEqual(second.batches, first.batches)
})

test('successors depend on verification, never just a finished build', () => {
  const server = runtime()
  const result = sync(fixture(), 'run_test', { apply: true, call: server.call })
  const first = result.batches[0], second = result.batches[1]
  assert.deepEqual(JSON.parse(server.records.find(row => row.id === second.build.id).deps), [first.verify.id])
  assert.deepEqual(JSON.parse(server.records.find(row => row.id === first.verify.id).deps), [first.build.id])
  server.records.find(row => row.id === first.build.id).status = 'completed'
  assert.equal(sync(fixture(), 'run_test', { call: server.call }).batches[0].verify.status, 'pending')
})

test('a lost create reply stops immediately; resume lists and reuses the accepted task', () => {
  const context = fixture(), server = runtime(); server.loseNextReply()
  assert.throws(() => sync(context, 'run_test', { apply: true, call: server.call }), /Lost reply/)
  assert.equal(creates(server), 1)
  const result = sync(context, 'run_test', { apply: true, call: server.call })
  assert.equal(result.created, 3); assert.equal(creates(server), 4)
  assert.equal(result.batches[0].build.id, 'task_1')
})

test('drift anywhere aborts before new records, including a removed batch', () => {
  for (const change of [
    context => { context.batches[1].acceptance = 'Changed evidence' },
    context => { context.batches.pop(); context.tasks[2].done = true },
    context => { context.tasks[0].description = 'Changed task definition' },
  ]) {
    const context = fixture(), server = runtime()
    sync(context, 'run_test', { apply: true, call: server.call }); change(context)
    const before = creates(server)
    assert.throws(() => sync(context, 'run_test', { apply: true, call: server.call }), /drift/)
    assert.equal(creates(server), before)
  }
})

test('duplicate identities and changed dependency edges stop import', () => {
  for (const corrupt of [
    records => records.push({ ...records[0], id: 'task_duplicate' }),
    records => { records[2].deps = JSON.stringify([records[0].id]) },
    records => { records[1].status = 'completed' },
  ]) {
    const server = runtime(); sync(fixture(), 'run_test', { apply: true, call: server.call }); corrupt(server.records)
    assert.throws(() => sync(fixture(), 'run_test', { apply: true, call: server.call }))
    assert.equal(creates(server), 4)
  }
})

test('checked progress does not change stored task definitions or create new tasks', () => {
  const context = fixture(), server = runtime()
  sync(context, 'run_test', { apply: true, call: server.call })
  context.tasks[0].done = true
  assert.equal(sync(context, 'run_test', { apply: true, call: server.call }).created, 0)
})

test('read-only status creates zero tasks and leaves its input unchanged', () => {
  const context = fixture(), before = JSON.stringify(context), server = runtime()
  const result = sync(context, 'run_test', { call: server.call })
  assert.equal(result.created, 0); assert.equal(result.batches[0].build, null)
  assert.equal(creates(server), 0); assert.equal(JSON.stringify(context), before)
})

test('wrong-Run, legacy and incomplete runtime replies fail closed', () => {
  for (const reply of [{ tasks: [] }, { runId: 'run_other', legacyReadOnly: false, tasks: [] },
    { runId: 'run_test', legacyReadOnly: true, tasks: [] },
    { runId: 'run_test', legacyReadOnly: false, tasks: [], count: 3 },
    { runId: 'run_test', legacyReadOnly: false, tasks: [], truncated: true },
    { runId: 'run_test', legacyReadOnly: false, tasks: [{ id: 'task_1', run_id: 'run_other' }] }]) {
    let mutations = 0
    assert.throws(() => sync(fixture(), 'run_test', { apply: true, call: verb => { if (verb !== 'task-list') mutations++; return reply } }))
    assert.equal(mutations, 0)
  }
})

test('feature loading rejects a path outside the repo and reads actual files without changing bytes', () => {
  const root = fs.mkdtempSync(path.join(os.tmpdir(), 'speckit-orca-'))
  try {
    const feature = path.join(root, 'specs', '057-example'); fs.mkdirSync(feature, { recursive: true })
    for (const name of ['spec.md', 'plan.md']) fs.writeFileSync(path.join(feature, name), '# Artifact\n')
    fs.writeFileSync(path.join(feature, 'tasks.md'), markdown)
    const before = fs.readFileSync(path.join(feature, 'tasks.md'))
    const loaded = loadFeature('specs/057-example', root, false)
    assert.equal(loaded.tasks.length, 3)
    assert.deepEqual(fs.readFileSync(path.join(feature, 'tasks.md')), before)
    assert.throws(() => loadFeature('..', root, false), /Feature must/)
  } finally { fs.rmSync(root, { recursive: true, force: true }) }
})

test('JSON field order and done markers do not affect imported definitions', () => {
  const context = fixture()
  const original = definitions(context)
  const reordered = JSON.parse(JSON.stringify({ reviewed: true, batches: context.batches, version: 1 }))
  reordered.batches = reordered.batches.map(batch => Object.fromEntries(Object.entries(batch).reverse()))
  context.batches = validatePlan(reordered, context.tasks)
  assert.deepEqual(definitions(context), original)
})


test('appending a new reviewed batch preserves imported identities and only creates its pair', () => {
  const context = fixture(), server = runtime()
  const first = sync(context, 'run_test', { apply: true, call: server.call })
  context.tasks.push({ id: 'T004', description: 'Wire CI', phase: 'CI', done: false })
  context.batches.push({ id: 'B003', title: 'CI', tasks: ['T004'], deps: ['B002'], lane: 'simple', paths: ['.github/workflows/ci.yml'], acceptance: 'CI runs tool tests' })
  const next = sync(context, 'run_test', { apply: true, call: server.call })
  assert.equal(next.created, 2)
  assert.deepEqual(next.batches.slice(0, 2), first.batches)
  assert.equal(sync(context, 'run_test', { apply: true, call: server.call }).created, 0)
})
