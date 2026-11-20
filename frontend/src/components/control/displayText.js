import { te, useControlLocale } from '@/domain/controlLocale'

const { language, t } = useControlLocale()

// Shared labels for the control drawers, detail cards and 3D annotations.
const labels = {
  멈춤: ['Stopped', '停止', '停止'],
  '메인 라인': ['Main line', 'メインライン', '主线'],
  '검사·출고': ['Inspection and shipping', '検査・出荷', '检查与出货'],
  상세: ['Details', '詳細', '详情'],
  작업지시서: ['Work order', '作業指示書', '工单'],
  단계: ['steps', '工程', '步骤'],
  회: ['times', '回', '次'],
  차: ['attempt', '回目', '次'],
  '입구 대기': ['Waiting at entry', '入口待機', '入口等待'],
  부터: ['since', 'から', '起'],
  '남은 노드': ['Remaining nodes', '残りノード', '剩余节点'],
  재주문점: ['Reorder point', '発注点', '再订货点'],
  '정보를 불러오는 중': ['Loading data', '情報を読み込み中', '正在加载信息'],
  '정보 없음 (아직 수신 전이거나 보관 기간이 지남)': [
    'No data yet or retention period expired',
    '未受信または保存期間切れ',
    '尚未接收数据或保留期已过',
  ],
  '확인 후 작업자 HMI에서 메인 라인을 정지하세요. OnTrack은 설비를 직접 멈추지 않습니다.': [
    'After checking, stop the main line from the operator HMI. OnTrack does not stop the equipment directly.',
    '確認後、作業者用HMIでメインラインを停止してください。OnTrackが設備を直接停止することはありません。',
    '确认后，请通过操作员HMI停止主线。OnTrack不会直接停止设备。',
  ],
  '확인 후 작업자 HMI에서 Q-CV1(검사 라인)을 정지하세요. 차가 오래 오지 않습니다.': [
    'After checking, stop Q-CV1 (inspection line) from the operator HMI. No vehicle is expected soon.',
    '確認後、作業者用HMIでQ-CV1（検査ライン）を停止してください。しばらく車両は到着しません。',
    '确认后，请通过操作员HMI停止Q-CV1（检查线）。短时间内无车辆到达。',
  ],
  '곧 차가 도착합니다. 작업자 HMI에서 Q-CV1을 다시 가동하세요 (가속 시간 포함).': [
    'A vehicle will arrive soon. Restart Q-CV1 from the operator HMI and allow time to accelerate.',
    'まもなく車両が到着します。作業者用HMIでQ-CV1を再稼働してください（加速時間を含む）。',
    '车辆即将到达，请通过操作员HMI重新启动Q-CV1并预留加速时间。',
  ],
  '운반은 끝났는데': ['Transport complete,', '搬送完了、', '运输已完成，'],
  '진입(ARRIVE)이 아직 없음': [
    'arrival (ARRIVE) not received',
    '進入（ARRIVE）未受信',
    '尚未收到进入（ARRIVE）信号',
  ],
  '권고 · 경보': ['Recommendations and alerts', '推奨と警報', '建议与警报'],
  미확인: ['Unacknowledged', '未確認', '未确认'],
  '정지 권고': ['Stop recommendations', '停止推奨', '停线建议'],
  '설비 정지는 작업자 HMI에서': [
    'Stop equipment from the operator HMI',
    '設備の停止は作業者用HMIから行います',
    '请通过操作员HMI停止设备',
  ],
  '지금 권고 없음': ['No recommendations', '推奨なし', '暂无建议'],
  경보: ['Alerts', '警報', '警报'],
  '활성 경보 없음': ['No active alerts', '有効な警報なし', '无活动警报'],
  '확인 제안': ['Suggested check', '推奨される確認', '建议检查'],
  원인: ['Cause', '原因', '原因'],
  '조치 제안': ['Suggested action', '推奨措置', '建议措施'],
  // T3-81 확인 표시·범례
  '다시 확인': ['Retry acknowledge', '再確認', '重新确认'],
  '방금 확인함': ['Just acknowledged', '確認しました', '刚刚确认'],
  '결품·정지·설비 막힘': [
    'Shortage, stop, or equipment blocked',
    '欠品・停止・設備閉塞',
    '缺料、停止或设备阻塞',
  ],
  '고장 · 라인 막힘 (경보)': [
    'Fault · line blocked (alert)',
    '故障・ライン閉塞（警報）',
    '故障 · 产线阻塞（警报）',
  ],
  'AGV 위험 (빨간 바닥 고리, 미확인이면 퍼짐)': [
    'AGV critical (red floor ring, pulses until acknowledged)',
    'AGV危険（赤い床リング、未確認なら点滅）',
    'AGV危险（红色地面圆环，未确认时扩散）',
  ],
  'AGV 주의 (주황 바닥 고리)': [
    'AGV warning (orange floor ring)',
    'AGV注意（オレンジの床リング）',
    'AGV警告（橙色地面圆环）',
  ],
  // T3-76 AGV 이상 카드 (AgvIssueCard·agvIssues)
  'AGV 이상': ['AGV issue', 'AGV異常', 'AGV异常'],
  'AGV 위험': ['AGV critical', 'AGV危険', 'AGV危险'],
  'AGV 진행 없음': ['AGV not progressing', 'AGV進行なし', 'AGV无进展'],
  어디: ['Where', '場所', '位置'],
  언제부터: ['Since', 'いつから', '开始时间'],
  이유: ['Reason', '理由', '原因'],
  무엇을: ['What to do', '対応', '处理'],
  '현장에서 순서대로 확인': ['Check on site in this order', '現場で順に確認', '在现场按顺序检查'],
  '할 일 정보 없음 · 현장 확인': [
    'No action info · check on site',
    '対応情報なし・現場確認',
    '无处理信息 · 现场检查',
  ],
  '아직 아무도 확인하지 않음': [
    'No one has acknowledged yet',
    'まだ誰も確認していません',
    '尚无人确认',
  ],
  'AGV·FMS 상태로 판단 · 서버 경보 아님(확인 기록 없음)': [
    'Judged from AGV and FMS status · not a server alert (no acknowledgment record)',
    'AGV・FMSの状態から判断・サーバー警報ではない（確認記録なし）',
    '根据AGV和FMS状态判断 · 非服务器警报（无确认记录）',
  ],
  초째: [' s', '秒経過', '秒'],
  분째: [' min', '分経過', '分钟'],
  '시간 ': [' h ', '時間', '小时'],
  '통신 끊김 · 적재 중': ['Communication lost · loaded', '通信切断・積載中', '通信中断 · 载货中'],
  '통신 끊김 · 작업 모름': [
    'Communication lost · task unknown',
    '通信切断・作業不明',
    '通信中断 · 任务未知',
  ],
  '경로 중간 정지': ['Stopped mid-route', '経路途中で停止', '路径中途停止'],
  '작업 상태 불일치': ['Task status mismatch', '作業状態の不一致', '任务状态不一致'],
  '현장 확인 필요': ['On-site check required', '現場確認が必要', '需要现场检查'],
  '이유 모름': ['Reason unknown', '理由不明', '原因未知'],
  '적재·하역 실패': ['Load/unload failed', '積み降ろし失敗', '装卸失败'],
  '주문 거부': ['Order rejected', '注文拒否', '订单被拒'],
  '알 수 없는 AGV 오류': ['Unknown AGV error', '不明なAGVエラー', '未知AGV错误'],
  '적재한 채 주문 취소': ['Order cancelled while loaded', '積載したまま注文取消', '载货时订单取消'],
  '재배정 대기': ['Waiting for reassignment', '再割当て待ち', '等待重新分配'],
  '주문 취소 (빈 차)': ['Order cancelled (empty)', '注文取消（空車）', '订单取消（空车）'],
  '작업 막힘 · 이유 모름': [
    'Task blocked · reason unknown',
    '作業停滞・理由不明',
    '任务受阻 · 原因未知',
  ],
  'AGV 적재 상태와 작업 차체 확인': [
    'Check the AGV load and the task body',
    'AGVの積載状態と作業車体を確認',
    '检查AGV载货状态和任务车身',
  ],
  'FMS 담당에게 작업 다시 지시 요청': [
    'Ask the FMS owner to reissue the task',
    'FMS担当に作業の再指示を依頼',
    '请FMS负责人重新下达任务',
  ],
  'FMS 담당에게 주문 내용 확인 요청': [
    'Ask the FMS owner to check the order',
    'FMS担当に注文内容の確認を依頼',
    '请FMS负责人确认订单内容',
  ],
  '실린 차체 확인': ['Check the loaded body', '積載車体を確認', '检查所载车身'],
  '차체를 어디로 보낼지 FMS 담당과 정하기': [
    'Decide with the FMS owner where to send the body',
    '車体の送り先をFMS担当と決める',
    '与FMS负责人确定车身去向',
  ],
  '빈 AGV가 있는지 확인': ['Check for a free AGV', '空きAGVがあるか確認', '检查是否有空闲AGV'],
  '다른 AGV가 대신함': ['Another AGV takes over', '別のAGVが代行', '由其他AGV接替'],
  '앞 장애물·사람': ['Obstacles or people ahead', '前方の障害物・人', '前方障碍物或人员'],
  '비상정지 버튼': ['Emergency stop button', '非常停止ボタン', '急停按钮'],
  '다른 AGV와 막힘': ['Blocked by another AGV', '他のAGVと干渉', '与其他AGV相互阻挡'],
  '바퀴·적재물': ['Wheels and load', '車輪・積載物', '车轮与载货'],
  // T3-76 (11/19 문구: '정지 권고' → 라인·위험, '원인 후보' → 원인, '조치 제안' → 할 일)
  '할 일': ['To do', 'やること', '待办'],
  라인: ['Line', 'ライン', '产线'],
  '메인 라인 정지': ['Main line stop', 'メインライン停止', '主线停线'],
  '지금 라인 경보 없음': ['No line alerts', 'ライン警報なし', '暂无产线警报'],
  'AGV 이상 없음': ['No AGV issues', 'AGV異常なし', '无AGV异常'],
  '위험 → 주의 → 알림': ['Critical → Warning → Info', '重大 → 注意 → 通知', '严重 → 警告 → 提示'],
  '진행 없음': ['Not progressing', '進行なし', '无进展'],
  '진행 없음 확인': ['Acknowledge stall', '進行なしを確認', '确认无进展'],
  '3D에서 이 AGV 보기': ['Show this AGV in 3D', 'このAGVを3Dで表示', '在3D中查看此AGV'],
  접기: ['Collapse', '閉じる', '收起'],
  펼치기: ['Expand', '開く', '展开'],
  '여유가 없습니다. 원인을 바로 처리해 메인 라인이 멈추지 않게 하세요.': [
    'No margin left. Resolve the cause now so the main line does not stop.',
    '余裕がありません。メインラインが止まらないよう、すぐに原因を処理してください。',
    '已无余量。请立即处理原因，避免主线停线。',
  ],
  '아직 여유가 있습니다. 원인을 미리 살펴 주세요.': [
    'There is still margin. Check the cause in advance.',
    'まだ余裕があります。事前に原因を確認してください。',
    '仍有余量。请提前检查原因。',
  ],
  '여유가 회복되어 해제되었습니다.': [
    'Margin recovered; cleared.',
    '余裕が回復し、解除されました。',
    '余量已恢复，已解除。',
  ],
  '확인 필요': ['Acknowledgment required', '確認が必要', '需要确认'],
  '보내는 중…': ['Sending…', '送信中…', '发送中…'],
  확인: ['Acknowledge', '確認', '确认'],
  확인함: ['Acknowledged', '確認済み', '已确认'],
  권고: ['Recommendations', '推奨', '建议'],
  '작업 · 설비': ['Tasks and equipment', '作業と設備', '任务与设备'],
  진행: ['In progress', '進行中', '进行中'],
  대기: ['Waiting', '待機', '等待'],
  막힘: ['Blocked', '閉塞', '阻塞'],
  '생산 현황': ['Production overview', '生産状況', '生产概况'],
  시간당: ['Per hour', '時間あたり', '每小时', 'Mỗi giờ'],
  직행률: ['First-pass yield', '直行率', '直通率', 'Tỷ lệ đạt lần đầu'],
  완료: ['Done', '完了', '完成'],
  재공: ['WIP', '仕掛品', '在制品'],
  카메라: ['Camera', 'カメラ', '摄像机'],
  전체: ['Overview', '全体', '总览'],
  위에서: ['Top view', '上面図', '俯视'],
  따라가기: ['Follow', '追従', '跟随'],
  'AGV나 차량을 먼저 선택하세요': [
    'Select an AGV or vehicle first',
    '先にAGVまたは車両を選択してください',
    '请先选择AGV或车辆',
  ],
  '계획 진행률을 불러오지 못함': [
    'Could not load plan progress',
    '計画の進捗を読み込めませんでした',
    '无法加载计划进度',
  ],
  '확인을 보내지 못했습니다': ['Could not acknowledge', '確認を送信できませんでした', '无法确认'],
  '알 수 없는 오류': ['Unknown error', '不明なエラー', '未知错误'],
  작업: ['Tasks', '作業', '任务'],
  설비: ['Equipment', '設備', '设备'],
  '투입 계획': ['Plans', '投入計画', '投产计划'],
  투입: ['Released', '投入', '投产'],
  '불러오는 중': ['Loading', '読み込み中', '加载中'],
  '발행된 계획 없음': ['No released plans', '発行済み計画なし', '无已发布计划'],
  '라인 위 차량 없음': ['No vehicles on the line', 'ライン上に車両なし', '产线上无车辆'],
  재작업: ['Rework', '手直し', '返工'],
  '진행 중': ['In progress', '進行中', '进行中'],
  '진행 중인 작업 없음': ['No active tasks', '進行中の作業なし', '无进行中的任务'],
  '대기 작업 없음': ['No waiting tasks', '待機中の作業なし', '无待处理任务'],
  '최근 완료': ['Recently completed', '最近完了', '最近完成'],
  '최근 30분 안에 끝난 작업 없음': [
    'No tasks completed in the last 30 minutes',
    '過去30分に完了した作業なし',
    '最近30分钟内无已完成任务',
  ],
  '작업 고르기': ['Select tasks', '作業を選択', '选择任务'],
  '배정·재배정은 FMS가 자동': [
    'FMS assigns and reassigns automatically',
    '割当と再割当はFMSが自動で実行',
    'FMS自动分配和重新分配',
  ],
  'AGV 배정 전': ['AGV unassigned', 'AGV未割当', '尚未分配AGV'],
  '설비·라인 작업': ['Equipment and line work', '設備・ライン作業', '设备和产线任务'],
  '차량이 있는 구역': ['Zones with vehicles', '車両のいるエリア', '有车辆的区域'],
  '지금 받은 값으로 계산': [
    'Calculated from received data',
    '受信データから算出',
    '根据接收数据计算',
  ],
  '완료 대수 / 계획': ['Completed / planned', '完了台数 / 計画', '完成数 / 计划数'],
  '출고 전체': ['Total shipped', '総出荷', '出货总数'],
  '대 (계획 밖 포함)': ['units (including unplanned)', '台（計画外を含む）', '辆（含计划外）'],
  목표: ['Target', '目標', '目标'],
  '재공 (라인 위 차량)': [
    'WIP (vehicles on line)',
    '仕掛品（ライン上の車両）',
    '在制品（产线车辆）',
  ],
  대: ['units', '台', '辆'],
  '설비 가동 중': ['Equipment running', '稼働中の設備', '运行中的设备'],
  고장: ['Fault', '故障', '故障'],
  'AGV 작업 중': ['Busy AGVs', '作業中のAGV', '作业中的AGV'],
  '통신 끊김': ['Communication lost', '通信切断', '通信中断'],
  가동률: ['Utilization', '稼働率', '利用率'],
  범례: ['Legend', '凡例', '图例'],
  '운송 화물': ['Cargo', '積載物', '运输货物'],
  '설비 · 경보': ['Equipment and alerts', '設備と警報', '设备与警报'],
  '라인 위 차체 (무채색)': [
    'Body on line (neutral)',
    'ライン上の車体（無彩色）',
    '产线车身（无彩色）',
  ],
  '정상 (가동·대기)': ['Normal (running or idle)', '正常（稼働・待機）', '正常（运行或待机）'],
  '컨베이어 가동 (채움·흐름)': [
    'Conveyor running (filled, moving)',
    'コンベヤ稼働（塗りつぶし、移動）',
    '输送机运行（填充、流动）',
  ],
  '결품·막힘·정지': ['Shortage, blockage, or stop', '欠品・閉塞・停止', '缺料、阻塞或停止'],
  '통신 끊김·모름': ['Communication lost or unknown', '通信切断・状態不明', '通信中断或状态未知'],
  '공장 설비는 모두 흰색. 색은 이상일 때만': [
    'Normal equipment is white. Color indicates an abnormal state.',
    '正常な設備は白色です。色は異常を表します。',
    '正常设备为白色。颜色表示异常状态。',
  ],
  '구역 라벨 ①② = 셀 설비 상태': [
    'Zone labels ①② indicate cell equipment status.',
    'エリアラベル①②はセル設備の状態を示します。',
    '区域标签①②表示工位设备状态。',
  ],
  가용: ['Available', '使用可能', '可用'],
  기준정보: ['Master data', 'マスターデータ', '主数据'],
  'AGV 없음': ['No AGVs', 'AGVなし', '无AGV'],
  외: ['and', 'ほか', '另有'],
  건: ['more', '件', '条'],
  자세히: ['Details', '詳細', '详情'],
  '기준정보에 재고 기준이 없습니다': [
    'No stock thresholds in master data',
    'マスターデータに在庫基準なし',
    '主数据中没有库存阈值',
  ],
  '서버 데이터 없음 — 재고 기준(최대·재주문점)만 보입니다': [
    'No server data. Showing only the maximum and reorder point.',
    'サーバーデータなし。最大値と発注点のみ表示します。',
    '无服务器数据，仅显示最大库存和再订货点。',
  ],
  결품: ['Shortage', '欠品', '缺料'],
  '보충 필요': ['Restock required', '補充が必要', '需要补货'],
  부족: ['Short by', '不足', '短缺'],
  '공급 중': ['Inbound', '搬入中', '补货中'],
  '기준정보에 설비가 없습니다': [
    'No equipment in master data',
    'マスターデータに設備なし',
    '主数据中没有设备',
  ],
  '셀 키트 재고': ['Cell kit stock', 'セルのキット在庫', '工位套件库存'],
  '마지막 수신': ['Last received', '最終受信', '最后接收'],
  '차량 없음': ['No vehicles', '車両なし', '无车辆'],
  '메인 라인 정지 권고': ['Main line stop recommendation', 'メインライン停止推奨', '主线停线建议'],
  'BF 점유': ['BF occupancy', 'BF占有数', 'BF占用'],
  택트: ['Takt', 'タクト', '节拍'],
  '다음 차 도착': ['Next vehicle arrival', '次の車両の到着', '下一辆车到达'],
  'BF 꽉 참 예상': ['Estimated time until BF is full', 'BF満車予測', 'BF满载预计'],
  '입고 차단 예상': ['Estimated time until BF blocks intake', 'BF入庫停止予測', 'BF入库受阻预计'],
  'BF 비움 예상': ['Estimated time until BF clears', 'BF解消予測', 'BF清空预计'],
  '· AGV 도착': ['· AGV arrival', '・AGV到着', '· AGV到达'],
  '· 셀 비움': ['· Cell clears', '・セル解放', '· 工位清空'],
  '남은 여유': ['Time margin', '残り余裕時間', '剩余裕量'],
  여유시간: ['Time margin', '余裕時間', '裕量时间'],
  '관리자 확인 필요': ['Admin check needed', '管理者の確認が必要', '需管理员确认'],
  '확인 필요 · 직전 판정 유지': [
    'Needs check · previous judgment kept',
    '要確認 · 直前の判定を維持',
    '需确认 · 维持上一次判定',
  ],
  '현재 자료로 판단할 수 없음': [
    'Cannot be judged from current data',
    '現在のデータでは判断できません',
    '当前数据无法判断',
  ],
  '실행 가능한 자동 배정 조치 없음 — 차체 AGV 배차·충전·통신 상태 확인': [
    'No executable automatic assignment action — check body AGV dispatch, charging and communication status',
    '実行可能な自動割当措置なし — 車体AGVの配車・充電・通信状態を確認',
    '无可执行的自动分配措施 — 请确认车身AGV的派车、充电和通信状态',
  ],
  '비움 불가': ['Cannot clear', '解消不可', '无法清空'],
  'BF를 비울 AGV·셀이 없음': [
    'No AGV or cell available to clear BF',
    'BFを解消できるAGV・セルなし',
    '无可用于清空BF的AGV或工位',
  ],
  '위험 없음 · 라인에 차가 없어 BF가 차지 않음': [
    'No risk. No vehicles on the line to fill BF.',
    'リスクなし。ライン上に車両がなくBFは満車になりません。',
    '无风险。产线无车，BF不会满载。',
  ],
  '입고 차단 예상 − BF 비움 예상': [
    'Time until BF blocks intake − time until BF clears',
    'BF入庫停止予測 − BF解消予測',
    'BF入库受阻预计 − BF清空预计',
  ],
  '계산 근거': ['Calculation details', '計算根拠', '计算依据'],
  '원인 후보': ['Possible causes', '原因候補', '可能原因'],
  '아직 정지할 단계는 아닙니다. 원인 후보를 살펴 주세요.': [
    'A stop is not required yet. Review the possible causes.',
    'まだ停止する段階ではありません。原因候補を確認してください。',
    '目前无需停线，请检查可能原因。',
  ],
  '여유가 회복되어 권고가 해제되었습니다.': [
    'The time margin has recovered and the recommendation was cleared.',
    '余裕時間が回復し、推奨が解除されました。',
    '时间裕量已恢复，建议已解除。',
  ],
  '검사 라인 대기 권고': [
    'Inspection line idle recommendation',
    '検査ライン待機推奨',
    '检查线待机建议',
  ],
  '뒤 Q1 도착 예상': ['until expected arrival at Q1', '後にQ1到着予定', '后预计到达Q1'],
  '어느 차': ['Vehicle', '車両', '车辆'],
  'BF (셀 없는 차)': [
    'BF (no cell for this vehicle)',
    'BF（セル工程なし）',
    'BF（此车辆无工位作业）',
  ],
  '들어올 차 없음': ['No incoming vehicle', '到着予定車両なし', '无即将到达的车辆'],
  '· 검사 라인 컨베이어': [
    '· Inspection line conveyor',
    '・検査ラインのコンベヤ',
    '· 检查线输送机',
  ],
  '권고가 해제되었습니다.': [
    'The recommendation was cleared.',
    '推奨が解除されました。',
    '建议已解除。',
  ],
  닫기: ['Close', '閉じる', '关闭'],
  열기: ['Open', '開く', '打开'],
  '닫기 (Esc)': ['Close (Esc)', '閉じる（Esc）', '关闭（Esc）'],
  대상: ['Target', '対象', '对象'],
  사용: ['Used', '使用中', '使用'],
  자리: ['slots', '枠', '个位置'],
  칸: ['slots', '枠', '个位置'],
  '충전 기준': ['Charging thresholds', '充電基準', '充电阈值'],
  '이하 진입 →': ['or below to start →', '以下で開始 →', '及以下开始 →'],
  '기준정보 없음': ['No master data', 'マスターデータなし', '无主数据'],
  '· 초당': ['· per sec', '・毎秒', '· 每秒'],
  충전기: ['Charger', '充電器', '充电器'],
  기: ['units', '台', '台'],
  '충전 자리': ['Charging slots', '充電枠', '充电位'],
  '기준정보에 충전 스테이션 없음': [
    'No charging station in master data',
    'マスターデータに充電ステーションなし',
    '主数据中无充电站',
  ],
  '충전 중': ['Charging', '充電中', '充电中'],
  '서 있음': ['Parked', '停車中', '已停放'],
  '비어 있음': ['Empty', '空き', '空闲'],
  '오는 중': ['Approaching', '接近中', '正在前往'],
  '충전 중 = 충전 자리에 서 있는 AGV (서버 충전 신호 전)': [
    'Charging: AGV parked at a charger, awaiting the server signal.',
    '充電中：充電枠に停車中のAGV（サーバー信号待ち）。',
    '充电中：AGV停在充电位，等待服务器信号。',
  ],
  '3D에서 보기': ['View in 3D', '3Dで表示', '在3D中查看'],
  구역: ['Zone', 'エリア', '区域'],
  차량: ['Vehicle', '車両', '车辆'],
  충전소: ['Charging station', '充電所', '充电站'],
  '구역 상태': ['Zone status', 'エリア状態', '区域状态'],
  '라인 상태 신호 없음': ['No line status signal', 'ライン状態信号なし', '无产线状态信号'],
  버퍼: ['Buffer', 'バッファ', '缓冲区'],
  '· 만차 (M5 막힘 위험)': [
    '· Full (risk of blocking M5)',
    '・満車（M5閉塞の恐れ）',
    '· 已满（M5阻塞风险）',
  ],
  '이 구역 설비 정보 없음': [
    'No equipment information in this zone',
    'このエリアの設備情報なし',
    '此区域无设备信息',
  ],
  '키트 재고': ['Kit stock', 'キット在庫', '套件库存'],
  '현재 위치': ['Current position', '現在位置', '当前位置'],
  '출고 완료': ['Shipped', '出荷済み', '已出货'],
  셀: ['Cell', 'セル', '工位'],
  '— (샤시캡은 셀 없음)': [
    '— (Chassis cab has no cell)',
    '—（シャシーキャブはセル工程なし）',
    '—（底盘驾驶室没有工位作业）',
  ],
  순번: ['Sequence', '順番', '序号'],
  '— (계획 없이 투입)': ['— (Released without a plan)', '—（計画なしで投入）', '—（无计划投产）'],
  '샤시캡은 셀 단계 없음': [
    'Chassis cab has no cell step',
    'シャシーキャブはセル工程なし',
    '底盘驾驶室没有工位步骤',
  ],
  '진입 → 완료 · 작업 시간': [
    'Arrival → completion · work time',
    '進入 → 完了・作業時間',
    '进入 → 完成 · 作业时间',
  ],
  '단계 정보 없음': ['No step information', '工程情報なし', '无步骤信息'],
  '차체 AGV 이송 →': ['Body transfer by AGV →', '車体AGV搬送 →', '车身AGV运输 →'],
  '작업 중': ['Working', '作業中', '作业中'],
  '이력에서 보기': ['View history', '履歴で表示', '查看历史'],
  상태: ['Status', '状態', '状态'],
  '주행 중': ['Driving', '走行中', '行驶中'],
  정지: ['Stopped', '停止', '停止'],
  '운전 모드': ['Operating mode', '運転モード', '运行模式'],
  '수동 (배차 제외)': [
    'Manual (excluded from dispatch)',
    '手動（配車対象外）',
    '手动（不参与调度）',
  ],
  자동: ['Automatic', '自動', '自动'],
  '대기 원인': ['Cause of wait', '待機理由', '等待原因'],
  없음: ['None', 'なし', '无'],
  운송물: ['Cargo', '積載物', '货物'],
  공차: ['Empty', '空車', '空载'],
  목적지: ['Destination', '目的地', '目的地'],
  '도착 예상': ['ETA', '到着予定', '预计到达'],
  '남음(배정 때 계산)': ['remaining (at assignment)', '残り（割当時に算出）', '剩余（分配时计算）'],
  지남: ['Overdue', '経過', '已逾期'],
  '작업 정보 준비 중': ['Waiting for task data', '作業情報準備中', '等待任务信息'],
  배터리: ['Battery', 'バッテリー', '电量'],
  '현재 task': ['Current task', '現在の作業', '当前任务'],
  차체: ['Body', '車体', '车身'],
  배정: ['Assignment', '割当', '分配'],
  '이 AGV': ['This AGV', 'このAGV', '此AGV'],
  '작업 정보 준비 중 · 서버가 작업 정보를 보내면 출발 → 도착이 표시됩니다': [
    'Waiting for task data. The route will appear when the server sends it.',
    '作業情報準備中。サーバーから受信すると出発地 → 到着地が表示されます。',
    '等待任务信息。服务器发送后将显示出发地 → 目的地。',
  ],
  '마지막 작업': ['Last task', '最終作業', '最后任务'],
  위치: ['Position', '位置', '位置'],
  통신: ['Communication', '通信', '通信'],
  '통신 끊김 · 마지막 수신': [
    'Communication lost · last received',
    '通信切断・最終受信',
    '通信中断 · 最后接收',
  ],
  '아직 받은 값 없음 (홈 스테이션에 표시)': [
    'No data yet (shown at home station)',
    '未受信（ホームステーションに表示）',
    '尚无数据（显示在原始站点）',
  ],
  정상: ['Normal', '正常', '正常'],
  '전체 보기': ['Overview', '全体表示', '全景'],
  실물: ['Physical', '実機', '实体'],
  가상: ['Virtual', '仮想', '虚拟'],
  '받은 적 없음': ['No data received', '受信なし', '未接收'],
  '값 모름': ['Value unknown', '値不明', '值未知'],
  갱신: ['Updated', '更新', '更新'],
  알람: ['Alarm', 'アラーム', '告警'],
  '현재 차량': ['Current vehicle', '現在の車両', '当前车辆'],
  신호: ['Signal', '信号', '信号'],
  '실물 설비 (PLC·인버터)': [
    'Physical equipment (PLC/inverter)',
    '実機設備（PLC・インバータ）',
    '实体设备（PLC/变频器）',
  ],
  '가상 설비 (시뮬레이터)': [
    'Virtual equipment (simulator)',
    '仮想設備（シミュレータ）',
    '虚拟设备（模拟器）',
  ],
  '현재 값': ['Current values', '現在値', '当前值'],
  '수신 대기 (설비 값을 받은 적 없음)': [
    'Waiting for the first equipment values',
    '初回設備データの受信待ち',
    '等待首次设备数据',
  ],
  '최근 이벤트': ['Recent events', '最近のイベント', '最近事件'],
  '최근 20개': ['Latest 20', '最新20件', '最近20条'],
  '이벤트 없음': ['No events', 'イベントなし', '无事件'],
  가동: ['Running', '稼働', '运行'],
  판정: ['Result', '判定', '判定'],
  복구: ['Restored', '復旧', '恢复'],
  '키트 사용': ['Kit consumed', 'キット消費', '套件消耗'],
  '알 수 없음': ['Unknown', '不明', '未知'],
  예정: ['Scheduled', '予定', '计划中'],
  요청됨: ['Requested', '要求済み', '已请求'],
  배정됨: ['Assigned', '割当済み', '已分配'],
  '픽업 이동': ['Moving to pickup', '集荷地点へ移動中', '前往取货点'],
  적재: ['Loading', '積み込み', '装载'],
  운송: ['Transporting', '搬送中', '运输中'],
  하역: ['Unloading', '荷下ろし', '卸载'],
  '진행 불가': ['Blocked', '進行不可', '无法进行'],
  실패: ['Failed', '失敗', '失败'],
  취소: ['Canceled', '取消', '已取消'],
  '차체 운반': ['Body transfer', '車体搬送', '车身运输'],
  '키트 공급': ['Kit supply', 'キット供給', '套件供应'],
  충전: ['Charge', '充電', '充电'],
  '가장 가까움': ['Nearest', '最寄り', '最近'],
  '셀 고장 재배정': ['Reassigned after cell failure', 'セル故障で再割当', '工位故障后重新分配'],
  '통신 끊김 재배정': [
    'Reassigned after communication loss',
    '通信切断で再割当',
    '通信中断后重新分配',
  ],
  '수동 배정': ['Manually assigned', '手動割当', '手动分配'],
  'BF → 셀': ['BF → cell', 'BF → セル', 'BF → 工位'],
  '셀 → 검사': ['Cell → inspection', 'セル → 検査', '工位 → 检查'],
  '차체 AGV': ['Body AGV', '車体AGV', '车身AGV'],
  '부품 AGV': ['Parts AGV', '部品AGV', '零部件AGV'],
  부품: ['Parts', '部品', '零部件'],
  키트: ['Kit', 'キット', '套件'],
  수동: ['Manual', '手動', '手动'],
  '수신 전': ['Awaiting data', '受信待ち', '等待接收'],
  오류: ['Error', 'エラー', '错误'],
  '상태 모름': ['Status unknown', '状態不明', '状态未知'],
  카고: ['Cargo', 'カーゴ', '货运版'],
  패신저: ['Passenger', 'パッセンジャー', '乘用版'],
  샤시캡: ['Chassis cab', 'シャシーキャブ', '底盘驾驶室'],
  위험: ['Critical', '重大', '严重'],
  주의: ['Warning', '注意', '警告'],
  알림: ['Info', '通知', '提示'],
  해제: ['Cleared', '解除', '已解除'],
  '재가동 권고': ['Restart recommendation', '再稼働推奨', '建议重启'],
  '살펴보는 중': ['Monitoring', '監視中', '监控中'],
  '라인 막힘': ['Line blocked', 'ライン閉塞', '产线阻塞'],
  '설비 고장': ['Equipment fault', '設備故障', '设备故障'],
  '인버터 트립': ['Inverter trip', 'インバータトリップ', '变频器跳闸'],
  '배터리 부족': ['Low battery', 'バッテリー残量低下', '电量不足'],
  '체결 불량': ['Fastening defect', '締結不良', '紧固不良'],
  '장착 위치 불량': ['Incorrect installation position', '取付位置不良', '安装位置不良'],
  '동작 시험 실패': ['Functional test failure', '動作試験失敗', '功能测试失败'],
  '부품 누락': ['Missing part', '部品欠落', '部件缺失'],
  '갭·단차 초과': ['Gap or flushness out of tolerance', '隙間・段差の公差超過', '间隙或面差超限'],
  '외관 결함': ['Appearance defect', '外観不良', '外观缺陷'],
  '육안 불량': ['Visual inspection defect', '目視検査不良', '目视检查不良'],
  장애물: ['Obstacle', '障害物', '障碍物'],
  // T3-81: 메인 라인 '정지 권고' 대신 '정지 위험 · 대응 필요'. 정지 여부는 작업자 HMI에서 판단한다
  '메인 라인 정지 위험': ['Main line stop risk', 'メインライン停止リスク', '主线停线风险'],
  '정지 위험 · 대응 필요': [
    'Stop risk · action required',
    '停止リスク・要対応',
    '停线风险 · 需处置',
  ],
  '정지 위험입니다. 원인을 확인하고 지금 할 수 있는 대응을 먼저 하세요.': [
    'Stop risk. Check the cause first and take the response you can carry out now.',
    '停止リスクがあります。まず原因を確認し、今できる対応を行ってください。',
    '存在停线风险。请先确认原因，并采取当前可执行的应对措施。',
  ],
  '실제 안전 이상이면 현장 절차를 따르세요. 설비 정지 여부는 작업자 HMI에서 판단하며, OnTrack은 설비를 직접 멈추지 않습니다.':
    [
      'If there is a real safety problem, follow the on-site procedure. The operator HMI decides whether to stop equipment, and OnTrack does not stop equipment directly.',
      '実際に安全上の異常がある場合は、現場の手順に従ってください。設備を停止するかどうかは作業者用HMIで判断し、OnTrackが設備を直接停止することはありません。',
      '如确有安全异常，请遵循现场流程。是否停止设备由操作员HMI判断，OnTrack不会直接停止设备。',
    ],
  '이유를 모름 · 현장에서 순서대로 확인': [
    'Reason unknown · check on site in this order',
    '理由不明 · 現場で順番に確認',
    '原因不明 · 请按顺序现场确认',
  ],
  '현장 확인': ['On-site check', '現場確認', '现场确认'],
  '주변 장애물 확인': ['Check surrounding obstacles', '周辺の障害物を確認', '确认周围障碍物'],
  'FMS 담당 호출': ['Call the FMS owner', 'FMS担当者を呼ぶ', '呼叫FMS负责人'],
  '통신 끊김 · 위험': ['Communication lost · critical', '通信切断 · 重大', '通信中断 · 严重'],
  '이 브라우저에서 3D를 그릴 수 없습니다 (WebGL을 켜 주세요)': [
    '3D is unavailable. Enable WebGL in this browser.',
    '3D表示を利用できません。このブラウザーでWebGLを有効にしてください。',
    '无法显示3D。请在此浏览器中启用WebGL。',
  ],
  // T3-81 BF 위험 요약
  'BF 정지 위험 요약': ['BF stop risk summary', 'BF停止リスクの要約', 'BF停线风险摘要'],
  '확인함 · 위험 지속': [
    'Acknowledged · risk continues',
    '確認済み・リスク継続',
    '已确认 · 风险持续',
  ],
  '확인(ACK)은 위험을 알아봤다는 표시이며, 해소된 것은 아닙니다.': [
    'Acknowledgement (ACK) means the risk was noticed. It does not mean the risk is resolved.',
    '確認（ACK）はリスクを認識したという表示であり、解消を意味しません。',
    '确认（ACK）表示已注意到风险，并不代表风险已解除。',
  ],
  해소: ['Resolved', '解消', '已解除'],
  '위험 없음': ['No risk', 'リスクなし', '无风险'],
  '계산 불가': ['Cannot calculate', '計算不可', '无法计算'],
  대응: ['Response', '対応', '应对'],
  '픽업 담당 AGV': ['Pickup AGV', '集荷担当AGV', '取货负责AGV'],
  '근거 없음 · 확인 필요': ['No basis · check needed', '根拠なし・要確認', '无依据 · 需确认'],
  '후보이며 실제 배정과 다를 수 있음': [
    'Candidate; may differ from the actual assignment',
    '候補であり、実際の割り当てと異なる場合があります',
    '为候选，可能与实际分配不同',
  ],
}

