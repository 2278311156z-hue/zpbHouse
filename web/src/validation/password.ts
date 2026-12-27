export const temporaryPassword = '123456'
const passwordMinimum = 6
export const passwordHint = `至少 ${passwordMinimum} 个字符`
// 字符串迭代按 Unicode 码点计数，原生 minlength 会按 UTF-16 代码单元计数。
export function passwordError(value: string) {
  return [...value].length < passwordMinimum ? '密码' + passwordHint : ''
}
