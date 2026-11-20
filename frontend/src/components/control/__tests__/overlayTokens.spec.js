import { readFileSync } from 'node:fs'
import { resolve } from 'node:path'
import { cwd } from 'node:process'
import { describe, expect, it } from 'vitest'

// 관제 화면의 자리는 CSS 변수로 계산한다. 변수가 정의돼 있지 않으면 그 줄(left 등)이 통째로 무효가 되어
// 위쪽 배너·BF 띠 묶음이 가운데가 아니라 오른쪽 끝에 붙는다 (11/20 T3-81 #125: --legend-w 누락으로 배너가 오른쪽 끝에 붙었던 일의 재발 방지).
// vitest 는 frontend/ 에서 돈다(CI 도 같다). CSS 는 ?raw 로 가져오면 시험 환경에서 비어 있어 파일로 읽는다
const read = (path) => readFileSync(resolve(cwd(), path), 'utf8')
const tokens = read('src/styles/tokens.css')
const overlay = read('src/components/control/ControlOverlay.vue')

const names = (text, pattern) => new Set([...text.matchAll(pattern)].map((m) => m[1]))

describe('ControlOverlay 가 쓰는 CSS 변수', () => {
  it('모두 tokens.css 에 있거나 ControlOverlay 가 직접 정한다', () => {
    const used = names(overlay, /var[(](--[a-z0-9-]+)/g)
    const defined = new Set([
      ...names(tokens, /(--[a-z0-9-]+)[ ]*:/g),
      ...names(overlay, /'(--[a-z0-9-]+)'[ ]*:/g),
      ...names(overlay, /^[ ]*(--[a-z0-9-]+)[ ]*:/gm),
    ])
    const missing = [...used].filter((n) => !defined.has(n))
    expect(missing).toEqual([])
  })
})