// 열린 위험·주의인데 조치가 비었을 때의 안내. '대응 불필요·정상'으로 읽히거나 'FMS 가 배정 중'이라는 뜻으로 읽히면 안 된다
export const NO_ACTION_NOTICE =
  '실행 가능한 자동 배정 조치 없음 — 차체 AGV 배차·충전·통신 상태 확인'

export function uiText(text) {
  const translation = Object.hasOwn(labels, text) ? labels[text] : null
  return translation ? t(text, ...translation) : text
}

// '확인 필요'는 uiText 에서 경보 확인 줄의 'Acknowledgment required'(ACK 필요)다. 판단할 자료가 모자란다는 뜻(BF 띠의 판단 불가)은 따로 번역한다
export const needsCheckText = () => t('확인 필요', 'Needs check', '要確認', '需要核实')

export function localizeAlertTitle(title, fallback) {
  if (language.value === 'ko') return title || fallback
  if (Object.hasOwn(labels, title)) return uiText(title)
  return uiText(fallback) || title
}

// ---- 경보 원인·조치 한 줄 (docs/api/alerts.md) ----
// 서버는 {code, message(한국어)}만 보낸다(params는 DB에 없다). 여기서는 정규식으로 ID·숫자만 꺼내
// {code, params}를 만들고, 문장은 te()가 언어별 카탈로그 템플릿(alert.note.*)으로 만든다.
// params가 이미 있는 원인(fake 데이터)은 그대로 쓴다. 모양을 모르는 문구는 원문을 보인다.
const ID = String.raw`[^\s·(),:]+`
const word = (name) => ({ key: `alert.word.${name}` })
const part = (name, params) => ({ key: `alert.part.${name}`, params })
const orUnknown = (value) => (value === '모름' ? word('unknown') : value)

