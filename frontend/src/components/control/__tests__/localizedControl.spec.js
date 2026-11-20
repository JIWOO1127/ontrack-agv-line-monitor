import { afterEach, expect, it } from 'vitest'
import { mount } from '@vue/test-utils'
import { useControlLocale } from '@/domain/controlLocale'
import AlertPanel from '../AlertPanel.vue'
import MapLegend from '../MapLegend.vue'
import WorkPanel from '../WorkPanel.vue'

const { setLanguage } = useControlLocale()
afterEach(() => setLanguage('ko'))

it('rerenders mounted control panels in Japanese and Simplified Chinese', async () => {
  const alert = mount(AlertPanel)
  const legend = mount(MapLegend)
  const work = mount(WorkPanel)
  try {
    await setLanguage('ja')
    expect(alert.text()).toContain('有効な警報なし')
    expect(legend.text()).toContain('積載物')
    expect(work.text()).toContain('進行中の作業なし')
    await setLanguage('zh-CN')
    expect(alert.text()).toContain('无活动警报')
    expect(legend.text()).toContain('运输货物')
    expect(work.text()).toContain('无进行中的任务')
  } finally {
    alert.unmount()
    legend.unmount()
    work.unmount()
  }
})
