// 테스트용: 저장소 docs/design/master-data/*.json (GitHub 기준정보 세트)을 읽는다
import fs from 'node:fs'
import path from 'node:path'
import { fileURLToPath } from 'node:url'

const DESIGN = path.resolve(
  path.dirname(fileURLToPath(import.meta.url)),
  '../../../../../docs/design',
)
const DIR = path.join(DESIGN, 'master-data')
// 단방향 순환로 지도 (T3-109, ADR-0023). 생성기로 만든 폴더라 손으로 고치지 않는다
const LOOP_DIR = path.join(DESIGN, 'master-data-loop')

function loadDir(dir) {
  const out = {}
  for (const f of fs.readdirSync(dir)) {
    if (!f.endsWith('.json')) continue
    out[f.replace(/\.json$/, '')] = JSON.parse(fs.readFileSync(path.join(dir, f), 'utf8'))
  }
  return out
}

export const loadGithubSheets = () => loadDir(DIR)
export const loadLoopSheets = () => loadDir(LOOP_DIR)

export const clone = (v) => JSON.parse(JSON.stringify(v))