function parseSignal(text) {
  const m = new RegExp(`^(${ID})( 라인)? 신호 없음(?: · 서버 마지막 수신 (.+))?$`).exec(text)
  if (!m) return null
  const [, id, line, time] = m
  if (time)
    return {
      code: 'COMM_LOST.AGV',
      params: { agv_id: id, time: time === '기록 없음' ? word('noRecord') : time },
    }
  return { code: line ? 'COMM_LOST.ZONE' : 'COMM_LOST.EQUIPMENT', params: { target: id } }
}

function parsePosition(text) {
  const where = /^끊기기 직전 위치: (.+)$/.exec(text)?.[1]
  if (!where) return null
  const node = new RegExp(`^노드 (${ID})$`).exec(where)?.[1]
  if (node) return { code: 'AGV_LAST_NODE.NODE', params: { node_id: node } }
  const xy = /^노드 모름 \(좌표 x=(-?[\d.]+) y=(-?[\d.]+)\)$/.exec(where)
  if (xy) return { code: 'AGV_LAST_NODE.COORDS', params: { x: xy[1], y: xy[2] } }
  return where === '모름' ? { code: 'AGV_LAST_NODE.UNKNOWN', params: {} } : null
}

function parseTask(text) {
  const value = /^끊기기 직전 작업: (.+)$/.exec(text)?.[1]
  if (!value) return null
  let m = new RegExp(
    `^운반 중 (${ID}) · 단계 (${ID})(?: · 남은 노드 (\\d+|모름))?(?: · 작업 차체 (${ID}))?$`,
  ).exec(value)
  if (m) {
    const [, task, stage, nodes, body] = m
    const items = []
    if (nodes) items.push(part('remainingNodes', { count: orUnknown(nodes) }))
    if (body) items.push(part('taskBody', { body_no: orUnknown(body) }))
    return { code: 'AGV_TRANSFER', params: { task_id: task, stage, details: { items } } }
  }
  if (value === '운반 중 아님 (AGV가 받은 주문 없음)')
    return { code: 'AGV_NO_TRANSFER.NO_ORDER', params: {} }
  m = new RegExp(`^운반 중 아님 \\(마지막 주문 (${ID}) 노드를 모두 지남\\)$`).exec(value)
  if (m) return { code: 'AGV_NO_TRANSFER.NODES_PASSED', params: { order_id: m[1] } }
  m = new RegExp(`^운반 중 아님 \\(마지막 작업 (${ID}) (${ID})\\)$`).exec(value)
  if (m) return { code: 'AGV_NO_TRANSFER.FINISHED', params: { task_id: m[1], task_status: m[2] } }
  m = new RegExp(
    `^확인 불가 \\(주문 (${ID})의 FMS 작업 정보 없음 · 남은 노드 (\\d+|모름)\\)$`,
  ).exec(value)
  if (m)
    return {
      code: 'AGV_TASK_UNKNOWN.NO_FMS_TASK',
      params: { order_id: m[1], count: orUnknown(m[2]) },
    }
  m = new RegExp(`^확인 불가 \\(작업 (${ID})이\\(가\\) (${ID})에 배정됨\\)$`).exec(value)
  if (m) return { code: 'AGV_TASK_UNKNOWN.OTHER_AGV', params: { task_id: m[1], agv_id: m[2] } }
  m = new RegExp(
    `^진행 여부 확인 불가 \\(작업 (${ID}) · 단계 (${ID}) · (남은 노드 모름|AGV는 주문 노드를 모두 지남) · 작업 차체 (${ID})\\)$`,
  ).exec(value)
  if (m)
    return {
      code: 'AGV_TASK_UNKNOWN.PROGRESS',
      params: {
        task_id: m[1],
        stage: m[2],
        reason: word(m[3] === '남은 노드 모름' ? 'remainingUnknown' : 'allNodesPassed'),
        body_no: orUnknown(m[4]),
      },
    }
  return null
}

