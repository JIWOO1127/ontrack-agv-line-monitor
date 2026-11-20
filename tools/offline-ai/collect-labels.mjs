import { readdirSync, readFileSync, writeFileSync } from 'node:fs'

const src = new URL('../../frontend/src/', import.meta.url)
const output = new URL('../../backend/src/main/resources/ui-labels.txt', import.meta.url)
// 번역 키 카탈로그(키 → 영어 기본 문구). 서버가 Ollama 번역 묶음을 만들 때 쓴다
const catalogOutput = new URL('../../backend/src/main/resources/ui-catalog.json', import.meta.url)
const quoted = String.raw`'(?:[^'\\]|\\.)*'|"(?:[^"\\]|\\.)*"`
const call = new RegExp(String.raw`\bt\(\s*(?:${quoted})\s*,\s*(${quoted})`, 'g')
const dictionary = new RegExp(String.raw`(?:${quoted})\s*:\s*\[\s*(${quoted})`, 'g')
const labels = new Set()

function unquote(literal) {
  if (literal.startsWith('"')) return JSON.parse(literal)
  return literal.slice(1, -1).replace(/\\(['"\\])/g, '$1')
}

function collect(dir) {
  for (const item of readdirSync(dir, { withFileTypes: true })) {
    if (item.name === '__tests__') continue
    const path = new URL(item.name + (item.isDirectory() ? '/' : ''), dir)
    if (item.isDirectory()) {
      collect(path)
      continue
    }
    if (!/\.(vue|js)$/.test(item.name)) continue
    const file = readFileSync(path, 'utf8')
    const patterns = item.name === 'displayText.js' ? [call, dictionary] : [call]
    for (const pattern of patterns) {
      for (const [, literal] of file.matchAll(pattern)) {
        const label = unquote(literal)
        if (label.trim() === label && /[a-zA-Z]/.test(label) && label.length <= 220 && !/[\r\n\\]/.test(label)) {
          labels.add(label)
        }
      }
    }
  }
}

collect(src)
writeFileSync(output, [...labels].sort().join('\n') + '\n')

const { default: english } = await import(new URL('i18n/en.js', src))
const catalog = Object.fromEntries(Object.keys(english).sort().map((key) => [key, english[key]]))
writeFileSync(catalogOutput, JSON.stringify(catalog, null, 2) + '\n')
