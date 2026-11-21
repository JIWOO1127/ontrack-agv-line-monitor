// 보고서 종류별 Markdown 내려받기. 화면과 같은 build* 결과만 쓴다(화면에 없는 수치는 넣지 않는다).
import { formatKst } from '../report'
import { STATUS_TEXT, aiPart, esc, table, val } from '../reportMarkdown'

const hhmm = (ms) => formatKst(ms).slice(11)
// 표의 공정 이름: 화면 칸용으로 줄인 label 대신 기준정보 이름 전체 ('M3 크래시패드·헤드…' → 'M3 크래시패드·헤드라이닝')
const stepName = (x) => (x.name ? `${x.id} ${x.name}` : x.label)

function head(title, report, opts) {
  const { period } = report
  const out = [
    `# OnTrack ${title}`,
    '',
    `- 조회 범위: ${formatKst(period.from)} ~ ${formatKst(period.to)} (KST, ${period.label}, 끝 시각 제외)`,
    `- 생성 시각: ${formatKst(report.generatedAt)} (KST)`,
    `- 데이터 최신 시각: ${formatKst(report.latestDataAt)} (KST)`,
  ]
  if (opts.mode === 'fake')
    out.push('- 데이터: **가짜 모드** (화면 시험용 발생기, 실제 운영 값 아님)')
  if (report.status !== 'error') out.push(`- 상태: ${STATUS_TEXT[report.status] ?? report.status}`)
  out.push('', '## 요약', '')
  if (report.status === 'error') out.push(`- 조회 실패: ${report.error}`)
  else if (report.findings.length) out.push(...report.findings.map((f) => `- ${f}`))
  else out.push('- 기간 안에 요약할 수 있는 수치가 없습니다.')
  return out
}

function tail(report, opts) {
  const out = ['', ...aiPart(opts.ai)]
  out.push('', '## 데이터 출처와 한계', '', '| 원천 | 상태 | 받은 건수 |', '| --- | --- | ---: |')
  for (const c of report.coverage)
    out.push(`| ${esc(c.label)} | ${c.ok ? '정상' : `실패: ${esc(c.error)}`} | ${val(c.count)} |`)
  out.push('', ...report.limits.map((l) => `- ${l}`), '')
  return out.join('\n')
}

/** 파일 이름: ontrack-<종류>-YYYYMMDD-HHmm.<ext> (생성 시각, KST). ext 기본은 md */
export function reportFileNameOf(kind, report, ext = 'md') {
  const t = formatKst(report.generatedAt).replace(/[-: ]/g, '')
  return `ontrack-${kind}-${t.slice(0, 8)}-${t.slice(8, 12)}.${ext}`
}

