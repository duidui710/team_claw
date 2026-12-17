export interface MdmRow {
  code: string
  name?: string
  username?: string
  managementUnit?: string
  orgDimensions?: string
  sysStatus?: string
  sysDelete?: string
  empStatus?: string
  company?: string
  department?: string
  email?: string
  versionNumber: number | null
  receivedAt?: string
}

interface Organization {
  sourceSystem: string
  code: string
  name: string
  dimension?: string
  parentCode?: string
  active: boolean
  deleted: boolean
  version?: number
}

interface Person {
  sourceSystem: string
  personCode: string
  loginName: string
  displayName: string
  companyCode?: string
  departmentCode?: string
  email?: string
  effective: boolean
  deleted: boolean
  stateVersion?: number
}

/** Display the canonical directory without mixing laboratory identities into employee counts. */
export function centerMdmRows(organizations: Organization[], people: Person[]) {
  const orgs: MdmRow[] = organizations.filter(row => row.sourceSystem === 'mdm:ciic').map(row => ({
    code: row.code, name: row.name, orgDimensions: row.dimension, managementUnit: row.parentCode,
    sysStatus: row.active && !row.deleted ? '启用' : '停用', versionNumber: row.version ?? null,
  }))
  const persons: MdmRow[] = people.filter(row => row.sourceSystem === 'mdm:ciic').map(row => ({
    code: row.personCode, username: row.loginName, name: row.displayName,
    company: row.companyCode, department: row.departmentCode, email: row.email,
    empStatus: row.effective && !row.deleted ? '可用' : '不可用', sysDelete: row.deleted ? '是' : '否',
    versionNumber: row.stateVersion ?? null,
  }))
  orgs.sort((a,b) => a.code.localeCompare(b.code))
  persons.sort((a,b) => a.code.localeCompare(b.code))
  return { orgs, persons }
}

export function searchMdmRows(rows: MdmRow[], keyword: string) {
  const needle = keyword.trim().toLocaleLowerCase()
  if (!needle) return rows
  return rows.filter(row => [row.code, row.name, row.username, row.email].some(value => value?.toLocaleLowerCase().includes(needle)))
}
