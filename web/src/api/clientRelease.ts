import { api } from '../api'
import type { Device, Policy, ReleaseChange, Snapshot } from '../types/clientRelease'

function isPolicy(value: Policy) {
  return value && Number.isSafeInteger(value.build) && value.build >= 0 && typeof value.force === 'boolean'
}

function isDevice(value: Device) {
  return (
    value &&
    typeof value.id === 'string' &&
    typeof value.name === 'string' &&
    typeof value.ip === 'string' &&
    Number.isSafeInteger(value.build) &&
    Number.isSafeInteger(value.lastSeen) &&
    typeof value.online === 'boolean' &&
    typeof value.legacy === 'boolean' &&
    (value.pilotCapable == null || typeof value.pilotCapable === 'boolean')
  )
}

export async function clientSnapshot() {
  const data = await api<Snapshot>('client-release/devices')
  if (!isPolicy(data) || !Array.isArray(data.devices) || !data.devices.every(isDevice)) {
    throw new Error('客户端列表异常，请稍后重试')
  }
  const plan = data.pilot
  if (
    plan != null &&
    (!isPolicy(plan) ||
      !plan.revision ||
      !Array.isArray(plan.targets) ||
      !plan.targets.length ||
      !plan.targets.every((id) => typeof id === 'string'))
  ) {
    throw new Error('试点信息异常，请稍后重试')
  }
  data.devices.sort(
    (a, b) =>
      Number(b.online) - Number(a.online) ||
      a.name.localeCompare(b.name, 'zh-CN') ||
      a.ip.localeCompare(b.ip),
  )
  return data
}

/** 指定空列表表示遗漏试点电脑，禁止回退到全员发布。 */
export async function publishClient(file: File, force: boolean, targets?: string[]) {
  const data = new FormData()
  data.append('file', file)
  data.append('force', String(force))
  if (targets) {
    if (!targets.length) throw new Error('请选择试点电脑')
    data.append('targets', targets.join(','))
  }
  const build = await api<number>(targets ? 'client-release/pilot' : 'client-release', 'POST', data)
  if (!Number.isSafeInteger(build) || build <= 0) throw new Error('请重新打开版本管理确认客户端版本')
  return build
}

export async function changeRelease(change: ReleaseChange) {
  const policy = change.action
    ? await api<Policy>('client-release/pilot/' + change.action, 'POST', {
        revision: change.revision,
        force: change.force,
      })
    : await api<Policy>('client-release/mode', 'POST', change)
  if (!isPolicy(policy)) throw new Error('请重新打开版本管理确认更新方式')
  return policy
}
