// 테스트용: 저장소 docs/design/master-data/*.json (GitHub 기준정보 세트)을 읽는다
import fs from 'node:fs'
import path from 'node:path'
import { fileURLToPath } from 'node:url'

const DIR = path.resolve(
  path.dirname(fileURLToPath(import.meta.url)),
  '../../../../../docs/design/master-data',
)

export function loadGithubSheets() {
  const out = {}
  for (const f of fs.readdirSync(DIR)) {
    if (!f.endsWith('.json')) continue
    out[f.replace(/\.json$/, '')] = JSON.parse(fs.readFileSync(path.join(DIR, f), 'utf8'))
  }
  return out
}

export const clone = (v) => JSON.parse(JSON.stringify(v))