export function bottleneckToMarkdown(r, opts = {}) {
  const out = head('공정 병목', r, opts)
  if (r.status !== 'error') {
    const k = r.kpi
    out.push(
      '',
      '## 지표',
      '',
      `- 가장 오래 기다린 공정: ${k.worst ? `${k.worst.label} 평균 ${k.worst.mean}분 (${k.worst.n}건)` : '표본 부족'}`,
      `- 전 공정 평균 대기: ${val(k.avgWait, '분')} (대기 기록 ${k.waitCount}건, 공정 ${k.stepCount}개)`,
      `- 최대 대기열: ${k.peakQueue && k.peakQueue.n > 0 ? `${k.peakQueue.stepId} 앞 ${k.peakQueue.n}대 (${formatKst(k.peakQueue.from).slice(5)})` : '없음'}`,
      `- 부하율 최고: ${k.loadMax ? `${k.loadMax.label} ${k.loadMax.pct}%` : '집계 없음'}`,
      `- 대기가 체류에서 차지하는 비율: ${val(k.waitShare, '%')} (대기 ${k.waitTotalMin}분 / 체류 ${k.stayTotalMin}분)`,
      '',
      '## 공정별 평균 대기 (시간대별, 분)',
      '',
      ...table(
        [
          { title: '공정', get: stepName },
          ...r.buckets.map((b, i) => ({
            title: b.label,
            num: true,
            get: (x) => val(x.cells[i].mean),
          })),
          { title: '평균', num: true, get: (x) => val(x.avg) },
          { title: '건수', num: true, get: (x) => x.n },
        ],
        r.heat.rows,
      ),
      '',
      '## 공정에서 보낸 시간 = 대기 + 작업 (평균, 분)',
      '',
      ...table(
        [
          { title: '공정', get: stepName },
          { title: '대기', num: true, get: (x) => val(x.wait) },
          { title: '작업', num: true, get: (x) => val(x.work) },
          { title: '대기 건수', num: true, get: (x) => x.nWait },
        ],
        r.stack,
      ),
      '',
      '## 공정별 부하율',
      '',
      ...table(
        [
          { title: '공정', get: stepName },
          { title: '부하율(%)', num: true, get: (x) => x.pct },
          { title: '계산', get: (x) => x.basis },
          { title: '주의', get: (x) => (x.warn ? '주의' : '') },
        ],
        r.load,
      ),
      '',
      '## 가장 오래 기다린 차량',
      '',
      ...table(
        [
          { title: '차량', get: (x) => x.bodyNo },
          { title: '공정', get: (x) => x.stepId },
          { title: '대기(분)', num: true, get: (x) => x.waitMin },
          { title: '도착', num: true, get: (x) => hhmm(x.arrivedAt) },
        ],
        r.longest,
      ),
    )
  }
  return [...out, tail(r, opts)].join('\n')
}

export function dailyToMarkdown(r, opts = {}) {
  const out = head('일일 실적', r, opts)
  if (r.status !== 'error') {
    const k = r.kpi
    out.push(
      '',
      '## 지표',
      '',
      `- 완료 ${k.done}대, 지금 진행 중 ${k.wipNow}대 (조회 시점 값)`,
      `- 계획 대비: ${k.planPct == null ? '집계 없음' : `${k.planPct}% (${k.done} / ${r.plan.total}대${r.plan.ids.length ? `, 계획 ${r.plan.ids.join(', ')}` : ''})`}`,
      `- 시간당 완료: ${val(k.perHour, '대')}${k.planPerHour != null ? ` (계획 ${k.planPerHour}대/시간)` : ''}`,
      `- 리드타임: 중앙값 ${val(k.lead.median, '분')} · p90 ${val(k.lead.p90, '분')} (${k.lead.n}대)`,
      `- 재작업: ${k.reworkTotal}회, ${k.reworkVehicles}대 (완료의 ${val(k.reworkPct, '%')})`,
      '',
      '## 계획 → 투입 → 완료',
      '',
      `- 계획 ${val(r.funnel.plan, '대')} → 투입 ${r.funnel.started}대 → 완료 ${r.funnel.done}대 (지금 진행 중 ${r.funnel.wipNow}대)`,
      '',
      '## 시간대별 완료 대수',
      '',
      ...table(
        [
          { title: '시간대', get: (x) => x.label },
          { title: '완료', num: true, get: (x) => x.done },
          { title: '누적 완료', num: true, get: (x) => x.cumDone },
          { title: '누적 계획', num: true, get: (x) => val(x.planCum) },
          { title: '계획 대비 차이', num: true, get: (x) => val(x.diff) },
        ],
        r.hourly,
      ),
      '',
      '## 사양별 완료',
      '',
      ...table(
        [
          { title: '사양', get: (x) => x.label },
          { title: '완료', num: true, get: (x) => x.count },
          { title: '비중(%)', num: true, get: (x) => x.pct },
        ],
        r.specs,
      ),
      '',
      `## 리드타임 이상치${r.fenceMin != null ? ` (${r.fenceMin}분 초과)` : ''}`,
      '',
      ...table(
        [
          { title: '차량', get: (x) => x.bodyNo },
          { title: '사양', get: (x) => x.specLabel },
          { title: '리드타임(분)', num: true, get: (x) => x.min },
        ],
        r.outliers,
      ),
    )
  }
  return [...out, tail(r, opts)].join('\n')
}