const LOAD_KINDS = { 차체: 'body', 키트: 'kit', 적재물: 'load' }

function parseLoad(text) {
  const value = /^끊기기 직전 적재\(AGV 보고\): (.+)$/.exec(text)?.[1]
  if (!value) return null
  if (value === '없음') return { code: 'AGV_LOAD', params: { loads: word('none') } }
  const items = []
  for (const piece of value.split(' · ')) {
    const m = new RegExp(`^(${ID}) (${ID}|\\(번호 없음\\))$`).exec(piece)
    if (!m) return null
    const kind = LOAD_KINDS[m[1]] ? word(LOAD_KINDS[m[1]]) : m[1]
    const id = m[2] === '(번호 없음)' ? word('noNumber') : m[2]
    items.push(part('loadItem', { kind, load_id: id }))
  }
  return { code: 'AGV_LOAD', params: { loads: { items, join: ' · ' } } }
}

function parseFieldCheck(text) {
  const m = new RegExp(
    `^현장 확인 필요: (${ID})(?:을\\(를\\) 노드 (${ID}) 부근에서 확인|( 마지막 위치 모름 · 현장에서 AGV를 찾아 확인))(?: · (?:작업 (${ID}) 운반 상태와 차체 적재 확인|(운반 작업 진행 여부 확인)|(적재물 확인)))?$`,
  ).exec(text)
  if (!m) return null
  const [, agv, node, lost, task, progress, load] = m
  let extra = ''
  if (task) extra = part('checkTransfer', { task_id: task })
  else if (progress) extra = part('checkProgress')
  else if (load) extra = part('checkLoad')
  return lost
    ? { code: 'FIELD_CHECK.LOST', params: { agv_id: agv, extra } }
    : { code: 'FIELD_CHECK.NODE', params: { agv_id: agv, node_id: node, extra } }
}

