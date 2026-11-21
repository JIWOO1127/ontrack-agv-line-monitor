// 보고서 문서(docx) 내려받기 (T3-99). 순수 함수.
// 숫자와 문장은 화면·Markdown 만드는 코드(reports/markdown.js, reportMarkdown.js)가 한 곳에서 정한다.
// 문서는 그 글을 블록(절·글머리표·표·문단·인용)으로 나눠 받아 그린다(그래서 화면과 어긋나지 않는다).

// 표 구분선: | --- | ---: | :---: |
const SEPARATOR = /^\|\s*:?-{3,}:?\s*(\|\s*:?-{3,}:?\s*)*\|?$/
// '이름: 내용' (콜론 뒤에 공백이 있을 때만. 12:00 같은 시각은 나누지 않는다)
const KEY_VALUE = /^(.{1,30}?):\s+(.+)$/
const CHECK = /^\[( |x)\]\s+(.*)$/

// '| a | b\|c |' → ['a', 'b|c']  (칸 안의 \| 는 | 글자)
function splitRow(line) {
  const body = line.trim().replace(/^\|/, '').replace(/\|$/, '')
  const cells = []
  let cur = ''
  for (let i = 0; i < body.length; i++) {
    const c = body[i]
    if (c === '\\' && body[i + 1] === '|') {
      cur += '|'
      i++
    } else if (c === '|') {
      cells.push(cur.trim())
      cur = ''
    } else cur += c
  }
  cells.push(cur.trim())
  return cells
}

const plain = (s) => s.replace(/\*\*/g, '').trim()

// '---:' → right, ':---:' → center, 그 밖 → left
function alignOf(cell) {
  const c = cell.trim()
  if (c.startsWith(':') && c.endsWith(':')) return 'center'
  return c.endsWith(':') ? 'right' : 'left'
}

function bulletItem(raw) {
  const text = plain(raw)
  const check = CHECK.exec(text)
  if (check) return { text: check[2].trim(), checked: check[1] === 'x' }
  const kv = KEY_VALUE.exec(text)
  return kv ? { key: kv[1].trim(), value: kv[2].trim() } : { text }
}

/**
 * Markdown 글 → 문서 블록
 * @returns {{title: string, blocks: Array<object>}}
 *   section {level 2|3, text} · bullets {items: [{key,value}|{text}|{text,checked}]}
 *   table {header, align, rows} · quote {text} · paragraph {text}
 */
export function markdownToBlocks(md) {
  const lines = String(md ?? '').split('\n')
  const blocks = []
  let title = ''
  for (let i = 0; i < lines.length; i++) {
    const line = lines[i].trimEnd()
    if (!line.trim()) continue

    const heading = /^(#{1,6})\s+(.*)$/.exec(line)
    if (heading) {
      const text = plain(heading[2])
      if (heading[1].length === 1) title ||= text
      else blocks.push({ type: 'section', level: heading[1].length === 2 ? 2 : 3, text })
      continue
    }

    if (line.startsWith('|')) {
      const block = [line]
      while (i + 1 < lines.length && lines[i + 1].trim().startsWith('|'))
        block.push(lines[++i].trimEnd())
      const sepIdx = block.findIndex((l) => SEPARATOR.test(l.trim()))
      const rows = block.filter((l) => !SEPARATOR.test(l.trim())).map((l) => splitRow(l).map(plain))
      const header = rows[0] ?? []
      const align = sepIdx >= 0 ? splitRow(block[sepIdx]).map(alignOf) : header.map(() => 'left')
      blocks.push({ type: 'table', header, align, rows: rows.slice(1) })
      continue
    }

    if (/^[-*]\s+/.test(line)) {
      const item = bulletItem(line.replace(/^[-*]\s+/, ''))
      const last = blocks.at(-1)
      if (last?.type === 'bullets') last.items.push(item)
      else blocks.push({ type: 'bullets', items: [item] })
      continue
    }

    if (line.startsWith('>')) {
      blocks.push({ type: 'quote', text: plain(line.replace(/^>\s*/, '')) })
      continue
    }

    blocks.push({ type: 'paragraph', text: plain(line) })
  }
  return { title, blocks }
}
