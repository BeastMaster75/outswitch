import assert from 'node:assert/strict'
import { test } from 'node:test'
import fs from 'node:fs'
import os from 'node:os'
import path from 'node:path'
import { createHash } from 'node:crypto'
import { spawnSync } from 'node:child_process'

const script = path.join(path.dirname(new URL(import.meta.url).pathname), 'plan-review-check.sh')

function check(t, { author, reviewer, status = 'fixed', final = true }) {
  const root = fs.mkdtempSync(path.join(os.tmpdir(), 'plan-review-'))
  t.after(() => fs.rmSync(root, { recursive: true, force: true }))
  const feature = path.join(root, 'specs', '001-x')
  fs.mkdirSync(feature, { recursive: true })
  fs.writeFileSync(path.join(feature, 'plan.md'), '# Plan\n')
  const sha = createHash('sha256').update('# Plan\n').digest('hex')
  fs.writeFileSync(path.join(feature, 'plan-review.md'), [
    '# Plan Review: 001-x', `Plan author: ${author}`, `Reviewer: ${reviewer}`, '',
    '| ID | Severity | Finding | Resolution | Status |', '| :--- | :--- | :--- | :--- | :--- |',
    `| 1 | HIGH | gap | added | ${status} |`, '', final ? `Final plan sha256: ${sha}` : '',
  ].join('\n'))
  return spawnSync('bash', [script, feature], { cwd: root, encoding: 'utf8' })
}

test('a human reviewer may review a model-written plan', t => {
  const r = check(t, { author: 'claude-opus', reviewer: 'octocat (human)' })
  assert.equal(r.status, 0, r.stderr)
})

test('a model from another family may review', t => {
  assert.equal(check(t, { author: 'claude-opus', reviewer: 'gemini-pro' }).status, 0)
  assert.equal(check(t, { author: 'octocat (human)', reviewer: 'gpt-5' }).status, 0)
})

test('the same model family is rejected', t => {
  const r = check(t, { author: 'claude-opus', reviewer: 'claude-sonnet' })
  assert.equal(r.status, 1)
  assert.match(r.stderr, /same model family/)
})

test('a person cannot review their own plan', t => {
  const r = check(t, { author: 'Octocat (human)', reviewer: 'octocat (human)' })
  assert.equal(r.status, 1)
  assert.match(r.stderr, /reviewed their own plan/)
})

test('an unknown reviewer must be named as a model or marked (human)', t => {
  const r = check(t, { author: 'claude-opus', reviewer: 'someone' })
  assert.equal(r.status, 1)
  assert.match(r.stderr, /\(human\)/)
})

test('open findings and a missing final hash still block', t => {
  assert.match(check(t, { author: 'claude-opus', reviewer: 'octocat (human)', status: 'open' }).stderr, /still open/)
  assert.match(check(t, { author: 'claude-opus', reviewer: 'octocat (human)', final: false }).stderr, /Final plan sha256/)
})
