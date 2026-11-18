# Pure plan construction. Loading this file does not access DB/files or reset data.
function Get-LocalResetPlan {
    param([switch]$IncludeEquipMessages)
    $tables = @('work_order_step', 'work_order_event', 'work_order',
        'equipment_event', 'equipment_state', 'line_state', 'agv_state',
        'alert_event', 'alert', 'fms_task_event', 'fms_task_assignment', 'fms_task',
        'production_plan_item', 'production_plan')
    if ($IncludeEquipMessages) { $tables += 'equip_event_message' }
    $identifiers = ($tables | ForEach-Object { 'public."' + $_ + '"' }) -join ', '
    $countSql = ($tables | ForEach-Object { "SELECT '$_' AS table_name, count(*) AS rows FROM public.`"$_`"" }) -join ' UNION ALL '
    [pscustomobject]@{
        tables = $tables
        sql = "BEGIN; SET LOCAL lock_timeout = '5s'; TRUNCATE TABLE $identifiers RESTART IDENTITY; COMMIT;"
        countSql = $countSql + ';'
    }
}
