import { describe, expect, it } from 'vitest'
import { colName, crc32, masterXlsx, zipStored } from '../xlsxWrite'

// 시험용: 압축 안 한 ZIP을 중앙 디렉터리로 읽는다 → { 이름: 글자 }
function unzip(bytes) {
  const dv = new DataView(bytes.buffer, bytes.byteOffset, bytes.byteLength)
  const dec = new TextDecoder()
  let e = bytes.length - 22
  expect(dv.getUint32(e, true)).toBe(0x06054b50)
  const count = dv.getUint16(e + 10, true)
  let p = dv.getUint32(e + 16, true)
  const out = {}
  for (let i = 0; i < count; i++) {
    expect(dv.getUint32(p, true)).toBe(0x02014b50)
    const crc = dv.getUint32(p + 16, true)
    const size = dv.getUint32(p + 20, true)
    const nameLen = dv.getUint16(p + 28, true)
    const local = dv.getUint32(p + 42, true)
    const name = dec.decode(bytes.subarray(p + 46, p + 46 + nameLen))
    expect(dv.getUint32(local, true)).toBe(0x04034b50)
    const start = local + 30 + dv.getUint16(local + 26, true)
    const data = bytes.subarray(start, start + size)
    expect(crc32(data)).toBe(crc)
    out[name] = dec.decode(data)
    p += 46 + nameLen
  }
  return out
}

describe('xlsxWrite', () => {
  it('열 이름: A, Z, AA, AZ', () => {
    expect([0, 25, 26, 51].map(colName)).toEqual(['A', 'Z', 'AA', 'AZ'])
  })

  it('CRC32 표준 값', () => {
    expect(crc32(new TextEncoder().encode('123456789'))).toBe(0xcbf43926)
  })

  it('ZIP: 이름·내용·CRC가 맞다', () => {
    const files = unzip(
      zipStored([
        ['a.txt', '가나다'],
        ['b/c.xml', '<x/>'],
      ]),
    )
    expect(files).toEqual({ 'a.txt': '가나다', 'b/c.xml': '<x/>' })
  })

  it('시트: 서버 내보내기 순서·한국어 시트 이름, 1행 열 이름, 값 종류별 셀', () => {
    const sheets = {
      agvs: { sheet: 'AGV', columns: ['agv_id'], rows: [{ agv_id: 'AGV-B01' }] },
      zones: {
        sheet: '구역',
        columns: ['zone_id', 'x', 'ok', 'note'],
        rows: [
          { zone_id: 'M1', x: 16.4, ok: true, note: null },
          { zone_id: 'A&B <1>', x: 3, ok: false, note: '' },
        ],
      },
    }
    const f = unzip(masterXlsx(sheets))
    // 구역이 AGV보다 먼저 (서버 순서)
    expect(f['xl/workbook.xml']).toMatch(/name="구역" sheetId="1".*name="AGV" sheetId="2"/)
    const s1 = f['xl/worksheets/sheet1.xml']
    expect(s1).toContain('<c r="A1" t="inlineStr"><is><t xml:space="preserve">zone_id</t></is></c>')
    expect(s1).toContain('<c r="B2"><v>16.4</v></c>')
    expect(s1).toContain('<c r="C2" t="b"><v>1</v></c>')
    expect(s1).not.toContain('r="D2"') // null은 빈 칸
    expect(s1).toContain('A&amp;B &lt;1&gt;') // XML 이스케이프
    expect(s1).not.toContain('r="D3"') // 빈 글자도 빈 칸
    expect(f['[Content_Types].xml']).toContain('/xl/worksheets/sheet2.xml')
    expect(f['xl/_rels/workbook.xml.rels']).toContain('Target="styles.xml"')
  })

  it('XML에 못 넣는 문자(제어 문자·U+FFFE)는 빼고 탭·줄바꿈은 둔다', () => {
    const text = 'x\u0001y\u0007z\ufffe\tw\nv'
    const f = unzip(masterXlsx({ codes: { columns: ['a'], rows: [{ a: text }] } }))
    expect(f['xl/worksheets/sheet1.xml']).toContain('>xyz\tw\nv<')
  })

  it('columns가 없으면 행의 키로 열을 만든다', () => {
    const f = unzip(masterXlsx({ codes: { rows: [{ a: 1 }, { b: 2 }] } }))
    expect(f['xl/workbook.xml']).toContain('name="공통 코드"')
    expect(f['xl/worksheets/sheet1.xml']).toMatch(/>a<.*>b</)
  })
})