export function shiftToMarkdown(r, opts = {}) {
  const out = head('교대 인수인계', r, opts)
  const x = opts.extra || {}
  if (r.status !== 'error') {
    const s = r.sections
    out.push('', '## 라인 구역별 차량 현황 (지금)', '')
    if (s.line.status === 'error') out.push(`- 조회 실패: ${s.line.error}`)
    else
      out.push(
        `- 라인 안 차량 ${s.line.total}대${s.line.unknown ? ` (구역 불명 ${s.line.unknown}대)` : ''}`,
        '',
        ...table(
          [
            { title: '묶음', get: (c) => c.group },
            { title: '구역', get: (c) => c.id },
            { title: '차량', num: true, get: (c) => c.count },
            { title: '상태', get: (c) => c.text },
          ],
          s.line.groups.flatMap((g) => g.cells.map((c) => ({ ...c, group: g.label }))),
        ),
      )
    out.push('', '## 열린 경보', '')
    if (s.alerts.status === 'error') out.push(`- 조회 실패: ${s.alerts.error}`)
    else
      out.push(
        ...table(
          [
            { title: '등급', get: (a) => a.levelLabel },
            { title: '종류', get: (a) => a.kindLabel },
            { title: '대상', get: (a) => a.target },
            { title: '열린 시간(분)', num: true, get: (a) => val(a.openMin) },
            { title: '확인', get: (a) => (a.acked ? '확인함' : '확인 안 함') },
          ],
          s.alerts.open,
        ),
      )
    out.push('', '## 설비 상태 (지금)', '')
    if (s.equipment.status === 'error') out.push(`- 조회 실패: ${s.equipment.error}`)
    else
      out.push(
        `- 가동 ${s.equipment.counts.RUN} · 대기 ${s.equipment.counts.IDLE} · 정지 ${s.equipment.counts.STOP} · 고장 ${s.equipment.counts.DOWN} · 그 밖 ${s.equipment.counts.OTHER} (총 ${s.equipment.total}대)`,
        `- 이번 교대 고장 정지 합계 ${s.equipment.downTotalMin}분 (설비 ${s.equipment.downEquip}대, ${s.equipment.downCount}회)`,
        '',
        ...table(
          [
            { title: '설비', get: (e) => e.equipId },
            { title: '구역', get: (e) => e.zoneId ?? '-' },
            { title: '상태', get: (e) => e.stateText },
            { title: '지속(분)', num: true, get: (e) => val(e.minutes) },
          ],
          s.equipment.stopped,
        ),
      )
    out.push('', '## AGV 배터리 (지금 값)', '')
    if (s.agvs.status === 'error') out.push(`- 조회 실패: ${s.agvs.error}`)
    else
      out.push(
        ...table(
          [
            { title: 'AGV', get: (g) => g.agvId },
            { title: '배터리(%)', num: true, get: (g) => val(g.pct) },
            { title: '기준(%)', num: true, get: (g) => val(g.lowPct) },
            { title: '상태', get: (g) => g.status },
          ],
          s.agvs.rows,
        ),
      )
    out.push('', '## 셀 키트 재고 (지금 값)', '')
    if (s.kits.status === 'error') out.push(`- 조회 실패: ${s.kits.error}`)
    else
      out.push(
        ...table(
          [
            { title: '키트', get: (k) => k.label },
            { title: '수량', num: true, get: (k) => val(k.qty) },
            { title: '최대', num: true, get: (k) => val(k.max) },
            { title: '재주문점', num: true, get: (k) => val(k.reorder) },
            { title: '', get: (k) => (k.soon ? '임박' : '') },
          ],
          s.kits.rows,
        ),
      )
    out.push('', '## 운송 작업 (지금)', '')
    if (s.tasks.status === 'error') out.push(`- 조회 실패: ${s.tasks.error}`)
    else out.push(`- 진행 중 ${s.tasks.active}건, 막힘 ${s.tasks.blocked.length}건`)
  }
  out.push('', '## 다음 조 전달 사항', '')
  if (x.author) out.push(`- 작성자: ${x.author}`)
  out.push(x.memo?.trim() ? x.memo.trim() : '- (메모 없음)')
  out.push('', '## 인수 확인 (받는 조)', '')
  const items = x.checklist?.length ? x.checklist : r.checklist || []
  const done = x.checks || []
  if (items.length) out.push(...items.map((c, i) => `- [${done[i] ? 'x' : ' '}] ${c}`))
  else out.push('- 없음')
  return [...out, tail(r, opts)].join('\n')
}