// 알람 코드·정지 사유는 설비·라인이 보낸 값이라 원문 그대로 끼운다
function parseFault(text, code) {
  const m = new RegExp(`^(${ID}) 고장(?: (.+))?$`).exec(text)
  if (!m) return null
  return {
    code: code === 'INV_TRIP' ? 'INV_TRIP' : 'EQUIP_FAULT',
    params: { equip_id: m[1], alarm: m[2] ? ` ${m[2]}` : '' },
  }
}

function parseBlocked(text) {
  const m = new RegExp(`^(${ID}) 막힘(?: \\((.+)\\))?$`).exec(text)
  return m
    ? { code: 'LINE_BLOCKED', params: { zone_id: m[1], reason: m[2] ? ` (${m[2]})` : '' } }
    : null
}

function parseInspection(text) {
  const seconds = /^다음 차 도착까지 약 (\d+)초$/.exec(text)?.[1]
  return seconds ? { code: 'INSPECTION_IDLE', params: { seconds } } : null
}

const AGV_COUNTS = {
  '작업 중': 'BUSY',
  '진행 없음': 'STALLED',
  '작업 여부 모름': 'WORK_UNKNOWN',
  '충전 필요': 'LOW_BATTERY',
  '통신 끊김': 'COMM_LOST',
  '위치 모름': 'POSITION_UNKNOWN',
  '받은 적 없음': 'NO_DATA',
}

