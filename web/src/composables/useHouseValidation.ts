import { ref, computed, nextTick, useTemplateRef, type Ref } from 'vue'
import type { House } from '../models/house'

export const roomFields = [
  ['bedrooms', '室'],
  ['living', '厅'],
  ['bathrooms', '卫'],
  ['kitchens', '厨'],
  ['balconies', '阳台'],
] as const

export function useHouseValidation(h: Ref<House>, mismatch: Ref<string>, custom: Ref<boolean>) {
  const property = useTemplateRef<HTMLFormElement>('property')
  const touched = ref(new Set<string>())
  const checkAll = ref(false)
  // 删除联系人时，保留其余各行的独立校验状态。
  const contacts = new WeakMap<object, string>()
  let contactSeq = 0
  function contactKey(o: object) {
    if (!contacts.has(o)) contacts.set(o, 'owner' + ++contactSeq)
    return contacts.get(o)!
  }
  function markTouched(event: FocusEvent) {
    const el = event.target
    if (el instanceof HTMLInputElement && el.name) touched.value.add(el.name)
  }
  const issues = computed(() => {
    const errors = new Map<string, string>()
    const v = h.value
    function check(key: string, bad: boolean, message: string) {
      if (bad && (checkAll.value || touched.value.has(key))) errors.set(key, message)
    }
    check('district', !v.district.trim(), '请填写区县')
    check('community', !v.community.trim() || !!mismatch.value, mismatch.value || '请填写小区名称')
    check('building', !v.building.trim(), '请填写楼栋')
    check('unit', !v.unit.trim(), '请填写单元，无单元的房源可填“无单元”')
    check('room', !v.room.trim(), '请填写房号')
    check('address', !v.address.trim(), '请填写详细地址')
    for (const [key, label] of roomFields) {
      const min = key === 'bedrooms' ? 1 : 0
      check(
        key,
        !Number.isInteger(v[key]) || v[key] < min || v[key] > 100,
        '户型中的“' + label + '”请填 ' + min + ' 至 100 的整数',
      )
    }
    const decimal = (n: number) => Number.isFinite(n) && Number(n.toFixed(2)) === n
    check(
      'area',
      !decimal(v.area) || v.area <= 0 || v.area > 1000000,
      '请填写大于 0 且不超过 100 万的建筑面积，最多两位小数',
    )
    const provided = (n: unknown) => n !== '' && n != null
    check(
      'floor',
      !v.floor ||
        !Number.isInteger(v.floor) ||
        v.floor < -50 ||
        v.floor > 500 ||
        (v.totalFloors > 0 && v.floor > v.totalFloors),
      !v.floor ? '请填写所在楼层，不能为 0' : '请核对所在楼层及总楼层',
    )
    check(
      'totalFloors',
      provided(v.totalFloors) &&
        (!Number.isInteger(v.totalFloors) || v.totalFloors < 0 || v.totalFloors > 500),
      '总楼层请填 0 至 500 的整数',
    )
    check(
      'rent',
      provided(v.rent) && (!decimal(v.rent) || v.rent < 0 || v.rent > 100000000),
      '月租金请填 0 至 1 亿的金额，最多两位小数',
    )
    check('payment', custom.value && !v.payment.trim(), '请填写自定义押付方式')
    v.owners.forEach((o, i) => {
      const key = contactKey(o)
      const who = i ? '第 ' + (i + 1) + ' 位联系人' : '房东'
      check(key + 'Name', !o.name.trim(), '请填写' + who + '姓名')
      const phone = o.phone.trim()
      check(
        key + 'Phone',
        !/^[0-9０-９+()（） ,，;；/\-#转]+$/.test(phone) || phone.replace(/[^0-9０-９]/g, '').length < 3,
        phone ? '请检查' + who + '的联系电话' : '请填写' + who + '的联系电话',
      )
    })
    return errors
  })
  function field(name: string) {
    const message = issues.value.get(name)
    return { name, 'aria-invalid': message ? true : undefined, 'aria-description': message }
  }
  const warning = computed(() => {
    const [first] = issues.value.values()
    return first && issues.value.size > 1 ? first + '（共 ' + issues.value.size + ' 处标红）' : first
  })
  function validate() {
    checkAll.value = true
    if (!issues.value.size) return true
    void nextTick(() => {
      const input = property.value?.querySelector<HTMLInputElement>('[aria-invalid="true"]')
      input?.focus({ preventScroll: true })
      input?.scrollIntoView({ block: 'nearest' })
    })
    return false
  }

  function resetValidation() {
    touched.value.clear()
    checkAll.value = false
  }
  return { touched, contactKey, markTouched, field, warning, validate, resetValidation }
}