export function qualityToMarkdown(r, opts = {}) {
  const out = head('공정 품질', r, opts)
  if (r.status !== 'error') {
    const k = r.kpi
    out.push(
      '',
      '## 지표',
      '',
      `- 1차 합격률: ${val(k.firstPassPct, '%')} (${k.clean} / ${k.done}대, 재작업 없이 끝남)`,
      `- NG ${k.ngTotal}건 (판정 ${k.judged}건, 판정 공정 ${k.judgeSteps}곳)`,
      `- 재작업: ${k.reworkTotal}회, ${k.reworkVehicles}대`,
      `- 가장 많은 NG 사유: ${k.topCode ? `${k.topCode.code} ${k.topCode.label} ${k.topCode.count}건 (${k.topCode.pct}%)` : '없음'}`,
      `- 재작업으로 늘어난 시간: ${k.leadDelta == null ? '집계 없음' : `${k.leadDelta >= 0 ? '+' : ''}${k.leadDelta}분 (리드타임 중앙값 차이)`}`,
      '',
      '## NG 사유별 비중과 누적',
      '',
      ...table(
        [
          { title: '사유', get: (x) => `${x.code} ${x.label}` },
          { title: '건수', num: true, get: (x) => x.count },
          { title: '비중(%)', num: true, get: (x) => x.pct },
          { title: '누적(%)', num: true, get: (x) => x.cumPct },
        ],
        r.pareto.rows,
      ),
      '',
      '## 판정 공정별 NG율',
      '',
      ...table(
        [
          { title: '공정', get: stepName },
          { title: 'NG / 판정', num: true, get: (x) => `${x.ng} / ${x.n}` },
          { title: 'NG율(%)', num: true, get: (x) => x.pct },
          { title: '', get: (x) => (x.few ? '판정 20건 미만' : '') },
        ],
        r.steps,
      ),
      '',
      '## 시간대별 NG',
      '',
      ...table(
        [
          { title: '시간대', get: (x) => x.label },
          { title: 'NG', num: true, get: (x) => x.ng },
        ],
        r.hourly,
      ),
      '',
      '## 재작업한 차량의 횟수',
      '',
      ...table(
        [
          { title: '재작업', get: (x) => `${x.times}회` },
          { title: '차량(대)', num: true, get: (x) => x.vehicles },
        ],
        r.reworkDist,
      ),
      '',
      '## 사양별 NG 사유',
      '',
      ...table(
        [
          { title: '사양', get: (x) => x.label },
          ...r.matrix.cols.map((c, i) => ({ title: c.label, num: true, get: (x) => x.cells[i] })),
          { title: '합계', num: true, get: (x) => x.total },
          {
            title: '완료 대비',
            num: true,
            get: (x) => `${x.total} / ${x.done}${x.pct == null ? '' : ` · ${x.pct}%`}`,
          },
        ],
        r.matrix.rows,
      ),
      '',
      '## 재작업이 많은 차량',
      '',
      ...table(
        [
          { title: '차량', get: (x) => x.bodyNo },
          { title: '사양', get: (x) => x.specLabel },
          { title: '재작업', num: true, get: (x) => `${x.times}회` },
          { title: 'NG 사유 순서', get: (x) => x.codes.join(' → ') || '-' },
          { title: '리드타임(분)', num: true, get: (x) => val(x.leadMin) },
        ],
        r.reworkTable,
      ),
    )
  }
  return [...out, tail(r, opts)].join('\n')
}