// 진행 없음 AGV 목록: "AGV-B04(D_WB, 12:34:56부터), AGV-B05(위치 모름, 01:02:03부터)"
function parseStalledTail(tail) {
  const items = []
  for (const piece of tail.split(/(?<=\)), /)) {
    const m = new RegExp(`^(${ID})\\(([^,()]+), (\\d{2}:\\d{2}:\\d{2})부터\\)$`).exec(piece)
    if (!m) return null
    items.push(
      part('stalledAgv', {
        agv_id: m[1],
        node: m[2] === '위치 모름' ? word('positionUnknown') : m[2],
        time: m[3],
      }),
    )
  }
  return part('agvStalled', { agvs: { items, join: ', ' } })
}

// 쉬는 AGV 요약: 쉬는 차체 AGV 없음 | 가장 가까운 쉬는 차체 AGV: ID N초, 뒤에 (개수들)와 · 진행 없음: 목록
function parseIdleSummary(text) {
  const m = new RegExp(
    `^(?:(쉬는 차체 AGV 없음)|가장 가까운 쉬는 차체 AGV: (${ID}) (\\d+)초)(?: \\(([^()]+)\\))?(?: · 진행 없음: (.+))?$`,
  ).exec(text)
  if (!m) return null
  const [, none, agv, seconds, others, stalledTail] = m
  let counts = ''
  if (others) {
    const items = []
    for (const piece of others.split(', ')) {
      const c = /^(.+) (\d+)대$/.exec(piece)
      if (!c || !AGV_COUNTS[c[1]]) return null
      items.push(part(`agvCount.${AGV_COUNTS[c[1]]}`, { count: c[2] }))
    }
    counts = part('agvCounts', { counts: { items, join: ', ' } })
  }
  const stalled = stalledTail ? parseStalledTail(stalledTail) : ''
  if (stalled === null) return null
  return none
    ? { code: 'BODY_AGV_SHORTAGE.NONE', params: { others: counts, stalled } }
    : {
        code: 'BODY_AGV_SHORTAGE.NEAREST',
        params: { agv_id: agv, seconds, others: counts, stalled },
      }
}

// BF 픽업 담당 AGV의 ETA를 못 쓰는 이유 (BfPickupEtaSource.invalidReason)
const PICKUP_REASONS = {
  '값 없음': 'NO_VALUE',
  'AGV 상태 모름': 'NO_STATUS',
  '통신 끊김': 'COMM_LOST',
  '진행 없음': 'STALLED',
}

// "AGV-B02 ETA 확인 필요(이유), AGV-B03 ETA 확인 필요(이유)"
function parsePickupUnconfirmed(text) {
  const items = []
  for (const piece of text.split(', ')) {
    const m = new RegExp(`^(${ID}) ETA 확인 필요\\((.+)\\)$`).exec(piece)
    if (!m) return null
    const stale = /^(\d+)초 전 값$/.exec(m[2])
    const reason = stale
      ? part('pickupReason.STALE', { seconds: stale[1] })
      : PICKUP_REASONS[m[2]] && part(`pickupReason.${PICKUP_REASONS[m[2]]}`)
    if (!reason) return null
    items.push(part('pickupUnconfirmed', { agv_id: m[1], reason }))
  }
  return { items, join: ', ' }
}

function parseShortage(text) {
  const pickup = /^BF 픽업 담당 (.+)$/.exec(text)
  if (!pickup) return parseIdleSummary(text)
  const rest = pickup[1]
  // 담당 AGV 중 쓸 수 있는 ETA가 있음: "AGV-B01 40초" (+ " · 못 쓰는 AGV 목록")
  const valid = new RegExp(`^(${ID}) (\\d+)초(?: · (.+))?$`).exec(rest)
  if (valid) {
    const [, agv, seconds, unconfirmed] = valid
    const list = unconfirmed ? parsePickupUnconfirmed(unconfirmed) : ''
    if (list === null) return null
    return {
      code: 'BODY_AGV_SHORTAGE.PICKUP',
      params: {
        agv_id: agv,
        seconds,
        unconfirmed: list && part('pickupUnconfirmedTail', { list }),
      },
    }
  }
  // 전부 못 씀: "목록 · 쉬는 AGV 요약"
  const split = rest.indexOf(' · ')
  if (split < 0) return null
  const list = parsePickupUnconfirmed(rest.slice(0, split))
  const idle = parseIdleSummary(rest.slice(split + 3))
  if (!list || !idle) return null
  return {
    code: 'BODY_AGV_SHORTAGE.PICKUP_UNCONFIRMED',
    params: { list, idle: { key: `alert.note.${idle.code}`, params: idle.params } },
  }
}

// 고장 목록(셀(설비 상태, …))은 식별자와 상태 값이라 원문 그대로 끼운다
function parseCellFault(text) {
  const m = new RegExp(`^BF 맨 앞 (${ID})의 목적 셀을 쓸 수 없음: (.+)$`).exec(text)
  return m ? { code: 'CELL_FAULT', params: { body_no: m[1], faults: m[2] } } : null
}

function parseCellFull(text) {
  const m = new RegExp(
    `^BF 맨 앞 (${ID})의 목적 셀 (${ID}) 작업 중, 남은 (\\d+)초(?: \\(고장: (.+)\\))?$`,
  ).exec(text)
  if (!m) return null
  const [, body, cell, seconds, faults] = m
  return {
    code: 'CELL_FULL',
    params: {
      body_no: body,
      cell_id: cell,
      seconds,
      faults: faults ? part('cellFaults', { faults }) : '',
    },
  }
}

function parseKitShortage(text) {
  const cell = new RegExp(`^(${ID}) 셀 키트 결품$`).exec(text)?.[1]
  return cell ? { code: 'KIT_SHORTAGE', params: { cell_id: cell } } : null
}

// 서버는 더 안 보내지만(#127) 예전 경보 이력에 남아 있다. 번역 키·파서는 지우지 않는다
const parsePrioritize = (text) =>
  text === '유휴 차체 AGV를 BF에 우선 배정' ? { code: 'PRIORITIZE_IDLE_AGV', params: {} } : null

function parseUseS4(text) {
  const cell = new RegExp(`^(${ID})\\(유연 셀\\) 대체 투입$`).exec(text)?.[1]
  return cell ? { code: 'USE_S4', params: { cell_id: cell } } : null
}

// T3-87: 권할 조치를 지금 실행할 수 없는 이유 중 S4 두 가지(#122). 'AGV 우선 배정 불가'는 mapAlert 가 거른다. 고장 목록은 식별자와 상태라 원문 그대로 끼운다
function parseActionUnavailable(text) {
  const busy = new RegExp(`^(${ID}) 대체 투입 불가: (${ID}) 작업 중, 남은 ([0-9]+)초$`).exec(text)
  if (busy)
    return { code: 'ACTION_UNAVAILABLE.CELL_BUSY', params: { cell_id: busy[2], seconds: busy[3] } }
  const fault = new RegExp(`^(${ID}) 대체 투입 불가: (${ID}) 고장[(](.+)[)]$`).exec(text)
  return fault
    ? { code: 'ACTION_UNAVAILABLE.CELL_FAULT', params: { cell_id: fault[2], faults: fault[3] } }
    : null
}

// 서버 원인·조치 코드 → 문구 모양. 코드가 없거나 모르는 코드면 모든 모양을 차례로 맞춰 본다.
const NOTE_PARSERS = {
  ACTION_UNAVAILABLE: parseActionUnavailable,
  COMM_LOST: parseSignal,
  AGV_LAST_NODE: parsePosition,
  AGV_TRANSFER: parseTask,
  AGV_NO_TRANSFER: parseTask,
  AGV_TASK_UNKNOWN: parseTask,
  AGV_LOAD: parseLoad,
  FIELD_CHECK: parseFieldCheck,
  EQUIP_FAULT: parseFault,
  INV_TRIP: parseFault,
  LINE_BLOCKED: parseBlocked,
  INSPECTION_IDLE: parseInspection,
  BODY_AGV_SHORTAGE: parseShortage,
  CELL_FAULT: parseCellFault,
  CELL_FULL: parseCellFull,
  KIT_SHORTAGE: parseKitShortage,
  PRIORITIZE_IDLE_AGV: parsePrioritize,
  USE_S4: parseUseS4,
}
const ALL_NOTE_PARSERS = [...new Set(Object.values(NOTE_PARSERS))]

/** 원인·조치 한 줄 → {code, params}. 모르면 null */
export function parseAlertNote(text, code) {
  if (!text || typeof text !== 'string') return null
  const parsers = Object.hasOwn(NOTE_PARSERS, code) ? [NOTE_PARSERS[code]] : ALL_NOTE_PARSERS
  for (const parse of parsers) {
    const parsed = parse(text, code)
    if (parsed) return parsed
  }
  return null
}

/**
 * 원인·조치 한 줄을 화면 언어로. note는 서버 문구(문자열)이거나 {code, message, params}다.
 * params가 있으면 그대로, 없으면 문구에서 ID·숫자를 꺼내 te()로 만든다.
 */
export function localizeAlertNote(text, code, params) {
  if (language.value === 'ko' || !text || typeof text !== 'string') return text
  const fixed = uiText(text)
  if (fixed !== text) return fixed
  if (params && code) return te(code, params, text)
  const parsed = parseAlertNote(text, code)
  return parsed ? te(parsed.code, parsed.params, text) : text
}

/** 원인·조치 목록. codes·params는 같은 순서의 배열(mapAlert의 causeNoteCodes·causeNoteParams 등) */
export function localizeAlertNotes(texts, codes, params) {
  return (texts ?? []).map((text, i) => localizeAlertNote(text, codes?.[i], params?.[i]))
}
